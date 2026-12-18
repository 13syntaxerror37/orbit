import MapKit
import SwiftUI

struct ContentView: View {
    @EnvironmentObject var model: AppModel
    @State private var selected = 0
    @State private var sheet: Sheet?
    @State private var focus: Member?
    @State private var focusTick = 0 // each tap on a member, even the same one again
    @State private var tripsFor: Member?
    @State private var shownTrip: Trip?
    @State private var hasMyLocation = false
    @State private var locationOff = false
    @State private var page: Page?
    @State private var pageBack: Page?
    @State private var sosHidden = false
    @AppStorage("sosStarted") private var sosStarted: Double = 0
    enum Sheet: String, Identifiable { case places, trips; var id: String { rawValue } }

    private func open(_ p: Page?, back: Page? = nil) { withAnimation(.easeOut(duration: 0.2)) { pageBack = back; page = p } }
    private func closePage() { withAnimation(.easeOut(duration: 0.2)) { page = pageBack; pageBack = nil } }

    private var circle: CircleSummary? { model.circles.indices.contains(selected) ? model.circles[selected] : nil }
    private var paused: Bool { if case .paused = model.sharing { return true } else { return false } }

    var body: some View {
        ZStack(alignment: .top) {
            OrbitMapView(client: model.client, members: circle?.members ?? [], places: circle?.places ?? [], focus: focus, focusTick: focusTick, trip: shownTrip)
                .ignoresSafeArea()

            // Floating top bar: circle switcher and the always-visible sharing status.
            VStack(spacing: 10) {
                HStack {
                    Button { open(.circles) } label: {
                        // See-through circle chip just under the status bar.
                        HStack(spacing: 6) {
                            Image(systemName: "person.2").font(.system(size: 13, weight: .semibold)).foregroundStyle(OrbitStyle.ink2)
                            Text(circle?.name ?? "No circle yet").font(.orbitChip).lineLimit(1)
                            if let n = circle?.members.count { Text("· \(n)").font(.orbitChip).foregroundStyle(OrbitStyle.ink2) }
                            Image(systemName: "chevron.down").font(.system(size: 10, weight: .bold)).foregroundStyle(OrbitStyle.ink3)
                        }
                        .glassCapsule()
                    }
                    .foregroundStyle(OrbitStyle.ink).accessibilityLabel("Circles")
                    Spacer()
                    Button { open(.settings) } label: {
                        Image(systemName: "gearshape.fill").font(.system(size: 15, weight: .semibold))
                            .frame(width: 40, height: 40)
                            .background(Circle().fill(.ultraThinMaterial)).background(Circle().fill(OrbitStyle.glass))
                            .overlay(Circle().stroke(OrbitStyle.line, lineWidth: 1))
                            .shadow(color: .black.opacity(0.18), radius: 16, y: 12)
                    }
                    .foregroundStyle(OrbitStyle.ink).accessibilityLabel("Settings")
                    let off = locationOff && !paused
                    Button {
                        if off { if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }; return }
                        let wasPaused = paused
                        model.run { c in if wasPaused { try c.resumeSharing() } else { try c.pauseSharing(untilMs: nil) } }
                    } label: {
                        HStack(spacing: 8) {
                            Circle().fill(.white.opacity(paused || off ? 0.6 : 1)).frame(width: 8, height: 8)
                            Text(paused ? "Paused · Resume" : off ? "Location off" : "Sharing · Pause").font(.orbitAccessory)
                        }
                        .foregroundStyle(.white).padding(.horizontal, 13).padding(.vertical, 9)
                        .background(Capsule().fill(paused || off ? OrbitStyle.paused : OrbitStyle.accent))
                        .shadow(color: .black.opacity(0.18), radius: 16, y: 12)
                    }
                    .accessibilityLabel(paused ? "Location sharing paused. Resume." : "Sharing your location. Pause.")
                }
            }
            .padding(.horizontal, 16).padding(.top, 6)

            VStack(alignment: .trailing, spacing: 12) {
                Spacer()
                // Recenter: zoom back to your blue dot.
                Button { focus = nil; shownTrip = nil; NotificationCenter.default.post(name: .orbitRecenter, object: nil) } label: {
                    Image(systemName: hasMyLocation ? "location.fill" : "location").font(.system(size: 17, weight: .semibold))
                        .frame(width: 46, height: 46).background(Circle().fill(OrbitStyle.screen))
                        .shadow(color: .black.opacity(0.15), radius: 8, y: 2)
                }
                .foregroundStyle(hasMyLocation ? OrbitStyle.accentInk : OrbitStyle.ink3).padding(.trailing, 16)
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
                            Text("Orbit can't use your location").font(.orbitChip)
                            Text("Your circles can't see where you are.").font(.orbitCaption).opacity(0.9)
                        }
                        Spacer()
                        Text("Fix in Settings").fontWeight(.bold)
                    }
                    .foregroundStyle(.white).padding(.horizontal, 16).padding(.vertical, 12)
                    .background(RoundedRectangle(cornerRadius: 19).fill(OrbitStyle.sos))
                }
                .padding(.horizontal, 16).padding(.top, 64)
            }

            if let t = shownTrip {
                Button { shownTrip = nil; NotificationCenter.default.post(name: .orbitRecenter, object: nil) } label: {
                    Text("\(Units.distance(t.distanceM)) trip · tap to close").font(.orbitChip).glassCapsule()
                }
                .foregroundStyle(OrbitStyle.ink).padding(.top, 64)
            }

            // What a button just did: a short message that fades by itself.
            if let n = model.notice {
                VStack {
                    // Notification-style card: about 90 % wide, radius 19, glass, 36 pt accent icon tile.
                    HStack(spacing: 12) {
                        Image(systemName: "bell.fill").font(.system(size: 16, weight: .semibold)).foregroundStyle(.white)
                            .frame(width: 36, height: 36).background(RoundedRectangle(cornerRadius: 10).fill(OrbitStyle.accent))
                        Text(n).font(.orbitChip).foregroundStyle(OrbitStyle.ink)
                    }
                    .padding(.horizontal, 14).padding(.vertical, 12)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(RoundedRectangle(cornerRadius: 19).fill(.ultraThinMaterial))
                    .background(RoundedRectangle(cornerRadius: 19).fill(OrbitStyle.glass))
                    .overlay(RoundedRectangle(cornerRadius: 19).stroke(OrbitStyle.line, lineWidth: 1))
                    .shadow(color: .black.opacity(0.15), radius: 16, y: 8)
                    .padding(.horizontal, 20).padding(.top, locationOff ? 136 : 64)
                    Spacer()
                }
                .transition(.opacity).zIndex(5).allowsHitTesting(false)
                .accessibilityLabel(n)
            }

            if model.sosActive && !sosHidden {
                SosActiveView(started: sosStarted > 0 ? Date(timeIntervalSince1970: sosStarted) : nil) { sosHidden = true }
                    .transition(.opacity).zIndex(8)
            }
            if let p = page { pageView(p).transition(.move(edge: .trailing)).zIndex(9) }

            // Someone is ringing this phone: say who, with a Dismiss button that stops the sound.
            if let who = model.ringingFrom {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("\(who) is looking for this phone").font(.orbitChip)
                        Text("Your phone is ringing").font(.orbitCaption).opacity(0.9)
                    }
                    Spacer()
                    Button("Dismiss") { model.dismissRing() }.fontWeight(.bold)
                }
                .foregroundStyle(.white).padding(.horizontal, 16).padding(.vertical, 12)
                .background(RoundedRectangle(cornerRadius: 19).fill(OrbitStyle.sos))
                .shadow(color: .black.opacity(0.2), radius: 12, y: 6)
                .padding(.horizontal, 16).padding(.top, locationOff ? 136 : 64).zIndex(6)
            }

            if let i = model.crashIncident { CrashOverlay(incident: i).transition(.opacity).zIndex(10) }
        }
        .onChange(of: model.sosActive) { _, on in if on { sosHidden = false; if sosStarted == 0 { sosStarted = Date().timeIntervalSince1970 } } else { sosStarted = 0 } }
        .onReceive(NotificationCenter.default.publisher(for: .orbitCIPage)) { n in
            if let name = n.object as? String, let p = Page(rawValue: name) { page = p }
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
                case .places: if let c = circle { PlacesSheet(circle: c) }
                case .trips: if let c = circle, let m = tripsFor { TripsSheet(circle: c, member: m) { t in shownTrip = t; focus = nil; sheet = nil } }
                }
            }
            .presentationDetents([.medium, .large])
            .presentationCornerRadius(24)
            .presentationDragIndicator(.visible)
            .presentationBackground(OrbitStyle.screen)
        }
        .alert("Something went wrong", isPresented: .constant(model.error != nil)) { Button("OK") { model.error = nil } } message: { Text(model.error ?? "") }
        .onAppear { model.location.start() }
    }

    @ViewBuilder private func pageView(_ p: Page) -> some View {
        switch p {
        case .settings:
            SettingsPage(circle: circle, close: { open(nil) }, open: { open($0, back: .settings) }, onPlaces: { open(nil); sheet = .places })
        case .privacy: PrivacyPage(close: closePage)
        case .circles: CirclesPage(selected: $selected, close: closePage, onInvite: { open(.invite, back: .circles) })
        case .invite:
            if let c = circle { InvitePage(circle: c, close: closePage) } else { CirclesPage(selected: $selected, close: closePage, onInvite: {}) }
        case .pause: PausePage(close: closePage)
        }
    }

    /// Bottom sheet: 24 pt top corners, grabber, title with a teal count, quick actions and member rows.
    private var bottomCard: some View {
        VStack(alignment: .leading, spacing: 0) {
            Grabber().padding(.bottom, 15)
            // Quick actions first (spec: home sheet), then the circle title and its people.
            HStack {
                RoundAction(icon: "checkmark.circle.fill", label: "Check in", enabled: circle != nil) {
                    if let c = circle { model.run { try $0.checkIn(circleId: c.id, message: "I'm here") } }
                }
                Spacer()
                RoundAction(icon: "mappin.circle.fill", label: "Places", enabled: circle != nil) { sheet = .places }
                Spacer()
                RoundAction(icon: "person.crop.circle.badge.plus", label: "Invite") { open(circle != nil ? .invite : .circles) }
                Spacer()
                SOSButton(active: model.sosActive, onTap: { sosHidden = false }) {
                    let active = model.sosActive
                    model.run { c in if active { try c.cancelSos() } else { try c.startSos(note: "") } }
                }
            }
            .padding(.top, 4).padding(.bottom, 12)
            if let c = circle {
                // With location off you aren't really sharing, whatever the setting says.
                let count = c.members.filter { m in
                    if case .paused = m.sharing { return false }
                    return !(locationOff && m.id == model.myId)
                }.count
                SheetTitle(title: c.name, accessory: "\(count) sharing").padding(.bottom, 8)
            }
            if let c = circle {
                ScrollView {
                    VStack(spacing: 0) {
                        let sorted = c.members.sorted { ($0.crash != nil && $0.crash?.phase != .okay ? 0 : 1) < ($1.crash != nil && $1.crash?.phase != .okay ? 0 : 1) }
                        ForEach(Array(sorted.enumerated()), id: \.element.id) { i, m in
                            if i > 0 { Hairline() }
                            MemberCard(member: m, circle: c, onTrips: { tripsFor = m; sheet = .trips }).onTapGesture { focus = m; focusTick += 1; shownTrip = nil }
                        }
                    }
                }
                .frame(maxHeight: c.members.contains { $0.crash != nil && $0.id != model.myId } ? 420 : 230)
            } else {
                VStack(spacing: 6) {
                    Image(systemName: "person.2.fill").font(.system(size: 24)).foregroundStyle(OrbitStyle.accentInk)
                        .frame(width: 56, height: 56).background(RoundedRectangle(cornerRadius: 17).fill(OrbitStyle.accentSoft)).padding(.bottom, 6)
                    Text("Start your first circle").font(.orbitSheetTitle).foregroundStyle(OrbitStyle.ink)
                    Text("Create one for family or friends, or join with an invite.").font(.orbitBody).foregroundStyle(OrbitStyle.ink2).multilineTextAlignment(.center)
                    Button("Create or join") { open(.circles) }.buttonStyle(PillButtonStyle()).padding(.top, 10)
                }
                .frame(maxWidth: .infinity).padding(.vertical, 8)
            }
        }
        .padding(.horizontal, 19).padding(.top, 10).padding(.bottom, 34)
        .background(
            UnevenRoundedRectangle(topLeadingRadius: 24, topTrailingRadius: 24)
                .fill(OrbitStyle.screen)
                .shadow(color: .black.opacity(0.08), radius: 15, y: -10)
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
                Image(systemName: icon).font(.system(size: 21, weight: .medium))
                    .frame(width: 53, height: 53)
                    .background(Circle().fill(OrbitStyle.screen2))
                    .foregroundStyle(OrbitStyle.ink)
                Text(label).font(.orbitTag).foregroundStyle(OrbitStyle.ink2)
            }
        }
        .buttonStyle(.plain).disabled(!enabled).opacity(enabled ? 1 : 0.4)
    }
}

/// A member row: 42 pt avatar, bold name, one-line status, battery outline with %.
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
        HStack(spacing: 13) {
            InitialsAvatar(initials: OrbitStyle.initials(member.displayName),
                           color: member.sosActive ? OrbitStyle.sos : paused ? OrbitStyle.paused : Color(uiColor: OrbitStyle.uiColor(for: member.id)))
            VStack(alignment: .leading, spacing: 2) {
                // Name and battery on one line, so a narrow phone doesn't squeeze the name.
                HStack(spacing: 6) {
                    Text(member.id == model.myId ? "\(member.displayName) (you)" : member.displayName)
                        .font(.orbitRowTitle).tracking(-0.17).foregroundStyle(OrbitStyle.ink).lineLimit(1)
                    Spacer(minLength: 0)
                    if let b = member.batteryPct { BatteryView(pct: Int(b)) }
                }
                Text(status).font(.orbitCaption).foregroundStyle(member.sosActive ? OrbitStyle.sos : OrbitStyle.ink3).lineLimit(1)
            }
            HStack(spacing: 7) {
            SmallRound(icon: "calendar", label: "Trips", action: onTrips)
            if member.id != model.myId {
                let first = member.displayName.split(separator: " ").first.map(String.init) ?? "them"
                SmallRound(icon: "bolt.fill", label: "Live") {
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
        }
        if member.id != model.myId { CrashPanel(member: member, circle: circle) }
        }
        .padding(.vertical, 9.5)
        .background(RoundedRectangle(cornerRadius: 12).fill(member.sosActive ? OrbitStyle.sos.opacity(0.10) : .clear))
        .contentShape(Rectangle())
    }
}

struct SmallRound: View {
    let icon: String
    let label: String
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            Image(systemName: icon).font(.system(size: 13, weight: .semibold))
                .frame(width: 34, height: 34).background(Circle().fill(OrbitStyle.screen2))
                .foregroundStyle(OrbitStyle.ink)
        }
        .buttonStyle(.plain).accessibilityLabel(label)
    }
}

/// Hold for 2 seconds to send, so it cannot fire from a pocket. Red radial disc and glow, like the SOS mockup.
struct SOSButton: View {
    let active: Bool
    var onTap: () -> Void = {}
    let action: () -> Void
    var body: some View {
        VStack(spacing: 6) {
            Text(active ? "STOP" : "SOS").font(.system(size: 13, weight: .heavy)).tracking(0.26).foregroundStyle(.white)
                .frame(width: 53, height: 53)
                .background(
                    Circle().fill(active
                        ? AnyShapeStyle(Color(white: 0.12))
                        : AnyShapeStyle(RadialGradient(colors: [Color(red: 1, green: 0.48, blue: 0.49), OrbitStyle.sos, Color(red: 0.71, green: 0.15, blue: 0.17)],
                                                       center: UnitPoint(x: 0.4, y: 0.35), startRadius: 0, endRadius: 40)))
                )
                .overlay(Circle().stroke(.white.opacity(0.18), lineWidth: 3))
                .shadow(color: OrbitStyle.sos.opacity(active ? 0 : 0.5), radius: 10, y: 5)
                .onTapGesture { if active { onTap() } }
                .onLongPressGesture(minimumDuration: 2) {
                    UINotificationFeedbackGenerator().notificationOccurred(.warning)
                    action()
                }
            Text("Hold").font(.orbitTag).foregroundStyle(OrbitStyle.ink2)
        }
        .accessibilityLabel(active ? "Stop SOS" : "Send SOS, hold for two seconds")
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
                SheetTitle(title: "Places")
                Text("Get a notification when someone arrives or leaves. Checked on each phone, never on a server.")
                    .font(.orbitCaption).foregroundStyle(OrbitStyle.ink3)
                VStack(spacing: 0) {
                    ForEach(Array(circle.places.enumerated()), id: \.element.id) { i, p in
                        if i > 0 { Hairline() }
                        HStack(spacing: 13) {
                            PlaceTile()
                            VStack(alignment: .leading, spacing: 2) {
                                Text(p.name).font(.orbitRowTitle).foregroundStyle(OrbitStyle.ink).lineLimit(1)
                                Text("\(Int(p.radiusM)) m radius").font(.orbitCaption).foregroundStyle(OrbitStyle.ink3)
                            }
                            Spacer()
                            Button { model.run { try $0.removePlace(circleId: circle.id, placeId: p.id) } } label: {
                                Image(systemName: "xmark").font(.system(size: 12, weight: .bold)).foregroundStyle(OrbitStyle.ink3)
                                    .frame(width: 30, height: 30).background(Circle().fill(OrbitStyle.screen2))
                            }.buttonStyle(.plain).accessibilityLabel("Remove \(p.name)")
                        }
                        .padding(.vertical, 9.5)
                    }
                }
                Hairline().padding(.vertical, 6)
                Text("Add a place at your current location").font(.orbitRowTitle).foregroundStyle(OrbitStyle.ink)
                TextField("Name (Home, School…)", text: $name).textFieldStyle(RoundedFieldStyle())
                Text("Radius \(Int(radius)) m").font(.orbitCaption).foregroundStyle(OrbitStyle.ink3)
                Slider(value: $radius, in: 50...1000).tint(OrbitStyle.accent)
                Button("Add place") {
                    guard let me = model.client.myHistory(sinceMs: 0, simplifyM: 0).last else { model.error = "Waiting for your location"; return }
                    model.run { _ = try $0.addPlace(circleId: circle.id, name: name.isEmpty ? "Place" : name, lat: me.lat, lon: me.lon, radiusM: Float(radius)) }
                    dismiss()
                }
                .buttonStyle(PillButtonStyle())
            }
            .padding(.horizontal, 19).padding(.top, 24).padding(.bottom, 27)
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
    var focusTick = 0
    var trip: Trip? = nil

    func makeUIView(context: Context) -> MKMapView {
        let map = MKMapView()
        map.delegate = context.coordinator
        map.showsCompass = false
        map.pointOfInterestFilter = .excludingAll
        // One world only: keep the camera over it (no repeats beside it).
        map.setCameraBoundary(MKMapView.CameraBoundary(mapRect: .world), animated: false)
        map.addOverlay(TorTileOverlay(client: client), level: .aboveLabels)
        // Your own position as the standard blue dot (only while the map is on screen).
        map.showsUserLocation = true
        context.coordinator.map = map
        context.coordinator.myId = client.myId()
        context.coordinator.client = client
        context.coordinator.members = members
        return map
    }

    func updateUIView(_ map: MKMapView, context: Context) {
        context.coordinator.members = members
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
        if focusTick != context.coordinator.handledFocus, let m = focus {
            // Tapping a member pans and zooms to them once; the map is then free to move.
            context.coordinator.handledFocus = focusTick
            let f = members.first(where: { $0.id == m.id })?.lastFix ?? m.lastFix
            let own = m.id == myId ? map.userLocation.location?.coordinate : nil
            if let c = own ?? f.map({ CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon) }) {
                map.setRegion(MKCoordinateRegion(center: c, latitudinalMeters: 800, longitudinalMeters: 800), animated: true)
                context.coordinator.centered = true
            }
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
        var handledFocus = 0
        weak var map: MKMapView?
        var myId = ""
        var members: [Member] = []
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
            // Don't zoom out past the world filling the screen (MapKit would
            // otherwise show copies of it side by side).
            let world = MKMapRect.world, v = mapView.visibleMapRect
            let over = max(v.size.width / world.size.width, v.size.height / world.size.height)
            if over > 1.001 {
                let w = v.size.width / over, h = v.size.height / over
                let x = min(max(v.midX - w / 2, world.minX), world.maxX - w)
                let y = min(max(v.midY - h / 2, world.minY), world.maxY - h)
                mapView.setVisibleMapRect(MKMapRect(x: x, y: y, width: w, height: h), animated: true)
                return
            }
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
            if let u = annotation as? MKUserLocation {
                // You: your own pin with two soft pulse rings (spec: live map).
                let v = mapView.dequeueReusableAnnotationView(withIdentifier: "me") ?? MKAnnotationView(annotation: u, reuseIdentifier: "me")
                v.annotation = u
                let mine = members.first { $0.id == myId }
                var paused = false
                if let m = mine, case .paused = m.sharing { paused = true }
                v.image = OrbitStyle.pin(id: myId, name: mine?.displayName ?? (UserDefaults.standard.string(forKey: "displayName") ?? "You"),
                                         sos: mine?.sosActive ?? false, paused: paused, mine: true)
                v.canShowCallout = false
                return v
            }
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
                r.strokeColor = UIColor(OrbitStyle.indigo)
                r.lineWidth = 4
                r.lineCap = .round
                return r
            }
            if let c = overlay as? MKCircle {
                let r = MKCircleRenderer(circle: c)
                r.fillColor = OrbitStyle.accentUI.withAlphaComponent(0.16)
                r.strokeColor = OrbitStyle.accentUI.withAlphaComponent(0.6)
                r.lineWidth = 2
                return r
            }
            return MKOverlayRenderer(overlay: overlay)
        }
    }
}

extension Notification.Name {
    static let orbitRecenter = Notification.Name("orbitRecenter")
    static let orbitHasMyLocation = Notification.Name("orbitHasMyLocation")
    static let orbitCIPage = Notification.Name("orbitCIPage")
}
