package app.orbit

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import uniffi.orbit.Accuracy
import uniffi.orbit.DeviceContext
import uniffi.orbit.LocationFix
import uniffi.orbit.LocationPolicy
import uniffi.orbit.MotionState
import uniffi.orbit.SharingState

/**
 * Foreground service that feeds OS fixes to the Rust core and applies the
 * battery policy it returns. While it runs, a notification always says that
 * location is being shared and offers Pause.
 */
class LocationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var lm: LocationManager
    private var current: LocationPolicy? = null
    private var motion = MotionState.UNKNOWN
    private var lastFix: Location? = null
    private val listener = LocationListenerCompat { onFix(it) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        lm = getSystemService(LocationManager::class.java)
        val main = android.os.Handler(mainLooper)
        CrashGuard.onPolicyMayChange = { main.post { applyPolicy() } }
        // The app came on screen or left it: switch between live and battery-saving updates.
        onVisibilityChanged = { main.post { applyPolicy(); if (MainActivity.visible) freshFix() } }
        hourlyCheck = { main.post { checkMoved() } }
    }

    /**
     * Once an hour (LocateWorker, only while online): standing still, the
     * phone uses no GPS at all, so ask for one cheap Wi-Fi/cell fix to see
     * whether you've moved. If you haven't, nothing is sent.
     */
    @SuppressLint("MissingPermission")
    private fun checkMoved() {
        if (current?.accuracy != Accuracy.PASSIVE || MainActivity.visible) return // already tracking
        val provider = when {
            Build.VERSION.SDK_INT >= 31 && lm.hasProvider(LocationManager.FUSED_PROVIDER) -> LocationManager.FUSED_PROVIDER
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            else -> LocationManager.GPS_PROVIDER
        }
        runCatching {
            LocationManagerCompat.getCurrentLocation(lm, provider, android.os.CancellationSignal(), ContextCompat.getMainExecutor(this)) { loc: Location? ->
                loc?.let { onFix(it) }
            }
        }
    }

    /** Show yourself straight away: the OS's last known fix, then one fresh fix. */
    @SuppressLint("MissingPermission")
    private fun freshFix() {
        runCatching {
            lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
        }.getOrNull()?.let { last ->
            OrbitApp.instance.events.myLocation.value = OrbitApp.instance.events.myLocation.value?.takeIf { it.time > last.time } ?: last
            // Only feed it to your circles if it is recent.
            if (System.currentTimeMillis() - last.time < 2 * 60_000) onFix(last)
        }
        val provider = when {
            Build.VERSION.SDK_INT >= 31 && lm.hasProvider(LocationManager.FUSED_PROVIDER) -> LocationManager.FUSED_PROVIDER
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            else -> LocationManager.NETWORK_PROVIDER
        }
        runCatching {
            LocationManagerCompat.getCurrentLocation(lm, provider, android.os.CancellationSignal(), ContextCompat.getMainExecutor(this)) { loc ->
                loc?.let { onFix(it) }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Location permission taken away (in Settings, or Android restarting
        // the service after it was revoked): a location service may not run
        // then, and trying crashed the app. Stop quietly; the app shows the
        // "Fix in Settings" banner instead.
        val allowed = listOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)
            .any { ContextCompat.checkSelfPermission(this, it) == android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (!allowed) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_PAUSE -> scope.launch { OrbitApp.instance.client.pauseForMinutes(60); syncNow() }
            ACTION_RESUME -> scope.launch { OrbitApp.instance.client.resumeSharing(); syncNow() }
            ACTION_CRASH_OK -> CrashGuard.imOk(this)
            ACTION_CRASH_HELP -> CrashGuard.needHelp(this)
        }
        CrashGuard.refresh(this)
        try {
            ServiceCompat.startForeground(this, 1, statusNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (e: Exception) {
            // Android refused (e.g. started from the background): don't crash.
            android.util.Log.w("OrbitLocation", "can't start in the foreground: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        current = null
        applyPolicy()
        if (intent?.action == null) freshFix()
        return START_STICKY
    }

    override fun onDestroy() {
        LocationManagerCompat.removeUpdates(lm, listener)
        CrashGuard.onPolicyMayChange = null
        onVisibilityChanged = null
        hourlyCheck = null
        scope.cancel()
        super.onDestroy()
    }

    private fun deviceContext(): DeviceContext {
        val bm = getSystemService(BatteryManager::class.java)
        val pm = getSystemService(PowerManager::class.java)
        return DeviceContext(
            motion = motion,
            batteryPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100).toUByte(),
            charging = bm.isCharging,
            lowPowerMode = pm.isPowerSaveMode,
            beingWatched = false, // the core adds live-mode requests itself
            sosActive = false,
            appInForeground = MainActivity.visible,
        )
    }

    private fun onFix(loc: Location) {
        // The blue dot follows you even while paused: it is only shown to you.
        OrbitApp.instance.events.myLocation.value = loc
        // Speed-based motion estimate: no Play Services needed. Wi-Fi/cell
        // fixes carry no speed, so work it out from the previous fix.
        val prev = lastFix
        lastFix = loc
        val speed = when {
            loc.hasSpeed() -> loc.speed
            prev != null && loc.time > prev.time + 30_000 -> {
                val d = (loc.distanceTo(prev) - loc.accuracy - prev.accuracy).coerceAtLeast(0f)
                d / ((loc.time - prev.time) / 1000f)
            }
            else -> null
        }
        motion = when {
            speed == null -> MotionState.UNKNOWN
            speed < 0.5f -> MotionState.STATIONARY
            speed < 2.5f -> MotionState.WALKING
            speed < 7f -> MotionState.CYCLING
            else -> MotionState.DRIVING
        }
        val ctx = deviceContext()
        val fix = LocationFix(
            lat = loc.latitude, lon = loc.longitude, accuracyM = loc.accuracy,
            speedMps = if (loc.hasSpeed()) loc.speed else null,
            batteryPct = ctx.batteryPct, charging = ctx.charging, timestampMs = loc.time.toULong(),
        )
        scope.launch {
            val app = OrbitApp.instance
            val syncNow = runCatching { app.client.onLocation(fix, ctx) }.getOrDefault(false)
            // Offline: keep it queued; it goes out when the connection is back (OrbitApp).
            if (syncNow && OrbitApp.online(this@LocationService)) runCatching { app.events.publish(this@LocationService, app.client.sync(System.currentTimeMillis().toULong())) }
            else if (MainActivity.visible) app.events.circles.value = app.client.circles() // your own card updates at once
            CrashGuard.refresh(this@LocationService)
            applyPolicy()
            updateNotification()
        }
    }

    @SuppressLint("MissingPermission")
    private fun applyPolicy() {
        val policy = OrbitApp.instance.client.locationPolicy(deviceContext(), System.currentTimeMillis().toULong())
        if (policy == current) return
        current = policy
        val quality = when (policy.accuracy) {
            Accuracy.HIGH -> LocationRequestCompat.QUALITY_HIGH_ACCURACY
            Accuracy.BALANCED -> LocationRequestCompat.QUALITY_BALANCED_POWER_ACCURACY
            Accuracy.LOW, Accuracy.PASSIVE -> LocationRequestCompat.QUALITY_LOW_POWER
        }
        val provider = when {
            policy.accuracy == Accuracy.PASSIVE -> LocationManager.PASSIVE_PROVIDER
            Build.VERSION.SDK_INT >= 31 && lm.hasProvider(LocationManager.FUSED_PROVIDER) -> LocationManager.FUSED_PROVIDER
            policy.accuracy == Accuracy.HIGH -> LocationManager.GPS_PROVIDER
            else -> LocationManager.NETWORK_PROVIDER
        }
        val req = LocationRequestCompat.Builder(policy.intervalS.toLong() * 1000)
            .setQuality(quality)
            .setMinUpdateDistanceMeters(policy.distanceFilterM)
            .setMinUpdateIntervalMillis(policy.intervalS.toLong() * 500)
            // Let the OS deliver fixes in batches: the CPU sleeps in between.
            .setMaxUpdateDelayMillis(policy.uploadEveryS.toLong() * 1000)
            .build()
        LocationManagerCompat.removeUpdates(lm, listener)
        LocationManagerCompat.requestLocationUpdates(lm, provider, req, ContextCompat.getMainExecutor(this), listener)
    }

    private fun syncNow() {
        val app = OrbitApp.instance
        runCatching { app.events.publish(this, app.client.sync(System.currentTimeMillis().toULong())) }
        applyPolicy()
        updateNotification()
    }

    private fun updateNotification() {
        getSystemService(android.app.NotificationManager::class.java).notify(1, statusNotification())
    }

    private fun statusNotification(): Notification {
        val paused = runCatching { OrbitApp.instance.client.sharingState() is SharingState.Paused }.getOrDefault(false)
        val circles = OrbitApp.instance.events.circles.value.joinToString { it.name }.ifBlank { "your circles" }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val toggle = Intent(this, LocationService::class.java).setAction(if (paused) ACTION_RESUME else ACTION_PAUSE)
        return NotificationCompat.Builder(this, OrbitApp.CH_SHARING)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle(if (paused) "Location sharing paused" else "Sharing your location")
            .setContentText(if (paused) "Your circles see that you paused" else "With $circles")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, if (paused) "Resume" else "Pause 1 hour", PendingIntent.getService(this, 1, toggle, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
    }

    companion object {
        /** Set while the service runs; MainActivity calls it from onResume/onPause. */
        @Volatile var onVisibilityChanged: (() -> Unit)? = null
        /** Set while the service runs; LocateWorker calls it once an hour. */
        @Volatile var hourlyCheck: (() -> Unit)? = null
        const val ACTION_PAUSE = "app.orbit.PAUSE"
        const val ACTION_RESUME = "app.orbit.RESUME"
        const val ACTION_CRASH_OK = "app.orbit.CRASH_OK"
        const val ACTION_CRASH_HELP = "app.orbit.CRASH_HELP"
    }
}

/** Pause for N minutes. */
fun uniffi.orbit.OrbitClient.pauseForMinutes(minutes: Long) =
    pauseSharing((System.currentTimeMillis() + minutes * 60_000).toULong())
