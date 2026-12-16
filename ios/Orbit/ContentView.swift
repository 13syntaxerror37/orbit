import MapKit
import SwiftUI

struct ContentView: View {
    @EnvironmentObject var model: AppModel
    @State private var selected = 0
    @State private var sheet: Sheet?
    @State private var focus: Member?
    @State private var tripsFor: Member?
    @State private var shownTrip: Trip?
    @State private var hasMyLocation = false
    @State private var locationOff = false
    enum Sheet: String, Identifiable { case circles, places, safety, trips; var id: String { rawValue } }

    private var circle: CircleSummary? { model.circles.indices.contains(selected) ? model.circles[selected] : nil }
    private var paused: Bool { if case .paused = model.sharing { return true } else { return false } }

    var body: some View {
        ZStack(alignment: .top) {
            OrbitMapView(client: model.client, members: circle?.members ?? [], places: circle?.places ?? [], focus: focus, trip: shownTrip)
                .ignoresSafeArea()

            // Floating top bar: circle switcher and the always-visible sharing status.
            VStack(spacing: 10) {
                HStack {
                    Menu {
                        ForEach(model.circles.indices, id: \.self) { i in
                            Button(model.circles[i].name) { selected = i; focus = nil }
                        }
                        Divider()
                        Button("Create or join…") { sheet = .circles }
                    } label: {
                        HStack(spacing: 6) {
                            Text(circle?.name ?? "No circle yet").fontWeight(.semibold).lineLimit(1)
                            Image(systemName: "chevron.down").font(.caption.weight(.bold)).foregroundStyle(.secondary)
                        }
                        .padding(.horizontal, 16).padding(.vertical, 10)
                        .background(Capsule().fill(.regularMaterial)).shadow(color: .black.opacity(0.12), radius: 8, y: 2)
                    }.foregroundStyle(.primary)
                    Spacer()
                    Button { sheet = .safety } label: {
                        Image(systemName: "shield.lefthalf.filled").font(.system(size: 15, weight: .semibold))
                            .frame(width: 40, height: 40).background(Circle().fill(.regularMaterial))
                            .shadow(color: .black.opacity(0.12), radius: 8, y: 2)
                    }
                    .foregroundStyle(OrbitStyle.accent).accessibilityLabel("Safety")
                    Button {
                        let wasPaused = paused
                        model.run { c in if wasPaused { try c.resumeSharing() } else { try c.pauseSharing(untilMs: nil) } }
                    } label: {
                        HStack(spacing: 8) {
                            Circle().fill(.white.opacity(paused ? 0.6 : 1)).frame(width: 8, height: 8)
                            Text(paused ? "Paused · Resume" : "Sharing · Pause").font(.footnote.weight(.medium))
                        }
                        .foregroundStyle(.white).padding(.horizontal, 14).padding(.vertical, 10)
                        .background(Capsule().fill(paused ? OrbitStyle.paused : OrbitStyle.accent))
                        .shadow(color: .black.opacity(0.12), radius: 8, y: 2)
                    }
                    .accessibilityLabel(paused ? "Location sharing paused. Resume." : "Sharing your location. Pause.")
                }
            }
            .padding(.horizontal, 16).padding(.top, 8)

            VStack(alignment: .trailing, spacing: 12) {
                Spacer()
                // Recenter: zoom back to your blue dot.
                Button { focus = nil; shownTrip = nil; NotificationCenter.default.post(name: .orbitRecenter, object: nil) } label: {
                    Image(systemName: hasMyLocation ? "location.fill" : "location").font(.system(size: 17, weight: .semibold))
                        .frame(width: 46, height: 46).background(Circle().fill(.regularMaterial))
                        .shadow(color: .black.opacity(0.15), radius: 8, y: 2)
                }
                .foregroundStyle(Color.blue).padding(.trailing, 16)
                .accessibilityLabel("Center on my location")
                bottomCard
            }.ignoresSafeArea(edges: .bottom)

            // Location off for Orbit: one tap to its Settings page.
            if locationOff {
                Button {
                    if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                } label: {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Orbit can't use your location").fontWeight(.semibold)
                            Text("Your circles can't see where you are.").font(.caption).opacity(0.9)
                        }
                        Spacer()
                        Text("Fix in Settings").fontWeight(.bold)
                    }
                    .foregroundStyle(.white).padding(.horizontal, 16).padding(.vertical, 12)
                    .background(RoundedRectangle(cornerRadius: 20).fill(OrbitStyle.sos))
                }
                .padding(.horizontal, 16).padding(.top, 64)
            }

            if let t = shownTrip {
                Button { shownTrip = nil } label: {
                    Text("\(Units.distance(t.distanceM)) trip · tap to close").font(.subheadline.weight(.semibold))
                        .padding(.horizontal, 16).padding(.vertical, 10)
                        .background(Capsule().fill(.regularMaterial)).shadow(color: .black.opacity(0.12), radius: 8, y: 2)
                }
                .foregroundStyle(.primary).padding(.top, 64)
            }

            // What a button just did: a short message that fades by itself.
            if let n = model.notice {
                VStack {
                    Text(n).font(.subheadline.weight(.medium)).foregroundStyle(.white)
                        .padding(.horizontal, 16).padding(.vertical, 12)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(RoundedRectangle(cornerRadius: 20).fill(Color(red: 0.15, green: 0.2, blue: 0.22)))
                        .shadow(color: .black.opacity(0.15), radius: 8, y: 2)
                        .padding(.horizontal, 16).padding(.top, locationOff ? 136 : 64)
                    Spacer()
                }
                .transition(.opacity).zIndex(5).allowsHitTesting(false)
                .accessibilityLabel(n)
            }

            if let i = model.crashIncident { CrashOverlay(incident: i).transition(.opacity).zIndex(10) }
        }
        .onReceive(NotificationCenter.default.publisher(for: .orbitHasMyLocation)) { _ in hasMyLocation = true }
        .onReceive(NotificationCenter.default.publisher(for: .orbitLocationProblem)) { n in locationOff = (n.object as? Bool) ?? false }
        .onReceive(NotificationCenter.default.publisher(for: .orbitCIOpenTrips)) { n in
            // CI only: select a circle and open someone's trips for a screenshot.
            guard let (circleName, memberName) = n.object as? (String, String) else { return }
            if let i = model.circles.firstIndex(where: { $0.name == circleName }) { selected = i }
            if let m = circle?.members.first(where: { $0.displayName == memberName }) { tripsFor = m; sheet = .trips }
        }
        .sheet(item: $sheet) { s in
            Group {
                switch s {
                case .circles: CirclesSheet(circle: circle)
                case .places: if let c = circle { PlacesSheet(circle: c) }
                case .safety: SafetySheet()
                case .trips: if let c = circle, let m = tripsFor { TripsSheet(circle: c, member: m) { t in shownTrip = t; focus = nil; sheet = nil } }
                }
            }
            .presentationDetents([.medium, .large])
            .presentationCornerRadius(32)
        }
        .alert("Something went wrong", isPresented: .constant(model.error != nil)) { Button("OK") { model.error = nil } } message: { Text(model.error ?? "") }
        .onAppear { model.location.start() }
    }

    /// Rounded bottom card: quick actions and the member list.
    private var bottomCard: some View {
        VStack(alignment: .leading, spacing: 14) {
            Capsule().fill(Color.secondary.opacity(0.3)).frame(width: 36, height: 5).frame(maxWidth: .infinity)
            HStack {
                RoundAction(icon: "checkmark.circle.fill", label: "Check in", enabled: circle != nil) {
                    if let c = circle { model.run { try $0.checkIn(circleId: c.id, message: "I'm here") } }
                }
                Spacer()
                RoundAction(icon: "mappin.circle.fill", label: "Places", enabled: circle != nil) { sheet = .places }
                Spacer()
                RoundAction(icon: "person.crop.circle.badge.plus", label: "Invite") { sheet = .circles }
                Spacer()
                SOSButton(active: model.sosActive) {
                    let active = model.sosActive
                    model.run { c in if active { try c.cancelSos() } else { try c.startSos(note: "") } }
                }
            }
            if let c = circle {
                Text("\(c.members.count) in \(c.name)").font(.subheadline.weight(.medium)).foregroundStyle(.secondary)
                ScrollView {
                    VStack(spacing: 8) {
                        ForEach(c.members.sorted { ($0.crash != nil && $0.crash?.phase != .okay ? 0 : 1) < ($1.crash != nil && $1.crash?.phase != .okay ? 0 : 1) }, id: \.id) { m in
                            MemberCard(member: m, circle: c, onTrips: { tripsFor = m; sheet = .trips }).onTapGesture { focus = m; shownTrip = nil }
                        }
                    }
                }
                .frame(maxHeight: c.members.contains { $0.crash != nil && $0.id != model.myId } ? 420 : 220)
            } else {
                VStack(spacing: 8) {
                    Text("Start your first circle").font(.headline)
                    Text("Create one for family or friends, or join with an invite.").font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
                    Button("Create or join") { sheet = .circles }.buttonStyle(PillButtonStyle()).padding(.top, 8)
                }
                .frame(maxWidth: .infinity).padding(.vertical, 12)
            }
        }
        .padding(.horizontal, 20).padding(.top, 10).padding(.bottom, 34)
        .background(
            UnevenRoundedRectangle(topLeadingRadius: 32, topTrailingRadius: 32)
                .fill(Color(uiColor: .systemBackground))
                .shadow(color: .black.opacity(0.12), radius: 16, y: -2)
        )
    }
}

struct RoundAction: View {
    let icon: String
    let label: String
    var enabled = true
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            VStack(spacing: 6) {
                Image(systemName: icon).font(.system(size: 22, weight: .medium))
                    .frame(width: 56, height: 56)
                    .background(Circle().fill(OrbitStyle.accent.opacity(0.12)))
                    .foregroundStyle(OrbitStyle.accent)
                Text(label).font(.caption.weight(.medium)).foregroundStyle(.secondary)
            }
        }
        .buttonStyle(.plain).disabled(!enabled).opacity(enabled ? 1 : 0.4)
    }
}

struct MemberCard: View {
    @EnvironmentObject var model: AppModel
    let member: Member
    let circle: CircleSummary
    var onTrips: () -> Void = {}

    private var paused: Bool { if case .paused = member.sharing { return true } else { return false } }

    var status: String {
        if member.sosActive { return "SOS active" }
        if paused { return "Paused sharing" }
        let when = member.lastSeenMs.map { RelativeDateTimeFormatter().localizedString(for: Date(timeIntervalSince1970: Double($0) / 1000), relativeTo: Date()) }
        if let p = circle.places.first(where: { $0.id == member.atPlace }) { return "At \(p.name)" + (when.map { " · \($0)" } ?? "") }
        return when.map { "Updated \($0)" } ?? "Waiting for location"
    }

    var body: some View {
        VStack(spacing: 10) {
        HStack(spacing: 12) {
            Text(OrbitStyle.initials(member.displayName)).font(.headline).foregroundStyle(.white)
                .frame(width: 44, height: 44)
                .background(Circle().fill(member.sosActive ? OrbitStyle.sos : paused ? OrbitStyle.paused : Color(uiColor: OrbitStyle.uiColor(for: member.id))))
            VStack(alignment: .leading, spacing: 2) {
                Text(member.id == model.myId ? "\(member.displayName) (you)" : member.displayName).fontWeight(.semibold).lineLimit(1)
                Text(status).font(.footnote).foregroundStyle(member.sosActive ? OrbitStyle.sos : .secondary)
            }
            Spacer(minLength: 4)
            if let b = member.batteryPct {
                Text("\(b)%").font(.caption).padding(.horizontal, 10).padding(.vertical, 4)
                    .background(Capsule().fill(b <= 20 ? OrbitStyle.sos.opacity(0.12) : Color(uiColor: .systemBackground)))
                    .foregroundStyle(b <= 20 ? OrbitStyle.sos : .secondary)
            }
            SmallRound(icon: "calendar", label: "Trips", action: onTrips)
            if member.id != model.myId {
                let first = member.displayName.split(separator: " ").first.map(String.init) ?? "them"
                SmallRound(icon: "play.fill", label: "Live") {
                    model.send(asking: "Asking \(first) for live location…",
                               sent: "Asked \(first) to share live location for 5 minutes ✓",
                               queued: "No connection. Your request goes to \(first) when you're back online.",
                               wait: { "You already asked \(first). Try again in \($0)s." }) {
                        try $0.requestLive(circleId: circle.id, memberId: member.id, nowMs: AppModel.nowMs())
                    }
                }
                SmallRound(icon: "bell.fill", label: "Ring") {
                    model.send(asking: "Ringing \(first)'s phone…",
                               sent: "Sent ✓ \(first)'s phone is ringing.",
                               queued: "No connection. \(first)'s phone rings when you're back online.",
                               wait: { "You just rang \(first). You can ring again in \($0)s." }) {
                        try $0.ringMember(circleId: circle.id, memberId: member.id, nowMs: AppModel.nowMs())
                    }
                }
            }
        }
        if member.id != model.myId { CrashPanel(member: member, circle: circle) }
        }
        .padding(12)
        .background(RoundedRectangle(cornerRadius: 22).fill(member.sosActive ? OrbitStyle.sos.opacity(0.10) : OrbitStyle.card))
        .contentShape(RoundedRectangle(cornerRadius: 22))
    }
}

struct SmallRound: View {
    let icon: String
    let label: String
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            Image(systemName: icon).font(.system(size: 13, weight: .semibold))
                .frame(width: 34, height: 34).background(Circle().fill(OrbitStyle.accent.opacity(0.14)))
                .foregroundStyle(OrbitStyle.accent)
        }
        .buttonStyle(.plain).accessibilityLabel(label)
    }
}

/// Hold for 2 seconds to send, so it cannot fire from a pocket.
struct SOSButton: View {
    let active: Bool
    let action: () -> Void
    var body: some View {
        VStack(spacing: 6) {
            Text(active ? "STOP" : "SOS").font(.footnote.weight(.bold)).foregroundStyle(.white)
                .frame(width: 56, height: 56)
                .background(Circle().fill(active ? Color(white: 0.12) : OrbitStyle.sos))
                .shadow(color: OrbitStyle.sos.opacity(active ? 0 : 0.35), radius: 8, y: 3)
                .onLongPressGesture(minimumDuration: 2) {
                    UINotificationFeedbackGenerator().notificationOccurred(.warning)
                    action()
                }
            Text("Hold").font(.caption.weight(.medium)).foregroundStyle(.secondary)
        }
        .accessibilityLabel(active ? "Stop SOS" : "Send SOS, hold for two seconds")
    }
}

struct CirclesSheet: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.dismiss) var dismiss
    let circle: CircleSummary?
    @State private var text = ""
    @State private var invite: String?

    private var isInvite: Bool { text.trimmingCharacters(in: .whitespaces).hasPrefix("orbit1:") }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                Text("Circles").font(.title.bold())
                TextField("New circle name, or paste an invite", text: $text)
                    .textFieldStyle(RoundedFieldStyle()).textInputAutocapitalization(.never)
                Button(isInvite ? "Join circle" : "Create circle") {
                    let t = text.trimmingCharacters(in: .whitespaces)
                    if isInvite { model.join(invite: t) } else { model.run { _ = try $0.createCircle(name: t) } }
                    dismiss()
                }
                .buttonStyle(PillButtonStyle()).disabled(text.trimmingCharacters(in: .whitespaces).isEmpty)

                if let c = circle {
                    Divider().padding(.vertical, 6)
                    Text("Invite to \(c.name)").font(.headline)
                    Text("Invites are valid for 24 hours. Share them only with the person you're inviting.")
                        .font(.footnote).foregroundStyle(.secondary)
                    if let invite {
                        ShareLink(item: invite) { Label("Share invite", systemImage: "square.and.arrow.up") }
                            .buttonStyle(PillButtonStyle())
                    } else {
                        Button("Create invite") {
                            invite = try? model.client.createInvite(circleId: c.id, validForS: 86_400, nowMs: AppModel.nowMs())
                        }
                        .buttonStyle(PillButtonStyle())
                    }
                    Button("Leave \(c.name)", role: .destructive) { model.run { try $0.leaveCircle(circleId: c.id) }; dismiss() }
                        .frame(maxWidth: .infinity).padding(.top, 4)
                }
            }
            .padding(24)
        }
    }
}

struct PlacesSheet: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.dismiss) var dismiss
    let circle: CircleSummary
    @State private var name = ""
    @State private var radius = 150.0

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                Text("Places").font(.title.bold())
                Text("Get a notification when someone arrives or leaves. Checked on each phone, never on a server.")
                    .font(.footnote).foregroundStyle(.secondary)
                ForEach(circle.places, id: \.id) { p in
                    HStack {
                        Image(systemName: "mappin.circle.fill").foregroundStyle(OrbitStyle.accent).font(.title3)
                        VStack(alignment: .leading) {
                            Text(p.name).fontWeight(.medium)
                            Text("\(Int(p.radiusM)) m radius").font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer()
                        Button { model.run { try $0.removePlace(circleId: circle.id, placeId: p.id) } } label: {
                            Image(systemName: "xmark").font(.footnote.weight(.bold)).frame(width: 32, height: 32)
                                .background(Circle().fill(Color(uiColor: .systemBackground)))
                        }.buttonStyle(.plain).accessibilityLabel("Remove \(p.name)")
                    }
                    .padding(12).background(RoundedRectangle(cornerRadius: 18).fill(OrbitStyle.card))
                }
                Divider().padding(.vertical, 6)
                Text("Add a place at your current location").font(.headline)
                TextField("Name (Home, School…)", text: $name).textFieldStyle(RoundedFieldStyle())
                Text("Radius \(Int(radius)) m").font(.footnote).foregroundStyle(.secondary)
                Slider(value: $radius, in: 50...1000).tint(OrbitStyle.accent)
                Button("Add place") {
                    guard let me = model.client.myHistory(sinceMs: 0, simplifyM: 0).last else { model.error = "Waiting for your location"; return }
                    model.run { _ = try $0.addPlace(circleId: circle.id, name: name.isEmpty ? "Place" : name, lat: me.lat, lon: me.lon, radiusM: Float(radius)) }
                    dismiss()
                }
                .buttonStyle(PillButtonStyle())
            }
            .padding(24)
        }
    }
}

final class MemberAnnotation: MKPointAnnotation {
    var member: Member?
}

struct OrbitMapView: UIViewRepresentable {
    let client: OrbitClient
    let members: [Member]
    let places: [Place]
    let focus: Member?
    var trip: Trip? = nil

    func makeUIView(context: Context) -> MKMapView {
        let map = MKMapView()
        map.delegate = context.coordinator
        map.showsCompass = false
        map.pointOfInterestFilter = .excludingAll
        map.addOverlay(TorTileOverlay(client: client), level: .aboveLabels)
        // Your own position as the standard blue dot (only while the map is on screen).
        map.showsUserLocation = true
        context.coordinator.map = map
        context.coordinator.myId = client.myId()
        context.coordinator.client = client
        return map
    }

    func updateUIView(_ map: MKMapView, context: Context) {
        map.removeAnnotations(map.annotations)
        map.removeOverlays(map.overlays.filter { $0 is MKCircle })
        for p in places { map.addOverlay(MKCircle(center: .init(latitude: p.lat, longitude: p.lon), radius: CLLocationDistance(p.radiusM))) }
        let myId = context.coordinator.myId
        let pins = members.compactMap { m -> MemberAnnotation? in
            // You are the blue dot; no second pin for yourself.
            guard let f = m.lastFix, m.id != myId || map.userLocation.location == nil else { return nil }
            let a = MemberAnnotation()
            a.member = m
            a.coordinate = .init(latitude: f.lat, longitude: f.lon)
            a.title = m.displayName
            return a
        }
        map.addAnnotations(pins)
        map.removeOverlays(map.overlays.filter { $0 is MKPolyline })
        if let t = trip, t.path.count >= 2 {
            let coords = t.path.map { CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon) }
            let line = MKPolyline(coordinates: coords, count: coords.count)
            map.addOverlay(line, level: .aboveLabels)
            map.setVisibleMapRect(line.boundingMapRect, edgePadding: UIEdgeInsets(top: 120, left: 40, bottom: 320, right: 40), animated: true)
            return
        }
        if let f = focus?.lastFix {
            map.setRegion(MKCoordinateRegion(center: .init(latitude: f.lat, longitude: f.lon), latitudinalMeters: 1200, longitudinalMeters: 1200), animated: true)
        } else if !context.coordinator.centered {
            // Open on yourself: your blue dot, or your last shared position.
            if let me = map.userLocation.location?.coordinate ?? members.first(where: { $0.id == myId })?.lastFix.map({ CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon) }) {
                map.setRegion(MKCoordinateRegion(center: me, latitudinalMeters: 1000, longitudinalMeters: 1000), animated: false)
                context.coordinator.centered = true
            } else if !pins.isEmpty {
                map.showAnnotations(pins, animated: false)
            }
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    final class Coordinator: NSObject, MKMapViewDelegate {
        var centered = false
        weak var map: MKMapView?
        var myId = ""
        var client: OrbitClient?
        private var recenterObserver: NSObjectProtocol?

        override init() {
            super.init()
            recenterObserver = NotificationCenter.default.addObserver(forName: .orbitRecenter, object: nil, queue: .main) { [weak self] _ in
                self?.recenter()
            }
        }

        /// The recenter button: zoom to your blue dot.
        func recenter() {
            guard let map, let me = map.userLocation.location?.coordinate else { return }
            map.setRegion(MKCoordinateRegion(center: me, latitudinalMeters: 600, longitudinalMeters: 600), animated: true)
            centered = true
        }

        func mapView(_ mapView: MKMapView, didUpdate userLocation: MKUserLocation) {
            NotificationCenter.default.post(name: .orbitHasMyLocation, object: nil)
            LocationManager.diag["blue_dot"] = userLocation.location?.coordinate.latitude ?? 0
            if !centered, let me = userLocation.location?.coordinate {
                mapView.setRegion(MKCoordinateRegion(center: me, latitudinalMeters: 1000, longitudinalMeters: 1000), animated: false)
                centered = true
                if let c = client { DispatchQueue.global(qos: .utility).async { c.prefetchTiles(lat: me.latitude, lon: me.longitude, zoom: 16) } }
            }
        }

        /// The map stopped moving: load the tiles around the screen and one
        /// zoom level in and out, so the next pan or zoom comes from the phone.
        private var settle: DispatchWorkItem?
        func mapView(_ mapView: MKMapView, regionDidChangeAnimated animated: Bool) {
            settle?.cancel()
            guard let c = client else { return }
            let r = mapView.region
            let width = Double(mapView.bounds.width)
            guard r.span.longitudeDelta > 0, width > 0 else { return }
            // The tile zoom MapKit draws at for this view (tiles are 256 points).
            let z = max(0, min(19, Int((log2(360.0 * width / (r.span.longitudeDelta * 256.0))).rounded())))
            let n = r.center.latitude + r.span.latitudeDelta / 2, s = r.center.latitude - r.span.latitudeDelta / 2
            let e = r.center.longitude + r.span.longitudeDelta / 2, w = r.center.longitude - r.span.longitudeDelta / 2
            let item = DispatchWorkItem {
                DispatchQueue.global(qos: .utility).async { c.prefetchView(zoom: UInt8(z), north: n, south: s, east: e, west: w) }
            }
            settle = item
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.3, execute: item)
        }

        func mapView(_ mapView: MKMapView, viewFor annotation: MKAnnotation) -> MKAnnotationView? {
            if annotation is MKUserLocation { return nil } // standard blue dot
            guard let a = annotation as? MemberAnnotation, let m = a.member else { return nil }
            let v = mapView.dequeueReusableAnnotationView(withIdentifier: "member") ?? MKAnnotationView(annotation: a, reuseIdentifier: "member")
            v.annotation = a
            var paused = false
            if case .paused = m.sharing { paused = true }
            v.image = OrbitStyle.pin(id: m.id, name: m.displayName, sos: m.sosActive, paused: paused)
            v.canShowCallout = true
            return v
        }

        func mapView(_ mapView: MKMapView, rendererFor overlay: MKOverlay) -> MKOverlayRenderer {
            if let t = overlay as? MKTileOverlay { return MKTileOverlayRenderer(tileOverlay: t) }
            if let l = overlay as? MKPolyline {
                let r = MKPolylineRenderer(polyline: l)
                r.strokeColor = UIColor(OrbitStyle.accent)
                r.lineWidth = 6
                r.lineCap = .round
                return r
            }
            if let c = overlay as? MKCircle {
                let r = MKCircleRenderer(circle: c)
                r.fillColor = UIColor(OrbitStyle.accent).withAlphaComponent(0.12)
                r.strokeColor = UIColor(OrbitStyle.accent).withAlphaComponent(0.6)
                r.lineWidth = 1.5
                return r
            }
            return MKOverlayRenderer(overlay: overlay)
        }
    }
}

extension Notification.Name {
    static let orbitRecenter = Notification.Name("orbitRecenter")
    static let orbitHasMyLocation = Notification.Name("orbitHasMyLocation")
}
