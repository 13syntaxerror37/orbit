package app.orbit

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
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
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import uniffi.orbit.CircleSummary
import uniffi.orbit.Member
import uniffi.orbit.SharingState

class MainActivity : ComponentActivity() {
    private val app get() = OrbitApp.instance
    private fun now() = System.currentTimeMillis().toULong()

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.ACCESS_FINE_LOCATION] == true || granted[Manifest.permission.ACCESS_COARSE_LOCATION] == true) {
            ContextCompat.startForegroundService(this, Intent(this, LocationService::class.java))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Configuration.getInstance().userAgentValue = "orbit" // osmdroid never fetches by itself here
        val invite = intent?.data?.toString()?.takeIf { it.startsWith("orbit1:") }
        setContent {
            MaterialTheme {
                var configured by remember { mutableStateOf(OrbitApp.isConfigured(this)) }
                if (configured) {
                    LaunchedEffect(Unit) { invite?.let { io { app.client.joinCircle(it, now()) } } }
                    OrbitScreen()
                } else {
                    SetupScreen { configured = true; onResume() }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        visible = true
        if (!OrbitApp.isConfigured(this)) return
        io { app.client.setNetworkActive(true); app.events.publish(this, app.client.sync(now())) }
    }

    override fun onPause() {
        visible = false
        if (OrbitApp.isConfigured(this)) io { app.client.setNetworkActive(false) }
        super.onPause()
    }

    private fun io(block: suspend () -> Unit) = lifecycleScope.launch(Dispatchers.IO) {
        try { block() } catch (e: Exception) {
            withContext(Dispatchers.Main) { Toast.makeText(this@MainActivity, e.message ?: "Error", Toast.LENGTH_LONG).show() }
        }
    }

    /** First launch: who you are and which relay your circle uses. */
    @Composable
    private fun SetupScreen(done: () -> Unit) {
        var name by remember { mutableStateOf("") }
        var relay by remember { mutableStateOf("http://") }
        val valid = name.isNotBlank() &&
            (Regex("^http://[a-z2-7]{56}\\.onion(:\\d+)?/?$").matches(relay.trim()) ||
                Regex("^http://(127\\.0\\.0\\.1|localhost|10\\.0\\.2\\.2):\\d+/?$").matches(relay.trim()))
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Welcome to Orbit", style = MaterialTheme.typography.headlineMedium)
            Text("Orbit shares your location only with circles you choose to join. You'll always see when you're sharing, and you can pause or leave at any time.")
            OutlinedTextField(name, { name = it }, label = { Text("Your name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(relay, { relay = it }, label = { Text("Relay address (http://…onion)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Text("Everyone in a circle must use the same relay. For local testing on the emulator you can use http://10.0.2.2:8080.", style = MaterialTheme.typography.bodySmall)
            Button(onClick = { OrbitApp.saveSetup(this@MainActivity, name.trim(), relay.trim().removeSuffix("/")); done() }, enabled = valid) { Text("Continue") }
        }
    }

    @Composable
    private fun OrbitScreen() {
        val circles by app.events.circles.collectAsState()
        var selected by remember { mutableIntStateOf(0) }
        var sharing by remember { mutableStateOf<SharingState>(SharingState.Sharing) }
        var sos by remember { mutableStateOf(false) }
        var dialog by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(Unit) {
            withContext(Dispatchers.IO) {
                app.events.circles.value = app.client.circles()
                sharing = app.client.sharingState(); sos = app.client.sosActive()
            }
            permissions.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.POST_NOTIFICATIONS))
        }
        val circle = circles.getOrNull(selected)

        Column(Modifier.fillMaxSize()) {
            // Always-visible sharing status (consent indicator).
            val paused = sharing is SharingState.Paused
            Row(
                Modifier.fillMaxWidth().background(if (paused) Color(0xFF6B6B6B) else Color(0xFF1B7F5B)).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(if (paused) "Sharing paused" else "Sharing your location with ${circles.size} circle(s)", color = Color.White, modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    io {
                        if (paused) app.client.resumeSharing() else app.client.pauseSharing(null)
                        sharing = app.client.sharingState(); app.events.publish(this@MainActivity, app.client.sync(now()))
                    }
                }) { Text(if (paused) "Resume" else "Pause", color = Color.White) }
            }

            if (circles.size > 1) {
                ScrollableTabRow(selectedTabIndex = selected) {
                    circles.forEachIndexed { i, c -> Tab(selected = i == selected, onClick = { selected = i }, text = { Text(c.name) }) }
                }
            }

            Box(Modifier.weight(1f)) { OrbitMap(circle) }

            LazyColumn(Modifier.heightIn(max = 260.dp)) {
                items(circle?.members ?: emptyList(), key = { it.id }) { m -> MemberRow(circle!!, m) }
            }

            Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                OutlinedButton(onClick = { circle?.let { c -> io { app.client.checkIn(c.id, "I'm here"); app.client.sync(now()) } } }, enabled = circle != null) { Text("Check in") }
                OutlinedButton(onClick = { dialog = "circle" }) { Text("Circles") }
                OutlinedButton(onClick = { dialog = "place" }, enabled = circle != null) { Text("Places") }
                // SOS: long-press only, to avoid pocket triggers.
                Box(
                    Modifier.size(56.dp).background(if (sos) Color.Black else Color(0xFFD32F2F), CircleShape)
                        .pointerInput(sos) {
                            detectTapGestures(onLongPress = {
                                io {
                                    if (sos) app.client.cancelSos() else app.client.startSos("")
                                    sos = app.client.sosActive(); app.client.sync(now())
                                }
                            })
                        },
                    contentAlignment = Alignment.Center,
                ) { Text(if (sos) "STOP" else "SOS", color = Color.White) }
            }
        }

        when (dialog) {
            "circle" -> CircleDialog(circle) { dialog = null }
            "place" -> circle?.let { PlaceDialog(it) { dialog = null } }
        }
    }

    @Composable
    private fun MemberRow(c: CircleSummary, m: Member) {
        val me = m.id == app.client.myId()
        val place = c.places.firstOrNull { it.id == m.atPlace }?.name
        val status = when {
            m.sosActive -> "SOS active"
            m.sharing is SharingState.Paused -> "Paused sharing"
            place != null -> "At $place"
            m.lastFix != null -> "Updated ${ago(m.lastSeenMs)}"
            else -> "No location yet"
        }
        ListItem(
            headlineContent = { Text(if (me) "${m.displayName} (you)" else m.displayName) },
            supportingContent = { Text(status) },
            trailingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    m.batteryPct?.let { Text("$it%  ") }
                    if (!me) {
                        TextButton(onClick = { io { app.client.requestLive(c.id, m.id, now()); app.client.sync(now()) } }) { Text("Live") }
                        TextButton(onClick = { io { app.client.ringMember(c.id, m.id); app.client.sync(now()) } }) { Text("Ring") }
                    }
                }
            },
        )
    }

    private fun ago(ms: ULong?): String {
        ms ?: return "never"
        val min = (System.currentTimeMillis() - ms.toLong()) / 60_000
        return if (min < 1) "just now" else if (min < 60) "$min min ago" else "${min / 60} h ago"
    }

    @Composable
    private fun OrbitMap(circle: CircleSummary?) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                val provider = MapTileProviderArray(TorTileProvider.SOURCE, null, arrayOf<MapTileModuleProviderBase>(TorTileProvider()))
                MapView(ctx, provider).apply { setMultiTouchControls(true); controller.setZoom(13.0) }
            },
            update = { map ->
                map.overlays.clear()
                circle?.members?.forEach { m ->
                    val f = m.lastFix ?: return@forEach
                    map.overlays.add(Marker(map).apply {
                        position = GeoPoint(f.lat, f.lon)
                        title = m.displayName
                        snippet = m.batteryPct?.let { "Battery $it%" }
                    })
                }
                circle?.members?.mapNotNull { it.lastFix }?.lastOrNull()?.let { map.controller.setCenter(GeoPoint(it.lat, it.lon)) }
                map.invalidate()
            },
        )
    }

    @Composable
    private fun CircleDialog(circle: CircleSummary?, close: () -> Unit) {
        var text by remember { mutableStateOf("") }
        var invite by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = close,
            title = { Text("Circles") },
            text = {
                Column {
                    OutlinedTextField(text, { text = it }, label = { Text("New circle name, or paste an invite") })
                    invite?.let { Text("Invite (valid 24 h, share privately):\n$it", Modifier.padding(top = 8.dp)) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    io {
                        if (text.startsWith("orbit1:")) app.client.joinCircle(text.trim(), now()) else if (text.isNotBlank()) app.client.createCircle(text.trim())
                        app.events.publish(this@MainActivity, app.client.sync(now()))
                    }
                    close()
                }) { Text("Create / Join") }
            },
            dismissButton = {
                if (circle != null) TextButton(onClick = {
                    io {
                        val inv = app.client.createInvite(circle.id, 86_400u, now())
                        invite = inv
                        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, inv), "Share invite"))
                    }
                }) { Text("Invite to ${circle.name}") }
            },
        )
    }

    @Composable
    private fun PlaceDialog(circle: CircleSummary, close: () -> Unit) {
        var name by remember { mutableStateOf("") }
        var radius by remember { mutableFloatStateOf(150f) }
        AlertDialog(
            onDismissRequest = close,
            title = { Text("Add a place at your location") },
            text = {
                Column {
                    OutlinedTextField(name, { name = it }, label = { Text("Name (Home, School…)") })
                    Text("Radius: ${radius.toInt()} m")
                    Slider(radius, { radius = it }, valueRange = 50f..1000f)
                    circle.places.forEach { p ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(p.name, Modifier.weight(1f))
                            TextButton(onClick = { io { app.client.removePlace(circle.id, p.id); app.events.publish(this@MainActivity, app.client.sync(now())) } }) { Text("Remove") }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    io {
                        val me = app.client.myHistory(0u, 0.0).lastOrNull() ?: error("No location yet")
                        app.client.addPlace(circle.id, name.ifBlank { "Place" }, me.lat, me.lon, radius)
                        app.events.publish(this@MainActivity, app.client.sync(now()))
                    }
                    close()
                }) { Text("Add") }
            },
        )
    }

    companion object {
        @Volatile var visible = false
    }
}
