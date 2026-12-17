package app.orbit

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Phone
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.orbit.CircleSummary
import uniffi.orbit.SharingState

private fun nowMs() = System.currentTimeMillis().toULong()
private fun prefs(ctx: android.content.Context) = ctx.getSharedPreferences("orbit", android.content.Context.MODE_PRIVATE)

/** Run off the main thread; errors go to a toast, then sync so the circle hears about it. */
private fun work(ctx: android.content.Context, scope: kotlinx.coroutines.CoroutineScope, sync: Boolean = true, block: suspend () -> Unit) {
    scope.launch(Dispatchers.IO) {
        try {
            block()
            if (sync) runCatching { OrbitApp.instance.events.publish(ctx, OrbitApp.instance.client.sync(nowMs())) }
        } catch (e: Exception) {
            withContext(Dispatchers.Main) { android.widget.Toast.makeText(ctx, e.message ?: "Something went wrong", android.widget.Toast.LENGTH_LONG).show() }
        }
    }
}

// ---------------------------------------------------------------- 17 Settings

@Composable
fun SettingsPage(circle: CircleSummary?, close: () -> Unit, onPause: () -> Unit, onPlaces: () -> Unit, onPrivacy: () -> Unit) {
    val ctx = LocalContext.current
    val client = OrbitApp.instance.client
    val scope = rememberCoroutineScope()
    var crash by remember { mutableStateOf(true) }
    var phone by remember { mutableStateOf<String?>(null) }
    var editPhone by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { crash = client.crashDetectionEnabled(); phone = client.myPhone() } }
    val mode by Appearance.mode.collectAsState()
    Page("Settings", "Everything here stays on this phone unless it says otherwise.", close) {
        SectionHeader("Appearance")
        AppearancePicker(mode) { Appearance.set(ctx, it) }
        SectionHeader("Safety")
        Group {
            GroupRow(
                "Crash detection", "Asks if you're OK after a hard impact in a car",
                icon = OrbitIcons.Car, iconTint = OrbitColors.Amber, iconBg = OrbitColors.Amber.copy(alpha = 0.18f),
            ) { OrbitToggle(crash) { v -> crash = v; work(ctx, scope, sync = false) { client.setCrashDetection(v) } } }
            GroupRow(
                "Your phone number", "${phone ?: "Not set"} · shared with your circles", icon = Icons.Outlined.Phone,
                divider = true, chevron = true, onClick = { editPhone = true },
            )
            GroupRow(
                "Test crash alert", "Runs the real alert, marked as a test", icon = Icons.Outlined.Notifications,
                divider = true, chevron = true, onClick = { CrashGuard.startTest(ctx); close() },
            )
            if (!Emergency.canNotifyFullScreen(ctx) && Build.VERSION.SDK_INT >= 34) {
                GroupRow(
                    "Show crash alerts on the lock screen", "Allow the crash alert to show over the lock screen", icon = Icons.Outlined.Lock,
                    divider = true, chevron = true,
                    onClick = { runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:" + ctx.packageName))) } },
                )
            }
        }
        SectionHeader("Sharing")
        Group {
            GroupRow("Pause sharing", "For 15 min, 1 hour or until tomorrow", icon = OrbitIcons.Pause,
                iconTint = Orbit.c.ink, iconBg = Orbit.c.screen, chevron = true, onClick = onPause)
            if (circle != null) {
                val n = circle.places.size
                GroupRow("Places", "$n ${if (n == 1) "place" else "places"} in ${circle.name}", icon = Icons.Outlined.Place,
                    divider = true, chevron = true, onClick = onPlaces)
            }
        }
        SectionHeader("Privacy")
        Group {
            GroupRow("Privacy & data", "Location history, relay server, app version", icon = Icons.Outlined.Lock, chevron = true, onClick = onPrivacy)
        }
        OfflineMaps()
    }
    if (editPhone) PhoneDialog(phone ?: "", close = { editPhone = false }) { phone = it }
}

/** "Your phone number": shared end-to-end encrypted so the circle can call or text after a crash alert. */
@Composable
private fun PhoneDialog(current: String, close: () -> Unit, saved: (String?) -> Unit) {
    val ctx = LocalContext.current
    val client = OrbitApp.instance.client
    val scope = rememberCoroutineScope()
    var phone by remember { mutableStateOf(current) }
    var error by remember { mutableStateOf<String?>(null) }
    OrbitDialog(close) {
        Text("Your phone number", style = OrbitType.sheetTitle, color = Orbit.c.ink)
        Text("Shared end-to-end encrypted with your circles so they can call or text you after a crash alert.",
            style = OrbitType.caption, color = Orbit.c.ink3)
        LabeledField(phone, { phone = it; error = null }, "Phone number", "+1 415 555 0134", isError = error != null,
            keyboard = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Phone))
        error?.let { Text(it, style = OrbitType.caption, color = OrbitColors.Sos) }
        PillButton("Save phone number") {
            scope.launch(Dispatchers.IO) {
                runCatching { client.setMyPhone(phone.ifBlank { null }) }
                    .onSuccess {
                        withContext(Dispatchers.Main) { saved(phone.ifBlank { null }); close() }
                        runCatching { OrbitApp.instance.events.publish(ctx, client.sync(nowMs())) } // offline: goes out later
                    }
                    .onFailure { error = it.message ?: "That doesn't look like a phone number" }
            }
        }
        TextButton(onClick = close, modifier = Modifier.fillMaxWidth()) { Text("Cancel", color = Orbit.c.ink2) }
    }
}

// ---------------------------------------------------------------- 18 Privacy & data

@Composable
fun PrivacyPage(close: () -> Unit) {
    val ctx = LocalContext.current
    val client = OrbitApp.instance.client
    val scope = rememberCoroutineScope()
    var days by remember { mutableIntStateOf(prefs(ctx).getInt("history_days", 30)) }
    var confirmDelete by remember { mutableStateOf(false) }
    var editRelay by remember { mutableStateOf(false) }
    val relay = OrbitApp.relayAddress(ctx)
    Page(
        "Privacy & data", "Your own history stays on your phone. The relay only holds padded, encrypted messages for 7 days.", close,
        bottom = {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Lock, null, tint = Orbit.c.ink3, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(5.dp))
                Text("End-to-end encrypted · routed through Tor", fontSize = 12.sp, color = Orbit.c.ink3)
            }
        },
    ) {
        SectionHeader("Location history")
        Group {
            Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Keep my history for", style = OrbitType.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = Orbit.c.ink)
                Segmented(listOf("1" to "1 day", "7" to "7 days", "30" to "30 days"), days.toString(), onSelect = { v ->
                    days = v.toInt(); prefs(ctx).edit().putInt("history_days", days).apply()
                    work(ctx, scope, sync = false) { client.setHistoryRetentionDays(days.toUInt()) }
                }, track = Orbit.c.screen, thumb = Orbit.c.screen2)
            }
            GroupRow("Delete my history", icon = Icons.Outlined.Delete, iconTint = OrbitColors.Sos, iconBg = OrbitColors.Sos.copy(alpha = 0.12f),
                titleColor = OrbitColors.Sos, divider = true, onClick = { confirmDelete = true })
        }
        SectionHeader("Relay")
        Group {
            GroupRow("Relay server", relay.removePrefix("http://").let { if (it.length > 26) it.take(10) + "…" + it.takeLast(12) else it },
                icon = OrbitIcons.Server, action = "Change", onClick = { editRelay = true })
            uniffi.orbit.relayLink(relay)?.takeIf { relay.endsWith(".onion") }?.let { link ->
                GroupRow("Share setup link", "Friends only need to enter their name", icon = Icons.Outlined.Share, divider = true, chevron = true, onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, "Join me on Orbit. Tap to set it up (you'll only need to enter your name):\n$link")
                    ctx.startActivity(Intent.createChooser(send, "Share setup link"))
                })
            }
        }
        SectionHeader("App")
        Group { UpdateRow() }
    }
    if (confirmDelete) {
        OrbitDialog({ confirmDelete = false }) {
            Text("Delete your history?", style = OrbitType.sheetTitle, color = Orbit.c.ink)
            Text("Your past locations and trips are removed from this phone. This can't be undone.", style = OrbitType.body, color = Orbit.c.ink2)
            DialogButton("Delete my history", danger = true) {
                work(ctx, scope, sync = false) { client.deleteMyHistory() }; confirmDelete = false
            }
            DialogButton("Cancel") { confirmDelete = false }
        }
    }
    if (editRelay) RelayDialog { editRelay = false }
}

/** Relay address: everyone in a circle must use the same one; changing it restarts Orbit. */
@Composable
private fun RelayDialog(close: () -> Unit) {
    val ctx = LocalContext.current
    var relay by remember { mutableStateOf(OrbitApp.relayAddress(ctx)) }
    val clean = remember(relay) { uniffi.orbit.normalizeRelayAddress(relay) }
    OrbitDialog(close) {
        Text("Relay server", style = OrbitType.sheetTitle, color = Orbit.c.ink)
        Text("The .onion address of your relay. Everyone in a circle must use the same one. Changing it restarts Orbit.",
            style = OrbitType.caption, color = Orbit.c.ink3)
        LabeledField(relay, { relay = it }, "Relay address", "http://…onion", isError = relay.isNotBlank() && clean == null)
        PillButton("Use this relay", enabled = clean != null && clean != OrbitApp.relayAddress(ctx)) { clean?.let { OrbitApp.changeRelay(ctx, it) } }
        TextButton(onClick = close, modifier = Modifier.fillMaxWidth()) { Text("Cancel", color = Orbit.c.ink2) }
    }
}

/** Buttons inside dialogs and cards: 51 tall capsules (secondary, primary or emergency). */
@Composable
fun DialogButton(text: String, primary: Boolean = false, danger: Boolean = false, modifier: Modifier = Modifier.fillMaxWidth(), onClick: () -> Unit) {
    Button(
        onClick = onClick, shape = CircleShape, modifier = modifier.height(51.dp), elevation = null,
        colors = ButtonDefaults.buttonColors(
            containerColor = when { danger -> OrbitColors.Sos; primary -> Orbit.c.accent; else -> Orbit.c.screen2 },
            contentColor = if (danger || primary) Color.White else Orbit.c.ink,
        ),
    ) { Text(text, style = OrbitType.button, maxLines = 1) }
}

// ---------------------------------------------------------------- 11 Circles

@Composable
fun CirclesPage(circles: List<CircleSummary>, selected: Int, onSelect: (Int) -> Unit, onInvite: () -> Unit, close: () -> Unit) {
    val ctx = LocalContext.current
    val client = OrbitApp.instance.client
    val scope = rememberCoroutineScope()
    val myId = remember { client.myId() }
    var text by remember { mutableStateOf("") }
    var removing by remember { mutableStateOf<uniffi.orbit.Member?>(null) }
    val circle = circles.getOrNull(selected)
    val isInvite = text.trim().startsWith("orbit1:")
    Page("Circles", "Each circle has its own key. Removing someone rotates it, so they can't read anything new.", close,
        bottom = circle?.let { c -> {
            TextButton(onClick = { work(ctx, scope) { client.leaveCircle(c.id) }; close() }, modifier = Modifier.fillMaxWidth()) {
                Text("Leave ${c.name}", color = OrbitColors.Sos, style = OrbitType.button)
            }
        } },
    ) {
        Spacer(Modifier.height(18.dp))
        if (circles.isNotEmpty()) {
            Group {
                circles.forEachIndexed { i, c ->
                    val sharing = c.members.count { it.sharing !is SharingState.Paused }
                    GroupRow(c.name, "${c.members.size} ${if (c.members.size == 1) "person" else "people"} · $sharing sharing",
                        icon = OrbitIcons.Group, iconBg = if (i == selected) Orbit.c.accentSoft else Orbit.c.screen,
                        iconTint = if (i == selected) Orbit.c.accentInk else Orbit.c.ink2, divider = i > 0, onClick = { onSelect(i) },
                    ) { if (i == selected) Icon(Icons.Filled.Check, "Selected", tint = Orbit.c.accent, modifier = Modifier.size(20.dp)) }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        LabeledField(text, { text = it }, "New circle name, or paste an invite", "Name, or paste an invite")
        Spacer(Modifier.height(12.dp))
        PillButton(if (isInvite) "Join circle" else "Create circle", enabled = text.isNotBlank()) {
            val t = text.trim()
            work(ctx, scope) { if (t.startsWith("orbit1:")) client.joinCircle(t, nowMs()) else client.createCircle(t) }
            close()
        }
        if (circle != null) {
            SectionHeader("In ${circle.name}")
            Group {
                circle.members.sortedBy { if (it.id == myId) 1 else 0 }.forEachIndexed { i, m ->
                    val me = m.id == myId
                    MemberGroupRow(m, if (me) "You" else m.displayName, if (me) "That's you" else m.lastSeenMs?.let { "Updated ${agoText(it)}" } ?: "Member",
                        divider = i > 0, action = if (me) null else "Remove") { removing = m }
                }
                GroupRow("Invite to ${circle.name}", "A link that works for 24 hours", icon = Icons.Filled.Add, divider = true, chevron = true, onClick = onInvite)
            }
        }
    }
    removing?.let { m ->
        OrbitDialog({ removing = null }) {
            Text("Remove ${m.displayName}?", style = OrbitType.sheetTitle, color = Orbit.c.ink)
            Text("They stop seeing ${circle?.name ?: "this circle"}, and the circle gets a new key so they can't read anything new.",
                style = OrbitType.body, color = Orbit.c.ink2)
            DialogButton("Remove", danger = true) { circle?.let { c -> work(ctx, scope) { client.removeMember(c.id, m.id) } }; removing = null }
            DialogButton("Cancel") { removing = null }
        }
    }
}

@Composable
private fun MemberGroupRow(m: uniffi.orbit.Member, name: String, sub: String, divider: Boolean, action: String?, onAction: () -> Unit) {
    Column {
        if (divider) Hairline()
        Row(Modifier.fillMaxWidth().heightIn(min = 53.dp).padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            InitialsAvatar(AvatarMarker.initials(m.displayName), if (m.sharing is SharingState.Paused) OrbitColors.Paused else OrbitColors.forId(m.id), 36.dp)
            Spacer(Modifier.width(13.dp))
            Column(Modifier.weight(1f)) {
                Text(name, style = OrbitType.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = Orbit.c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(sub, style = OrbitType.caption, color = Orbit.c.ink3, maxLines = 1)
            }
            action?.let { Text(it, Modifier.clip(CircleShape).clickable(onClick = onAction).padding(8.dp), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = OrbitColors.Sos) }
        }
    }
}

fun agoText(ms: ULong): String {
    val min = (System.currentTimeMillis() - ms.toLong()) / 60_000
    return when { min < 1 -> "just now"; min < 60 -> "$min min ago"; min < 1440 -> "${min / 60} h ago"; else -> "${min / 1440} d ago" }
}

// ---------------------------------------------------------------- 08 Invite

@Composable
fun InvitePage(circle: CircleSummary, close: () -> Unit) {
    val ctx = LocalContext.current
    val client = OrbitApp.instance.client
    var invite by remember { mutableStateOf<Pair<String, Long>?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(circle.id) {
        withContext(Dispatchers.IO) {
            runCatching { client.createInvite(circle.id, 86_400u, nowMs()) }
                .onSuccess { invite = it to System.currentTimeMillis() + 86_400_000L }.onFailure { failed = it.message }
        }
    }
    val now = rememberTicker()
    Page("Invite to ${circle.name}", "Invites are valid for 24 hours. Share them only with the person you're inviting.", close) {
        Spacer(Modifier.height(24.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(
                Modifier.fillMaxWidth(0.74f).aspectRatio(1f).shadow(10.dp, RoundedCornerShape(22.dp), ambientColor = Color.Black.copy(alpha = 0.15f), spotColor = Color.Black.copy(alpha = 0.15f))
                    .clip(RoundedCornerShape(22.dp)).background(Color.White).border(1.dp, Orbit.c.line, RoundedCornerShape(22.dp))
                    .padding(18.dp),
                contentAlignment = Alignment.Center,
            ) {
                val inv = invite?.first
                val qr = remember(inv) { inv?.let { qrBitmap(it) } }
                when {
                    qr != null -> Image(qr, "Invite code", Modifier.fillMaxSize(), filterQuality = androidx.compose.ui.graphics.FilterQuality.None)
                    failed != null -> Text(failed!!, color = OrbitColors.Sos, textAlign = TextAlign.Center)
                    else -> CircularProgressIndicator(color = OrbitColors.Accent, strokeWidth = 3.dp)
                }
            }
        }
        Spacer(Modifier.height(22.dp))
        PillButton("Share invite", enabled = invite != null) {
            invite?.let { (inv, _) ->
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, inv), "Share invite"))
            }
        }
        invite?.let { (_, until) ->
            val left = ((until - now) / 60_000).coerceAtLeast(0)
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Lock, null, tint = Orbit.c.ink3, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(5.dp))
                Text("Expires in ${left / 60} h ${left % 60} m", fontSize = 13.sp, color = Orbit.c.ink3)
            }
        }
    }
}

private fun qrBitmap(text: String): androidx.compose.ui.graphics.ImageBitmap? = runCatching {
    val m = com.google.zxing.qrcode.QRCodeWriter().encode(text, com.google.zxing.BarcodeFormat.QR_CODE, 0, 0, mapOf(com.google.zxing.EncodeHintType.MARGIN to 0))
    val bmp = android.graphics.Bitmap.createBitmap(m.width, m.height, android.graphics.Bitmap.Config.ARGB_8888)
    for (y in 0 until m.height) for (x in 0 until m.width) bmp.setPixel(x, y, if (m.get(x, y)) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
    bmp.asImageBitmap()
}.getOrNull()

// ---------------------------------------------------------------- 07 Pause

@Composable
fun PausePage(sharing: SharingState, close: () -> Unit, onPause: (ULong?) -> Unit, onResume: () -> Unit) {
    val paused = sharing as? SharingState.Paused
    var choice by remember { mutableStateOf("60") }
    val now = rememberTicker()
    androidx.activity.compose.BackHandler(onBack = close)
    Surface(Modifier.fillMaxSize(), color = Orbit.c.screen, contentColor = Orbit.c.ink) {
        Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 31.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(56.dp))
            // Pause orb: 86 circle, grey gradient, white pause icon.
            Box(Modifier.size(86.dp).shadow(14.dp, CircleShape).clip(CircleShape).background(Brush.verticalGradient(listOf(Color(0xFFA3A9B2), Color(0xFF6B7280)))),
                contentAlignment = Alignment.Center) { Icon(OrbitIcons.Pause, null, tint = Color.White, modifier = Modifier.size(38.dp)) }
            Spacer(Modifier.height(22.dp))
            Text(if (paused != null) "Sharing paused" else "Pause sharing", style = OrbitType.screenTitle, color = Orbit.c.ink)
            Spacer(Modifier.height(8.dp))
            Text(
                if (paused != null) "Your circles can't see where you are. They see “Paused”, never a fake location."
                else "Your circles will see “Paused”, never a fake location. SOS and crash alerts still work.",
                style = OrbitType.body, color = Orbit.c.ink2, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(26.dp))
            if (paused == null) {
                Segmented(listOf("15" to "15 min", "60" to "1 hour", "tomorrow" to "Until tomorrow"), choice, { choice = it })
            } else {
                Hairline()
                Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Resumes automatically", Modifier.weight(1f), style = OrbitType.body, color = Orbit.c.ink2)
                    val until = paused.untilMs?.toLong()
                    Text(
                        if (until == null) "when you resume" else ((until - now) / 60_000).coerceAtLeast(0).let { m -> if (m < 60) "in $m min" else "in ${m / 60} h ${m % 60} min" },
                        fontWeight = FontWeight.Bold, fontSize = 14.5.sp, color = Orbit.c.ink,
                    )
                }
                Hairline()
            }
            Spacer(Modifier.weight(1f))
            if (paused == null) {
                PillButton("Pause sharing") {
                    val until = when (choice) {
                        "15" -> System.currentTimeMillis() + 15 * 60_000L
                        "60" -> System.currentTimeMillis() + 60 * 60_000L
                        else -> java.util.Calendar.getInstance().apply {
                            add(java.util.Calendar.DAY_OF_YEAR, 1); set(java.util.Calendar.HOUR_OF_DAY, 8)
                            set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0)
                        }.timeInMillis
                    }
                    onPause(until.toULong())
                }
            } else {
                PillButton("Resume now", onClick = onResume)
            }
        }
    }
}

// ---------------------------------------------------------------- 13 SOS active

/** How long STOP must be held to cancel SOS. */
private const val HOLD_MS = 2000

/** Dark red SOS background (spec: SOS screen), the same in both themes. */
val SosBackground = Brush.verticalGradient(listOf(Color(0xFF2A0F12), Color(0xFF120709)))

@Composable
fun SosActiveScreen(circles: List<CircleSummary>, startedMs: Long?, onStop: () -> Unit, onHide: () -> Unit) {
    val now = rememberTicker()
    androidx.activity.compose.BackHandler(onBack = onHide)
    Box(Modifier.fillMaxSize().background(SosBackground)) {
        Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(OrbitColors.Sos.copy(alpha = 0.45f), Color.Transparent), radius = 900f,
            center = androidx.compose.ui.geometry.Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY).let { androidx.compose.ui.geometry.Offset.Unspecified })))
        Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 24.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth()) {
                TextButton(onClick = onHide) { Text("Map", color = Color.White.copy(alpha = 0.8f), fontWeight = FontWeight.SemiBold) }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.clip(CircleShape).background(OrbitColors.Sos).padding(horizontal = 12.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(Color.White)); Spacer(Modifier.width(6.dp))
                Text("SOS ACTIVE" + (startedMs?.let { " · " + mmss(now - it).trimStart('0').let { s -> if (s.startsWith(":")) "0$s" else s } } ?: ""),
                    color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.04.em)
            }
            Spacer(Modifier.height(16.dp))
            Text("Your circles can see you", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text("Your circles see your live, high-accuracy location until you stop. This works even while sharing is paused.",
                color = Color.White.copy(alpha = 0.75f), style = OrbitType.body, textAlign = TextAlign.Center)
            Spacer(Modifier.height(34.dp))
            // STOP: near-black disc in a ring; hold to cancel, so it can't stop by
            // accident. While held, the ring fills clockwise; letting go early resets it.
            val hold = remember { androidx.compose.animation.core.Animatable(0f) }
            val holdScope = rememberCoroutineScope()
            val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
            Box(
                Modifier.size(190.dp)
                    .drawBehind {
                        val sw = 6.dp.toPx()
                        val arc = androidx.compose.ui.geometry.Size(size.width - sw, size.height - sw)
                        val tl = androidx.compose.ui.geometry.Offset(sw / 2, sw / 2)
                        drawArc(Color.White.copy(alpha = 0.25f), 0f, 360f, false, tl, arc, style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
                        drawArc(Color.White, -90f, 360f * hold.value, false, tl, arc,
                            style = androidx.compose.ui.graphics.drawscope.Stroke(sw, cap = androidx.compose.ui.graphics.StrokeCap.Round))
                    }
                    .padding(14.dp)
                    .shadow(20.dp, CircleShape, ambientColor = OrbitColors.Sos, spotColor = OrbitColors.Sos)
                    .clip(CircleShape).background(Brush.radialGradient(listOf(Color(0xFF3A3D42), Color(0xFF15171A))))
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown()
                            val fill = holdScope.launch {
                                // Timed by the clock, not the animation system: with
                                // animations turned off (an accessibility setting) an
                                // animation would finish at once and cancel on a tap.
                                val start = System.nanoTime()
                                while (true) {
                                    val p = ((System.nanoTime() - start) / 1e6f / HOLD_MS).coerceAtMost(1f)
                                    hold.snapTo(p)
                                    if (p >= 1f) break
                                    kotlinx.coroutines.delay(16)
                                }
                                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                onStop()
                            }
                            waitForUpOrCancellation()
                            if (hold.value < 1f) {
                                fill.cancel()
                                holdScope.launch { hold.animateTo(0f, androidx.compose.animation.core.tween(250)) }
                            }
                        }
                    }
                    .semantics {
                        contentDescription = "Stop SOS, hold to cancel"
                        onLongClick("Stop SOS") { onStop(); true }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("STOP", color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 0.02.em)
                    Text("Hold to cancel", color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp)
                }
            }
            Spacer(Modifier.height(34.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                circles.forEach { c ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.07f)).padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(OrbitIcons.Group, null, tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.size(17.dp)); Spacer(Modifier.width(10.dp))
                        Text(c.name, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Text(" · ${c.members.size} ${if (c.members.size == 1) "person" else "people"}", color = Color.White.copy(alpha = 0.6f), fontSize = 15.sp, modifier = Modifier.weight(1f))
                        Text("seeing you live", color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            Text("Location updates every few seconds over Tor", color = Color.White.copy(alpha = 0.55f), fontSize = 12.5.sp)
        }
    }
}

/** Settings > Offline maps: the region maps on this phone, each with Delete. */
@Composable
private fun OfflineMaps() {
    var items by remember { mutableStateOf(MapEngine.downloaded()) }
    val region by MapEngine.region.collectAsState()
    LaunchedEffect(region) { items = MapEngine.downloaded() }
    SectionHeader("Offline maps")
    Group {
        if (items.isEmpty()) {
            GroupRow("No region maps yet", "Move the map to a place and tap Download on the card.", icon = Icons.Outlined.Place)
        }
        items.forEachIndexed { i, it ->
            GroupRow(it.name, "${(it.totalSize + 500_000) / 1_000_000} MB", icon = Icons.Outlined.Place, divider = i > 0,
                action = "Delete", actionColor = OrbitColors.Sos,
                onClick = { MapEngine.delete(it.id); items = MapEngine.downloaded() })
        }
    }
    Text(
        "Maps are drawn on your phone from OpenStreetMap data, so looking around the map sends nothing. " +
            "Map files download through Tor. Map data © OpenStreetMap contributors. Map engine: CoMaps.",
        style = OrbitType.caption, color = Orbit.c.ink3, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
    )
}
