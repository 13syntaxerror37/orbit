package app.orbit

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.osmdroid.tileprovider.ExpirableBitmapDrawable
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.MapView
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan
import kotlin.math.cos
import kotlin.math.PI

/**
 * Map speed test, for test builds only (needs the adb-only test-mode file):
 *   adb shell am start -n app.orbit/.MainActivity -f 0x20000000 --ez orbit_map_bench true
 * Zooms and pans the map like a person would and times how long until every
 * tile on screen is sharp. Results go to logcat (tag OrbitBench) and on screen.
 */
object MapBench {
    @Volatile var map: MapView? = null
    val result = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    @Volatile private var running = false

    private data class Step(val name: String, val zoom: Double, val dx: Double = 0.0, val dy: Double = 0.0)

    private val steps = listOf(
        Step("open z15", 15.0),
        Step("zoom in z16", 16.0),
        Step("zoom in z17", 17.0),
        Step("zoom out z15", 15.0),
        Step("zoom out z13", 13.0),
        Step("zoom out z11", 11.0),
        Step("zoom in z15", 15.0),
        Step("pan east", 15.0, dx = 1.0),
        Step("pan north", 15.0, dy = -1.0),
        Step("pan west", 15.0, dx = -1.0),
        Step("pan south", 15.0, dy = 1.0),
        Step("zoom in z16 new spot", 16.0, dx = 0.6, dy = 0.4),
        Step("zoom out z14", 14.0),
    )

    /** [coldStartNs]: when the app was launched, to time the first screen from a cold start. */
    suspend fun run(coldStartNs: Long? = null) {
        if (running || !Emergency.testMode) return
        running = true
        try {
            var m = map
            while (m == null) { delay(50); m = map }
            if (coldStartNs != null) {
                var ok = false
                while (!ok && System.nanoTime() - coldStartNs < 60_000_000_000L) {
                    delay(100)
                    ok = withContext(Dispatchers.Main) { m.width > 0 && allSharp(m) }
                }
                val ms = (System.nanoTime() - coldStartNs) / 1_000_000
                Log.i("OrbitBench", "STEP cold start to sharp map: ${if (ok) "$ms ms" else "not done after 60 s"}")
                Log.i("OrbitBench", "  net: " + runCatching { OrbitApp.instance.client.tileStats() }.getOrDefault("?"))
                delay(2000)
            }
            val start = withContext(Dispatchers.Main) { m.mapCenter.let { GeoPoint(it.latitude, it.longitude) } }
            var center = start
            val times = mutableListOf<Long>()
            val lines = mutableListOf<String>()
            Log.i("OrbitBench", "START at ${start.latitude},${start.longitude}")
            Log.i("OrbitBench", "  before: " + runCatching { OrbitApp.instance.client.tileStats() }.getOrDefault("?"))
            for (s in steps) {
                val w = withContext(Dispatchers.Main) { m.width.toDouble() }
                val h = withContext(Dispatchers.Main) { m.height.toDouble() }
                // Pan by whole screens at this zoom.
                if (s.dx != 0.0 || s.dy != 0.0) {
                    val degPerPx = 360.0 / (256.0 * Math.pow(2.0, s.zoom)) / m.resources.displayMetrics.density.coerceAtLeast(1f)
                    center = GeoPoint(center.latitude - s.dy * h * degPerPx * cos(center.latitude * PI / 180), center.longitude + s.dx * w * degPerPx)
                }
                val t0 = System.nanoTime()
                withContext(Dispatchers.Main) { m.controller.setZoom(s.zoom); m.controller.setCenter(center); m.invalidate() }
                var done = false
                while (!done && System.nanoTime() - t0 < 30_000_000_000L) {
                    delay(100)
                    done = withContext(Dispatchers.Main) { allSharp(m) }
                }
                val ms = (System.nanoTime() - t0) / 1_000_000
                times += ms
                val line = "${s.name}: ${if (done) "$ms ms" else "not done after 30 s"}"
                lines += line
                Log.i("OrbitBench", "STEP $line")
                Log.i("OrbitBench", "  net: " + runCatching { OrbitApp.instance.client.tileStats() }.getOrDefault("?"))
                delay(2000) // a person looks at the map before moving again
            }
            val sorted = times.sorted()
            val summary = "median ${sorted[sorted.size / 2]} ms, worst ${sorted.last()} ms, " +
                "${times.count { it <= 2000 }}/${times.size} steps under 2 s"
            Log.i("OrbitBench", "DONE $summary")
            result.value = "Map speed test\n" + lines.joinToString("\n") + "\n" + summary
        } finally {
            running = false
        }
    }

    /** True when every tile on screen is in memory and not a blurry stand-in. */
    private fun allSharp(m: MapView): Boolean {
        val z = m.zoomLevelDouble.toInt()
        val bb = m.boundingBox
        val n = 1 shl z
        fun tx(lon: Double) = floor((lon + 180) / 360 * n).toInt().coerceIn(0, n - 1)
        fun ty(lat: Double): Int {
            val r = lat * PI / 180
            return floor((1 - ln(tan(r) + 1 / cos(r)) / PI) / 2 * n).toInt().coerceIn(0, n - 1)
        }
        val cache = m.tileProvider.tileCache
        for (x in tx(bb.lonWest)..tx(bb.lonEast)) for (y in ty(bb.latNorth)..ty(bb.latSouth)) {
            val d = cache.getMapTile(MapTileIndex.getTileIndex(z, x, y)) ?: return false
            // Not a blurry stand-in or a tile osmdroid scaled from another zoom.
            if (ExpirableBitmapDrawable.getState(d) != ExpirableBitmapDrawable.UP_TO_DATE) return false
        }
        return true
    }
}
