package app.orbit

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import uniffi.orbit.UpdateInfo
import java.io.File

/**
 * Updates from inside the app: look for a newer build (over Tor), download it
 * and hand it to Android's installer. Nothing is downloaded or installed until
 * the person taps Update. Android only accepts an update signed with the same
 * key as this app, and the app's data stays.
 */
object Updater {
    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Available(val info: UpdateInfo) : State
        data class Downloading(val info: UpdateInfo, val percent: Int) : State
        data class Installing(val info: UpdateInfo) : State
        data class Failed(val message: String, val info: UpdateInfo?) : State
    }

    val state = MutableStateFlow<State>(State.Idle)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private const val CHECK_EVERY_MS = 12 * 3600_000L

    /** Android's "install this update?" screen, when it wants to ask. */
    @Volatile private var confirm: Intent? = null
    /** Update was tapped, but Orbit first needs the "install unknown apps" setting. */
    @Volatile private var waitingForSetting: UpdateInfo? = null

    /** Off in builds without the permanent key (they could never install one), except against a local test relay. */
    fun supported(ctx: Context): Boolean = BuildConfig.UPDATES || !OrbitApp.relayAddress(ctx).endsWith(".onion")

    /** Orbit came on screen: finish what was waiting, or look for an update twice a day at most. */
    fun onAppOpened(ctx: Context) {
        waitingForSetting?.let { info ->
            waitingForSetting = null
            if (ctx.packageManager.canRequestPackageInstalls()) update(ctx, info)
            return
        }
        confirm?.let { openConfirm(ctx.applicationContext); return }
        if (!BuildConfig.UPDATES) return
        val last = prefs(ctx).getLong("update_checked", 0)
        if (System.currentTimeMillis() - last in 0 until CHECK_EVERY_MS) return
        check(ctx, quiet = true)
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("orbit", Context.MODE_PRIVATE)

    private fun busy() = state.value.let { it is State.Checking || it is State.Downloading || it is State.Installing }

    /** `quiet`: an automatic check says nothing unless there is an update. */
    fun check(ctx: Context, quiet: Boolean = false) {
        val app = ctx.applicationContext
        if (busy()) return
        val before = state.value
        if (!quiet) state.value = State.Checking
        scope.launch {
            val result = runCatching { OrbitApp.instance.client.checkUpdate(BuildConfig.VERSION_CODE.toULong()) }
            if (quiet && state.value != before) return@launch // something was tapped meanwhile
            result.onSuccess { info ->
                prefs(app).edit().putLong("update_checked", System.currentTimeMillis()).apply()
                state.value = if (info != null) State.Available(info) else if (quiet) before else State.UpToDate
            }.onFailure {
                if (!quiet) state.value = State.Failed("Couldn't check for updates. ${it.message ?: ""}".trim(), null)
            }
        }
    }

    fun later() { if (!busy()) state.value = State.Idle }

    fun update(ctx: Context, info: UpdateInfo) {
        if (busy()) return
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            waitingForSetting = info
            runCatching {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            return
        }
        val app = ctx.applicationContext
        state.value = State.Downloading(info, 0)
        scope.launch {
            val apk = File(app.cacheDir, "update.apk")
            val part = File(app.cacheDir, "update.apk.part")
            val progress = launch {
                while (true) {
                    delay(500)
                    val pct = (part.length() * 100 / info.size.toLong()).toInt().coerceIn(0, 99)
                    if (state.value is State.Downloading) state.value = State.Downloading(info, pct)
                }
            }
            try {
                OrbitApp.instance.client.downloadUpdate(info, apk.absolutePath)
                progress.cancel()
                state.value = State.Installing(info)
                install(app, apk)
            } catch (e: Exception) {
                progress.cancel()
                state.value = State.Failed("The update didn't finish. ${e.message ?: ""}".trim(), info)
            } finally {
                progress.cancel()
                apk.delete()
            }
        }
    }

    private fun install(app: Context, apk: File) {
        val installer = app.packageManager.packageInstaller
        // Leftovers of an earlier try.
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName) // anything that isn't Orbit is refused
            setSize(apk.length())
            // Tapping Update was the yes; Android 12+ then needn't ask again.
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            s.openWrite("orbit", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            // Mutable, because the installer adds its result to the intent.
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            s.commit(PendingIntent.getBroadcast(app, 31, Intent(app, InstallResult::class.java), flags).intentSender)
        }
    }

    private fun openConfirm(app: Context) {
        val i = confirm ?: return
        // From the background Android ignores this; it is tried again when Orbit opens.
        if (!MainActivity.visible) return
        confirm = null
        runCatching { app.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /** Android's installer reports back here (not exported). */
    class InstallResult : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val info = (state.value as? State.Installing)?.info
            when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT)
                    openConfirm(ctx.applicationContext)
                }
                PackageInstaller.STATUS_SUCCESS -> state.value = State.Idle
                PackageInstaller.STATUS_FAILURE_ABORTED -> state.value = info?.let { State.Available(it) } ?: State.Idle
                else -> state.value = State.Failed(
                    when (status) {
                        PackageInstaller.STATUS_FAILURE_STORAGE -> "There isn't enough free space to install the update."
                        PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                            "Android refused the update because it doesn't match this copy of Orbit."
                        else -> "Android couldn't install the update."
                    },
                    info,
                )
            }
        }
    }
}

/**
 * Installing an update closes Orbit. Sharing starts again by itself when Orbit
 * may use location in the background; otherwise a notification says to open it.
 */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED || !OrbitApp.isConfigured(ctx)) return
        fun allowed(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
        val resumed = (Build.VERSION.SDK_INT < 29 || allowed(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) &&
            allowed(Manifest.permission.ACCESS_FINE_LOCATION) &&
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, LocationService::class.java)) }.isSuccess
        if (Build.VERSION.SDK_INT >= 33 && !allowed(Manifest.permission.POST_NOTIFICATIONS)) return
        val open = PendingIntent.getActivity(ctx, 32, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, OrbitApp.CH_ALERTS)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Orbit was updated")
            .setContentText(if (resumed) "You're on ${BuildConfig.VERSION_NAME}." else "Tap to open it and keep sharing your location.")
            .setContentIntent(open).setAutoCancel(true).build()
        @Suppress("MissingPermission")
        NotificationManagerCompat.from(ctx).notify(32, n)
    }
}
