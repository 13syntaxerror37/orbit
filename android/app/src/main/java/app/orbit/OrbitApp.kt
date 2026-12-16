package app.orbit

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.security.KeyStore
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import uniffi.orbit.OrbitClient

class OrbitApp : Application() {
    /** Opened lazily; the first call bootstraps nothing on the network. */
    val client: OrbitClient by lazy {
        val prefs = getSharedPreferences("orbit", Context.MODE_PRIVATE)
        val name = prefs.getString("display_name", null) ?: android.os.Build.MODEL
        OrbitClient.open(filesDir.absolutePath, StorageKey.get(this), name, relayAddress(this))
    }

    val events = EventHub()

    override fun onCreate() {
        super.onCreate()
        instance = this
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_SHARING, "Location sharing status", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_ALERTS, "Arrivals, check-ins", NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(CH_SOS, "SOS, crash alerts and find-my-phone", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CH_CRASH, "Crash detected on this phone", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null) // the alarm plays separately, on the alarm volume
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        })
        watchConnectivity()
        // Background fetch when nothing is moving. 15 min is the OS minimum and
        // WorkManager batches it with other apps' work (cheap on battery).
        // Both only run while online: with no connection they wait, and run
        // once when it's back, instead of retrying again and again.
        val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "orbit-sync", ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).setConstraints(online).build(),
        )
        // Once an hour: have you moved? (Standing still uses no GPS otherwise.)
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "orbit-locate", ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<LocateWorker>(1, TimeUnit.HOURS).setConstraints(online).build(),
        )
    }

    /**
     * Store-and-send: alerts queued with no signal go out the moment the OS
     * reports a working connection (cellular or Wi-Fi). A system callback, so
     * no polling and no battery cost while offline.
     */
    private fun watchConnectivity() {
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        cm.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) { flushSoon() }
            override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) {
                if (caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)) flushSoon()
            }
            override fun onLost(network: android.net.Network) { netHandler.removeCallbacks(flushRunnable) }
        })
    }

    /**
     * A flaky connection can come and go many times a minute, and the OS also
     * reports signal changes. Wait until the connection has held for 5 s, and
     * try at most once a minute, so that never turns into a stream of attempts.
     * (An SOS or crash alert sends at once from where it happens, not from here.)
     */
    private val netHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val flushRunnable = Runnable { lastFlushTry = android.os.SystemClock.elapsedRealtime(); flushIfPending() }
    @Volatile private var lastFlushTry = 0L

    private fun flushSoon() {
        netHandler.removeCallbacks(flushRunnable)
        val sinceLast = android.os.SystemClock.elapsedRealtime() - lastFlushTry
        netHandler.postDelayed(flushRunnable, maxOf(5_000L, 60_000L - sinceLast))
    }

    private val flushing = java.util.concurrent.atomic.AtomicBoolean(false)

    fun flushIfPending() {
        if (!isConfigured(this) || !flushing.compareAndSet(false, true)) return
        Thread {
            try {
                if (client.pendingOutgoing() > 0u) runCatching { events.publish(this, client.sync(System.currentTimeMillis().toULong())) }
            } finally { flushing.set(false) }
        }.start()
    }

    companion object {
        lateinit var instance: OrbitApp
        const val CH_SHARING = "sharing"
        const val CH_ALERTS = "alerts"
        const val CH_SOS = "sos"
        const val CH_CRASH = "crash"

        /** True once the user has entered a name and relay on first launch. */
        fun isConfigured(ctx: Context): Boolean {
            val p = ctx.getSharedPreferences("orbit", Context.MODE_PRIVATE)
            return p.getString("display_name", null) != null && !relayAddress(ctx).contains("REPLACE_WITH")
        }

        fun saveSetup(ctx: Context, name: String, relay: String) {
            ctx.getSharedPreferences("orbit", Context.MODE_PRIVATE).edit()
                .putString("display_name", name).putString("relay", relay).apply()
        }

        /** Save a new relay and restart, so the Rust core reconnects to it. */
        fun changeRelay(ctx: Context, relay: String) {
            ctx.getSharedPreferences("orbit", Context.MODE_PRIVATE).edit().putString("relay", relay).commit()
            val launch = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName) ?: return
            ctx.startActivity(android.content.Intent.makeRestartActivityTask(launch.component))
            Runtime.getRuntime().exit(0)
        }

        /** True when the phone has a working internet connection right now. */
        fun online(ctx: Context): Boolean {
            val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }

        fun relayAddress(ctx: Context): String =
            ctx.getSharedPreferences("orbit", Context.MODE_PRIVATE).getString("relay", null) ?: BuildConfig.RELAY
    }
}

/** 32 random bytes encrypting Orbit's state file, wrapped by a hardware-backed Keystore key. */
object StorageKey {
    private const val ALIAS = "orbit-storage"

    fun get(ctx: Context): ByteArray {
        val prefs = ctx.getSharedPreferences("orbit", Context.MODE_PRIVATE)
        val wrapped = prefs.getString("wrapped_key", null)
        if (wrapped != null) return unwrap(Base64.decode(wrapped, Base64.NO_WRAP))
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        prefs.edit().putString("wrapped_key", Base64.encodeToString(wrap(key), Base64.NO_WRAP)).apply()
        return key
    }

    private fun keystoreKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return gen.generateKey()
    }

    private fun wrap(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, keystoreKey()) }
        return c.iv + c.doFinal(plain)
    }

    private fun unwrap(blob: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, keystoreKey(), GCMParameterSpec(128, blob, 0, 12))
        return c.doFinal(blob, 12, blob.size - 12)
    }
}
