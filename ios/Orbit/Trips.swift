import CoreLocation
import SwiftUI

/// Past week of trips for one person, worked out on this phone (mockup 05).
struct TripsSheet: View {
    @EnvironmentObject var model: AppModel
    let circle: CircleSummary
    let member: Member
    let onPick: (Trip) -> Void
    @State private var trips: [Trip]?

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(member.id == model.myId ? "Your trips" : "\(member.displayName)'s trips")
                .font(.orbitScreenTitle).tracking(-0.78).foregroundStyle(OrbitStyle.ink)
            Text("Past 7 days. Worked out on this phone; nothing extra is stored on the relay.")
                .font(.orbitCaption).foregroundStyle(OrbitStyle.ink3).padding(.top, 6)
            if let trips {
                if trips.isEmpty {
                    Text("No trips in the past week.").font(.orbitBody).foregroundStyle(OrbitStyle.ink2).padding(.top, 16)
                } else {
                    HStack(spacing: 8) {
                        SummaryTile(value: Units.distance(trips.reduce(0.0) { (sum: Double, t: Trip) in sum + t.distanceM }), label: "past 7 days")
                        SummaryTile(value: "\(trips.count)", label: trips.count == 1 ? "trip" : "trips")
                        SummaryTile(value: Units.duration(trips.reduce(UInt64(0)) { (sum: UInt64, t: Trip) in sum + (t.endMs - t.startMs) }), label: "moving")
                    }
                    .padding(.top, 16).padding(.bottom, 10)
                    ScrollView {
                        VStack(spacing: 0) {
                            ForEach(trips.indices, id: \.self) { i in
                                let t = trips[i]
                                Hairline()
                                Button { onPick(t) } label: { TripRow(trip: t, color: Color(uiColor: OrbitStyle.uiColor(for: member.id))) }
                                    .buttonStyle(.plain)
                            }
                        }
                    }
                }
            } else {
                ProgressView().padding(.top, 16)
            }
            Spacer()
        }
        .padding(.horizontal, 23).padding(.top, 28)
        .task {
            let c = model.client, cid = circle.id, mid = member.id
            let t = await Task.detached { (try? c.trips(circleId: cid, memberId: mid, nowMs: AppModel.nowMs())) ?? [] }.value
            trips = t
        }
    }
}

/// One trip: route thumbnail, when, and distance · duration · top speed.
struct TripRow: View {
    let trip: Trip
    let color: Color
    var body: some View {
        let t = trip
        HStack(spacing: 13) {
            RouteThumb(points: t.path.map { p -> (Double, Double) in (p.lat, p.lon) }, color: color)
            VStack(alignment: .leading, spacing: 2) {
                Text(Units.when(t.startMs, t.endMs, ongoing: t.ongoing)).font(.orbitRowTitle).foregroundStyle(OrbitStyle.ink).lineLimit(1)
                Text("\(Units.distance(t.distanceM)) · \(Units.duration(t.endMs - t.startMs)) · top \(Units.speed(t.topSpeedMps))")
                    .font(.orbitCaption).foregroundStyle(OrbitStyle.ink3).lineLimit(1)
            }
            Spacer(minLength: 0)
        }
        .padding(.vertical, 9.5).contentShape(Rectangle())
    }
}

/// Summary tile: radius 15, 12 × 10 padding, screen-2.
struct SummaryTile: View {
    let value: String
    let label: String
    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(value).font(.system(size: 17, weight: .bold)).foregroundStyle(OrbitStyle.ink).lineLimit(1).minimumScaleFactor(0.8)
            Text(label).font(.system(size: 12)).foregroundStyle(OrbitStyle.ink3).lineLimit(1)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 10).padding(.vertical, 12)
        .background(RoundedRectangle(cornerRadius: 15).fill(OrbitStyle.screen2))
    }
}

/// Trip thumbnail: 65 × 44, radius 12, map-land background, 3 pt rounded route in the member's colour.
struct RouteThumb: View {
    let points: [(Double, Double)]
    let color: Color
    var body: some View {
        Canvas { ctx, size in
            if let path = RouteThumb.path(points, in: size) {
                ctx.stroke(path, with: .color(color), style: StrokeStyle(lineWidth: 3, lineCap: .round, lineJoin: .round))
            }
        }
        .frame(width: 65, height: 44)
        .background(RoundedRectangle(cornerRadius: 12).fill(OrbitStyle.mapLand))
        .clipShape(RoundedRectangle(cornerRadius: 12))
    }

    /// The route scaled into the thumbnail, keeping its shape (longitude shrunk by latitude).
    static func path(_ points: [(Double, Double)], in size: CGSize) -> Path? {
        guard points.count >= 2 else { return nil }
        var minLat = Double.greatestFiniteMagnitude, maxLat = -Double.greatestFiniteMagnitude
        var minLon = Double.greatestFiniteMagnitude, maxLon = -Double.greatestFiniteMagnitude
        for p in points {
            minLat = min(minLat, p.0); maxLat = max(maxLat, p.0)
            minLon = min(minLon, p.1); maxLon = max(maxLon, p.1)
        }
        let pad: Double = 8
        let w: Double = Double(size.width) - 2 * pad
        let h: Double = Double(size.height) - 2 * pad
        let k: Double = cos((minLat + maxLat) / 2 * Double.pi / 180)
        let spanX: Double = max((maxLon - minLon) * k, 1e-9)
        let spanY: Double = max(maxLat - minLat, 1e-9)
        let scale: Double = min(w / spanX, h / spanY)
        let ox: Double = pad + (w - spanX * scale) / 2
        let oy: Double = pad + (h - spanY * scale) / 2
        let step = max(points.count / 60, 1)
        var path = Path()
        for i in 0..<points.count where i % step == 0 || i == points.count - 1 {
            let x: Double = ox + (points[i].1 - minLon) * k * scale
            let y: Double = oy + (maxLat - points[i].0) * scale
            let pt = CGPoint(x: x, y: y)
            if i == 0 { path.move(to: pt) } else { path.addLine(to: pt) }
        }
        return path
    }
}

/// Miles in the US, UK, Liberia and Myanmar; kilometres elsewhere.
enum Units {
    static var imperial: Bool { ["US", "GB", "LR", "MM"].contains(Locale.current.region?.identifier ?? "") }

    static func distance(_ m: Double) -> String {
        if imperial { return String(format: "%.1f mi", m / 1609.344) }
        return m < 1000 ? "\(Int(m)) m" : String(format: "%.1f km", m / 1000)
    }

    static func speed(_ mps: Float) -> String { imperial ? "\(Int(mps * 2.23694)) mph" : "\(Int(mps * 3.6)) km/h" }

    static func duration(_ ms: UInt64) -> String {
        let min = max(1, Int(ms / 60_000))
        return min < 60 ? "\(min) min" : "\(min / 60) h \(min % 60) min"
    }

    static func when(_ start: UInt64, _ end: UInt64, ongoing: Bool) -> String {
        let s = Date(timeIntervalSince1970: Double(start) / 1000), e = Date(timeIntervalSince1970: Double(end) / 1000)
        let cal = Calendar.current
        let day = cal.isDateInToday(s) ? "Today" : cal.isDateInYesterday(s) ? "Yesterday" : s.formatted(.dateTime.weekday(.abbreviated))
        let tf = Date.FormatStyle(date: .omitted, time: .shortened)
        return "\(day) \(s.formatted(tf)) – \(ongoing ? "now" : e.formatted(tf))"
    }
}

extension Notification.Name {
    static let orbitCIOpenTrips = Notification.Name("orbitCIOpenTrips")
}

/// Hooks for the simulator test only, driven by launch arguments. None of
/// them run unless the test passes the argument.
///   -ciJoin <invite>          join a circle on launch
///   -ciReport 1               write Documents/ci-report.json every 3 s
///   -ciOpenTrips "Circle|Name" open someone's trips after 45 s
///   -ciPage <settings|privacy|circles|invite|pause> open that page after 6 s
///   -ciDrive <seconds>        after 20 s, feed a northbound drive (13 m/s, a
///                             fix every 2 s) through the normal location
///                             callback. GitHub's simulators ignore repeated
///                             `simctl location set` (MapKit's own dot stays
///                             put too), so this drives everything after
///                             Core Location: the core, trips, sync, the map.
@MainActor
enum CIHarness {
    static func start(_ model: AppModel) {
        let d = UserDefaults.standard
        if let inv = d.string(forKey: "ciJoin"), !inv.isEmpty, !d.bool(forKey: "ciJoined") {
            d.set(true, forKey: "ciJoined")
            model.join(invite: inv)
        }
        if let o = d.string(forKey: "ciOpenTrips") {
            let parts = o.split(separator: "|").map(String.init)
            if parts.count == 2 {
                Task { @MainActor in
                    try? await Task.sleep(for: .seconds(45))
                    NotificationCenter.default.post(name: .orbitCIOpenTrips, object: (parts[0], parts[1]))
                }
            }
        }
        if let p = d.string(forKey: "ciPage"), !p.isEmpty {
            Task { @MainActor in
                try? await Task.sleep(for: .seconds(6))
                NotificationCenter.default.post(name: .orbitCIPage, object: p)
            }
        }
        let drive = d.integer(forKey: "ciDrive")
        if drive > 0 {
            Task { @MainActor in
                try? await Task.sleep(for: .seconds(20))
                let start = Date()
                var lat = 37.7749
                while Date().timeIntervalSince(start) < Double(drive) {
                    lat += 26.0 / 111_320.0 // 26 m north every 2 s
                    let loc = CLLocation(coordinate: .init(latitude: lat, longitude: -122.4194), altitude: 10,
                                         horizontalAccuracy: 5, verticalAccuracy: 5, course: 0, speed: 13, timestamp: Date())
                    model.location.locationManager(CLLocationManager(), didUpdateLocations: [loc])
                    try? await Task.sleep(for: .seconds(2))
                }
            }
        }
        if d.bool(forKey: "ciReport") {
            Timer.scheduledTimer(withTimeInterval: 3, repeats: true) { _ in Task { @MainActor in write(model) } }
        }
    }

    static func write(_ model: AppModel) {
        let c = model.client
        let now = AppModel.nowMs()
        let circles: [[String: Any]] = c.circles().map { ci in
            [
                "circle": ci.name,
                "members": ci.members.map { m -> [String: Any] in
                    let trips = (try? c.trips(circleId: ci.id, memberId: m.id, nowMs: now)) ?? []
                    return [
                        "name": m.displayName,
                        "me": m.id == c.myId(),
                        "lat": m.lastFix?.lat ?? 0,
                        "phone": m.phone ?? "",
                        "crash": m.crash.map { "\($0.phase)" } ?? "",
                        "trips_km": trips.map { $0.distanceM / 1000 },
                    ]
                },
            ]
        }
        let report: [String: Any] = [
            "circles": circles,
            "my_trips_km": ((try? c.trips(circleId: "", memberId: c.myId(), nowMs: now)) ?? []).map { $0.distanceM / 1000 },
            "tiles_cached": TorTileOverlay.loaded,
            "error": model.error ?? "",
            "location": LocationManager.diag,
        ]
        let url = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("ci-report.json")
        if let data = try? JSONSerialization.data(withJSONObject: report, options: [.prettyPrinted]) { try? data.write(to: url) }
    }
}
