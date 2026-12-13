import MapKit

/// OpenStreetMap tiles loaded through the Rust core, i.e. through Tor via your
/// relay, with an on-disk cache. No tile server sees your IP or map area.
final class TorTileOverlay: MKTileOverlay {
    private let client: OrbitClient
    /// Tiles drawn so far (the simulator test checks the map really loads).
    static var loaded = 0
    private static let queue = DispatchQueue(label: "orbit-tiles", qos: .userInitiated, attributes: .concurrent)

    init(client: OrbitClient) {
        self.client = client
        super.init(urlTemplate: nil)
        canReplaceMapContent = true
        maximumZ = 19
    }

    override func loadTile(at path: MKTileOverlayPath, result: @escaping (Data?, Error?) -> Void) {
        let c = client
        // A plain GCD thread per tile: fetches block on Tor, and several in
        // parallel fill the screen much faster than one at a time.
        TorTileOverlay.queue.async {
            do {
                let data = try c.fetchMapTile(z: UInt8(path.z), x: UInt32(path.x), y: UInt32(path.y))
                TorTileOverlay.loaded += 1
                result(data, nil)
            } catch {
                result(nil, error)
            }
        }
    }
}
