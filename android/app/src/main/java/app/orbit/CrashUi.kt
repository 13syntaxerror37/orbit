package app.orbit

import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.orbit.CircleSummary
import uniffi.orbit.CrashIncident
import uniffi.orbit.CrashPhase
import uniffi.orbit.Member

/** Wall clock that recomposes every second (for countdowns and "unresponsive for" timers). */
@Composable
fun rememberTicker(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1_000); now = System.currentTimeMillis() } }
    return now
}

fun mmss(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%02d:%02d".format(s / 60, s % 60)
}

/** Full-screen "Are you OK?" shown on this phone after a detected crash. */
@Composable
fun CrashOverlay(i: CrashIncident) {
    val ctx = LocalContext.current
    val now = rememberTicker()
    val left = i.respondByMs.toLong() - now
    val number = remember { Emergency.number(ctx) }
    Surface(Modifier.fillMaxSize(), color = OrbitColors.Sos) {
        Column(
            Modifier.fillMaxSize().systemBarsPadding().padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Spacer(Modifier.height(24.dp))
            Icon(Icons.Filled.Warning, null, tint = Color.White, modifier = Modifier.size(56.dp))
            if (i.test) Text("TEST", color = Color.White, fontWeight = FontWeight.Bold, letterSpacing = 4.sp)
            if (!i.escalated) {
                Text("Are you OK?", color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.Bold)
                Text("It looks like you were in a car crash. Your circle has been told.", color = Color.White, textAlign = TextAlign.Center)
                Text(mmss(left.coerceAtLeast(0)), color = Color.White, fontSize = 64.sp, fontWeight = FontWeight.Bold)
                Text(
                    if (i.test) "If you don't answer, Orbit will ask your circle for help (test only, nothing is dialled)."
                    else "If you don't answer, Orbit tells your circle you need help and opens the emergency dialer ($number).",
                    color = Color.White, textAlign = TextAlign.Center,
                )
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = { CrashGuard.imOk(ctx) }, shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = OrbitColors.Sos),
                    modifier = Modifier.fillMaxWidth().height(64.dp),
                ) { Text("I'm OK", fontSize = 22.sp, fontWeight = FontWeight.Bold) }
                OutlinedButton(
                    onClick = { CrashGuard.needHelp(ctx) }, shape = CircleShape,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                ) { Text("I need help", fontSize = 18.sp) }
            } else {
                Text("Your circle was asked to help", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                Text("They can see your live location, how long you've been unresponsive, and can call you or emergency services.",
                    color = Color.White, textAlign = TextAlign.Center)
                Spacer(Modifier.weight(1f))
                if (!i.test) {
                    Button(
                        onClick = { Emergency.call(ctx, number) }, shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = OrbitColors.Sos),
                        modifier = Modifier.fillMaxWidth().height(64.dp),
                    ) { Icon(Icons.Filled.Call, null); Spacer(Modifier.width(8.dp)); Text("Call $number", fontSize = 22.sp, fontWeight = FontWeight.Bold) }
                }
                OutlinedButton(
                    onClick = { CrashGuard.imOk(ctx) }, shape = CircleShape,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                ) { Text("I'm OK now", fontSize = 18.sp) }
            }
        }
    }
}

/** Red panel on a friend's card during a crash alert: live timer, Call/Text them, Call/Text emergency services. */
@Composable
fun CrashPanel(c: CircleSummary, m: Member) {
    val k = m.crash ?: return
    val ctx = LocalContext.current
    val now = rememberTicker()
    // "OK" stays visible for 30 minutes, then the panel goes away.
    if (k.phase == CrashPhase.OKAY && now - k.sinceMs.toLong() > 30 * 60_000) return
    var help by remember { mutableStateOf<String?>(null) } // "call" | "text"
    val number = remember { Emergency.number(ctx) }
    val first = m.displayName.substringBefore(' ')
    val ok = k.phase == CrashPhase.OKAY
    Surface(shape = RoundedCornerShape(18.dp), color = if (ok) Color(0xFF1E8E5A).copy(alpha = 0.12f) else OrbitColors.Sos.copy(alpha = 0.12f), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val title = when (k.phase) {
                CrashPhase.CHECKING -> "Possible car crash"
                CrashPhase.NEEDS_HELP -> "Not responding after a possible crash"
                CrashPhase.OKAY -> "Said they're OK after a crash alert"
            } + if (k.test) " (test)" else ""
            Text(title, color = if (ok) Color(0xFF1E8E5A) else OrbitColors.Sos, fontWeight = FontWeight.Bold)
            if (!ok) {
                Text("Unresponsive for ${mmss(now - k.detectedMs.toLong())}", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = OrbitColors.Sos)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    m.phone?.let { phone ->
                        HelpButton("Call $first", Icons.Filled.Call, Modifier.weight(1f)) { Emergency.call(ctx, phone) }
                        HelpButton("Text $first", Icons.Filled.Email, Modifier.weight(1f)) {
                            Emergency.text(ctx, phone, "Are you OK? Orbit says you may have been in a car crash. Reply or call me.")
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    HelpButton("Call $number", Icons.Filled.Call, Modifier.weight(1f), strong = true) { help = "call" }
                    HelpButton("Text $number", Icons.Filled.Email, Modifier.weight(1f), strong = true) { help = "text" }
                }
                if (m.phone == null) {
                    Text("$first hasn't shared a phone number in Orbit.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    help?.let { mode -> EmergencyHelpDialog(c, m, number, mode) { help = null } }
}

@Composable
private fun HelpButton(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier, strong: Boolean = false, onClick: () -> Unit) {
    Button(
        onClick = onClick, shape = CircleShape, modifier = modifier.height(44.dp), contentPadding = PaddingValues(horizontal = 10.dp),
        colors = if (strong) ButtonDefaults.buttonColors(containerColor = OrbitColors.Sos, contentColor = Color.White)
        else ButtonDefaults.filledTonalButtonColors(),
    ) { Icon(icon, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text(label, maxLines = 1) }
}

/**
 * Calling or texting emergency services for a friend. Builds the ready-made
 * message (coordinates, map link, street address), copies it, and either
 * opens the dialer with the address shown large to read out, or opens the
 * SMS app with the message filled in.
 */
@Composable
private fun EmergencyHelpDialog(c: CircleSummary, m: Member, number: String, mode: String, close: () -> Unit) {
    val ctx = LocalContext.current
    var msg by remember { mutableStateOf<String?>(null) }
    var address by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        val (text, addr) = withContext(Dispatchers.IO) { Emergency.messageFor(ctx, c.id, m.id) }
        msg = text; address = addr
        Emergency.copy(ctx, text)
        if (mode == "text") { Emergency.text(ctx, number, text); close() }
    }
    val fix = m.lastFix
    AlertDialog(
        onDismissRequest = close,
        shape = RoundedCornerShape(28.dp),
        title = { Text(if (mode == "call") "Calling $number for ${m.displayName}" else "Texting $number for ${m.displayName}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (msg == null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp))
                        Text("Getting their street address…")
                    }
                } else if (mode == "call") {
                    Text("Tell the dispatcher:", fontWeight = FontWeight.SemiBold)
                    address?.let { Text(it, fontSize = 22.sp, fontWeight = FontWeight.Bold) }
                    fix?.let { Text("GPS: %.5f, %.5f".format(it.lat, it.lon), fontSize = 18.sp) }
                    Text("Possible car crash. ${m.displayName} hasn't responded.", style = MaterialTheme.typography.bodyMedium)
                    Text("The full message with a map link is copied. Paste it into a text if they ask.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (fix == null) Text("Orbit doesn't have their location yet.", color = OrbitColors.Sos)
            }
        },
        confirmButton = {
            if (mode == "call") {
                Button(onClick = { Emergency.call(ctx, number) }, shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = OrbitColors.Sos)) { Text("Call $number now") }
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("Close") } },
    )
}

/** Safety settings: crash detection, shared phone number, test alert. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SafetySheet(close: () -> Unit) {
    val ctx = LocalContext.current
    val client = OrbitApp.instance.client
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(true) }
    var phone by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { enabled = client.crashDetectionEnabled(); phone = client.myPhone() ?: "" }
    }
    var relay by remember { mutableStateOf(OrbitApp.relayAddress(ctx)) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = close, sheetState = sheetState, shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)) {
        Column(
            Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp).imePadding().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("Safety", fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Crash detection", fontWeight = FontWeight.SemiBold)
                    Text(
                        "While you're in a moving car, Orbit watches for a crash. If it detects one it alarms and asks if you're OK, " +
                            "and tells your circles with your location, even if sharing is paused. With no answer in 60 seconds " +
                            "it asks them to help and opens the emergency dialer.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(checked = enabled, onCheckedChange = { v -> enabled = v; scope.launch(Dispatchers.IO) { client.setCrashDetection(v) } })
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Text("Your phone number", fontWeight = FontWeight.SemiBold)
            Text("Shared end-to-end encrypted with your circles so they can call or text you after a crash alert.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(
                phone, { phone = it; error = null }, label = { Text("Phone number") }, singleLine = true,
                shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth(), isError = error != null,
                supportingText = error?.let { e -> { Text(e) } },
            )
            Button(onClick = {
                scope.launch(Dispatchers.IO) {
                    runCatching { client.setMyPhone(phone.ifBlank { null }); OrbitApp.instance.events.publish(ctx, client.sync(System.currentTimeMillis().toULong())) }
                        .onFailure { error = it.message }
                }
            }, shape = CircleShape, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Save phone number") }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Text("Try it", fontWeight = FontWeight.SemiBold)
            Text("Runs the real alert. Your circles see it marked as a test, and nothing is dialled.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = { CrashGuard.startTest(ctx); close() }, shape = CircleShape, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Text("Test crash alert")
            }
            if (!Emergency.canNotifyFullScreen(ctx) && Build.VERSION.SDK_INT >= 34) {
                TextButton(onClick = {
                    runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:" + ctx.packageName))) }
                }) { Text("Allow the crash alert to show over the lock screen") }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            UpdateSection()
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Text("Relay server", fontWeight = FontWeight.SemiBold)
            Text("The .onion address of your relay. Everyone in a circle must use the same one. Changing it restarts Orbit.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val cleanRelay = remember(relay) { uniffi.orbit.normalizeRelayAddress(relay) }
            OutlinedTextField(
                relay, { relay = it }, label = { Text("Relay address") }, singleLine = true,
                shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth(), isError = relay.isNotBlank() && cleanRelay == null,
            )
            OutlinedButton(
                onClick = { cleanRelay?.let { OrbitApp.changeRelay(ctx, it) } },
                enabled = cleanRelay != null && cleanRelay != OrbitApp.relayAddress(ctx),
                shape = CircleShape, modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text("Use this relay") }
            uniffi.orbit.relayLink(OrbitApp.relayAddress(ctx))?.takeIf { OrbitApp.relayAddress(ctx).endsWith(".onion") }?.let { link ->
                TextButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, "Join me on Orbit. Tap to set it up (you'll only need to enter your name):\n$link")
                    ctx.startActivity(Intent.createChooser(send, "Share setup link"))
                }) { Text("Share setup link") }
            }
        }
    }
}
