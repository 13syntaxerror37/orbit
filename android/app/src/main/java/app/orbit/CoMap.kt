package app.orbit

import app.organicmaps.sdk.util.ConnectionState
import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import app.organicmaps.sdk.DownloadResourcesLegacyActivity
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.MapAppearance
import app.organicmaps.sdk.OrganicMaps
import app.organicmaps.sdk.downloader.CountryItem
import app.organicmaps.sdk.downloader.MapManager
import app.organicmaps.sdk.location.BaseLocationProvider
import app.organicmaps.sdk.location.LocationProviderFactory
import kotlinx.coroutines.flow.MutableStateFlow
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI

/**
 * The offline map engine: CoMaps (an Organic Maps fork, OpenStreetMap data).
 * The map is drawn on the phone from downloaded map files, so looking around
 * sends nothing anywhere. The only network use is downloading those files,
 * and that goes through Orbit's Tor client (see [routeOverTor]).
 *
 * Started the first time the map is shown, never from the background
 * location service, so it costs nothing while Orbit isn't open.
 */
object MapEngine {
    private const val TAG = "OrbitMap"

    /** The framework is up and the map can be created. */
    val ready = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)

    sealed interface World {
        /** Not checked yet. */
        data object Checking : World
        /** The world overview map is on the phone. */
        data object Ready : World
        /** Not downloaded; on mobile data it waits for a tap. */
        data class Needed(val bytes: Long) : World
        data class Downloading(val done: Long, val total: Long) : World
        data class Failed(val reason: String) : World
    }
    val world = MutableStateFlow<World>(World.Checking)

    private var om: OrganicMaps? = null

    fun get(): OrganicMaps? = om

    fun init(ctx: Context) {
        if (om != null) return
        val app = ctx.applicationContext
        routeOverTor()
        try {
            // The engine asks this about the network before each download.
            ConnectionState.INSTANCE.initialize(app)
            val o = OrganicMaps(
                app, "orbit", app.packageName, BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME,
                "${app.packageName}.maps", NoGps,
            )
            om = o
            o.init {
                // Flat map only: no 3D buildings or tilted view (less GPU work, and the overlay stays exact).
                Framework.nativeSet3dMode(false, false)
                ready.value = true
                checkWorld(app)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "map engine failed to start", t)
            error.value = t.message ?: t.toString()
        }
    }

    /**
     * Every HTTP(S) request the map engine makes (map list, map files) goes to
     * a proxy on 127.0.0.1 that Orbit's Rust core runs. It opens each
     * connection through Tor; the Tor exit looks the name up, so not even DNS
     * leaves the phone outside Tor. If the proxy can't start, requests go to
     * a closed port and fail: they never fall back to a direct connection.
     * (Orbit's own networking is in Rust and doesn't use Java's proxy setting.)
     */
    private fun routeOverTor() {
        val port = runCatching { OrbitApp.instance.client.mapProxyPort().toInt() }
            .onFailure { Log.w(TAG, "no Tor proxy for maps: $it") }
            .getOrDefault(1)
        val proxy = listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port)))
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI?): List<Proxy> = proxy
            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: java.io.IOException?) {}
        })
    }

    private fun unmetered(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        return !cm.isActiveNetworkMetered
    }

    fun checkWorld(ctx: Context) {
        val bytes = DownloadResourcesLegacyActivity.nativeGetBytesToDownload()
        when {
            bytes == 0 -> world.value = World.Ready
            bytes > 0 -> {
                world.value = World.Needed(bytes.toLong())
                // 60 MB, the same for everyone: fetch it by itself on Wi-Fi.
                if (unmetered(ctx)) downloadWorld()
            }
            else -> world.value = World.Failed(reason(bytes))
        }
    }

    fun downloadWorld() {
        val total = (world.value as? World.Needed)?.bytes
            ?: DownloadResourcesLegacyActivity.nativeGetBytesToDownload().toLong().coerceAtLeast(1)
        world.value = World.Downloading(0, total)
        val listener = object : DownloadResourcesLegacyActivity.Listener {
            override fun onProgress(bytesDownloaded: Int) {
                world.value = World.Downloading(bytesDownloaded.toLong(), total)
            }

            override fun onFinish(errorCode: Int) {
                if (errorCode == DownloadResourcesLegacyActivity.ERR_DOWNLOAD_SUCCESS) {
                    if (DownloadResourcesLegacyActivity.nativeStartNextFileDownload(this) == DownloadResourcesLegacyActivity.ERR_NO_MORE_FILES) worldDone()
                } else {
                    world.value = World.Failed(reason(errorCode))
                }
            }
        }
        if (DownloadResourcesLegacyActivity.nativeStartNextFileDownload(listener) == DownloadResourcesLegacyActivity.ERR_NO_MORE_FILES) worldDone()
    }

    private fun worldDone() {
        // Register the new files with the engine, as the CoMaps app does.
        Framework.nativeReloadWorldMaps()
        world.value = World.Ready
    }

    private fun reason(code: Int) = when (code) {
        DownloadResourcesLegacyActivity.ERR_NOT_ENOUGH_FREE_SPACE -> "Not enough free space on the phone."
        DownloadResourcesLegacyActivity.ERR_STORAGE_DISCONNECTED -> "The phone's storage isn't available."
        DownloadResourcesLegacyActivity.ERR_DISK_ERROR -> "Couldn't save the map file."
        else -> "Couldn't reach the map server over Tor."
    }

    /** Light or dark map, following Orbit's own appearance. */
    fun setDark(dark: Boolean) {
        if (!ready.value) return
        val want = if (dark) MapAppearance.Dark else MapAppearance.Light
        if (MapAppearance.get() != want) MapAppearance.set(want)
    }

    // ------------------------------------------------------------ regions

    /** A region map (country or part of one) the screen is over. */
    data class Region(val id: String, val name: String, val bytes: Long, val status: Int, val done: Long = 0)
    /** The region under the middle of the screen when its map isn't on the phone, or null. */
    val region = MutableStateFlow<Region?>(null)
    private var regionSlot = -1
    private var countryListening = false

    fun startRegionWatch() {
        if (!ready.value || countryListening) return
        countryListening = true
        MapManager.nativeSubscribeOnCountryChanged { id -> showRegion(id) }
        if (regionSlot < 0) regionSlot = MapManager.nativeSubscribe(object : MapManager.StorageCallback {
            override fun onStatusChanged(data: MutableList<MapManager.StorageCallbackData>) {
                val r = region.value ?: return
                if (data.any { it.countryId == r.id }) showRegion(r.id)
            }

            override fun onProgress(countryId: String, localSize: Long, remoteSize: Long) {
                val r = region.value ?: return
                if (countryId == r.id) region.value = r.copy(status = CountryItem.STATUS_PROGRESS, done = localSize, bytes = remoteSize.coerceAtLeast(r.bytes))
            }
        })
    }

    fun stopRegionWatch() {
        if (!countryListening) return
        countryListening = false
        MapManager.nativeUnsubscribeOnCountryChanged()
    }

    private fun showRegion(id: String?) {
        if (id.isNullOrEmpty()) { region.value = null; return }
        val item = CountryItem.fill(id)
        region.value = when (item.status) {
            CountryItem.STATUS_DONE, CountryItem.STATUS_UPDATABLE -> null
            else -> Region(id, item.name, item.totalSize, item.status, item.downloadedBytes)
        }
    }

    fun downloadRegion(id: String) {
        // Tapping Download is the consent; don't ask again about mobile data.
        if (!MapManager.nativeIsDownloadOn3gEnabled()) MapManager.nativeEnableDownloadOn3g()
        MapManager.startDownload(id)
        showRegion(id)
    }

    fun retryRegion(id: String) {
        MapManager.retryDownload(id)
        showRegion(id)
    }

    fun cancelRegion(id: String) {
        MapManager.nativeCancel(id)
        showRegion(id)
    }

    /** Region maps on the phone, for Settings. */
    fun downloaded(): List<CountryItem> {
        if (!ready.value) return emptyList()
        // Walk down to the downloaded leaves: a country with one region on the
        // phone is listed as a "partly" downloaded group.
        val leaves = ArrayList<CountryItem>()
        val todo = ArrayDeque<String?>().apply { add(null) }
        while (todo.isNotEmpty()) {
            val root = todo.removeFirst()
            val out = ArrayList<CountryItem>()
            MapManager.nativeListItems(root, 0.0, 0.0, false, true, out)
            for (it in out) {
                if (it.id == root) continue
                if (it.isExpandable) todo.add(it.id)
                else if (it.status == CountryItem.STATUS_DONE || it.status == CountryItem.STATUS_UPDATABLE) leaves.add(it)
            }
        }
        return leaves.sortedBy { it.name }
    }

    fun delete(id: String) = MapManager.nativeDelete(id)

    /** The engine's own location is never used: Orbit feeds the map nothing and draws "you" itself. */
    private object NoGps : LocationProviderFactory {
        override fun isGoogleLocationAvailable(context: Context) = false
        override fun getProvider(context: Context, listener: BaseLocationProvider.Listener): BaseLocationProvider =
            object : BaseLocationProvider(listener) {
                override fun start(interval: Long) {}
                override fun stop() {}
            }
    }
}
