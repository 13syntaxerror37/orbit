import MapKit
import SwiftUI

struct ContentView: View {
    @EnvironmentObject var model: AppModel
    @State private var selected = 0
    @State private var sheet: Sheet?
    enum Sheet: String, Identifiable { case circles, places; var id: String { rawValue } }

    private var circle: CircleSummary? { model.circles.indices.contains(selected) ? model.circles[selected] : nil }
    private var paused: Bool { if case .paused = model.sharing { return true } else { return false } }

    var body: some View {
        VStack(spacing: 0) {
            // Always-visible consent indicator.
            HStack {
                Image(systemName: paused ? "location.slash" : "location.fill")
                Text(paused ? "Sharing paused" : "Sharing your location with \(model.circles.count) circle(s)")
                Spacer()
                Button(paused ? "Resume" : "Pause") {
                    let wasPaused = paused
                    model.run { c in
                        if wasPaused { try c.resumeSharing() } else { try c.pauseSharing(untilMs: nil) }
                    }
                }.buttonStyle(.bordered).tint(.white)
            }
            .foregroundStyle(.white).padding(12)
            .background(paused ? Color.gray : Color(red: 0.1, green: 0.5, blue: 0.36))

            if model.circles.count > 1 {
                Picker("Circle", selection: $selected) {
                    ForEach(model.circles.indices, id: \.self) { Text(model.circles[$0].name).tag($0) }
                }.pickerStyle(.segmented).padding(8)
            }

            OrbitMapView(client: model.client, members: circle?.members ?? [], places: circle?.places ?? [])

            List(circle?.members ?? [], id: \.id) { m in MemberRow(member: m, circle: circle!) }
                .listStyle(.plain).frame(maxHeight: 240)

            HStack {
                Button("Check in") { if let c = circle { model.run { try $0.checkIn(circleId: c.id, message: "I'm here") } } }
                    .disabled(circle == nil)
                Button("Circles") { sheet = .circles }
                Button("Places") { sheet = .places }.disabled(circle == nil)
                Spacer()
                SOSButton(active: model.sosActive) {
                    let active = model.sosActive
                    model.run { c in
                        if active { try c.cancelSos() } else { try c.startSos(note: "") }
                    }
                }
            }
            .buttonStyle(.bordered).padding()
        }
        .sheet(item: $sheet) { s in
            switch s {
            case .circles: CirclesSheet(circle: circle)
            case .places: if let c = circle { PlacesSheet(circle: c) }
            }
        }
        .alert("Error", isPresented: .constant(model.error != nil)) { Button("OK") { model.error = nil } } message: { Text(model.error ?? "") }
        .onAppear { model.location.start() }
    }
}

struct MemberRow: View {
    @EnvironmentObject var model: AppModel
    let member: Member
    let circle: CircleSummary

    var status: String {
        if member.sosActive { return "SOS active" }
        if case .paused = member.sharing { return "Paused sharing" }
        if let p = circle.places.first(where: { $0.id == member.atPlace }) { return "At \(p.name)" }
        guard let t = member.lastSeenMs else { return "No location yet" }
        return "Updated " + RelativeDateTimeFormatter().localizedString(for: Date(timeIntervalSince1970: Double(t) / 1000), relativeTo: Date())
    }

    var body: some View {
        HStack {
            VStack(alignment: .leading) {
                Text(member.id == model.myId ? "\(member.displayName) (you)" : member.displayName).font(.headline)
                Text(status).font(.subheadline).foregroundStyle(member.sosActive ? .red : .secondary)
            }
            Spacer()
            if let b = member.batteryPct { Label("\(b)%", systemImage: b <= 20 ? "battery.25" : "battery.75").font(.caption) }
            if member.id != model.myId {
                Button("Live") { model.run { try $0.requestLive(circleId: circle.id, memberId: member.id, nowMs: AppModel.nowMs()) } }
                Button("Ring") { model.run { try $0.ringMember(circleId: circle.id, memberId: member.id) } }
            }
        }.buttonStyle(.borderless)
    }
}

/// Hold for 2 seconds to send, so it cannot fire from a pocket.
struct SOSButton: View {
    let active: Bool
    let action: () -> Void
    var body: some View {
        Text(active ? "STOP" : "SOS").bold().foregroundStyle(.white)
            .frame(width: 60, height: 60)
            .background(Circle().fill(active ? Color.black : Color.red))
            .onLongPressGesture(minimumDuration: 2) {
                UINotificationFeedbackGenerator().notificationOccurred(.warning)
                action()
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

    var body: some View {
        NavigationStack {
            Form {
                Section("Create or join") {
                    TextField("New circle name, or paste an invite", text: $text)
                    Button("Create / Join") {
                        let t = text.trimmingCharacters(in: .whitespaces)
                        if t.hasPrefix("orbit1:") { model.join(invite: t) } else if !t.isEmpty { model.run { _ = try $0.createCircle(name: t) } }
                        dismiss()
                    }
                }
                if let c = circle {
                    Section("Invite to \(c.name)") {
                        Button("Create invite (valid 24 h)") {
                            invite = try? model.client.createInvite(circleId: c.id, validForS: 86_400, nowMs: AppModel.nowMs())
                        }
                        if let invite { ShareLink(item: invite) { Label("Share privately", systemImage: "square.and.arrow.up") } }
                        Button("Leave \(c.name)", role: .destructive) { model.run { try $0.leaveCircle(circleId: c.id) }; dismiss() }
                    }
                }
            }.navigationTitle("Circles")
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
        NavigationStack {
            Form {
                Section("Add a place at your current location") {
                    TextField("Name (Home, School…)", text: $name)
                    Slider(value: $radius, in: 50...1000) { Text("Radius") }
                    Text("Radius: \(Int(radius)) m")
                    Button("Add") {
                        guard let me = model.client.myHistory(sinceMs: 0, simplifyM: 0).last else { model.error = "No location yet"; return }
                        model.run { _ = try $0.addPlace(circleId: circle.id, name: name.isEmpty ? "Place" : name, lat: me.lat, lon: me.lon, radiusM: Float(radius)) }
                        dismiss()
                    }
                }
                Section("Places") {
                    ForEach(circle.places, id: \.id) { p in
                        Text(p.name).swipeActions { Button("Remove", role: .destructive) { model.run { try $0.removePlace(circleId: circle.id, placeId: p.id) } } }
                    }
                }
            }.navigationTitle("Places")
        }
    }
}

struct OrbitMapView: UIViewRepresentable {
    let client: OrbitClient
    let members: [Member]
    let places: [Place]

    func makeUIView(context: Context) -> MKMapView {
        let map = MKMapView()
        map.delegate = context.coordinator
        map.addOverlay(TorTileOverlay(client: client), level: .aboveLabels)
        return map
    }

    func updateUIView(_ map: MKMapView, context: Context) {
        map.removeAnnotations(map.annotations)
        map.removeOverlays(map.overlays.filter { $0 is MKCircle })
        for p in places { map.addOverlay(MKCircle(center: .init(latitude: p.lat, longitude: p.lon), radius: CLLocationDistance(p.radiusM))) }
        let pins = members.compactMap { m -> MKPointAnnotation? in
            guard let f = m.lastFix else { return nil }
            let a = MKPointAnnotation()
            a.coordinate = .init(latitude: f.lat, longitude: f.lon)
            a.title = m.displayName
            a.subtitle = m.batteryPct.map { "Battery \($0)%" }
            return a
        }
        map.addAnnotations(pins)
        if !context.coordinator.centered, !pins.isEmpty {
            map.showAnnotations(pins, animated: false)
            context.coordinator.centered = true
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    final class Coordinator: NSObject, MKMapViewDelegate {
        var centered = false
        func mapView(_ mapView: MKMapView, rendererFor overlay: MKOverlay) -> MKOverlayRenderer {
            if let t = overlay as? MKTileOverlay { return MKTileOverlayRenderer(tileOverlay: t) }
            if let c = overlay as? MKCircle {
                let r = MKCircleRenderer(circle: c)
                r.fillColor = UIColor.systemTeal.withAlphaComponent(0.15)
                r.strokeColor = .systemTeal
                return r
            }
            return MKOverlayRenderer(overlay: overlay)
        }
    }
}
