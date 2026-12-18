import CoreLocation
import Network
import OrbitMapKit
import SwiftUI

/// The offline map engine (CoMaps, OpenStreetMap data): start-up, the world
/// overview map and region downloads. Map files only download through the
/// local proxy in the Rust core, i.e. over Tor; never directly.
@MainActor
final class MapEngine: ObservableObject {
    static let shared = MapEngine()

    enum World: Equatable { case checking, ready, needed(Int64), downloading(Int64, Int64), failed }

    @Published private(set) var started = false
    @Published private(set) var error: String?
    @Published private(set) var world: World = .checking
    /// The region under the middle of the map when it isn't on the phone yet.
    @Published private(set) var region: OMKRegion?
    /// The map has drawn at least once (simulator test report).
    nonisolated(unsafe) static var drawn = false

    private let net = NWPathMonitor()
    private var cheapNetwork = false

    func start(client: OrbitClient) {
        guard !started else { return }
        guard let res = Bundle.main.path(forResource: "CoMapsData", ofType: nil) else { error = "Map data is missing from the app"; return }
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("maps")
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        // With a local test relay there is no Tor proxy: port 0 downloads nothing.
        let port = (try? client.mapProxyPort()).map { Int32($0) } ?? 0
        guard OMKEngine.start(withResources: res, storage: dir.path, proxyPort: port) else { error = "The map couldn't start"; return }
        started = true
        net.pathUpdateHandler = { [weak self] p in
            let cheap = p.status == .satisfied && !p.isExpensive && !p.isConstrained
            Task { @MainActor in self?.cheapNetwork = cheap; if cheap, case .needed = self?.world { self?.downloadWorld() } }
        }
        net.start(queue: .global(qos: .utility))
        OMKEngine.setRegionHandler { [weak self] r in self?.region = r }
        checkWorld()
    }

    func checkWorld() {
        let left = OMKEngine.worldBytesToDownload()
        world = left == 0 ? .ready : left < 0 ? .failed : .needed(left)
        if cheapNetwork, case .needed = world { downloadWorld() }
    }

    func downloadWorld() {
        if case .downloading = world { return }
        world = .downloading(0, 1)
        OMKEngine.downloadWorld(progress: { [weak self] done, total in
            Task { @MainActor in self?.world = .downloading(done, total) }
        }, done: { [weak self] ok in
            Task { @MainActor in if ok { self?.world = .ready } else { self?.world = .failed } }
        })
    }

    func setDark(_ dark: Bool) { if started { OMKEngine.setDark(dark) } }
    func download(_ r: OMKRegion) { OMKEngine.downloadRegion(r.regionId) }
    func cancel(_ r: OMKRegion) { OMKEngine.cancelRegion(r.regionId) }
    func retry(_ r: OMKRegion) { OMKEngine.retryRegion(r.regionId) }
    func downloaded() -> [OMKRegion] { started ? OMKEngine.downloadedRegions() : [] }
    func delete(_ r: OMKRegion) { OMKEngine.deleteRegion(r.regionId) }
}

/// Keeps hold of the engine's view for the overlay, and ticks when it moves.
@MainActor
final class MapHandle: ObservableObject {
    weak var view: OMKMapView?
    @Published var tick = 0
    @Published var ready = false
    var handledFocus = 0
    var centered = false
}

/// The live map: the engine's map with Orbit's own layer drawn on top
/// (places, a trip, everyone's pins and your own position).
struct OrbitMapView: View {
    let client: OrbitClient
    let members: [Member]
    let places: [Place]
    let focus: Member?
    var focusTick = 0
    var trip: Trip? = nil
    var topInset: CGFloat = 60
    var bottomInset: CGFloat = 300

    @EnvironmentObject private var model: AppModel
    @StateObject private var handle = MapHandle()
    @ObservedObject private var engine = MapEngine.shared
    @Environment(\.colorScheme) private var scheme
    @State private var me: CLLocation?
    @State private var myId = ""

    var body: some View {
        ZStack {
            if engine.started {
                EngineMap(handle: handle).ignoresSafeArea()
                overlay.ignoresSafeArea().allowsHitTesting(false)
            } else {
                Rectangle().fill(OrbitStyle.screen2).ignoresSafeArea()
            }
        }
        .onAppear {
            myId = client.myId()
            engine.start(client: client)
            engine.setDark(scheme == .dark)
            if me == nil { me = model.location.lastLocation }
        }
        .onChange(of: scheme) { _, s in engine.setDark(s == .dark) }
        .onChange(of: handle.ready) { _, _ in engine.setDark(scheme == .dark); insets(); camera() }
        .onChange(of: focusTick) { _, _ in camera() }
        .onChange(of: trip?.startMs) { _, _ in camera() }
        .onChange(of: topInset) { _, _ in insets() }
        .onChange(of: bottomInset) { _, _ in insets() }
        .onReceive(NotificationCenter.default.publisher(for: .orbitMyLocation)) { n in
            guard let l = n.object as? CLLocation else { return }
            let first = me == nil
            me = l
            NotificationCenter.default.post(name: .orbitHasMyLocation, object: nil)
            LocationManager.diag["blue_dot"] = l.coordinate.latitude
            if first { camera() }
        }
        .onReceive(NotificationCenter.default.publisher(for: .orbitRecenter)) { _ in
            guard let v = handle.view, let c = me?.coordinate else { return }
            v.setCenterLatitude(c.latitude, longitude: c.longitude, zoom: 17, animated: true)
            handle.centered = true
        }
    }

    private func insets() { handle.view?.setTopInset(topInset, bottomInset: bottomInset) }

    /// Moves the map once for each event: a trip shown, a member tapped, or the first position.
    private func camera() {
        guard handle.ready, let v = handle.view else { return }
        if let t = trip, t.path.count >= 2 {
            let lats = t.path.map(\.lat), lons = t.path.map(\.lon)
            // Extra room at the bottom, where the card covers the map.
            let pad = (lats.max()! - lats.min()!) * 0.6 + 0.001
            v.showNorth(lats.max()! + pad * 0.3, south: lats.min()! - pad, east: lons.max()! + 0.001, west: lons.min()! - 0.001,
                        maxZoom: 17, animated: true)
            return
        }
        if focusTick != handle.handledFocus, let m = focus {
            handle.handledFocus = focusTick
            let f = members.first(where: { $0.id == m.id })?.lastFix ?? m.lastFix
            let own = m.id == myId ? me?.coordinate : nil
            if let c = own ?? f.map({ CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon) }) {
                v.setCenterLatitude(c.latitude, longitude: c.longitude, zoom: max(v.zoom(), 16), animated: true)
                handle.centered = true
            }
        } else if !handle.centered {
            let mine = members.first(where: { $0.id == myId })?.lastFix.map { CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon) }
            if let c = me?.coordinate ?? mine ?? members.compactMap(\.lastFix).first.map({ CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon) }) {
                v.setCenterLatitude(c.latitude, longitude: c.longitude, zoom: 16, animated: false)
                handle.centered = true
            }
        }
    }

    private var overlay: some View {
        let _ = handle.tick // redraw as the map moves
        let mine = members.first { $0.id == myId }
        let pins: [(Member, UIImage)] = members.compactMap { m in
            guard m.lastFix != nil, m.id != myId || me == nil else { return nil }
            var paused = false
            if case .paused = m.sharing { paused = true }
            return (m, OrbitStyle.pin(id: m.id, name: m.displayName, sos: m.sosActive, paused: paused, mine: m.id == myId))
        }
        var myPaused = false
        if let m = mine, case .paused = m.sharing { myPaused = true }
        let myPin = OrbitStyle.pin(id: myId, name: mine?.displayName ?? (UserDefaults.standard.string(forKey: "displayName") ?? "You"),
                                   sos: mine?.sosActive ?? false, paused: myPaused, mine: true)
        return Canvas { ctx, _ in
            guard let v = handle.view else { return }
            for p in places {
                let c = v.point(forLatitude: p.lat, longitude: p.lon)
                let r = CGFloat(p.radiusM) * v.pointsPerMeter(atLatitude: p.lat)
                let circle = Path(ellipseIn: CGRect(x: c.x - r, y: c.y - r, width: 2 * r, height: 2 * r))
                ctx.fill(circle, with: .color(OrbitStyle.accent.opacity(0.16)))
                ctx.stroke(circle, with: .color(OrbitStyle.accent.opacity(0.6)), lineWidth: 2)
            }
            if let t = trip, t.path.count >= 2 {
                var line = Path()
                for (i, f) in t.path.enumerated() {
                    let pt = v.point(forLatitude: f.lat, longitude: f.lon)
                    if i == 0 { line.move(to: pt) } else { line.addLine(to: pt) }
                }
                ctx.stroke(line, with: .color(OrbitStyle.indigo), style: StrokeStyle(lineWidth: 4, lineCap: .round, lineJoin: .round))
            }
            for (m, img) in pins {
                guard let f = m.lastFix else { continue }
                let c = v.point(forLatitude: f.lat, longitude: f.lon)
                ctx.draw(Image(uiImage: img), at: c)
            }
            if let l = me {
                let c = v.point(forLatitude: l.coordinate.latitude, longitude: l.coordinate.longitude)
                let r = CGFloat(max(l.horizontalAccuracy, 0)) * v.pointsPerMeter(atLatitude: l.coordinate.latitude)
                if r > 24 {
                    let circle = Path(ellipseIn: CGRect(x: c.x - r, y: c.y - r, width: 2 * r, height: 2 * r))
                    ctx.fill(circle, with: .color(OrbitStyle.accent.opacity(0.12)))
                }
                ctx.draw(Image(uiImage: myPin), at: c)
            }
        }
    }
}

/// The engine's own map view in SwiftUI.
private struct EngineMap: UIViewRepresentable {
    let handle: MapHandle

    func makeUIView(context: Context) -> OMKMapView {
        let v = OMKMapView(frame: .zero)
        handle.view = v
        v.onViewportChanged = { [weak handle] in handle?.tick &+= 1 }
        v.onReady = { [weak handle] in MapEngine.drawn = true; handle?.ready = true }
        return v
    }

    func updateUIView(_ v: OMKMapView, context: Context) {}
}

/// What the map needs: the world map, the region you're looking at, or why it can't start.
struct MapStatusCard: View {
    @ObservedObject private var engine = MapEngine.shared

    var body: some View {
        if let e = engine.error {
            card(e, detail: nil)
        } else if engine.started {
            switch engine.world {
            case .needed(let b):
                card("Download the world map", detail: "\(mb(b)) over Tor, once. Then the map works offline.", action: "Download") { engine.downloadWorld() }
            case .downloading(let d, let t):
                card("Downloading the world map", detail: "\(mb(d)) of \(mb(t)) over Tor", progress: t > 0 ? Double(d) / Double(t) : nil)
            case .failed:
                card("The world map didn't download", detail: "Check your connection.", action: "Try again") { engine.downloadWorld() }
            case .checking:
                EmptyView()
            case .ready:
                if let r = engine.region { regionCard(r) }
            }
        }
    }

    @ViewBuilder private func regionCard(_ r: OMKRegion) -> some View {
        switch r.status {
        case .downloading:
            card("Downloading \(r.name)", detail: "\(mb(r.downloaded)) of \(mb(r.bytes)) over Tor",
                 progress: r.bytes > 0 ? Double(r.downloaded) / Double(r.bytes) : nil, action: "Cancel") { engine.cancel(r) }
        case .failed:
            card("\(r.name) didn't download", detail: "Check your connection.", action: "Try again") { engine.retry(r) }
        case .notDownloaded:
            card("Map of \(r.name)", detail: "\(mb(r.bytes)) · streets and places, offline", action: "Download") { engine.download(r) }
        default:
            EmptyView()
        }
    }

    private func card(_ title: String, detail: String?, progress: Double? = nil, action: String? = nil, run: (() -> Void)? = nil) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 12) {
                Image(systemName: "map.fill").font(.system(size: 15, weight: .semibold)).foregroundStyle(.white)
                    .frame(width: 34, height: 34).background(RoundedRectangle(cornerRadius: 10).fill(OrbitStyle.accent))
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(.orbitChip).foregroundStyle(OrbitStyle.ink)
                    if let detail { Text(detail).font(.orbitCaption).foregroundStyle(OrbitStyle.ink2) }
                }
                Spacer(minLength: 8)
                if let action, let run {
                    Button(action, action: run).font(.orbitChip).foregroundStyle(OrbitStyle.accentInk)
                }
            }
            if let progress { ProgressView(value: progress).tint(OrbitStyle.accent) }
        }
        .padding(.horizontal, 14).padding(.vertical, 12)
        .background(RoundedRectangle(cornerRadius: 19).fill(.ultraThinMaterial))
        .background(RoundedRectangle(cornerRadius: 19).fill(OrbitStyle.glass))
        .overlay(RoundedRectangle(cornerRadius: 19).stroke(OrbitStyle.line, lineWidth: 1))
        .shadow(color: .black.opacity(0.15), radius: 16, y: 8)
        .padding(.horizontal, 16)
    }
}

/// Settings → Offline maps: the region maps on this phone, each with Delete.
struct OfflineMapsSection: View {
    @State private var regions: [OMKRegion] = []

    var body: some View {
        SectionHeader(text: "Offline maps")
        OrbitGroup {
            if regions.isEmpty {
                GroupRow(title: "No region maps yet", subtitle: "Open the map anywhere and tap Download", icon: "map")
            }
            ForEach(Array(regions.enumerated()), id: \.element.regionId) { i, r in
                GroupRow(title: r.name, subtitle: mb(r.bytes), icon: "map", divider: i > 0, action: "Delete", onTap: {
                    MapEngine.shared.delete(r)
                    regions = MapEngine.shared.downloaded()
                })
            }
        }
        Text("Map data © OpenStreetMap contributors. Map engine: CoMaps.").font(.orbitCaption).foregroundStyle(OrbitStyle.ink3)
            .padding(.horizontal, 4).padding(.top, 6)
            .onAppear { regions = MapEngine.shared.downloaded() }
    }
}

private func mb(_ b: Int64) -> String {
    b >= 1_000_000_000 ? String(format: "%.1f GB", Double(b) / 1e9) : "\(max(1, (b + 500_000) / 1_000_000)) MB"
}

extension Notification.Name {
    static let orbitRecenter = Notification.Name("orbitRecenter")
    static let orbitHasMyLocation = Notification.Name("orbitHasMyLocation")
    static let orbitCIPage = Notification.Name("orbitCIPage")
}
