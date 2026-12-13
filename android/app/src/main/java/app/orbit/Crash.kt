package app.orbit

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Geocoder
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.math.sqrt
import uniffi.orbit.AccelSample
import uniffi.orbit.CrashIncident
import uniffi.orbit.CrashTick
import uniffi.orbit.emergencyNumber

/**
 * Crash detection on this phone. The accelerometer is only switched on while
 * the Rust core says the phone recently moved at driving speed, and readings
 * arrive in hardware-batched chunks so the CPU can sleep between them.
 */
object CrashGuard : SensorEventListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val buf = ArrayList<AccelSample>()
    private var sensing = false
    private var ticker: Job? = null
    private var alarm: Ringtone? = null
    private lateinit var ctx: Context

    /** Set by LocationService: re-applies the GPS policy (fresh fixes while checking an impact). */
    @Volatile var onPolicyMayChange: (() -> Unit)? = null

    /** This phone's open crash alert, for the full-screen "Are you OK?" view. */
    val incident = MutableStateFlow<CrashIncident?>(null)

    private val client get() = OrbitApp.instance.client
    private fun now() = System.currentTimeMillis().toULong()

    /** Call after every location fix and when the app starts. */
    fun refresh(context: Context) {
        ctx = context.applicationContext
        scope.launch {
            val wanted = runCatching { client.crashSensingWanted(now()) }.getOrDefault(false)
            incident.value = client.crashIncident()
            setSensing(wanted)
            if ((wanted || incident.value != null) && ticker?.isActive != true) startTicker()
            if (incident.value != null && alarm == null && incident.value?.escalated == false) startAlarm()
        }
    }

    @Synchronized
    private fun setSensing(on: Boolean) {
        if (on == sensing) return
        val sm = ctx.getSystemService(SensorManager::class.java)
        val acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        if (on) {
            // 100 Hz, delivered in batches of up to 1 s.
            sm.registerListener(this, acc, 10_000, 1_000_000) // 100 Hz: a crash pulse is ~100 ms
        } else {
            sm.unregisterListener(this)
            synchronized(buf) { buf.clear() }
        }
        sensing = on
    }

    override fun onSensorChanged(e: SensorEvent) {
        val g = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]) / SensorManager.GRAVITY_EARTH
        val wall = System.currentTimeMillis() - (SystemClock.elapsedRealtimeNanos() - e.timestamp) / 1_000_000
        val batch = synchronized(buf) {
            buf.add(AccelSample(wall.toULong(), g))
            if (buf.size >= 100) ArrayList(buf).also { buf.clear() } else null
        }
        batch?.let { b ->
            scope.launch {
                handle(runCatching { client.onAcceleration(b, now()) }.getOrDefault(CrashTick.Idle))
                onPolicyMayChange?.invoke()
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun startTicker() {
        ticker = scope.launch {
            var n = 0
            while (isActive) {
                delay(1_000)
                // While an alert is open, keep retrying anything that didn't go out (no signal).
                if (++n % 20 == 0 && client.crashIncident() != null) OrbitApp.instance.flushIfPending()
                handle(runCatching { client.crashTick(now()) }.getOrDefault(CrashTick.Idle))
                onPolicyMayChange?.invoke()
                val open = client.crashIncident()
                incident.value = open
                val wanted = client.crashSensingWanted(now())
                setSensing(wanted)
                if (open == null && !wanted) break
            }
        }
    }

    private suspend fun handle(t: CrashTick) {
        when (t) {
            is CrashTick.Detected -> {
                incident.value = t.incident
                startAlarm()
                showAskNotification(t.incident)
                if (ticker?.isActive != true) startTicker()
                syncNow()
            }
            is CrashTick.Escalated -> {
                incident.value = t.incident
                stopAlarm()
                showEscalatedNotification(t.incident)
                if (!t.incident.test) openEmergencyDialer()
                syncNow()
            }
            CrashTick.Idle -> {}
        }
    }

    fun startTest(context: Context) {
        ctx = context.applicationContext
        scope.launch { handle(client.startTestCrash(now())) }
    }

    fun imOk(context: Context) {
        ctx = context.applicationContext
        scope.launch {
            client.crashImOk()
            incident.value = null
            stopAlarm()
            ctx.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
            syncNow()
        }
    }

    fun needHelp(context: Context) {
        ctx = context.applicationContext
        scope.launch { handle(client.crashNeedHelp()) }
    }

    private fun syncNow() {
        runCatching { OrbitApp.instance.events.publish(ctx, client.sync(now())) }
    }

    // ------------------------------------------------------------ alarm & notifications

    private fun startAlarm() {
        if (alarm != null) return
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        alarm = RingtoneManager.getRingtone(ctx, uri)?.apply {
            audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
            if (Build.VERSION.SDK_INT >= 28) isLooping = true
            play()
        }
        ctx.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 400), 0))
    }

    private fun stopAlarm() {
        alarm?.stop(); alarm = null
        ctx.getSystemService(Vibrator::class.java)?.cancel()
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        ctx, 20, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun serviceAction(action: String, code: Int): PendingIntent = PendingIntent.getService(
        ctx, code, Intent(ctx, LocationService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun showAskNotification(i: CrashIncident) {
        val n = NotificationCompat.Builder(ctx, OrbitApp.CH_CRASH)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(if (i.test) "Test: are you OK?" else "Possible crash detected. Are you OK?")
            .setContentText("Your circle has been told. If you don't answer, Orbit asks for help in 60 seconds.")
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setContentIntent(openApp())
            .setFullScreenIntent(openApp(), true)
            .addAction(0, "I'm OK", serviceAction(LocationService.ACTION_CRASH_OK, 21))
            .addAction(0, "Get help", serviceAction(LocationService.ACTION_CRASH_HELP, 22))
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n)
    }

    private fun showEscalatedNotification(i: CrashIncident) {
        val number = Emergency.number(ctx)
        val dial = PendingIntent.getActivity(ctx, 23, Emergency.dialIntent(number), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, OrbitApp.CH_CRASH)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(if (i.test) "Test: your circle was asked to help" else "Your circle was asked to help")
            .setContentText(if (i.test) "In a real crash your phone would now open the emergency dialer." else "Tap to call $number. Tap I'm OK if you're fine.")
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setContentIntent(if (i.test) openApp() else dial)
            .apply { if (!i.test) setFullScreenIntent(dial, true) }
            .apply { if (!i.test) addAction(0, "Call $number", dial) }
            .addAction(0, "I'm OK", serviceAction(LocationService.ACTION_CRASH_OK, 21))
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n)
    }

    /**
     * Android never lets an app place an emergency call by itself; the most it
     * allows is opening the dialer with the number ready. That happens right
     * away if Orbit is on screen, otherwise through the notification.
     */
    private fun openEmergencyDialer() {
        if (MainActivity.visible) {
            runCatching { ctx.startActivity(Emergency.dialIntent(Emergency.number(ctx)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    const val NOTIF_ID = 7
}

/** Helpers for calling or texting a friend or emergency services. */
object Emergency {
    fun number(ctx: Context): String {
        val tm = ctx.getSystemService(TelephonyManager::class.java)
        val iso = listOf(tm?.networkCountryIso, tm?.simCountryIso, Locale.getDefault().country).firstOrNull { !it.isNullOrBlank() } ?: ""
        return emergencyNumber(iso)
    }

    fun dialIntent(number: String) = Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number)))

    fun call(ctx: Context, number: String) = start(ctx, dialIntent(number))

    fun text(ctx: Context, number: String, body: String) =
        start(ctx, Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(number))).putExtra("sms_body", body))

    fun copy(ctx: Context, text: String) {
        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Location", text))
    }

    /**
     * Automated tests never reach the dialer or Messages. The test runner
     * creates this file over adb; apps can't write there, so nothing but a
     * person with adb can switch it on. (Even without it, Orbit only ever
     * opens the dialer or Messages pre-filled: it has no permission to place
     * a call or send a text itself, so a person always has to press Call/Send.)
     */
    private val TEST_SENTINEL = java.io.File("/data/local/tmp/orbit-test-mode")
    val testMode get() = runCatching { TEST_SENTINEL.exists() }.getOrDefault(false)

    private fun start(ctx: Context, i: Intent) {
        if (testMode) {
            android.util.Log.w("OrbitEmergency", "test mode: blocked ${i.action} ${i.data}")
            android.widget.Toast.makeText(ctx, "Test mode: would open ${i.data}", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        runCatching { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /**
     * Street address for a spot: first through the relay over Tor; if that
     * fails, the phone's own geocoder (Google's service) as an emergency
     * fallback, only when someone taps Call/Text for help.
     */
    suspend fun address(ctx: Context, lat: Double, lon: Double): String? {
        val client = OrbitApp.instance.client
        val viaTor = CoroutineScope(Dispatchers.IO).async { runCatching { client.reverseGeocode(lat, lon) }.getOrNull() }
        withTimeoutOrNull(12_000) { viaTor.await() }?.let { return it }
        if (!Geocoder.isPresent()) return null
        return withTimeoutOrNull(8_000) {
            CoroutineScope(Dispatchers.IO).async {
                runCatching {
                    @Suppress("DEPRECATION")
                    Geocoder(ctx, Locale.getDefault()).getFromLocation(lat, lon, 1)?.firstOrNull()?.getAddressLine(0)
                }.getOrNull()
            }.await()
        }
    }

    /** Ready-made text about a friend in a crash alert, plus the address found (if any). */
    suspend fun messageFor(ctx: Context, circleId: String, memberId: String): Pair<String, String?> {
        val client = OrbitApp.instance.client
        val m = client.circles().firstOrNull { it.id == circleId }?.members?.firstOrNull { it.id == memberId }
        val addr = m?.lastFix?.let { address(ctx, it.lat, it.lon) }
        return client.emergencyMessage(circleId, memberId, System.currentTimeMillis().toULong(), addr) to addr
    }

    fun canNotifyFullScreen(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 34 || ctx.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

    fun hasNotificationPermission(ctx: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
}
