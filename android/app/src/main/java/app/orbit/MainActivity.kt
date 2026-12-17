package app.orbit

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.MapTileProviderArray
import org.osmdroid.tileprovider.modules.MapTileModuleProviderBase
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.Polygon
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import org.osmdroid.util.BoundingBox
import uniffi.orbit.Trip
import uniffi.orbit.CrashPhase
import uniffi.orbit.CircleSummary
import uniffi.orbit.normalizeRelayAddress
import uniffi.orbit.relayFromLink
import uniffi.orbit.relayLink
import uniffi.orbit.Member
import uniffi.orbit.SharingState

class MainActivity : ComponentActivity() {
    private val app get() = OrbitApp.instance
    private fun now() = System.currentTimeMillis().toULong()

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.ACCESS_FINE_LOCATION] == true || granted[Manifest.permission.ACCESS_COARSE_LOCATION] == true) {
            ContextCompat.startForegroundService(this, Intent(this, LocationService::class.java))
        }
        locationProblem.value = locationProblem()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val created = System.nanoTime()
        super.onCreate(savedInstanceState)
        if (intent?.getBooleanExtra("orbit_map_bench", false) == true) lifecycleScope.launch { MapBench.run(coldStartNs = created) }
        enableEdgeToEdge()
        Configuration.getInstance().userAgentValue = "orbit" // osmdroid never fetches by itself here
        val invite = intent?.data?.toString()?.takeIf { it.startsWith("orbit1:") }
        // Setup link (orbit://relay/<address>): fills in the relay for you.
        val linkedRelay = intent?.data?.toString()?.let { relayFromLink(it) }
        setContent {
            OrbitTheme {
                var configured by remember { mutableStateOf(OrbitApp.isConfigured(this)) }
                if (configured) {
                    LaunchedEffect(Unit) { invite?.let { io { app.client.joinCircle(it, now()) } } }
                    val crash by CrashGuard.incident.collectAsState()
                    var askRelay by remember { mutableStateOf(linkedRelay?.takeIf { it != OrbitApp.relayAddress(this@MainActivity) }) }
                    Box(Modifier.fillMaxSize()) {
                        OrbitScreen()
                        crash?.let { CrashOverlay(it) }
                    }
                    askRelay?.let { r ->
                        AlertDialog(
                            onDismissRequest = { askRelay = null },
                            title = { Text("Switch relay?") },
                            text = { Text("This link sets your relay to\n$r\n\nEveryone in your circles needs to use the same relay. Orbit will restart.") },
                            confirmButton = { TextButton(onClick = { OrbitApp.changeRelay(this@MainActivity, r) }) { Text("Switch") } },
                            dismissButton = { TextButton(onClick = { askRelay = null }) { Text("Cancel") } },
                        )
                    }
                } else {
                    SetupScreen(linkedRelay) { configured = true; onResume() }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("orbit_map_bench", false)) { lifecycleScope.launch { MapBench.run() }; return }
        // A setup or invite link tapped while Orbit is open: handle it like a fresh launch.
        val d = intent.data?.toString() ?: return
        if (d.startsWith("orbit1:") || relayFromLink(d) != null) { setIntent(intent); recreate() }
    }

    override fun onResume() {
        super.onResume()
        visible = true
        LocationService.onVisibilityChanged?.invoke()
        if (!OrbitApp.isConfigured(this)) return
        locationProblem.value = locationProblem()
        if (locationProblem.value != "permission") {
            ContextCompat.startForegroundService(this, Intent(this, LocationService::class.java))
        }
        CrashGuard.refresh(this)
        Updater.onAppOpened(this)
        io { app.client.setNetworkActive(true); app.events.publish(this, app.client.sync(now())) }
        // Only while Orbit is open: load the map around you ahead of time
        // (skipped when already cached, so repeat opens cost nothing).
        io { ownLastPoint(this)?.let { app.client.prefetchTiles(it.latitude, it.longitude, 16u) } }
    }

    private fun locationProblem(): String? {
        val granted = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            .any { ContextCompat.checkSelfPermission(this, it) == android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (!granted) return "permission"
        val lm = getSystemService(android.location.LocationManager::class.java) ?: return null
        return if (androidx.core.location.LocationManagerCompat.isLocationEnabled(lm)) null else "off"
    }

    private fun openLocationSettings(problem: String) {
        val i = if (problem == "permission")
            Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null))
        else Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        runCatching { startActivity(i) }
    }

    override fun onPause() {
        visible = false
        LocationService.onVisibilityChanged?.invoke()
        if (OrbitApp.isConfigured(this)) io { app.client.setNetworkActive(false) }
        super.onPause()
    }

    private fun io(block: suspend () -> Unit) = lifecycleScope.launch(Dispatchers.IO) {
        try { block() } catch (e: Exception) {
            if (visible) withContext(Dispatchers.Main) { Toast.makeText(this@MainActivity, e.message ?: "Something went wrong", Toast.LENGTH_LONG).show() }
        }
    }

    private fun syncNow() = app.events.publish(this, app.client.sync(now()))

    /** Send what was just queued, then say whether it went out. */
    private fun sendAndConfirm(sent: String, queued: String) {
        notice(if (runCatching { syncNow() }.isSuccess) sent else queued)
    }

    /** A short message at the top of the map that a button did something; it fades after a few seconds. */
    private fun notice(text: String) {
        val id = System.nanoTime()
        noticeText.value = id to text
        lifecycleScope.launch { kotlinx.coroutines.delay(4000); if (noticeText.value?.first == id) noticeText.value = null }
    }

    // ---------------------------------------------------------------- setup

    /** First launch: who you are and which relay your circle uses. */
    @Composable
    private fun SetupScreen(linkedRelay: String?, done: () -> Unit) {
        var name by remember { mutableStateOf("") }
        var relay by remember { mutableStateOf(linkedRelay ?: "http://") }
        var editRelay by remember { mutableStateOf(linkedRelay == null) }
        // The Rust core tidies pasted/typed addresses (doubled http://, capitals, spaces, trailing /).
        val cleanRelay = remember(relay) { normalizeRelayAddress(relay) }
        val valid = name.isNotBlank() && cleanRelay != null
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            // Content scrolls; Continue stays pinned above the keyboard.
            Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(horizontal = 28.dp, vertical = 24.dp)) {
              Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
              ) {
                Box(
                    Modifier.size(64.dp).clip(RoundedCornerShape(22.dp)).background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Filled.LocationOn, null, tint = Color.White, modifier = Modifier.size(34.dp)) }
                Spacer(Modifier.height(8.dp))
                Text("Welcome to Orbit", fontSize = 32.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Share your location privately with the people you choose. End-to-end encrypted and routed through Tor. You'll always see when you're sharing, and you can pause any time.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                RoundedField(name, { name = it }, "Your name")
                if (!editRelay) {
                    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Relay set from your link", fontWeight = FontWeight.SemiBold)
                                Text(relay.removePrefix("http://").let { if (it.length > 24) it.take(10) + "…" + it.takeLast(12) else it },
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { editRelay = true }) { Text("Change") }
                        }
                    }
                }
                if (editRelay) RoundedField(relay, { relay = it }, "Relay address (http://…onion)")
                if (relay.length > "http://".length && cleanRelay == null) {
                    Text(
                        "That doesn't look like a relay address yet. It should end in .onion",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                    )
                }
                Text(
                    "Everyone in a circle uses the same relay. It only stores encrypted data it can't read.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
                Spacer(Modifier.height(12.dp))
                PillButton("Continue", Modifier.fillMaxWidth(), enabled = valid) {
                    OrbitApp.saveSetup(this@MainActivity, name.trim(), cleanRelay!!); done()
                }
            }
        }
    }

    @Composable
    private fun RoundedField(value: String, onChange: (String) -> Unit, label: String) {
        OutlinedTextField(
            value, onChange, label = { Text(label) }, singleLine = true,
            shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth(),
            colors = OutlinedTextFieldDefaults.colors(
                unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                focusedContainerColor = MaterialTheme.colorScheme.surface,
                unfocusedBorderColor = MaterialTheme.colorScheme.outline,
            ),
        )
    }

    // ---------------------------------------------------------------- main

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun OrbitScreen() {
        val circles by app.events.circles.collectAsState()
        var selected by remember { mutableIntStateOf(0) }
        var sharing by remember { mutableStateOf<SharingState>(SharingState.Sharing) }
        var sos by remember { mutableStateOf(false) }
        var sheet by remember { mutableStateOf<String?>(null) }
        var focus by remember { mutableStateOf<Member?>(null) }
        var tripsFor by remember { mutableStateOf<Member?>(null) }
        var shownTrip by remember { mutableStateOf<Trip?>(null) }
        val me by app.events.myLocation.collectAsState()
        var recenter by remember { mutableIntStateOf(0) }
        LaunchedEffect(Unit) {
            withContext(Dispatchers.IO) {
                app.events.circles.value = app.client.circles()
                sharing = app.client.sharingState(); sos = app.client.sosActive()
            }
            permissions.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.POST_NOTIFICATIONS))
        }
        // While the app is on screen, check for friends' updates every 15 s so
        // the map is live. In the background only the OS-scheduled sync runs.
        LaunchedEffect(Unit) {
            while (true) {
                kotlinx.coroutines.delay(15_000)
                if (visible) withContext(Dispatchers.IO) { runCatching { syncNow() } }
            }
        }
        val circle = circles.getOrNull(selected)
        val paused = sharing is SharingState.Paused
        // A friend's open crash alert gives the member list more room, so
        // their red panel (timer, Call/Text) is fully on screen.
        val myId = remember { app.client.myId() }
        val alert = circle?.members?.any { it.id != myId && it.crash != null && it.crash?.phase != CrashPhase.OKAY } == true
        val screenH = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp

            Box(Modifier.fillMaxSize()) {
                OrbitMap(circle, focus, shownTrip, me, recenter)
                var tilesBroken by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    while (true) {
                        tilesBroken = TorTileProvider.failed >= 4 && TorTileProvider.loaded == 0
                        kotlinx.coroutines.delay(2_000)
                    }
                }
                // Location off: one tap to the right Settings screen. (Some
                // phones, e.g. with a screen overlay app, block the Allow
                // buttons in the system prompt; Settings always works.)
                val problem by locationProblem.collectAsState()
                problem?.let { p ->
                    Surface(
                        onClick = { openLocationSettings(p) },
                        shape = RoundedCornerShape(20.dp), color = OrbitColors.Sos, shadowElevation = 6.dp,
                        modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 64.dp, start = 16.dp, end = 16.dp).fillMaxWidth(),
                    ) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(if (p == "permission") "Orbit can't use your location" else "Location is turned off", color = Color.White, fontWeight = FontWeight.SemiBold)
                                Text("Your circles can't see where you are.", color = Color.White.copy(alpha = 0.9f), style = MaterialTheme.typography.bodySmall)
                            }
                            Text("Fix in Settings", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                val bench by MapBench.result.collectAsState()
                bench?.let { text ->
                    Surface(
                        onClick = { MapBench.result.value = null },
                        shape = RoundedCornerShape(16.dp), color = Color(0xEE263238),
                        modifier = Modifier.align(Alignment.Center).padding(16.dp),
                    ) { Text(text, Modifier.padding(12.dp), color = Color.White, style = MaterialTheme.typography.bodySmall) }
                }
                val shown by noticeText.collectAsState()
                shown?.let { (_, text) ->
                    Surface(
                        shape = RoundedCornerShape(20.dp), color = Color(0xFF263238), shadowElevation = 6.dp,
                        modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding()
                            .padding(top = if (problem != null) 136.dp else 64.dp, start = 16.dp, end = 16.dp).fillMaxWidth()
                            .semantics { contentDescription = text },
                    ) {
                        Text(text, Modifier.padding(horizontal = 16.dp, vertical = 12.dp), color = Color.White, fontWeight = FontWeight.Medium)
                    }
                }
                UpdateBanner(
                    Modifier.align(Alignment.TopCenter).statusBarsPadding()
                        .padding(top = (if (problem != null) 136.dp else 64.dp) + (if (shown != null) 60.dp else 0.dp), start = 16.dp, end = 16.dp),
                )
                if (tilesBroken) {
                    Surface(
                        onClick = { sheet = "safety" },
                        shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface, shadowElevation = 6.dp,
                        modifier = Modifier.align(Alignment.Center).padding(horizontal = 32.dp),
                    ) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Map tiles aren't loading", fontWeight = FontWeight.SemiBold)
                            Text(
                                "Your relay isn't serving map tiles. Locations still work. Tap to set a relay that has maps turned on." +
                                    (TorTileProvider.lastError?.let { "\n\n($it)" } ?: ""),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                // Floating top bar: circle switcher + always-visible sharing status.
                Column(
                    Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CirclePill(circle?.name ?: "No circle yet") { sheet = "circles" }
                        Spacer(Modifier.weight(1f))
                        SmallRound(Icons.Filled.Settings, "Safety") { sheet = "safety" }
                        Spacer(Modifier.width(8.dp))
                        SharingPill(paused) {
                            io {
                                if (paused) app.client.resumeSharing() else app.client.pauseSharing(null)
                                sharing = app.client.sharingState(); syncNow()
                            }
                        }
                    }
                    if (circles.size > 1) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(circles.size) { i ->
                                FilterChip(
                                    selected = i == selected, onClick = { selected = i; focus = null },
                                    label = { Text(circles[i].name) }, shape = CircleShape,
                                )
                            }
                        }
                    }
                }
                // Fixed bottom panel (not draggable) with the recenter button
                // always just above it, never underneath.
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), horizontalAlignment = Alignment.End) {
                    Surface(
                        onClick = { focus = null; shownTrip = null; recenter++ },
                        enabled = me != null,
                        shape = CircleShape, color = MaterialTheme.colorScheme.surface, shadowElevation = 6.dp,
                        modifier = Modifier.padding(end = 16.dp, bottom = 12.dp).size(48.dp)
                            .semantics { contentDescription = if (me != null) "Center on my location" else "Finding your location" },
                    ) { Box(contentAlignment = Alignment.Center) { LocateIcon(if (me != null) Color(0xFF1A73E8) else Color.Gray) } }
                    Surface(
                        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
                        color = MaterialTheme.colorScheme.surface, shadowElevation = 12.dp,
                        modifier = Modifier.fillMaxWidth().heightIn(max = screenH * (if (alert) 0.62f else 0.42f)),
                    ) {
                        Column(Modifier.padding(top = 16.dp)) {
                            SheetContent(circle, sos,
                                onFocus = { focus = it; shownTrip = null },
                                onTrips = { tripsFor = it; sheet = "trips" },
                                onCheckIn = { circle?.let { c -> io { app.client.checkIn(c.id, "I'm here"); sendAndConfirm("Checked in ✓ Your circle was told you're here.", "No connection. Your check-in goes out when you're back online.") } } },
                                onPlaces = { sheet = "places" },
                                onInvite = { sheet = "circles" },
                                onSos = { io { if (sos) app.client.cancelSos() else app.client.startSos(""); sos = app.client.sosActive(); syncNow() } },
                            )
                        }
                    }
                }
            }

        when (sheet) {
            "circles" -> CirclesSheet(circle) { sheet = null }
            "places" -> circle?.let { PlacesSheet(it) { sheet = null } }
            "safety" -> SafetySheet { sheet = null }
            "trips" -> if (circle != null && tripsFor != null) TripsSheet(circle, tripsFor!!, close = { sheet = null }) { t -> shownTrip = t; focus = null; sheet = null }
        }
        shownTrip?.let { t ->
            Box(Modifier.fillMaxSize().statusBarsPadding().padding(top = 64.dp), contentAlignment = Alignment.TopCenter) {
                Surface(onClick = { shownTrip = null }, shape = CircleShape, color = MaterialTheme.colorScheme.surface, shadowElevation = 6.dp) {
                    Text("${Units.distance(t.distanceM)} trip · tap to close", Modifier.padding(horizontal = 16.dp, vertical = 10.dp), fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    @Composable
    private fun SheetContent(
        circle: CircleSummary?, sos: Boolean,
        onFocus: (Member) -> Unit, onTrips: (Member) -> Unit, onCheckIn: () -> Unit, onPlaces: () -> Unit, onInvite: () -> Unit, onSos: () -> Unit,
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp)) {
            // Quick actions: round icon buttons with labels.
            Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                RoundAction(Icons.Filled.CheckCircle, "Check in", enabled = circle != null, onClick = onCheckIn)
                RoundAction(Icons.Filled.Place, "Places", enabled = circle != null, onClick = onPlaces)
                RoundAction(Icons.Filled.Add, "Invite", onClick = onInvite)
                SosButton(sos, onSos)
            }
            if (circle == null) {
                EmptyState(onInvite)
            } else {
                Text("${circle.members.size} in ${circle.name}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                    // Anyone in a crash alert goes to the top, where it can't be missed.
                    items(circle.members.sortedBy { if (it.crash != null && it.crash?.phase != CrashPhase.OKAY) 0 else 1 }, key = { it.id }) { m -> MemberCard(circle, m, onTrips = { onTrips(m) }) { onFocus(m) } }
                }
            }
        }
    }

    @Composable
    private fun EmptyState(onStart: () -> Unit) {
        Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Start your first circle", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text("Create one for family or friends, or join with an invite.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(16.dp))
            PillButton("Create or join", onClick = onStart)
        }
    }

    @Composable
    private fun MemberCard(c: CircleSummary, m: Member, onTrips: () -> Unit, onClick: () -> Unit) {
        val me = m.id == app.client.myId()
        val place = c.places.firstOrNull { it.id == m.atPlace }?.name
        val paused = m.sharing is SharingState.Paused
        val status = when {
            m.sosActive -> "SOS active"
            paused -> "Paused sharing"
            place != null -> "At $place · ${ago(m.lastSeenMs)}"
            m.lastFix != null -> "Updated ${ago(m.lastSeenMs)}"
            else -> "Waiting for location"
        }
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = if (m.sosActive) OrbitColors.Sos.copy(alpha = 0.10f) else MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).clickable(onClick = onClick),
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(m, paused)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (me) "${m.displayName} (you)" else m.displayName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    // Status and battery on one line, so a narrow phone doesn't
                    // squeeze the name to one letter and wrap the status.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(status, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (m.sosActive) OrbitColors.Sos else MaterialTheme.colorScheme.onSurfaceVariant)
                        m.batteryPct?.let {
                            val low = it.toInt() <= 20
                            Text(" · ${it}%", style = MaterialTheme.typography.bodySmall, maxLines = 1,
                                color = if (low) OrbitColors.Sos else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Spacer(Modifier.width(6.dp))
                SmallRound(Icons.Filled.DateRange, "Trips", onClick = onTrips)
                if (!me) {
                    Spacer(Modifier.width(6.dp))
                    val first = m.displayName.substringBefore(' ').ifBlank { "them" }
                    SmallRound(Icons.Filled.PlayArrow, "Live") {
                        io {
                            val wait = app.client.requestLive(c.id, m.id, now())
                            if (wait > 0u) { notice("You already asked $first. Try again in ${wait}s."); return@io }
                            notice("Asking $first for live location…")
                            sendAndConfirm("Asked $first to share live location for 5 minutes ✓", "No connection. Your request goes to $first when you're back online.")
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    SmallRound(Icons.Filled.Notifications, "Ring") {
                        io {
                            val wait = app.client.ringMember(c.id, m.id, now())
                            if (wait > 0u) { notice("You just rang $first. You can ring again in ${wait}s."); return@io }
                            notice("Ringing $first's phone…")
                            sendAndConfirm("Sent ✓ $first's phone is ringing.", "No connection. $first's phone rings when you're back online.")
                        }
                    }
                }
            }
            if (!me) CrashPanel(c, m)
            }
        }
    }

    @Composable
    private fun Avatar(m: Member, paused: Boolean) {
        val color = when { m.sosActive -> OrbitColors.Sos; paused -> OrbitColors.Paused; else -> OrbitColors.forId(m.id) }
        Box(Modifier.size(44.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
            Text(AvatarMarker.initials(m.displayName), color = Color.White, fontWeight = FontWeight.Bold)
        }
    }


    /** Crosshair "my location" icon (not in the core icon set). */
    @Composable
    private fun LocateIcon(color: Color) {
        androidx.compose.foundation.Canvas(Modifier.size(24.dp)) {
            val c = center; val r = size.minDimension / 2
            val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = r * 0.18f)
            drawCircle(color, radius = r * 0.62f, center = c, style = stroke)
            drawCircle(color, radius = r * 0.3f, center = c)
            val w = r * 0.18f
            drawLine(color, androidx.compose.ui.geometry.Offset(c.x, 0f), androidx.compose.ui.geometry.Offset(c.x, r * 0.38f), w)
            drawLine(color, androidx.compose.ui.geometry.Offset(c.x, size.height), androidx.compose.ui.geometry.Offset(c.x, size.height - r * 0.38f), w)
            drawLine(color, androidx.compose.ui.geometry.Offset(0f, c.y), androidx.compose.ui.geometry.Offset(r * 0.38f, c.y), w)
            drawLine(color, androidx.compose.ui.geometry.Offset(size.width, c.y), androidx.compose.ui.geometry.Offset(size.width - r * 0.38f, c.y), w)
        }
    }

    @Composable
    private fun SmallRound(icon: ImageVector, label: String, onClick: () -> Unit) {
        FilledTonalIconButton(onClick = onClick, modifier = Modifier.size(36.dp), shape = CircleShape) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(18.dp))
        }
    }

    @Composable
    private fun RoundAction(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            FilledTonalIconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(56.dp), shape = CircleShape) {
                Icon(icon, contentDescription = label)
            }
            Spacer(Modifier.height(6.dp))
            // The label is tappable too: people aim for the word as often as the icon.
            Text(label, Modifier.clickable(enabled = enabled, onClick = onClick), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    /** Long-press to send, so it can't fire from a pocket. */
    @Composable
    private fun SosButton(active: Boolean, onToggle: () -> Unit) {
        val bg by animateColorAsState(if (active) Color(0xFF1C1F23) else OrbitColors.Sos, label = "sos")
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.size(56.dp).shadow(6.dp, CircleShape).clip(CircleShape).background(bg)
                    .pointerInput(active) { detectTapGestures(onLongPress = { onToggle() }) },
                contentAlignment = Alignment.Center,
            ) { Text(if (active) "STOP" else "SOS", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp) }
            Spacer(Modifier.height(6.dp))
            Text("Hold", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    @Composable
    private fun CirclePill(name: String, onClick: () -> Unit) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface, shadowElevation = 6.dp, onClick = onClick) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp))
                Text("  ▾", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    /** The consent indicator: always on screen, one tap to pause or resume. */
    @Composable
    private fun SharingPill(paused: Boolean, onClick: () -> Unit) {
        val bg by animateColorAsState(if (paused) OrbitColors.Paused else MaterialTheme.colorScheme.primary, label = "share")
        Surface(shape = CircleShape, color = bg, shadowElevation = 6.dp, onClick = onClick) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(Color.White.copy(alpha = if (paused) 0.6f else 1f)))
                Spacer(Modifier.width(8.dp))
                Text(if (paused) "Paused · Resume" else "Sharing · Pause", color = Color.White, fontWeight = FontWeight.Medium, fontSize = 13.sp)
            }
        }
    }

    @Composable
    private fun PillButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
        Button(onClick = onClick, enabled = enabled, shape = CircleShape, modifier = modifier.height(52.dp),
            contentPadding = PaddingValues(horizontal = 28.dp)) { Text(text, fontWeight = FontWeight.SemiBold) }
    }

    private fun ago(ms: ULong?): String {
        ms ?: return "never"
        val min = (System.currentTimeMillis() - ms.toLong()) / 60_000
        return when { min < 1 -> "just now"; min < 60 -> "$min min ago"; min < 1440 -> "${min / 60} h ago"; else -> "${min / 1440} d ago" }
    }

    @Composable
    private fun OrbitMap(circle: CircleSummary?, focus: Member?, trip: Trip?, me: android.location.Location?, recenter: Int) {
        // Open on yourself once; after that only the recenter button moves the map to you.
        var centered by remember { mutableStateOf(false) }
        var handledRecenter by remember { mutableIntStateOf(0) }
        val myId = remember { runCatching { app.client.myId() }.getOrDefault("") }
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                val provider = MapTileProviderArray(TorTileProvider.SOURCE, null, arrayOf<MapTileModuleProviderBase>(TorTileProvider()))
                MapView(ctx, provider).also { MapBench.map = it }.apply {
                    setMultiTouchControls(true)
                    zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
                    isTilesScaledToDpi = true
                    // Start on your own last position; with none yet, show the
                    // whole world rather than open ocean at 0,0.
                    val own = ownLastPoint(ctx)
                    controller.setZoom(if (own != null) 15.0 else 3.0)
                    controller.setCenter(own ?: GeoPoint(30.0, 0.0))
                    // Keep more decoded tiles in memory, so panning back is instant.
                    tileProvider.ensureCapacity(160)
                    // When the map stops moving, load the tiles around the screen
                    // and one zoom level in and out, so the next move is instant.
                    val settle = Runnable {
                        val bb = boundingBox
                        val z = zoomLevelDouble.toInt().coerceIn(0, 19)
                        io { app.client.prefetchView(z.toUByte(), bb.latNorth, bb.latSouth, bb.lonEast, bb.lonWest) }
                    }
                    addMapListener(org.osmdroid.events.DelayedMapListener(object : org.osmdroid.events.MapListener {
                        override fun onScroll(e: org.osmdroid.events.ScrollEvent?): Boolean { removeCallbacks(settle); postDelayed(settle, 50); return false }
                        override fun onZoom(e: org.osmdroid.events.ZoomEvent?): Boolean { removeCallbacks(settle); postDelayed(settle, 50); return false }
                    }, 300))
                }
            },
            update = { map ->
                map.overlays.clear()
                circle?.members?.forEach { m ->
                    val f = m.lastFix ?: return@forEach
                    if (m.id == myId && me != null) return@forEach // you are the blue dot
                    map.overlays.add(Marker(map).apply {
                        position = GeoPoint(f.lat, f.lon)
                        title = m.displayName
                        icon = AvatarMarker.drawable(map.resources, m.id, m.displayName, m.sosActive, m.sharing is SharingState.Paused)
                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    })
                }
                me?.let { loc ->
                    val p = GeoPoint(loc.latitude, loc.longitude)
                    if (loc.hasAccuracy() && loc.accuracy > 15f) {
                        map.overlays.add(Polygon(map).apply {
                            points = Polygon.pointsAsCircle(p, loc.accuracy.toDouble())
                            fillPaint.color = android.graphics.Color.argb(40, 26, 115, 232)
                            outlinePaint.color = android.graphics.Color.argb(90, 26, 115, 232)
                            outlinePaint.strokeWidth = 2f
                            setOnClickListener { _, _, _ -> false }
                        })
                    }
                    map.overlays.add(Marker(map).apply {
                        position = p
                        title = "You"
                        icon = BlueDot.drawable(map.resources)
                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    })
                }
                if (trip != null && trip.path.size >= 2) {
                    val pts = trip.path.map { GeoPoint(it.lat, it.lon) }
                    map.overlays.add(0, Polyline(map).apply {
                        setPoints(pts)
                        outlinePaint.color = android.graphics.Color.rgb(20, 150, 130)
                        outlinePaint.strokeWidth = 12f
                        outlinePaint.strokeCap = android.graphics.Paint.Cap.ROUND
                    })
                    map.post { map.zoomToBoundingBox(BoundingBox.fromGeoPoints(pts).increaseByScale(1.3f), true) }
                    map.invalidate()
                    return@AndroidView
                }
                val mine = me?.let { GeoPoint(it.latitude, it.longitude) }
                when {
                    recenter != handledRecenter && mine != null -> {
                        handledRecenter = recenter
                        map.controller.animateTo(mine, 17.0, 600L); centered = true
                    }
                    focus?.lastFix != null -> focus.lastFix!!.let {
                        if (map.zoomLevelDouble < 12.0) map.controller.setZoom(15.0)
                        map.controller.animateTo(GeoPoint(it.lat, it.lon))
                    }
                    !centered && mine != null -> {
                        map.controller.setZoom(16.0); map.controller.setCenter(mine); centered = true
                        io { app.client.prefetchTiles(mine.latitude, mine.longitude, 16u) } // instant zoom-out
                    }
                    !centered -> circle?.members?.firstOrNull { it.id == myId }?.lastFix?.let {
                        map.controller.setZoom(16.0); map.controller.setCenter(GeoPoint(it.lat, it.lon))
                    }
                }
                map.invalidate()
            },
        )
    }

    /** Your own most recent position: Orbit's history first, then the OS's last known fix. */
    private fun ownLastPoint(ctx: android.content.Context): GeoPoint? {
        runCatching {
            app.client.myHistory((System.currentTimeMillis() - 7 * 86_400_000L).toULong(), 0.0).lastOrNull()
        }.getOrNull()?.let { return GeoPoint(it.lat, it.lon) }
        val lm = ctx.getSystemService(android.location.LocationManager::class.java) ?: return null
        return runCatching {
            lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
        }.getOrNull()?.let { GeoPoint(it.latitude, it.longitude) }
    }

    // ---------------------------------------------------------------- sheets

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun CirclesSheet(circle: CircleSummary?, close: () -> Unit) {
        var text by remember { mutableStateOf("") }
        ModalBottomSheet(onDismissRequest = close, shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)) {
            Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Circles", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                RoundedField(text, { text = it }, "New circle name, or paste an invite")
                PillButton(if (text.trim().startsWith("orbit1:")) "Join circle" else "Create circle", Modifier.fillMaxWidth(), enabled = text.isNotBlank()) {
                    io {
                        val t = text.trim()
                        if (t.startsWith("orbit1:")) app.client.joinCircle(t, now()) else app.client.createCircle(t)
                        syncNow()
                    }
                    close()
                }
                if (circle != null) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                    Text("Invite to ${circle.name}", fontWeight = FontWeight.SemiBold)
                    Text("Invites are valid for 24 hours. Share them only with the person you're inviting.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(onClick = {
                        io {
                            val inv = app.client.createInvite(circle.id, 86_400u, now())
                            withContext(Dispatchers.Main) {
                                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, inv), "Share invite"))
                            }
                        }
                    }, shape = CircleShape, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                        Icon(Icons.Filled.Share, null); Spacer(Modifier.width(8.dp)); Text("Share invite")
                    }
                    TextButton(onClick = { io { app.client.leaveCircle(circle.id); syncNow() }; close() }, shape = CircleShape,
                        modifier = Modifier.fillMaxWidth()) { Text("Leave ${circle.name}", color = OrbitColors.Sos) }
                }
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun TripsSheet(circle: CircleSummary, m: Member, close: () -> Unit, onPick: (Trip) -> Unit) {
        var trips by remember { mutableStateOf<List<Trip>?>(null) }
        LaunchedEffect(m.id) {
            trips = withContext(Dispatchers.IO) { runCatching { app.client.trips(circle.id, m.id, now()) }.getOrDefault(emptyList()) }
        }
        val me = m.id == app.client.myId()
        ModalBottomSheet(onDismissRequest = close, shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)) {
            Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (me) "Your trips" else "${m.displayName}'s trips", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text("Past 7 days. Worked out on this phone; nothing extra is stored on the relay.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                when {
                    trips == null -> Text("Loading…")
                    trips!!.isEmpty() -> Text("No trips in the past week.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.heightIn(max = 480.dp)) {
                        items(trips!!.size) { i ->
                            val t = trips!![i]
                            Surface(onClick = { onPick(t) }, shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(14.dp)) {
                                    Text(Units.when_(t.startMs.toLong(), t.endMs.toLong(), t.ongoing), fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "${Units.distance(t.distanceM)} · ${Units.duration(t.endMs.toLong() - t.startMs.toLong())} · top ${Units.speed(t.topSpeedMps)}",
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun PlacesSheet(circle: CircleSummary, close: () -> Unit) {
        var name by remember { mutableStateOf("") }
        var radius by remember { mutableFloatStateOf(150f) }
        ModalBottomSheet(onDismissRequest = close, shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)) {
            Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Places", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text("Get a notification when someone arrives or leaves. Checked on each phone, never on a server.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                circle.places.forEach { p ->
                    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Place, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(p.name, fontWeight = FontWeight.Medium)
                                Text("${p.radiusM.toInt()} m radius", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { io { app.client.removePlace(circle.id, p.id); syncNow() } }) { Icon(Icons.Filled.Close, "Remove ${p.name}") }
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                Text("Add a place at your current location", fontWeight = FontWeight.SemiBold)
                RoundedField(name, { name = it }, "Name (Home, School…)")
                Text("Radius ${radius.toInt()} m", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Slider(radius, { radius = it }, valueRange = 50f..1000f)
                PillButton("Add place", Modifier.fillMaxWidth()) {
                    io {
                        val me = app.client.myHistory(0u, 0.0).lastOrNull() ?: error("Waiting for your location")
                        app.client.addPlace(circle.id, name.ifBlank { "Place" }, me.lat, me.lon, radius)
                        syncNow()
                    }
                    close()
                }
            }
        }
    }

    companion object {
        @Volatile var visible = false
        /** null, "permission" (Orbit not allowed) or "off" (phone's location switched off). */
        val locationProblem = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
        /** The current button confirmation, if any (id, text). */
        val noticeText = kotlinx.coroutines.flow.MutableStateFlow<Pair<Long, String>?>(null)
    }
}
