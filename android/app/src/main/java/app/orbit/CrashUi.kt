package app.orbit

import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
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

/** Full-screen "Are you OK?" shown on this phone after a detected crash (mockup 04). */
@Composable
fun CrashOverlay(i: CrashIncident) {
    val ctx = LocalContext.current
    val now = rememberTicker()
    val left = i.respondByMs.toLong() - now
    val total = (i.respondByMs.toLong() - i.detectedMs.toLong()).coerceAtLeast(1L)
    val number = remember { Emergency.number(ctx) }
    val tint = if (i.escalated) OrbitColors.Sos else OrbitColors.Amber
    Surface(Modifier.fillMaxSize(), color = Orbit.c.screen, contentColor = Orbit.c.ink) {
        Column(
            Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 31.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(48.dp))
            // Icon tile: 62 square, radius 19, amber at 18 %.
            Box(Modifier.size(62.dp).clip(RoundedCornerShape(19.dp)).background(tint.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Warning, null, tint = tint, modifier = Modifier.size(30.dp))
            }
            if (i.test) {
                Spacer(Modifier.height(12.dp))
                Text("TEST", Modifier.clip(CircleShape).background(tint.copy(alpha = 0.14f)).padding(horizontal = 10.dp, vertical = 4.dp),
                    color = tint, fontWeight = FontWeight.Bold, fontSize = 12.sp, letterSpacing = 3.sp)
            }
            Spacer(Modifier.height(18.dp))
            if (!i.escalated) {
                Text("Are you OK?", style = OrbitType.screenTitle, color = Orbit.c.ink)
                Spacer(Modifier.height(8.dp))
                Text("It looks like you were in a car crash. Your circle has been told.", style = OrbitType.body, color = Orbit.c.ink2, textAlign = TextAlign.Center)
                Spacer(Modifier.height(26.dp))
                CountdownRing(fraction = left.coerceAtLeast(0).toFloat() / total, label = mmss(left.coerceAtLeast(0)))
                Spacer(Modifier.height(22.dp))
                Text(
                    if (i.test) "If you don't answer, Orbit will ask your circle for help (test only, nothing is dialled)."
                    else "If you don't answer, Orbit tells your circle you need help and opens the emergency dialer ($number).",
                    style = OrbitType.caption, color = Orbit.c.ink3, textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(26.dp))
                PillButton("I'm OK") { CrashGuard.imOk(ctx) }
                Spacer(Modifier.height(10.dp))
                DangerButton("I need help") { CrashGuard.needHelp(ctx) }
            } else {
                Text("Your circle was asked to help", style = OrbitType.screenTitle, color = Orbit.c.ink, textAlign = TextAlign.Center)
                Spacer(Modifier.height(8.dp))
                Text("They can see your live location, how long you've been unresponsive, and can call you or emergency services.",
                    style = OrbitType.body, color = Orbit.c.ink2, textAlign = TextAlign.Center)
                Spacer(Modifier.height(32.dp))
                if (!i.test) {
                    Button(
                        onClick = { Emergency.call(ctx, number) }, shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = OrbitColors.Sos, contentColor = Color.White),
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                    ) { Icon(Icons.Filled.Call, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Call $number", style = OrbitType.button) }
                    Spacer(Modifier.height(10.dp))
                }
                SecondaryButton(onClick = { CrashGuard.imOk(ctx) }) { Text("I'm OK now") }
            }
        }
    }
}

/** Countdown ring: 110 across, 6 dp stroke, line-2 track, amber progress with round caps. */
@Composable
private fun CountdownRing(fraction: Float, label: String) {
    val track = Orbit.c.line2
    Box(Modifier.size(110.dp), contentAlignment = Alignment.Center) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val s = 6.dp.toPx()
            val inset = androidx.compose.ui.geometry.Offset(s / 2, s / 2)
            val arc = androidx.compose.ui.geometry.Size(size.width - s, size.height - s)
            drawArc(track, 0f, 360f, false, inset, arc, style = androidx.compose.ui.graphics.drawscope.Stroke(s))
            drawArc(OrbitColors.Amber, -90f, 360f * fraction.coerceIn(0f, 1f), false, inset, arc,
                style = androidx.compose.ui.graphics.drawscope.Stroke(s, cap = androidx.compose.ui.graphics.StrokeCap.Round))
        }
        Text(label, style = OrbitType.status, color = Orbit.c.ink)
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
    Surface(shape = RoundedCornerShape(15.dp), color = if (ok) Color(0xFF1E8E5A).copy(alpha = 0.12f) else OrbitColors.Sos.copy(alpha = 0.12f), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val title = when (k.phase) {
                CrashPhase.CHECKING -> "Possible car crash"
                CrashPhase.NEEDS_HELP -> "Not responding after a possible crash"
                CrashPhase.OKAY -> "Said they're OK after a crash alert"
            } + if (k.test) " (test)" else ""
            Text(title, color = if (ok) Color(0xFF1E8E5A) else OrbitColors.Sos, fontWeight = FontWeight.Bold)
            if (!ok) {
                Text("Unresponsive for ${mmss(now - k.detectedMs.toLong())}", style = OrbitType.status, color = OrbitColors.Sos)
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
                    Text("$first hasn't shared a phone number in Orbit.", style = OrbitType.caption, color = Orbit.c.ink3)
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
        else ButtonDefaults.buttonColors(containerColor = Orbit.c.screen, contentColor = Orbit.c.ink),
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
        shape = RoundedCornerShape(24.dp), containerColor = Orbit.c.screen,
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
                    Text("The full message with a map link is copied. Paste it into a text if they ask.", style = OrbitType.caption, color = Orbit.c.ink3)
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
    ModalBottomSheet(
        onDismissRequest = close, sheetState = sheetState, shape = SheetShape, containerColor = Orbit.c.screen, contentColor = Orbit.c.ink,
        tonalElevation = 0.dp, dragHandle = { Grabber(Modifier.padding(top = 10.dp)) },
    ) {
        Column(
            Modifier.padding(horizontal = 19.dp).padding(bottom = 27.dp).imePadding().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SheetTitle("Safety")
            Text("Appearance", style = OrbitType.rowTitle, color = Orbit.c.ink)
            val mode by Appearance.mode.collectAsState()
            Segmented(
                listOf(Appearance.SYSTEM to "System", Appearance.LIGHT to "Light", Appearance.DARK to "Dark"),
                selected = mode, onSelect = { Appearance.set(ctx, it) },
            )
            Hairline()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Crash detection", style = OrbitType.rowTitle, color = Orbit.c.ink)
                    Text(
                        "While you're in a moving car, Orbit watches for a crash. If it detects one it alarms and asks if you're OK, " +
                            "and tells your circles with your location, even if sharing is paused. With no answer in 60 seconds " +
                            "it asks them to help and opens the emergency dialer.",
                        style = OrbitType.caption, color = Orbit.c.ink3,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(colors = SwitchDefaults.colors(checkedTrackColor = Orbit.c.accent), checked = enabled, onCheckedChange = { v -> enabled = v; scope.launch(Dispatchers.IO) { client.setCrashDetection(v) } })
            }
            Hairline()
            Text("Your phone number", style = OrbitType.rowTitle, color = Orbit.c.ink)
            Text("Shared end-to-end encrypted with your circles so they can call or text you after a crash alert.",
                style = OrbitType.caption, color = Orbit.c.ink3)
            OrbitField(phone, { phone = it; error = null }, "Phone number", isError = error != null,
                supportingText = error?.let { e -> { Text(e) } })
            PillButton("Save phone number") {
                scope.launch(Dispatchers.IO) {
                    runCatching { client.setMyPhone(phone.ifBlank { null }); OrbitApp.instance.events.publish(ctx, client.sync(System.currentTimeMillis().toULong())) }
                        .onFailure { error = it.message }
                }
            }
            Hairline()
            Text("Try it", style = OrbitType.rowTitle, color = Orbit.c.ink)
            Text("Runs the real alert. Your circles see it marked as a test, and nothing is dialled.",
                style = OrbitType.caption, color = Orbit.c.ink3)
            SecondaryButton(onClick = { CrashGuard.startTest(ctx); close() }) { Text("Test crash alert") }
            if (!Emergency.canNotifyFullScreen(ctx) && Build.VERSION.SDK_INT >= 34) {
                TextButton(onClick = {
                    runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:" + ctx.packageName))) }
                }) { Text("Allow the crash alert to show over the lock screen") }
            }
            Hairline()
            UpdateSection()
            Hairline()
            Text("Relay server", style = OrbitType.rowTitle, color = Orbit.c.ink)
            Text("The .onion address of your relay. Everyone in a circle must use the same one. Changing it restarts Orbit.",
                style = OrbitType.caption, color = Orbit.c.ink3)
            val cleanRelay = remember(relay) { uniffi.orbit.normalizeRelayAddress(relay) }
            OrbitField(relay, { relay = it }, "Relay address", isError = relay.isNotBlank() && cleanRelay == null)
            SecondaryButton(
                onClick = { cleanRelay?.let { OrbitApp.changeRelay(ctx, it) } },
                enabled = cleanRelay != null && cleanRelay != OrbitApp.relayAddress(ctx),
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
