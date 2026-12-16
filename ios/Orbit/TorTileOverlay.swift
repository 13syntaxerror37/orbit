import MapKit
import UIKit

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
        // The core batches tiles requested together into a few pipelined
        // requests on kept-open Tor streams; cached tiles come from disk.
        TorTileOverlay.queue.async {
            do {
                let data = try c.fetchMapTile(z: UInt8(path.z), x: UInt32(path.x), y: UInt32(path.y))
                TorTileOverlay.loaded += 1
                result(data, nil)
            } catch {
                // No signal or a slow relay: show the cached tile from a lower
                // zoom, enlarged, rather than an empty square.
                if let d = TorTileOverlay.standIn(c, path) { result(d, nil) } else { result(nil, error) }
            }
        }
    }

    private static func standIn(_ c: OrbitClient, _ p: MKTileOverlayPath) -> Data? {
        guard p.z > 0 else { return nil }
        for up in 1...min(5, p.z) {
            guard let bytes = c.cachedMapTile(z: UInt8(p.z - up), x: UInt32(p.x >> up), y: UInt32(p.y >> up)),
                  let parent = UIImage(data: bytes)?.cgImage else { continue }
            let part = parent.width >> up
            guard part >= 8 else { return nil }
            let mask = (1 << up) - 1
            guard let crop = parent.cropping(to: CGRect(x: (p.x & mask) * part, y: (p.y & mask) * part, width: part, height: part)) else { continue }
            let size = CGSize(width: 256, height: 256)
            let img = UIGraphicsImageRenderer(size: size).image { _ in UIImage(cgImage: crop).draw(in: CGRect(origin: .zero, size: size)) }
            return img.pngData()
        }
        return nil
    }
}
