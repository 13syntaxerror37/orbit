package app.orbit

import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import org.osmdroid.tileprovider.modules.MapTileModuleProviderBase
import org.osmdroid.tileprovider.tilesource.ITileSource
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.MapTileIndex

/**
 * Loads map tiles through the Rust core, i.e. through Tor via your relay, with
 * an on-disk cache. A tile server never sees your IP or which area you view.
 */
// 8 tiles in flight at once: each one waits on a Tor round trip, so loading
// them in parallel is what makes the map fill quickly.
class TorTileProvider : MapTileModuleProviderBase(8, 64) {
    override fun getTileLoader(): TileLoader = object : TileLoader() {
        override fun loadTile(index: Long): Drawable? = runCatching<Drawable> {
            val bytes = OrbitApp.instance.client.fetchMapTile(
                MapTileIndex.getZoom(index).toUByte(),
                MapTileIndex.getX(index).toUInt(),
                MapTileIndex.getY(index).toUInt(),
            )
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("relay sent something that isn't an image")
            BitmapDrawable(OrbitApp.instance.resources, bmp)
        }.onSuccess { loaded++ }.onFailure { failed++; lastError = it.message; android.util.Log.w("OrbitTiles", "tile $index failed: ${it.message}") }.getOrNull()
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

        /** Only used for tile size/zoom metadata; no URL is ever contacted. */
        val SOURCE = XYTileSource("OrbitTor", 0, 19, 256, ".png", arrayOf())
    }
}
