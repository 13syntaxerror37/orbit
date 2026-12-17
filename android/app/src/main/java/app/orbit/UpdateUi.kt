package app.orbit

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private fun describe(s: Updater.State): String? = when (s) {
    is Updater.State.Checking -> "Checking over Tor…"
    is Updater.State.UpToDate -> "You have the newest version."
    is Updater.State.Available -> "Version ${s.info.versionName} is ready (${s.info.size.toLong() / 1_000_000} MB). Your circles and settings stay."
    is Updater.State.Downloading -> "Downloading over Tor… ${s.percent}%"
    is Updater.State.Installing -> "Installing. Orbit closes when it's done; open it again to carry on."
    is Updater.State.Failed -> s.message
    is Updater.State.Idle -> null
}

/** On the map, only when there is something to install (or it is being installed). */
@Composable
fun UpdateBanner(modifier: Modifier) {
    val ctx = LocalContext.current
    val state by Updater.state.collectAsState()
    val s = state
    val info = when (s) {
        is Updater.State.Available -> s.info
        is Updater.State.Failed -> s.info ?: return
        is Updater.State.Downloading, is Updater.State.Installing -> null
        else -> return
    }
    Surface(shape = RoundedCornerShape(19.dp), color = Orbit.c.screen, contentColor = Orbit.c.ink, shadowElevation = 8.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, Orbit.c.line), modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = if (info != null) 4.dp else 12.dp)) {
            Text(if (info != null) "Update available" else "Updating Orbit", style = OrbitType.chip, color = Orbit.c.ink)
            describe(s)?.let { Text(it, style = OrbitType.caption, color = Orbit.c.ink3) }
            if (s is Updater.State.Downloading) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(progress = { s.percent / 100f }, modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
                    color = Orbit.c.accent, trackColor = Orbit.c.screen2)
            }
            if (info != null) {
                Row(Modifier.align(Alignment.End)) {
                    TextButton(onClick = { Updater.later() }) { Text("Later", color = Orbit.c.ink2) }
                    TextButton(onClick = { Updater.update(ctx, info) }) { Text("Update", color = Orbit.c.accentInk, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    }
}

/** In the Safety sheet: which version this is, and a button to look for a newer one. */
@Composable
fun UpdateSection() {
    val ctx = LocalContext.current
    val state by Updater.state.collectAsState()
    val s = state
    Text("App version ${BuildConfig.VERSION_NAME}", style = OrbitType.rowTitle, color = Orbit.c.ink)
    if (!Updater.supported(ctx)) {
        Text("This is a development build, so it can't update itself.",
            style = OrbitType.caption, color = Orbit.c.ink3)
        return
    }
    Text(describe(s) ?: "Orbit looks for updates over Tor when you open it, and installs one only when you tap Update.",
        style = OrbitType.caption, color = Orbit.c.ink3)
    val info = (s as? Updater.State.Available)?.info ?: (s as? Updater.State.Failed)?.info
    SecondaryButton(
        onClick = { if (info != null) Updater.update(ctx, info) else Updater.check(ctx) },
        enabled = s !is Updater.State.Checking && s !is Updater.State.Downloading && s !is Updater.State.Installing,
    ) { Text(if (info != null) "Update now" else "Check for updates") }
}
