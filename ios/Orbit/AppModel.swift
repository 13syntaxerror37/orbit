import BackgroundTasks
import Foundation
import Network
import UserNotifications
import AudioToolbox
import SwiftUI

/// Bridges the Rust core (OrbitClient) to SwiftUI. All core calls run off the
/// main thread.
@MainActor
final class AppModel: ObservableObject {
    static let shared = AppModel()

    @Published var circles: [CircleSummary] = []
    @Published var sharing: SharingState = .sharing
    @Published var sosActive = false
    @Published var error: String?
    /// This phone's open crash alert (drives the full-screen "Are you OK?").
    @Published var crashIncident: CrashIncident?

    let client: OrbitClient
    lazy var location = LocationManager(model: self)
    lazy var crash = CrashSensor(model: self)

    private init() {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("orbit")
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        // Exclude from iCloud/iTunes backups.
        var rv = URLResourceValues(); rv.isExcludedFromBackup = true
        var d = dir; try? d.setResourceValues(rv)
        let relay = AppModel.relay
        let name = UserDefaults.standard.string(forKey: "displayName") ?? "Me"
        client = try! OrbitClient.open(dataDir: dir.path, storageKey: KeychainKey.get(), displayName: name, relay: relay)
        refresh()
        watchConnectivity()
        // While on screen, check for friends' updates every 15 s so the map is live.
        Timer.scheduledTimer(withTimeInterval: 15, repeats: true) { [weak self] _ in
            Task { @MainActor in
                guard let self, self.isForeground else { return }
                Task.detached { await self.sync() }
            }
        }
        Task { @MainActor in CIHarness.start(self) }
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .criticalAlert]) { _, _ in }
    }

    private let pathMonitor = NWPathMonitor()
    nonisolated(unsafe) static var online = true

    /// Store-and-send: alerts queued with no signal go out as soon as iOS
    /// reports a working connection again (event-driven, no polling).
    private func watchConnectivity() {
        let c = client
        // A flaky connection can come and go many times a minute: wait until
        // it has held for 5 s, and try at most once a minute.
        let q = DispatchQueue(label: "orbit.net")
        var pending: DispatchWorkItem?
        var lastTry = Date.distantPast
        pathMonitor.pathUpdateHandler = { [weak self] path in
            pending?.cancel()
            AppModel.online = path.status == .satisfied
            guard path.status == .satisfied else { return }
            let item = DispatchWorkItem {
                lastTry = Date()
                guard c.pendingOutgoing() > 0 else { return }
                Task.detached { await self?.sync() }
            }
            pending = item
            q.asyncAfter(deadline: .now() + max(5, 60 - Date().timeIntervalSince(lastTry)), execute: item)
        }
        pathMonitor.start(queue: q)
    }

    /// Relay from setup (or a `-relay` launch argument), else the build default.
    nonisolated static var relay: String {
        UserDefaults.standard.string(forKey: "relay")
            ?? Bundle.main.object(forInfoDictionaryKey: "OrbitRelay") as? String ?? ""
    }

    nonisolated static var isConfigured: Bool {
        UserDefaults.standard.string(forKey: "displayName") != nil && !relay.contains("REPLACE_WITH")
    }

    var myId: String { client.myId() }
    nonisolated static func nowMs() -> UInt64 { UInt64(Date().timeIntervalSince1970 * 1000) }

    func refresh() {
        circles = client.circles()
        sharing = client.sharingState()
        sosActive = client.sosActive()
    }

    /// Run a core call in the background, then refresh and optionally sync.
    func run(sync doSync: Bool = true, _ f: @escaping @Sendable (OrbitClient) throws -> Void) {
        let c = client
        Task.detached {
            do {
                try f(c)
                if doSync { await self.sync() } else { await MainActor.run { self.refresh() } }
            } catch {
                await MainActor.run { self.error = "\(error)" }
            }
        }
    }

    /// The current button confirmation shown at the top of the map.
    @Published var notice: String?
    /// Who is ringing this phone right now (shown with a Dismiss button), or nil.
    @Published var ringingFrom: String?

    /// Dismiss: stop the ring sound and remove its notifications.
    func dismissRing() {
        ringingFrom = nil
        let c = UNUserNotificationCenter.current()
        c.getDeliveredNotifications { list in
            c.removeDeliveredNotifications(withIdentifiers: list.map(\.request.identifier).filter { $0.hasPrefix("ring/") })
        }
    }

    func showNotice(_ text: String) {
        withAnimation { notice = text }
        DispatchQueue.main.asyncAfter(deadline: .now() + 4) { [weak self] in
            if self?.notice == text { withAnimation { self?.notice = nil } }
        }
    }

    /// For Ring and Live: queue the request (or say how long to wait when the
    /// button was pressed again too soon), send it, and say whether it went out.
    func send(asking: String, sent: String, queued: String, wait: @escaping @Sendable (UInt32) -> String,
              _ f: @escaping @Sendable (OrbitClient) throws -> UInt32) {
        let c = client
        Task.detached {
            do {
                let w = try f(c)
                if w > 0 { await MainActor.run { self.showNotice(wait(w)) }; return }
                await MainActor.run { self.showNotice(asking) }
                let ok = (try? c.sync(nowMs: AppModel.nowMs())) != nil
                await MainActor.run { self.refresh(); self.showNotice(ok ? sent : queued) }
            } catch {
                await MainActor.run { self.error = "\(error)" }
            }
        }
    }

    nonisolated func sync() async {
        let c = self.client
        do {
            let events = try c.sync(nowMs: AppModel.nowMs())
            await MainActor.run {
                self.refresh()
                events.forEach(self.notify)
            }
        } catch {
            await MainActor.run { self.error = "\(error)" }
        }
    }

    private(set) var isForeground = true

    func setForeground(_ active: Bool) {
        isForeground = active
        let c = client
        Task.detached { c.setNetworkActive(active: active) }
        location.foreground = active
        if active {
            crash.refresh()
            if AppModel.online { Task.detached { await self.sync() } }
            // Only while Orbit is open: load the map around you ahead of time
            // (skipped when already cached, so repeat opens cost nothing).
            DispatchQueue.global(qos: .utility).async {
                let weekAgo = AppModel.nowMs() - 7 * 86_400_000
                if let f = c.myHistory(sinceMs: weekAgo, simplifyM: 0).last { c.prefetchTiles(lat: f.lat, lon: f.lon, zoom: 16) }
            }
        }
    }

    func scheduleBackgroundSync() {
        let req = BGAppRefreshTaskRequest(identifier: "app.orbit.sync")
        req.earliestBeginDate = Date(timeIntervalSinceNow: 15 * 60)
        try? BGTaskScheduler.shared.submit(req)
    }

    func join(invite: String) { run { _ = try $0.joinCircle(invite: invite, nowMs: AppModel.nowMs()) } }

    private func name(_ circleId: String, _ memberId: String) -> String {
        circles.first { $0.id == circleId }?.members.first { $0.id == memberId }?.displayName ?? "Someone"
    }

    private func notify(_ e: CircleEvent) {
        var title = "", body = "", critical = false
        switch e {
        case let .arrived(c, m, place, _): title = "\(name(c, m)) arrived"; body = place
        case let .left(c, m, place, _): title = "\(name(c, m)) left"; body = place
        case let .checkIn(c, m, msg, _): title = "\(name(c, m)) checked in"; body = msg
        case let .sos(c, m, _, note): title = "SOS from \(name(c, m))"; body = note.isEmpty ? "Tap to see their location" : note; critical = true
        case let .lowBattery(c, m, pct, _): title = "\(name(c, m))'s battery is at \(pct)%"; body = "Last location saved"
        case let .memberJoined(_, _, n): title = "\(n) joined your circle"; body = "They can now see your location"
        case let .liveModeRequested(c, m, _): title = "\(name(c, m)) is viewing your live location"; body = "For the next few minutes"
        case let .sharingChanged(c, m, s):
            guard case .paused = s else { return }
            title = "\(name(c, m)) paused location sharing"
        case let .crashDetected(c, m, _, _, _, test):
            title = (test ? "Test: " : "") + "Possible car crash: \(name(c, m))"
            body = "Their phone detected a crash and is asking if they're OK. Open Orbit to see where they are and how long they've been unresponsive."
            critical = true
        case let .crashNeedsHelp(c, m, _, _, test):
            title = (test ? "Test: " : "") + "\(name(c, m)) isn't responding after a possible crash"
            body = "Call them, or call emergency services for them. Open Orbit for their exact location and a ready-made message."
            critical = true
        case let .crashOkay(c, m, test):
            title = "\(name(c, m)) says they're OK"; body = test ? "That was a test crash alert" : "After the crash alert"
        case let .ringRequested(c, m):
            title = "\(name(c, m)) is looking for this phone"; body = "Open Orbit to dismiss"; critical = true
            ringingFrom = name(c, m)
            // One sound at a time, however many rings arrive (the core lets
            // at most one through every 10 s anyway).
            if Date().timeIntervalSince(AppModel.lastRing) > 10 {
                AppModel.lastRing = Date()
                for i in 0..<5 {
                    DispatchQueue.main.asyncAfter(deadline: .now() + Double(i) * 1.5) { [weak self] in
                        guard self?.ringingFrom != nil else { return } // dismissed
                        AudioServicesPlayAlertSound(SystemSoundID(1005))
                    }
                }
                DispatchQueue.main.asyncAfter(deadline: .now() + 20) { [weak self] in self?.ringingFrom = nil }
            }
        default: return
        }
        let content = UNMutableNotificationContent()
        content.title = title; content.body = body
        content.sound = critical ? .defaultCritical : .default
        if critical { content.interruptionLevel = .timeSensitive }
        // Repeats from the same person replace their notification instead of stacking up.
        var id = UUID().uuidString
        if case let .ringRequested(c, m) = e { id = "ring/\(c)/\(m)" }
        if case let .liveModeRequested(c, m, _) = e { id = "live/\(c)/\(m)" }
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: id, content: content, trigger: nil))
    }

    private static var lastRing = Date.distantPast
}
