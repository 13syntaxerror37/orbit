import CoreLocation
import CoreMotion
import UIKit

/// Feeds Core Location fixes to the Rust core and applies the battery policy
/// it returns. `showsBackgroundLocationIndicator` keeps the blue status-bar
/// indicator on whenever location is used in the background: sharing is never
/// hidden from the person sharing.
@MainActor
final class LocationManager: NSObject, CLLocationManagerDelegate {
    private let manager = CLLocationManager()
    private let motionManager = CMMotionActivityManager()
    private weak var model: AppModel?
    private var motion: MotionState = .unknown
    private var current: LocationPolicy?
    var foreground = true { didSet { applyPolicy() } }
    /// Counters for the simulator test report (no location data leaves the app).
    nonisolated(unsafe) static var diag: [String: Any] = ["updates": 0, "fed": 0, "errors": [String]()]

    init(model: AppModel) {
        self.model = model
        super.init()
        manager.delegate = self
        manager.pausesLocationUpdatesAutomatically = true
        manager.activityType = .other
        UIDevice.current.isBatteryMonitoringEnabled = true
        if CMMotionActivityManager.isActivityAvailable() {
            // Motion coprocessor: near-zero power, tells us when to slow down.
            motionManager.startActivityUpdates(to: .main) { [weak self] a in
                guard let a, let self else { return }
                self.motion = a.automotive ? .driving : a.cycling ? .cycling : (a.walking || a.running) ? .walking : a.stationary ? .stationary : .unknown
                self.applyPolicy()
            }
        }
    }

    func start() {
        manager.requestWhenInUseAuthorization()
    }

    func locationManagerDidChangeAuthorization(_ m: CLLocationManager) {
        switch m.authorizationStatus {
        case .authorizedWhenInUse:
            m.requestAlwaysAuthorization() // shown after the user has seen the app
            applyPolicy()
        case .authorizedAlways:
            m.allowsBackgroundLocationUpdates = true
            m.showsBackgroundLocationIndicator = true
            m.startMonitoringSignificantLocationChanges()
            m.startMonitoringVisits()
            applyPolicy()
        default: break
        }
    }

    private func context() -> DeviceContext {
        let level = UIDevice.current.batteryLevel
        let state = UIDevice.current.batteryState
        return DeviceContext(
            motion: motion,
            batteryPct: level < 0 ? 100 : UInt8(level * 100),
            charging: state == .charging || state == .full,
            lowPowerMode: ProcessInfo.processInfo.isLowPowerModeEnabled,
            beingWatched: false, sosActive: false,
            appInForeground: foreground)
    }

    func applyPolicy() {
        guard let model else { return }
        // iOS may pause updates when it thinks we've stopped, and a paused
        // manager never resumes on its own. Let it pause only in the background
        // (to save battery); with the app open, moving must move the dot.
        manager.pausesLocationUpdatesAutomatically = !foreground
        let p = model.client.locationPolicy(ctx: context(), nowMs: AppModel.nowMs())
        guard p != current else { return }
        current = p
        switch p.accuracy {
        case .high: manager.desiredAccuracy = kCLLocationAccuracyBest
        case .balanced: manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
        case .low: manager.desiredAccuracy = kCLLocationAccuracyThreeKilometers
        case .passive: break
        }
        manager.distanceFilter = CLLocationDistance(p.distanceFilterM)
        if p.accuracy == .passive {
            // GPS off; significant-change, visits and place regions still wake us.
            manager.stopUpdatingLocation()
        } else {
            manager.startUpdatingLocation()
        }
        monitorPlaces()
    }

    /// Let iOS watch place boundaries in hardware (max 20 regions) so arrivals
    /// are detected even when GPS is off.
    private func monitorPlaces() {
        guard let model, CLLocationManager.isMonitoringAvailable(for: CLCircularRegion.self) else { return }
        let places = model.circles.flatMap(\.places).prefix(20)
        let wanted = Set(places.map(\.id))
        for r in manager.monitoredRegions where !wanted.contains(r.identifier) { manager.stopMonitoring(for: r) }
        for p in places where !manager.monitoredRegions.contains(where: { $0.identifier == p.id }) {
            manager.startMonitoring(for: CLCircularRegion(center: .init(latitude: p.lat, longitude: p.lon), radius: CLLocationDistance(p.radiusM), identifier: p.id))
        }
    }

    func locationManager(_ m: CLLocationManager, didEnterRegion region: CLRegion) { m.requestLocation() }
    func locationManager(_ m: CLLocationManager, didExitRegion region: CLRegion) { m.requestLocation() }
    func locationManager(_ m: CLLocationManager, didVisit visit: CLVisit) { m.requestLocation() }
    func locationManager(_ m: CLLocationManager, didFailWithError error: Error) {
        Self.note("fail: \(error)")
    }

    nonisolated static func note(_ e: String) {
        var errs = diag["errors"] as? [String] ?? []
        errs.append(e); diag["errors"] = Array(errs.suffix(5))
    }

    /// iOS paused updates (it thinks we stopped). Significant-change and visit
    /// monitoring wake us when we move again; if the app is open, resume now.
    func locationManagerDidPauseLocationUpdates(_ m: CLLocationManager) {
        current = nil
        if foreground { applyPolicy() }
    }

    func locationManager(_ m: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        Self.diag["updates"] = (Self.diag["updates"] as? Int ?? 0) + locations.count
        Self.diag["last_lat"] = locations.last?.coordinate.latitude ?? 0
        Self.diag["auth"] = m.authorizationStatus.rawValue
        Self.diag["filter"] = m.distanceFilter
        guard let model else { return }
        let ctx = context()
        let client = model.client
        let fixes = locations.filter { $0.horizontalAccuracy >= 0 }.map {
            LocationFix(lat: $0.coordinate.latitude, lon: $0.coordinate.longitude,
                        accuracyM: Float($0.horizontalAccuracy),
                        speedMps: $0.speed >= 0 ? Float($0.speed) : nil,
                        batteryPct: ctx.batteryPct, charging: ctx.charging,
                        timestampMs: UInt64($0.timestamp.timeIntervalSince1970 * 1000))
        }
        // Keep running briefly in the background to finish the Tor sync.
        let bg = UIApplication.shared.beginBackgroundTask(withName: "orbit-sync")
        Task.detached {
            var syncNow = false
            for f in fixes {
                do {
                    syncNow = try client.onLocation(fix: f, ctx: ctx) || syncNow
                    LocationManager.diag["fed"] = (LocationManager.diag["fed"] as? Int ?? 0) + 1
                } catch { LocationManager.note("onLocation: \(error)") }
            }
            if syncNow { await model.sync() }
            await MainActor.run {
                model.crash.refresh()
                self.applyPolicy()
                UIApplication.shared.endBackgroundTask(bg)
            }
        }
    }
}
