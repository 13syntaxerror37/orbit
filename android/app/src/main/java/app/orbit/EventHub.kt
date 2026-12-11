package app.orbit

import android.app.NotificationManager
import android.content.Context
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
    private val _events = MutableSharedFlow<CircleEvent>(extraBufferCapacity = 64)
    val events = _events.asSharedFlow()

    fun publish(ctx: Context, evs: List<CircleEvent>) {
        val app = OrbitApp.instance
        circles.value = app.client.circles()
        evs.forEach { _events.tryEmit(it); notify(ctx, it) }
    }

    private fun name(circleId: String, memberId: String): String =
        circles.value.firstOrNull { it.id == circleId }?.members?.firstOrNull { it.id == memberId }?.displayName ?: "Someone"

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
            is CircleEvent.RingRequested -> { ring(ctx); Triple(OrbitApp.CH_SOS, "${name(e.circleId, e.fromMemberId)} is looking for this phone", "") }
            else -> return
        }
        val n = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle(title).setContentText(text).setAutoCancel(true).build()
        ctx.getSystemService(NotificationManager::class.java).notify(e.hashCode(), n)
    }

    private fun ring(ctx: Context) {
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        RingtoneManager.getRingtone(ctx, uri)?.apply {
            audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
            play()
        }
    }
}
