package app.orbit

import android.annotation.SuppressLint
import android.view.MotionEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.MapController
import app.organicmaps.sdk.MapRenderingListener
import app.organicmaps.sdk.MapView
import app.organicmaps.sdk.OrbitBridge
import app.organicmaps.sdk.PlacePageActivationListener
import app.organicmaps.sdk.widget.placepage.PlacePageData
import uniffi.orbit.CircleSummary
import uniffi.orbit.Member
import uniffi.orbit.SharingState
import uniffi.orbit.Trip
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.tan

/** Earth's circumference / 360 at the equator, in metres (WGS 84). */
private const val M_PER_DEG = 111_319.49

/** CoMaps' Mercator: x is the longitude, y is in the same degree units. */
private fun mercY(lat: Double): Double {
    val l = lat.coerceIn(-86.0, 86.0) * PI / 180
    return ln(tan(PI / 4 + l / 2)) * 180 / PI
}

/**
 * Orbit's map: the CoMaps engine draws the offline OpenStreetMap map, and a
 * Compose layer on top draws places, a trip, and everyone's avatar, moving
 * with the map each frame. Tapping an avatar calls [onMemberTap].
 */
@SuppressLint("ClickableViewAccessibility")
@Composable
fun OrbitMapView(
    circle: CircleSummary?,
    focus: Member?,
    /** Bumped on every tap on a member, even the same one again. */
    focusTick: Int,
    trip: Trip?,
    me: android.location.Location?,
    recenter: Int,
    myId: String,
    myName: String,
    /** Pixels at the top and bottom covered by Orbit's bars and sheet. */
    topPx: Int,
    bottomPx: Int,
    startAt: Pair<Double, Double>?,
    onMemberTap: (Member) -> Unit,
    onNoLocation: (Member) -> Unit,
) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { MapEngine.init(ctx) }
    val ready by MapEngine.ready.collectAsState()
    val dark = orbitIsDark()
    LaunchedEffect(ready, dark) { MapEngine.setDark(dark) }
    if (!ready) {
        Box(Modifier.fillMaxSize().background(Orbit.c.screen))
        return
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val density = LocalDensity.current.density
    var engineUp by remember { mutableStateOf(false) }
    // Bumped by the engine each time the drawn map moves; the overlay redraws.
    val tick = remember { mutableIntStateOf(0) }
    // Where each avatar was last drawn, for taps.
    val pins = remember { ArrayList<Pair<Member, Offset>>() }
    val tap by rememberUpdatedState(onMemberTap)
    val controller = remember { arrayOfNulls<MapController>(1) }

    Box(Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { c ->
                val view = MapView(c)
                val mc = MapController(view, MapEngine.get()!!.locationHelper, object : MapRenderingListener {
                    override fun onRenderingCreated() { engineUp = true }
                    override fun onRenderingRestored() { engineUp = true }
                }, null, false)
                controller[0] = mc
                lifecycle.addObserver(mc)
                // Tap on an avatar: fly to that person. Anything else is the map's.
                var downX = 0f; var downY = 0f; var downT = 0L
                view.setOnTouchListener { v, e ->
                    when (e.actionMasked) {
                        MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; downT = e.eventTime }
                        MotionEvent.ACTION_UP -> if (e.eventTime - downT < 400 && hypot(e.x - downX, e.y - downY) < 12 * density) {
                            val hit = pins.minByOrNull { hypot(it.second.x - e.x, it.second.y - e.y) }
                                ?.takeIf { hypot(it.second.x - e.x, it.second.y - e.y) < 30 * density }
                            if (hit != null) {
                                val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                                v.onTouchEvent(cancel)
                                cancel.recycle()
                                tap(hit.first)
                                return@setOnTouchListener true
                            }
                        }
                    }
                    false
                }
                view
            },
            onRelease = { controller[0]?.let { lifecycle.removeObserver(it) } },
        )

        DisposableEffect(engineUp) {
            if (engineUp) {
                OrbitBridge.nativeSetViewportListener { tick.intValue++ }
                // Orbit shows no place cards: a tapped shop or street just stays a map.
                Framework.nativePlacePageActivationListener(NoPlacePage)
                MapEngine.startRegionWatch()
            }
            onDispose {
                if (engineUp) {
                    OrbitBridge.nativeSetViewportListener(null)
                    Framework.nativeRemovePlacePageActivationListener(NoPlacePage)
                    MapEngine.stopRegionWatch()
                }
            }
        }
        // Keep the scale bar, © OpenStreetMap and the compass clear of Orbit's bars and sheet.
        LaunchedEffect(engineUp, topPx, bottomPx) {
            val mc = controller[0] ?: return@LaunchedEffect
            if (!engineUp) return@LaunchedEffect
            mc.updateBottomWidgetsOffset(0, bottomPx)
            mc.updateCompassOffset(0, topPx)
        }

        // Camera: as the old map did. Open on you once; the recenter button,
        // a tapped member and a picked trip move it after that.
        var centered by remember { mutableStateOf(false) }
        var handledRecenter by remember { mutableIntStateOf(0) }
        var handledFocus by remember { mutableIntStateOf(0) }
        val noLocation by rememberUpdatedState(onNoLocation)
        LaunchedEffect(engineUp, trip, focusTick, recenter, me != null) {
            if (!engineUp) return@LaunchedEffect
            if (trip != null && trip.path.size >= 2) {
                val north = trip.path.maxOf { it.lat }; val south = trip.path.minOf { it.lat }
                val east = trip.path.maxOf { it.lon }; val west = trip.path.minOf { it.lon }
                val span = maxOf(north - south, (east - west) * cos(Math.toRadians((north + south) / 2)), 0.003)
                // Extra room below, so the route sits above the bottom sheet.
                OrbitBridge.nativeShowRect(north + span * 0.15, south - span * 0.9, east + span * 0.1, west - span * 0.1, 17, true)
                return@LaunchedEffect
            }
            when {
                recenter != handledRecenter && me != null -> {
                    handledRecenter = recenter
                    OrbitBridge.nativeSetCenter(me.latitude, me.longitude, 17, true); centered = true
                }
                // Tapping a member flies to them once; the map is then free to move.
                focusTick != handledFocus && focus != null -> {
                    handledFocus = focusTick
                    val own = if (focus.id == myId) me?.let { it.latitude to it.longitude } else null
                    val target = own ?: (circle?.members?.firstOrNull { it.id == focus.id } ?: focus).lastFix?.let { it.lat to it.lon }
                    if (target != null) {
                        OrbitBridge.nativeSetCenter(target.first, target.second, maxOf(OrbitBridge.nativeGetZoom(), 16), true); centered = true
                    } else noLocation(focus)
                }
                !centered && me != null -> { OrbitBridge.nativeSetCenter(me.latitude, me.longitude, 16, false); centered = true }
                !centered -> {
                    val own = circle?.members?.firstOrNull { it.id == myId }?.lastFix?.let { it.lat to it.lon } ?: startAt
                    own?.let { OrbitBridge.nativeSetCenter(it.first, it.second, 16, false) }
                }
            }
        }

        val res = ctx.resources
        Canvas(Modifier.fillMaxSize()) {
            if (tick.intValue == 0) return@Canvas
            val m = OrbitBridge.nativeGetGtoP()
            fun pt(lat: Double, lon: Double): Offset {
                val y = mercY(lat)
                return Offset((lon * m[0] + y * m[2] + m[4]).toFloat(), (lon * m[1] + y * m[3] + m[5]).toFloat())
            }
            val pxPerUnit = hypot(m[0], m[1])
            fun metres(lat: Double, r: Double) = (r / (M_PER_DEG * cos(Math.toRadians(lat))) * pxPerUnit).toFloat()

            // Places: a soft teal ring for each geofence.
            circle?.places?.forEach { pl ->
                val c = pt(pl.lat, pl.lon); val r = metres(pl.lat, pl.radiusM.toDouble())
                drawCircle(OrbitColors.Accent.copy(alpha = 30 / 255f), r, c)
                drawCircle(OrbitColors.Accent.copy(alpha = 140 / 255f), r, c, style = Stroke(2f * density))
            }
            if (trip != null && trip.path.size >= 2) {
                val path = Path()
                trip.path.forEachIndexed { i, p -> val o = pt(p.lat, p.lon); if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y) }
                drawPath(path, OrbitColors.Indigo, style = Stroke(4f * density, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            pins.clear()
            circle?.members?.forEach { mem ->
                val f = mem.lastFix ?: return@forEach
                if (mem.id == myId && me != null) return@forEach // you are drawn below, from the live fix
                val o = pt(f.lat, f.lon)
                val bmp = AvatarMarker.drawable(res, mem.id, mem.displayName, mem.sosActive, mem.sharing is SharingState.Paused).bitmap
                drawImage(bmp.asImageBitmap(), Offset(o.x - bmp.width / 2f, o.y - bmp.height / 2f))
                pins.add(mem to o)
            }
            me?.let { loc ->
                val o = pt(loc.latitude, loc.longitude)
                val mine = circle?.members?.firstOrNull { it.id == myId }
                val color = OrbitColors.forId(myId)
                if (loc.hasAccuracy() && loc.accuracy > 15f) {
                    val r = metres(loc.latitude, loc.accuracy.toDouble())
                    drawCircle(color.copy(alpha = 36 / 255f), r, o)
                    drawCircle(color.copy(alpha = 90 / 255f), r, o, style = Stroke(2f))
                }
                val bmp = AvatarMarker.drawable(res, myId, mine?.displayName ?: myName, mine?.sosActive == true,
                    mine?.sharing is SharingState.Paused, mine = true).bitmap
                drawImage(bmp.asImageBitmap(), Offset(o.x - bmp.width / 2f, o.y - bmp.height / 2f))
                mine?.let { pins.add(it to o) }
            }
        }
    }
}

private object NoPlacePage : PlacePageActivationListener {
    override fun onPlacePageActivated(data: PlacePageData) { Framework.nativeDeactivatePopup() }
    override fun onPlacePageDeactivated() {}
    override fun onSwitchFullScreenMode() {}
}

private fun mb(bytes: Long) = if (bytes < 1_000_000) "under 1 MB" else "${(bytes + 500_000) / 1_000_000} MB"

/**
 * One card above the bottom sheet about map files: the world overview map
 * (needed once) and the map of the region on screen. Downloads go over Tor.
 */
@Composable
fun MapStatusCard(modifier: Modifier = Modifier) {
    val ready by MapEngine.ready.collectAsState()
    val error by MapEngine.error.collectAsState()
    val world by MapEngine.world.collectAsState()
    val region by MapEngine.region.collectAsState()
    data class Card(val title: String, val subtitle: String?, val action: String?, val progress: Float?, val onClick: (() -> Unit)?)
    val card: Card? = when {
        error != null -> Card("The map couldn't start", error, null, null, null)
        !ready -> null
        world is MapEngine.World.Needed -> Card("Download the world map", "${mb((world as MapEngine.World.Needed).bytes)}, once, over Tor. Then you pick the regions you want.", "Download", null) { MapEngine.downloadWorld() }
        world is MapEngine.World.Downloading -> (world as MapEngine.World.Downloading).let {
            val f = (it.done.toFloat() / it.total.coerceAtLeast(1)).coerceIn(0f, 1f)
            Card("Getting the world map over Tor", "${(f * 100).toInt()} % of ${mb(it.total)}", null, f, null)
        }
        world is MapEngine.World.Failed -> Card("The world map didn't download", (world as MapEngine.World.Failed).reason, "Try again", null) { MapEngine.downloadWorld() }
        world !is MapEngine.World.Ready -> null
        region != null -> region!!.let { r ->
            when (r.status) {
                app.organicmaps.sdk.downloader.CountryItem.STATUS_PROGRESS, app.organicmaps.sdk.downloader.CountryItem.STATUS_ENQUEUED,
                app.organicmaps.sdk.downloader.CountryItem.STATUS_APPLYING -> {
                    val f = (r.done.toFloat() / r.bytes.coerceAtLeast(1)).coerceIn(0f, 1f)
                    Card("Downloading ${r.name} over Tor", "${(f * 100).toInt()} % of ${mb(r.bytes)}", "Cancel", f) { MapEngine.cancelRegion(r.id) }
                }
                app.organicmaps.sdk.downloader.CountryItem.STATUS_FAILED ->
                    Card("${r.name} didn't download", "Check your connection and try again.", "Retry", null) { MapEngine.retryRegion(r.id) }
                else -> Card("Map of ${r.name}", "${mb(r.bytes)}. Streets and places stay on your phone, so the map works offline.", "Download", null) { MapEngine.downloadRegion(r.id) }
            }
        }
        else -> null
    }
    card ?: return
    val c = card
    androidx.compose.material3.Surface(
        shape = androidx.compose.foundation.shape.RoundedCornerShape(19.dp),
        color = Orbit.c.glass.copy(alpha = 0.96f), contentColor = Orbit.c.ink, shadowElevation = 8.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, Orbit.c.line),
        modifier = modifier,
    ) {
        androidx.compose.foundation.layout.Column(Modifier.padding(horizontal = 15.dp, vertical = 13.dp)) {
            androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                    androidx.compose.material3.Text(c.title, style = OrbitType.chip, color = Orbit.c.ink)
                    c.subtitle?.let { androidx.compose.material3.Text(it, style = OrbitType.caption, color = Orbit.c.ink2) }
                }
                if (c.action != null && c.onClick != null) {
                    androidx.compose.foundation.layout.Spacer(Modifier.width(10.dp))
                    androidx.compose.material3.TextButton(onClick = c.onClick) {
                        androidx.compose.material3.Text(c.action, color = Orbit.c.accentInk, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    }
                }
            }
            c.progress?.let {
                androidx.compose.foundation.layout.Spacer(Modifier.height(8.dp))
                androidx.compose.material3.LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth(), color = Orbit.c.accent, trackColor = Orbit.c.line)
            }
        }
    }
}
