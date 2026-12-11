import BackgroundTasks
import Foundation
import UserNotifications
import AudioToolbox

/// Bridges the Rust core (OrbitClient) to SwiftUI. All core calls run off the
/// main thread.
@MainActor
final class AppModel: ObservableObject {
    static let shared = AppModel()

    @Published var circles: [CircleSummary] = []
    @Published var sharing: SharingState = .sharing
    @Published var sosActive = false
    @Published var error: String?

    let client: OrbitClient
    lazy var location = LocationManager(model: self)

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
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .criticalAlert]) { _, _ in }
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

    func setForeground(_ active: Bool) {
        let c = client
        Task.detached { c.setNetworkActive(active: active) }
        location.foreground = active
        if active { Task.detached { await self.sync() } }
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
        case let .ringRequested(c, m):
            title = "\(name(c, m)) is looking for this phone"; critical = true
            for _ in 0..<5 { AudioServicesPlayAlertSound(SystemSoundID(1005)) }
        default: return
        }
        let content = UNMutableNotificationContent()
        content.title = title; content.body = body
        content.sound = critical ? .defaultCritical : .default
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: UUID().uuidString, content: content, trigger: nil))
    }
}
