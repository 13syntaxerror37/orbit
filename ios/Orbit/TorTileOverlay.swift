import MapKit

/// OpenStreetMap tiles loaded through the Rust core, i.e. through Tor via your
/// relay, with an on-disk cache. No tile server sees your IP or map area.
final class TorTileOverlay: MKTileOverlay {
    private let client: OrbitClient

    init(client: OrbitClient) {
        self.client = client
        super.init(urlTemplate: nil)
        canReplaceMapContent = true
        maximumZ = 19
    }

    override func loadTile(at path: MKTileOverlayPath, result: @escaping (Data?, Error?) -> Void) {
        let c = client
        Task.detached(priority: .utility) {
            do {
                result(try c.fetchMapTile(z: UInt8(path.z), x: UInt32(path.x), y: UInt32(path.y)), nil)
            } catch {
                result(nil, error)
            }
        }
    }
}
