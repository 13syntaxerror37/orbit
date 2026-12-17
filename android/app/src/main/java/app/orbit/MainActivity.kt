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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.em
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
        Appearance.load(this)
        enableEdgeToEdge()
        Configuration.getInstance().userAgentValue = "orbit" // osmdroid never fetches by itself here
        val invite = intent?.data?.toString()?.takeIf { it.startsWith("orbit1:") }
        // Setup link (orbit://relay/<address>): fills in the relay for you.
        val linkedRelay = intent?.data?.toString()?.let { relayFromLink(it) }
        setContent {
            OrbitTheme {
                // Status bar icons follow Orbit's own light/dark choice.
                val dark = orbitIsDark()
                LaunchedEffect(dark) {
                    val style = if (dark) androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                        else androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                    enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                }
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
                    Modifier.size(62.dp).clip(RoundedCornerShape(19.dp)).background(Orbit.c.accent),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Filled.LocationOn, null, tint = Color.White, modifier = Modifier.size(34.dp)) }
                Spacer(Modifier.height(8.dp))
                Text("Welcome to Orbit", style = OrbitType.screenTitle, color = Orbit.c.ink)
                BodyText(
                    "Share your location privately with the people you choose. End-to-end encrypted and routed through Tor. You'll always see when you're sharing, and you can pause any time.",
                )
                Spacer(Modifier.height(12.dp))
                LabeledField(name, { name = it }, "Your name", "Alex")
                if (!editRelay) {
                    Surface(shape = RoundedCornerShape(15.dp), color = Orbit.c.screen2, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.CheckCircle, null, tint = Orbit.c.accentInk)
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
                if (editRelay) LabeledField(relay, { relay = it }, "Relay address (http://…onion)", isError = relay.length > "http://".length && cleanRelay == null)
                if (relay.length > "http://".length && cleanRelay == null) {
                    Text(
                        "That doesn't look like a relay address yet. It should end in .onion",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                    )
                }
                Text(
                    "Everyone in a circle uses the same relay. It only stores encrypted data it can't read.",
                    style = OrbitType.caption, color = Orbit.c.ink3,
                )
              }
                Spacer(Modifier.height(12.dp))
                PillButton("Continue", Modifier.fillMaxWidth(), enabled = valid) {
                    OrbitApp.saveSetup(this@MainActivity, name.trim(), cleanRelay!!); done()
                }
            }
        }
    }

    // ---------------------------------------------------------------- main

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun OrbitScreen() {
        val circles by app.events.circles.collectAsState()
        // Saveable: switching light/dark recreates the screen and must keep your circle.
        var selected by rememberSaveable { mutableIntStateOf(0) }
        // Full-screen pages over the map: settings, privacy, circles, invite, pause.
        var page by rememberSaveable { mutableStateOf<String?>(null) }
        var pageBack by rememberSaveable { mutableStateOf<String?>(null) }
        fun open(p: String?, back: String? = null) { pageBack = back; page = p }
        var sosHidden by rememberSaveable { mutableStateOf(false) }
        val prefs = remember { getSharedPreferences("orbit", MODE_PRIVATE) }
        var sharing by remember { mutableStateOf<SharingState>(SharingState.Sharing) }
        var sos by remember { mutableStateOf(false) }
        var sheet by remember { mutableStateOf<String?>(null) }
        var focus by remember { mutableStateOf<Member?>(null) }
        var focusTick by remember { mutableIntStateOf(0) } // each tap on a member, even the same one again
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
        // Banners and cards start under the top bar, and under the circle chips when there are several circles.
        val topPad = if (circles.size > 1) 112.dp else 64.dp
        val problemNow by locationProblem.collectAsState()

            Box(Modifier.fillMaxSize()) {
                OrbitMap(circle, focus, focusTick, shownTrip, me, recenter)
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
                // Status bar scrim: keeps the clock and icons readable over any map.
                Box(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars.add(WindowInsets(top = 12.dp)))
                    .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Orbit.c.screen.copy(alpha = 0.85f), Orbit.c.screen.copy(alpha = 0f)))))
                problem?.let { p ->
                    Surface(
                        onClick = { openLocationSettings(p) },
                        shape = RoundedCornerShape(19.dp), color = OrbitColors.Sos, shadowElevation = 6.dp,
                        modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = topPad, start = 16.dp, end = 16.dp).fillMaxWidth(),
                    ) {
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(if (p == "permission") "Orbit can't use your location" else "Location is turned off", color = Color.White, style = OrbitType.chip)
                                Text("Your circles can't see where you are.", color = Color.White.copy(alpha = 0.9f), style = OrbitType.caption)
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
                // What a button just did: a notification-style card (spec: 90 % wide, radius 19, glass, accent icon tile).
                val shown by noticeText.collectAsState()
                shown?.let { (_, text) ->
                    Surface(
                        shape = RoundedCornerShape(19.dp), color = Orbit.c.glass.copy(alpha = 0.94f), contentColor = Orbit.c.ink,
                        shadowElevation = 8.dp,
                        border = androidx.compose.foundation.BorderStroke(1.dp, Orbit.c.line),
                        modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding()
                            .padding(top = if (problem != null) topPad + 72.dp else topPad).fillMaxWidth(0.9f)
                            .semantics { contentDescription = text },
                    ) {
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(Orbit.c.accent), contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.Notifications, null, tint = Color.White, modifier = Modifier.size(19.dp))
                            }
                            Spacer(Modifier.width(12.dp))
                            Text(text, style = OrbitType.chip, color = Orbit.c.ink)
                        }
                    }
                }
                UpdateBanner(
                    Modifier.align(Alignment.TopCenter).statusBarsPadding()
                        .padding(top = (if (problem != null) topPad + 72.dp else topPad) + (if (shown != null) 60.dp else 0.dp), start = 16.dp, end = 16.dp),
                )
                // Someone is ringing this phone: say who, with a Dismiss button that stops the sound.
                val ringer by app.events.ringingFrom.collectAsState()
                ringer?.let { who ->
                    Surface(
                        shape = RoundedCornerShape(19.dp), color = OrbitColors.Sos, shadowElevation = 8.dp,
                        modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding()
                            .padding(top = if (problem != null) topPad + 72.dp else topPad, start = 16.dp, end = 16.dp).fillMaxWidth(),
                    ) {
                        Row(Modifier.padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("$who is looking for this phone", color = Color.White, style = OrbitType.chip)
                                Text("Your phone is ringing", color = Color.White.copy(alpha = 0.9f), style = OrbitType.caption)
                            }
                            TextButton(onClick = { app.events.stopRing(this@MainActivity) }) {
                                Text("Dismiss", color = Color.White, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
                if (tilesBroken) {
                    Surface(
                        onClick = { open("privacy") },
                        shape = RoundedCornerShape(19.dp), color = Orbit.c.screen, shadowElevation = 6.dp,
                        modifier = Modifier.align(Alignment.Center).padding(horizontal = 32.dp),
                    ) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Map tiles aren't loading", style = OrbitType.rowTitle, color = Orbit.c.ink)
                            Text(
                                "Your relay isn't serving map tiles. Locations still work. Tap to set a relay that has maps turned on." +
                                    (TorTileProvider.lastError?.let { "\n\n($it)" } ?: ""),
                                style = OrbitType.caption, color = Orbit.c.ink2,
                            )
                        }
                    }
                }
                // Floating top bar, just under the status bar: see-through circle chip,
                // Safety, and the always-visible sharing status.
                Column(
                    Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        CirclePill(circle?.name ?: "No circle yet", circle?.members?.size, Modifier.weight(1f, fill = false)) { open("circles") }
                        Spacer(Modifier.width(8.dp))
                      Row(verticalAlignment = Alignment.CenterVertically) {
                        GlassRound(Icons.Filled.Settings, "Settings") { open("settings") }
                        Spacer(Modifier.width(8.dp))
                        SharingPill(paused, off = problem != null && !paused) {
                            val p = problem
                            if (p != null && !paused) { openLocationSettings(p); return@SharingPill }
                            io {
                                if (paused) app.client.resumeSharing() else app.client.pauseSharing(null)
                                sharing = app.client.sharingState(); syncNow()
                            }
                        }
                      }
                    }
                    if (circles.size > 1) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(circles.size) { i ->
                                FilterChip(
                                    selected = i == selected, onClick = { selected = i; focus = null },
                                    label = { Text(circles[i].name, style = OrbitType.chip) }, shape = CircleShape,
                                    colors = FilterChipDefaults.filterChipColors(
                                        containerColor = Orbit.c.glass, labelColor = Orbit.c.ink,
                                        selectedContainerColor = Orbit.c.accent, selectedLabelColor = Color.White,
                                    ),
                                    border = FilterChipDefaults.filterChipBorder(true, i == selected, borderColor = Orbit.c.line, selectedBorderColor = Color.Transparent),
                                )
                            }
                        }
                    }
                }
                // Fixed bottom sheet (not draggable) with the recenter button
                // always just above it, never underneath.
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), horizontalAlignment = Alignment.End) {
                    Surface(
                        onClick = { focus = null; shownTrip = null; recenter++ },
                        enabled = me != null,
                        shape = CircleShape, color = Orbit.c.screen, shadowElevation = 6.dp,
                        modifier = Modifier.padding(end = 16.dp, bottom = 12.dp).size(48.dp)
                            .semantics { contentDescription = if (me != null) "Center on my location" else "Finding your location" },
                    ) { Box(contentAlignment = Alignment.Center) { LocateIcon(if (me != null) Orbit.c.accentInk else Orbit.c.ink3) } }
                    Surface(
                        shape = SheetShape,
                        color = Orbit.c.screen, shadowElevation = 12.dp,
                        modifier = Modifier.fillMaxWidth().heightIn(max = screenH * (if (alert) 0.62f else if (circle == null) 0.56f else 0.46f)),
                    ) {
                        Column(Modifier.padding(top = 10.dp)) {
                            SheetContent(circle, sos,
                                onFocus = { focus = it; focusTick++; shownTrip = null },
                                onTrips = { tripsFor = it; sheet = "trips" },
                                onCheckIn = { circle?.let { c -> io { app.client.checkIn(c.id, "I'm here"); sendAndConfirm("Checked in ✓ Your circle was told you're here.", "No connection. Your check-in goes out when you're back online.") } } },
                                onPlaces = { sheet = "places" },
                                onInvite = { if (circle != null) open("invite") else open("circles") },
                                onCreate = { open("circles") },
                                onSos = {
                                    io {
                                        if (sos) app.client.cancelSos() else app.client.startSos("")
                                        sos = app.client.sosActive()
                                        if (sos) { prefs.edit().putLong("sos_started", System.currentTimeMillis()).apply(); sosHidden = false }
                                        syncNow()
                                    }
                                },
                                onShowSos = { sosHidden = false },
                                locationOff = problemNow != null,
                            )
                        }
                    }
                }
            }

        when (sheet) {
            "places" -> circle?.let { PlacesSheet(it) { sheet = null } }
            "trips" -> if (circle != null && tripsFor != null) TripsSheet(circle, tripsFor!!, close = { sheet = null }) { t -> shownTrip = t; focus = null; sheet = null }
        }
        shownTrip?.let { t ->
            Box(Modifier.fillMaxSize().statusBarsPadding().padding(top = topPad), contentAlignment = Alignment.TopCenter) {
                GlassChip(onClick = { shownTrip = null; recenter++ }) {
                    Text("${Units.distance(t.distanceM)} trip · tap to close", style = OrbitType.chip)
                }
            }
        }
        if (sos && !sosHidden) {
            SosActiveScreen(circles, prefs.getLong("sos_started", 0L).takeIf { it > 0 }, onStop = {
                io { app.client.cancelSos(); sos = app.client.sosActive(); syncNow() }
            }, onHide = { sosHidden = true })
        }
        val close = { page = pageBack; pageBack = null }
        when (page) {
            "settings" -> SettingsPage(circle, close = { page = null },
                onPause = { open("pause", back = "settings") }, onPlaces = { page = null; sheet = "places" }, onPrivacy = { open("privacy", back = "settings") })
            "privacy" -> PrivacyPage(close)
            "circles" -> CirclesPage(circles, selected, onSelect = { selected = it; focus = null }, onInvite = { open("invite", back = "circles") }, close = close)
            "invite" -> if (circle != null) InvitePage(circle, close) else LaunchedEffect(Unit) { page = null }
            "pause" -> PausePage(sharing, close,
                onPause = { until -> io { app.client.pauseSharing(until); sharing = app.client.sharingState(); syncNow() }; page = null },
                onResume = { io { app.client.resumeSharing(); sharing = app.client.sharingState(); syncNow() }; page = null })
        }
    }

    @Composable
    private fun SheetContent(
        circle: CircleSummary?, sos: Boolean,
        onFocus: (Member) -> Unit, onTrips: (Member) -> Unit, onCheckIn: () -> Unit, onPlaces: () -> Unit, onInvite: () -> Unit,
        onCreate: () -> Unit, onSos: () -> Unit, onShowSos: () -> Unit, locationOff: Boolean,
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 19.dp)) {
            Grabber()
            // Quick actions first (spec: home sheet), then the circle title and its people.
            Row(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                RoundAction(Icons.Filled.CheckCircle, "Check in", enabled = circle != null, onClick = onCheckIn)
                RoundAction(Icons.Filled.Place, "Places", enabled = circle != null, onClick = onPlaces)
                RoundAction(Icons.Filled.Add, "Invite", onClick = onInvite)
                SosButton(sos, onSos, onShowSos)
            }
            if (circle != null) {
                val myId = app.client.myId()
                // With location off you aren't really sharing, whatever the setting says.
                val sharingCount = circle.members.count { it.sharing !is SharingState.Paused && !(locationOff && it.id == myId) }
                SheetTitle(circle.name, "$sharingCount sharing")
            }
            if (circle == null) {
                EmptyState(onCreate)
            } else {
                LazyColumn(contentPadding = PaddingValues(bottom = 27.dp)) {
                    // Anyone in a crash alert goes to the top, where it can't be missed.
                    val sorted = circle.members.sortedBy { if (it.crash != null && it.crash?.phase != CrashPhase.OKAY) 0 else 1 }
                    itemsIndexed(sorted, key = { _, m -> m.id }) { i, m -> MemberCard(circle, m, isFirst = i == 0, onTrips = { onTrips(m) }) { onFocus(m) } }
                }
            }
        }
    }

    @Composable
    private fun EmptyState(onStart: () -> Unit) {
        Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 27.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            // The icon tile only where there's room: a small screen must still show the button.
            if (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp >= 700) {
                Box(Modifier.size(56.dp).clip(RoundedCornerShape(17.dp)).background(Orbit.c.accentSoft), contentAlignment = Alignment.Center) {
                    Icon(OrbitIcons.Group, null, tint = Orbit.c.accentInk, modifier = Modifier.size(28.dp))
                }
                Spacer(Modifier.height(12.dp))
            }
            Text("Start your first circle", style = OrbitType.sheetTitle, color = Orbit.c.ink)
            Spacer(Modifier.height(4.dp))
            BodyText("Create one for family or friends, or join with an invite.")
            Spacer(Modifier.height(16.dp))
            PillButton("Create or join", onClick = onStart)
        }
    }

    /** A member row: 42 dp avatar, bold name, one-line status, battery, hairline above every row but the first. */
    @Composable
    private fun MemberCard(c: CircleSummary, m: Member, isFirst: Boolean, onTrips: () -> Unit, onClick: () -> Unit) {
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
        Column(Modifier.fillMaxWidth()) {
            if (!isFirst) Hairline()
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .then(if (m.sosActive) Modifier.background(OrbitColors.Sos.copy(alpha = 0.10f)) else Modifier)
                    .clickable(onClick = onClick).padding(vertical = 9.5.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(m, paused)
                Spacer(Modifier.width(13.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (me) "${m.displayName} (you)" else m.displayName,
                        style = OrbitType.rowTitle, color = Orbit.c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    // Status and battery on the second line, so the name gets the whole width.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(status, Modifier.weight(1f), style = OrbitType.caption, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (m.sosActive) OrbitColors.Sos else Orbit.c.ink3)
                        m.batteryPct?.let { Spacer(Modifier.width(6.dp)); Battery(it.toInt()) }
                    }
                }
                Spacer(Modifier.width(8.dp))
                SmallRound(Icons.Filled.DateRange, "Trips", onClick = onTrips)
                if (!me) {
                    Spacer(Modifier.width(7.dp))
                    val first = m.displayName.substringBefore(' ').ifBlank { "them" }
                    SmallRound(OrbitIcons.Bolt, "Live") {
                        io {
                            val wait = app.client.requestLive(c.id, m.id, now())
                            if (wait > 0u) { notice("You already asked $first. Try again in ${wait}s."); return@io }
                            notice("Asking $first for live location…")
                            sendAndConfirm("Asked $first to share live location for 5 minutes ✓", "No connection. Your request goes to $first when you're back online.")
                        }
                    }
                    Spacer(Modifier.width(7.dp))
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
        InitialsAvatar(AvatarMarker.initials(m.displayName), color, 42.dp)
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
        FilledTonalIconButton(
            onClick = onClick, modifier = Modifier.size(34.dp), shape = CircleShape,
            colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = Orbit.c.screen2, contentColor = Orbit.c.ink),
        ) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(17.dp))
        }
    }

    /** Round see-through button over the map (matches the circle chip). */
    @Composable
    private fun GlassRound(icon: ImageVector, label: String, onClick: () -> Unit) {
        Surface(
            onClick = onClick, shape = CircleShape, color = Orbit.c.glass, contentColor = Orbit.c.ink,
            border = androidx.compose.foundation.BorderStroke(1.dp, Orbit.c.line),
            modifier = Modifier.size(40.dp).shadow(10.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.18f), spotColor = Color.Black.copy(alpha = 0.18f)),
        ) { Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = label, modifier = Modifier.size(19.dp)) } }
    }

    @Composable
    private fun RoundAction(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            FilledTonalIconButton(
                onClick = onClick, enabled = enabled, modifier = Modifier.size(53.dp), shape = CircleShape,
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = Orbit.c.screen2, contentColor = Orbit.c.ink,
                    disabledContainerColor = Orbit.c.screen2, disabledContentColor = Orbit.c.ink3.copy(alpha = 0.6f),
                ),
            ) {
                Icon(icon, contentDescription = label, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.height(6.dp))
            // The label is tappable too: people aim for the word as often as the icon.
            Text(label, Modifier.clickable(enabled = enabled, onClick = onClick), style = OrbitType.tag, color = Orbit.c.ink2)
        }
    }

    /** Long-press to send, so it can't fire from a pocket. Red radial disc and glow, like the SOS mockup. */
    @Composable
    private fun SosButton(active: Boolean, onToggle: () -> Unit, onShow: () -> Unit) {
        val density = androidx.compose.ui.platform.LocalDensity.current.density
        val brush: androidx.compose.ui.graphics.Brush = if (active) androidx.compose.ui.graphics.SolidColor(Color(0xFF1C1F23))
            else androidx.compose.ui.graphics.Brush.radialGradient(
                0f to Color(0xFFFF7A7E), 0.55f to OrbitColors.Sos, 1f to Color(0xFFB4262B),
                center = androidx.compose.ui.geometry.Offset(52f * 0.4f * density, 52f * 0.35f * density),
                radius = 52f * 0.75f * density,
            )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.size(53.dp)
                    .shadow(if (active) 4.dp else 10.dp, CircleShape, ambientColor = OrbitColors.Sos, spotColor = OrbitColors.Sos)
                    .clip(CircleShape).background(brush)
                    .border(3.dp, Color.White.copy(alpha = if (active) 0.25f else 0.18f), CircleShape)
                    .pointerInput(active) { detectTapGestures(onTap = { if (active) onShow() }, onLongPress = { onToggle() }) },
                contentAlignment = Alignment.Center,
            ) { Text(if (active) "STOP" else "SOS", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp, letterSpacing = 0.02.em) }
            Spacer(Modifier.height(6.dp))
            Text("Hold", style = OrbitType.tag, color = Orbit.c.ink2)
        }
    }

    /** See-through circle chip just under the status bar. */
    @Composable
    private fun CirclePill(name: String, count: Int?, modifier: Modifier = Modifier, onClick: () -> Unit) {
        // On a narrow phone the circle name gives way, never the sharing status.
        GlassChip(modifier.semantics { contentDescription = "Circles" }, onClick = onClick) {
            Icon(Icons.Filled.Person, null, Modifier.size(16.dp), tint = Orbit.c.ink2)
            Spacer(Modifier.width(6.dp))
            Text(name, style = OrbitType.chip, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).widthIn(max = 150.dp))
            count?.let { Text(" · $it", style = OrbitType.chip, color = Orbit.c.ink2) }
            Text("  ▾", color = Orbit.c.ink3, style = OrbitType.chip)
        }
    }

    /** The consent indicator: always on screen, one tap to pause or resume. */
    @Composable
    private fun SharingPill(paused: Boolean, off: Boolean = false, onClick: () -> Unit) {
        val bg by animateColorAsState(if (paused || off) OrbitColors.Paused else Orbit.c.accent, label = "share")
        Surface(
            shape = CircleShape, color = bg, onClick = onClick,
            modifier = Modifier.shadow(10.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.18f), spotColor = Color.Black.copy(alpha = 0.18f)),
        ) {
            Row(Modifier.padding(horizontal = 13.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(Color.White.copy(alpha = if (paused) 0.6f else 1f)))
                Spacer(Modifier.width(7.dp))
                Text(when { paused -> "Paused · Resume"; off -> "Location off"; else -> "Sharing · Pause" }, color = Color.White, style = OrbitType.accessory, maxLines = 1, softWrap = false)
            }
        }
    }

    private fun ago(ms: ULong?): String {
        ms ?: return "never"
        val min = (System.currentTimeMillis() - ms.toLong()) / 60_000
        return when { min < 1 -> "just now"; min < 60 -> "$min min ago"; min < 1440 -> "${min / 60} h ago"; else -> "${min / 1440} d ago" }
    }

    @Composable
    private fun OrbitMap(circle: CircleSummary?, focus: Member?, focusTick: Int, trip: Trip?, me: android.location.Location?, recenter: Int) {
        // Open on yourself once; after that only the recenter button moves the map to you.
        var centered by remember { mutableStateOf(false) }
        var handledRecenter by remember { mutableIntStateOf(0) }
        val handledFocus = remember { intArrayOf(0) }
        val zoomedTrip = remember { arrayOfNulls<Trip>(1) }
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
                    // One world only: no copies side by side or above and below, and
                    // no zooming out past the point where the world fills the screen.
                    isHorizontalMapRepetitionEnabled = false
                    isVerticalMapRepetitionEnabled = false
                    setScrollableAreaLimitLatitude(MapView.getTileSystem().maxLatitude, MapView.getTileSystem().minLatitude, 0)
                    setScrollableAreaLimitLongitude(MapView.getTileSystem().minLongitude, MapView.getTileSystem().maxLongitude, 0)
                    addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ ->
                        val w = r - l; val h = b - t
                        if (w <= 0 || h <= 0) return@addOnLayoutChangeListener
                        // Tiles are 256 px scaled to the screen density; the world is 256 · 2^z of them across.
                        val tile = 256.0 * v.resources.displayMetrics.density
                        val fill = Math.log(maxOf(w, h) / tile) / Math.log(2.0)
                        minZoomLevel = fill.coerceAtLeast(0.0)
                        if (zoomLevelDouble < minZoomLevel) controller.setZoom(minZoomLevel)
                    }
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
                // Places: a soft teal ring for each geofence.
                val placeColor = OrbitColors.Accent.toArgb()
                circle?.places?.forEach { pl ->
                    map.overlays.add(Polygon(map).apply {
                        points = Polygon.pointsAsCircle(GeoPoint(pl.lat, pl.lon), pl.radiusM.toDouble())
                        fillPaint.color = androidx.core.graphics.ColorUtils.setAlphaComponent(placeColor, 30)
                        outlinePaint.color = androidx.core.graphics.ColorUtils.setAlphaComponent(placeColor, 140)
                        outlinePaint.strokeWidth = 2f * map.resources.displayMetrics.density
                        title = pl.name
                        setOnClickListener { _, _, _ -> false }
                    })
                }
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
                    // You: your own pin with two soft pulse rings (spec: live map).
                    val mine = circle?.members?.firstOrNull { it.id == myId }
                    val myName = mine?.displayName ?: map.context.getSharedPreferences("orbit", android.content.Context.MODE_PRIVATE).getString("display_name", null) ?: "You"
                    val myColor = OrbitColors.forId(myId).toArgb()
                    if (loc.hasAccuracy() && loc.accuracy > 15f) {
                        map.overlays.add(Polygon(map).apply {
                            points = Polygon.pointsAsCircle(p, loc.accuracy.toDouble())
                            fillPaint.color = androidx.core.graphics.ColorUtils.setAlphaComponent(myColor, 36)
                            outlinePaint.color = androidx.core.graphics.ColorUtils.setAlphaComponent(myColor, 90)
                            outlinePaint.strokeWidth = 2f
                            setOnClickListener { _, _, _ -> false }
                        })
                    }
                    map.overlays.add(Marker(map).apply {
                        position = p
                        title = "You"
                        icon = AvatarMarker.drawable(map.resources, myId, myName, mine?.sosActive == true,
                            mine?.sharing is SharingState.Paused, mine = true)
                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    })
                }
                if (trip != null && trip.path.size >= 2) {
                    val pts = trip.path.map { GeoPoint(it.lat, it.lon) }
                    map.overlays.add(0, Polyline(map).apply {
                        setPoints(pts)
                        outlinePaint.color = OrbitColors.Indigo.toArgb()
                        outlinePaint.strokeWidth = 4f * map.resources.displayMetrics.density
                        outlinePaint.strokeCap = android.graphics.Paint.Cap.ROUND
                    })
                    // Fit the route once per trip. Worked out by hand: osmdroid's
                    // zoomToBoundingBox misplaces the map for a straight north-south
                    // route (zero width) or before the map has its size.
                    if (zoomedTrip[0] !== trip) {
                        zoomedTrip[0] = trip
                        val north = pts.maxOf { it.latitude }; val south = pts.minOf { it.latitude }
                        val east = pts.maxOf { it.longitude }; val west = pts.minOf { it.longitude }
                        val midLat = (north + south) / 2
                        val span = maxOf(north - south, (east - west) * Math.cos(Math.toRadians(midLat)), 0.003) * 1.6
                        val zoom = (Math.log(360.0 / span) / Math.log(2.0)).coerceIn(3.0, 17.0)
                        map.controller.setZoom(zoom)
                        // A little south of the middle, so the route sits above the bottom sheet.
                        map.controller.setCenter(GeoPoint(midLat - span * 0.25, (east + west) / 2))
                    }
                    map.invalidate()
                    return@AndroidView
                }
                zoomedTrip[0] = null
                val mine = me?.let { GeoPoint(it.latitude, it.longitude) }
                when {
                    recenter != handledRecenter && mine != null -> {
                        handledRecenter = recenter
                        map.controller.animateTo(mine, 17.0, 600L); centered = true
                    }
                    // Tapping a member pans and zooms to them once; the map is then free to move.
                    focusTick != handledFocus[0] && focus != null -> {
                        handledFocus[0] = focusTick
                        val f = (circle?.members?.firstOrNull { it.id == focus.id } ?: focus).lastFix
                        val own = if (focus.id == myId) me?.let { GeoPoint(it.latitude, it.longitude) } else null
                        val target = own ?: f?.let { GeoPoint(it.lat, it.lon) }
                        if (target != null) { map.controller.animateTo(target, maxOf(map.zoomLevelDouble, 16.0), 600L); centered = true }
                        else notice("${focus.displayName} hasn't shared a location yet")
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

    /** Spec sheet: 24 dp top corners, grabber, screen background. */
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun OrbitSheet(close: () -> Unit, full: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
        ModalBottomSheet(
            onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = full), shape = SheetShape, containerColor = Orbit.c.screen, contentColor = Orbit.c.ink,
            tonalElevation = 0.dp, dragHandle = { Grabber(Modifier.padding(top = 10.dp)) }, content = content,
        )
    }

    /** Trips (mockup 05): title, explanation, three summary tiles, rows with a route thumbnail. */
    @Composable
    private fun TripsSheet(circle: CircleSummary, m: Member, close: () -> Unit, onPick: (Trip) -> Unit) {
        var trips by remember { mutableStateOf<List<Trip>?>(null) }
        LaunchedEffect(m.id) {
            trips = withContext(Dispatchers.IO) { runCatching { app.client.trips(circle.id, m.id, now()) }.getOrDefault(emptyList()) }
        }
        val me = m.id == app.client.myId()
        val color = OrbitColors.forId(m.id)
        // Opens fully: the summary tiles would otherwise push the list off screen.
        // A fixed height from the start: the list loads after the sheet opens,
        // and a sheet sized to "Loading…" would cut the trips off.
        val sheetH = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp * 0.8f
        OrbitSheet(close, full = true) {
            Column(Modifier.height(sheetH).padding(horizontal = 23.dp).padding(bottom = 27.dp)) {
                Text(if (me) "Your trips" else "${m.displayName}'s trips", style = OrbitType.screenTitle, color = Orbit.c.ink)
                Spacer(Modifier.height(6.dp))
                Text("Past 7 days. Worked out on this phone; nothing extra is stored on the relay.",
                    style = OrbitType.caption, color = Orbit.c.ink3)
                Spacer(Modifier.height(16.dp))
                when {
                    trips == null -> Text("Loading…", style = OrbitType.body, color = Orbit.c.ink2)
                    trips!!.isEmpty() -> Text("No trips in the past week.", style = OrbitType.body, color = Orbit.c.ink2)
                    else -> {
                        val all = trips!!
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SummaryTile(Units.distance(all.sumOf { it.distanceM }), "7 days", Modifier.weight(1f))
                            SummaryTile("${all.size}", if (all.size == 1) "trip" else "trips", Modifier.weight(1f))
                            SummaryTile(Units.duration(all.sumOf { it.endMs.toLong() - it.startMs.toLong() }), "moving", Modifier.weight(1f))
                        }
                        Spacer(Modifier.height(10.dp))
                        LazyColumn(modifier = Modifier.weight(1f)) {
                            items(all.size) { i ->
                                val t = all[i]
                                Hairline()
                                Row(
                                    Modifier.fillMaxWidth().clickable { onPick(t) }.padding(vertical = 9.5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RouteThumb(t.path.map { it.lat to it.lon }, color)
                                    Spacer(Modifier.width(13.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(Units.when_(t.startMs.toLong(), t.endMs.toLong(), t.ongoing), style = OrbitType.rowTitle, color = Orbit.c.ink,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            "${Units.distance(t.distanceM)} · ${Units.duration(t.endMs.toLong() - t.startMs.toLong())} · top ${Units.speed(t.topSpeedMps)}",
                                            style = OrbitType.caption, color = Orbit.c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /** Summary tile: radius 15, 12 × 10 padding, screen-2. */
    @Composable
    private fun SummaryTile(value: String, label: String, modifier: Modifier) {
        Column(modifier.clip(RoundedCornerShape(15.dp)).background(Orbit.c.screen2).padding(horizontal = 10.dp, vertical = 12.dp)) {
            Text(value, fontSize = 17.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.01).em, color = Orbit.c.ink, maxLines = 1)
            Text(label, fontSize = 12.sp, color = Orbit.c.ink3, maxLines = 1)
        }
    }

    /** Places (mockup 02): sheet title, place rows with an icon tile and hairlines, then "add a place". */
    @Composable
    private fun PlacesSheet(circle: CircleSummary, close: () -> Unit) {
        var name by remember { mutableStateOf("") }
        var radius by remember { mutableFloatStateOf(150f) }
        OrbitSheet(close) {
            Column(Modifier.padding(horizontal = 19.dp).padding(bottom = 27.dp).verticalScroll(rememberScrollState())) {
                SheetTitle("Places")
                Text("Get a notification when someone arrives or leaves. Checked on each phone, never on a server.",
                    style = OrbitType.caption, color = Orbit.c.ink3)
                Spacer(Modifier.height(8.dp))
                circle.places.forEachIndexed { i, p ->
                    if (i > 0) Hairline()
                    Row(Modifier.fillMaxWidth().padding(vertical = 9.5.dp), verticalAlignment = Alignment.CenterVertically) {
                        PlaceTile()
                        Spacer(Modifier.width(13.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.name, style = OrbitType.rowTitle, color = Orbit.c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${p.radiusM.toInt()} m radius", style = OrbitType.caption, color = Orbit.c.ink3)
                        }
                        IconButton(onClick = { io { app.client.removePlace(circle.id, p.id); syncNow() } }) {
                            Icon(Icons.Filled.Close, "Remove ${p.name}", tint = Orbit.c.ink3, modifier = Modifier.size(20.dp))
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Hairline()
                Spacer(Modifier.height(16.dp))
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Add a place at your current location", style = OrbitType.rowTitle, color = Orbit.c.ink)
                    LabeledField(name, { name = it }, "Name (Home, School…)", "Home")
                    GeofencePreview(radius)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Radius", Modifier.weight(1f), style = OrbitType.rowTitle, color = Orbit.c.ink)
                        Text("${radius.toInt()} m", style = OrbitType.rowTitle.copy(fontWeight = FontWeight.Bold), color = Orbit.c.ink)
                    }
                    OrbitSlider(radius, { radius = it }, 50f..1000f)
                    PillButton("Add place") {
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
    }

    /** Add-place preview (spec: add place): the geofence ring around your pin, sized by the radius. */
    @Composable
    private fun GeofencePreview(radius: Float) {
        val accent = Orbit.c.accent
        val grid = Orbit.c.line
        Box(Modifier.fillMaxWidth().height(130.dp).clip(RoundedCornerShape(17.dp)).background(Orbit.c.screen2), contentAlignment = Alignment.Center) {
            androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                val step = 26.dp.toPx()
                var x = step / 2; while (x < size.width) { drawLine(grid, androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Offset(x, size.height), 1f); x += step }
                var y = step / 2; while (y < size.height) { drawLine(grid, androidx.compose.ui.geometry.Offset(0f, y), androidx.compose.ui.geometry.Offset(size.width, y), 1f); y += step }
                val r = (18f + (radius - 50f) / 950f * 42f).dp.toPx()
                drawCircle(accent.copy(alpha = 0.16f), r, center)
                drawCircle(accent, r, center, style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx(),
                    pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(8f, 6f))))
                drawCircle(Color.White, 9.dp.toPx(), center)
                drawCircle(accent, 6.dp.toPx(), center)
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
