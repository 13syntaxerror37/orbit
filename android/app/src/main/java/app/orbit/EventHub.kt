package app.orbit

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import uniffi.orbit.CircleEvent
import uniffi.orbit.CircleSummary
import uniffi.orbit.SharingState

/** Fans Rust events out to the UI and to notifications. */
class EventHub {
    val circles = MutableStateFlow<List<CircleSummary>>(emptyList())
    /** Your own latest position, for the blue dot. Stays on the phone. */
    val myLocation = MutableStateFlow<android.location.Location?>(null)
    /** Who is ringing this phone right now (shown in the app with a Dismiss button), or null. */
    val ringingFrom = MutableStateFlow<String?>(null)
    private val _events = MutableSharedFlow<CircleEvent>(extraBufferCapacity = 64)
    val events = _events.asSharedFlow()

    fun publish(ctx: Context, evs: List<CircleEvent>) {
        val app = OrbitApp.instance
        circles.value = app.client.circles()
        evs.forEach { _events.tryEmit(it); notify(ctx, it) }
    }

    private fun name(circleId: String, memberId: String): String =
        circles.value.firstOrNull { it.id == circleId }?.members?.firstOrNull { it.id == memberId }?.displayName ?: "Someone"

    private fun member(circleId: String, memberId: String) =
        circles.value.firstOrNull { it.id == circleId }?.members?.firstOrNull { it.id == memberId }

    private fun openApp(ctx: Context) = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** A friend's crash alert: high priority, opens the app (live "unresponsive" timer), Call / Text right from the notification. */
    private fun notifyCrash(ctx: Context, circleId: String, memberId: String, title: String, text: String) {
        val m = member(circleId, memberId)
        val b = NotificationCompat.Builder(ctx, OrbitApp.CH_SOS)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setContentIntent(openApp(ctx)).setAutoCancel(true)
        m?.phone?.let { phone ->
            val call = PendingIntent.getActivity(ctx, memberId.hashCode(), Emergency.dialIntent(phone), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(0, "Call ${m.displayName}", call)
        }
        b.addAction(0, "See location & help", openApp(ctx))
        ctx.getSystemService(NotificationManager::class.java).notify("crash/$circleId/$memberId".hashCode(), b.build())
    }

    private fun notify(ctx: Context, e: CircleEvent) {
        val (channel, title, text) = when (e) {
            is CircleEvent.Arrived -> Triple(OrbitApp.CH_ALERTS, "${name(e.circleId, e.memberId)} arrived", e.placeName)
            is CircleEvent.Left -> Triple(OrbitApp.CH_ALERTS, "${name(e.circleId, e.memberId)} left", e.placeName)
            is CircleEvent.CheckIn -> Triple(OrbitApp.CH_ALERTS, "${name(e.circleId, e.memberId)} checked in", e.message)
            is CircleEvent.Sos -> Triple(OrbitApp.CH_SOS, "SOS from ${name(e.circleId, e.memberId)}", e.note.ifBlank { "Tap to see their location" })
            is CircleEvent.LowBattery -> Triple(OrbitApp.CH_ALERTS, "${name(e.circleId, e.memberId)}'s battery is at ${e.batteryPct}%", "Last location saved")
            is CircleEvent.MemberJoined -> Triple(OrbitApp.CH_ALERTS, "${e.displayName} joined your circle", "They can now see your location")
            is CircleEvent.LiveModeRequested -> Triple(OrbitApp.CH_SHARING, "${name(e.circleId, e.fromMemberId)} is viewing your live location", "For the next few minutes")
            is CircleEvent.SharingChanged -> if (e.sharing is SharingState.Paused) Triple(OrbitApp.CH_ALERTS, "${name(e.circleId, e.memberId)} paused location sharing", "") else return
            is CircleEvent.CrashDetected -> {
                val who = name(e.circleId, e.memberId)
                notifyCrash(ctx, e.circleId, e.memberId, (if (e.test) "Test: " else "") + "Possible car crash: $who",
                    "Their phone detected a crash and is asking if they're OK. Open Orbit to see where they are and how long they've been unresponsive.")
                return
            }
            is CircleEvent.CrashNeedsHelp -> {
                val who = name(e.circleId, e.memberId)
                notifyCrash(ctx, e.circleId, e.memberId, (if (e.test) "Test: " else "") + "$who isn't responding after a possible crash",
                    "Call them, or call emergency services for them. Open Orbit for their exact location and a ready-made message.")
                return
            }
            is CircleEvent.CrashOkay -> Triple(OrbitApp.CH_SOS, "${name(e.circleId, e.memberId)} says they're OK", if (e.test) "That was a test crash alert" else "After the crash alert")
            is CircleEvent.RingRequested -> {
                val who = name(e.circleId, e.fromMemberId)
                ringingFrom.value = who
                ring(ctx)
                notifyRing(ctx, "ring/${e.circleId}/${e.fromMemberId}".hashCode(), "$who is looking for this phone")
                return
            }
            else -> return
        }
        val n = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle(title).setContentText(text).setContentIntent(openApp(ctx)).setAutoCancel(true).build()
        // Repeats from the same person replace their notification instead of stacking up.
        val id = when (e) {
            is CircleEvent.RingRequested -> "ring/${e.circleId}/${e.fromMemberId}".hashCode()
            is CircleEvent.LiveModeRequested -> "live/${e.circleId}/${e.fromMemberId}".hashCode()
            else -> e.hashCode()
        }
        ctx.getSystemService(NotificationManager::class.java).notify(id, n)
    }

    /** The ring notification: Dismiss silences it (so does swiping it away). */
    private fun notifyRing(ctx: Context, id: Int, title: String) {
        val stop = PendingIntent.getBroadcast(ctx, id, Intent(ctx, RingDismissReceiver::class.java).putExtra("id", id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, OrbitApp.CH_SOS)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle(title).setContentText("Tap Dismiss to stop the sound")
            .setCategory(NotificationCompat.CATEGORY_ALARM).setPriority(NotificationCompat.PRIORITY_MAX)
            .setContentIntent(openApp(ctx)).setAutoCancel(true)
            .addAction(0, "Dismiss", stop).setDeleteIntent(stop)
            .build()
        synchronized(this) { ringIds += id }
        ctx.getSystemService(NotificationManager::class.java).notify(id, n)
    }
    private val ringIds = mutableSetOf<Int>()

    /** Stop the ring: sound off, ring notifications gone, banner in the app gone. */
    @Synchronized
    fun stopRing(ctx: Context) {
        ringStop.removeCallbacksAndMessages(null)
        ringing?.stop(); ringing = null
        ringingFrom.value = null
        val nm = ctx.getSystemService(NotificationManager::class.java)
        ringIds.forEach { nm.cancel(it) }; ringIds.clear()
    }

    /**
     * One ringtone at a time: a new ring while one is playing does nothing,
     * and the sound stops by itself after 20 seconds. (Each ring used to start
     * another player, so many rings at once could freeze the phone.)
     */
    private var ringing: android.media.Ringtone? = null
    private val ringStop = android.os.Handler(android.os.Looper.getMainLooper())

    @Synchronized
    private fun ring(ctx: Context) {
        if (ringing?.isPlaying == true) return
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        ringing = RingtoneManager.getRingtone(ctx.applicationContext, uri)?.apply {
            audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
            play()
        }
        ringStop.removeCallbacksAndMessages(null)
        ringStop.postDelayed({ synchronized(this) { ringing?.stop(); ringing = null; ringingFrom.value = null } }, 20_000)
    }
}

/** The ring notification's Dismiss button (and swiping it away). */
class RingDismissReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) = OrbitApp.instance.events.stopRing(ctx)
}
