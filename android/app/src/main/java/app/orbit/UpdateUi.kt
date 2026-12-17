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
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface, shadowElevation = 6.dp, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = if (info != null) 4.dp else 12.dp)) {
            Text(if (info != null) "Update available" else "Updating Orbit", fontWeight = FontWeight.SemiBold)
            describe(s)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (s is Updater.State.Downloading) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(progress = { s.percent / 100f }, modifier = Modifier.fillMaxWidth().padding(end = 8.dp))
            }
            if (info != null) {
                Row(Modifier.align(Alignment.End)) {
                    TextButton(onClick = { Updater.later() }) { Text("Later") }
                    TextButton(onClick = { Updater.update(ctx, info) }) { Text("Update") }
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
    Text("App version ${BuildConfig.VERSION_NAME}", fontWeight = FontWeight.SemiBold)
    if (!Updater.supported(ctx)) {
        Text("This is a development build, so it can't update itself.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    Text(describe(s) ?: "Orbit looks for updates over Tor when you open it, and installs one only when you tap Update.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val info = (s as? Updater.State.Available)?.info ?: (s as? Updater.State.Failed)?.info
    OutlinedButton(
        onClick = { if (info != null) Updater.update(ctx, info) else Updater.check(ctx) },
        enabled = s !is Updater.State.Checking && s !is Updater.State.Downloading && s !is Updater.State.Installing,
        shape = CircleShape, modifier = Modifier.fillMaxWidth().height(52.dp),
    ) { Text(if (info != null) "Update now" else "Check for updates") }
}
