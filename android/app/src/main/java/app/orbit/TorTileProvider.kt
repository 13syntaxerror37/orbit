package app.orbit

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.graphics.drawable.Drawable
import org.osmdroid.tileprovider.ExpirableBitmapDrawable
import org.osmdroid.tileprovider.modules.MapTileModuleProviderBase
import org.osmdroid.tileprovider.tilesource.ITileSource
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.MapTileIndex
import java.util.concurrent.ConcurrentHashMap

/**
 * Loads map tiles through the Rust core, i.e. through Tor via your relay, with
 * an on-disk cache. A tile server never sees your IP or which area you view.
 *
 * Speed: tiles on the phone load straight from disk. The rest go to the core
 * together (it batches the requests from these 16 threads into a few
 * pipelined requests on kept-open Tor streams). If a tile can't be loaded, for
 * example with no signal, the map shows the nearest cached tile from a lower
 * zoom, enlarged, instead of a grey square, and tries again a little later.
 */
class TorTileProvider : MapTileModuleProviderBase(16, 96) {
    override fun getTileLoader(): TileLoader = object : TileLoader() {
        override fun loadTile(index: Long): Drawable? {
            val z = MapTileIndex.getZoom(index)
            val x = MapTileIndex.getX(index)
            val y = MapTileIndex.getY(index)
            val client = OrbitApp.instance.client
            val res = OrbitApp.instance.resources
            client.cachedMapTile(z.toUByte(), x.toUInt(), y.toUInt())?.let { b ->
                BitmapFactory.decodeByteArray(b, 0, b.size)?.let { loaded++; return ExpirableBitmapDrawable(it) }
            }
            // Failed a moment ago: show the stand-in without asking the network again.
            val lastFail = failedAt[index]
            if (lastFail != null && System.currentTimeMillis() - lastFail < RETRY_MS) return standIn(z, x, y)
            return runCatching {
                val bytes = client.fetchMapTile(z.toUByte(), x.toUInt(), y.toUInt())
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("relay sent something that isn't an image")
                ExpirableBitmapDrawable(bmp)
            }.onSuccess { loaded++; failedAt.remove(index) }
                .onFailure {
                    failed++; lastError = it.message
                    failedAt[index] = System.currentTimeMillis()
                    if (failedAt.size > 2000) failedAt.clear()
                    android.util.Log.w("OrbitTiles", "tile $z/$x/$y failed: ${it.message}")
                }
                .getOrElse { standIn(z, x, y) }
        }

        /** The cached tile from up to 5 zoom levels up, cropped and enlarged; marked expired so the map asks again later. */
        private fun standIn(z: Int, x: Int, y: Int): Drawable? {
            val client = OrbitApp.instance.client
            for (up in 1..minOf(5, z)) {
                val pz = z - up
                val bytes = client.cachedMapTile(pz.toUByte(), (x shr up).toUInt(), (y shr up).toUInt()) ?: continue
                val parent = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: continue
                val part = parent.width shr up
                if (part < 8) return null
                val sx = (x and ((1 shl up) - 1)) * part
                val sy = (y and ((1 shl up) - 1)) * part
                val out = Bitmap.createBitmap(parent.width, parent.height, Bitmap.Config.RGB_565)
                android.graphics.Canvas(out).drawBitmap(parent, Rect(sx, sy, sx + part, sy + part), Rect(0, 0, out.width, out.height),
                    android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
                return ExpirableBitmapDrawable(out).also { ExpirableBitmapDrawable.setState(it, ExpirableBitmapDrawable.EXPIRED) }
            }
            return null
        }
    }

    override fun getUsesDataConnection() = true
    override fun getMinimumZoomLevel() = 0
    override fun getMaximumZoomLevel() = 19
    override fun getName() = "Orbit Tor tiles"
    override fun getThreadGroupName() = "orbit-tiles"
    override fun setTileSource(tileSource: ITileSource?) {}

    companion object {
        /** Counters the map screen reads to explain a blank map. */
        @Volatile var loaded = 0
        @Volatile var failed = 0
        @Volatile var lastError: String? = null
        private const val RETRY_MS = 20_000L
        private val failedAt = ConcurrentHashMap<Long, Long>()

        /** Only used for tile size/zoom metadata; no URL is ever contacted. */
        val SOURCE = XYTileSource("OrbitTor", 0, 19, 256, ".png", arrayOf())
    }
}
