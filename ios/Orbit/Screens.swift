import CoreImage.CIFilterBuiltins
import SwiftUI

/// Full-screen pages over the map (mockups 07, 08, 11, 13, 17, 18).
enum Page: String, Identifiable {
    case settings, privacy, circles, invite, pause
    var id: String { rawValue }
}

// MARK: - Building blocks (spec: grouped lists)

struct SectionHeader: View {
    let text: String
    var body: some View {
        Text(text.uppercased()).font(.system(size: 12.5, weight: .semibold)).tracking(0.5)
            .foregroundStyle(OrbitStyle.ink3).padding(.top, 22).padding(.bottom, 8).padding(.leading, 4)
    }
}

/// A rounded group of rows on screen-2.
struct OrbitGroup<Content: View>: View {
    @ViewBuilder let content: Content
    var body: some View {
        VStack(spacing: 0) { content }
            .padding(.horizontal, 15)
            .background(RoundedRectangle(cornerRadius: 17).fill(OrbitStyle.screen2))
    }
}

struct GroupRow<Trailing: View>: View {
    let title: String
    var subtitle: String? = nil
    var icon: String? = nil
    var tint: Color = OrbitStyle.accentInk
    var tile: Color = OrbitStyle.accentSoft
    var titleColor: Color = OrbitStyle.ink
    var divider = false
    var chevron = false
    var action: String? = nil
    var onTap: (() -> Void)? = nil
    @ViewBuilder var trailing: Trailing

    var body: some View {
        VStack(spacing: 0) {
            if divider { Hairline() }
            let row = HStack(spacing: 13) {
                if let icon {
                    Image(systemName: icon).font(.system(size: 15, weight: .semibold)).foregroundStyle(tint)
                        .frame(width: 34, height: 34).background(RoundedRectangle(cornerRadius: 10).fill(tile))
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(.system(size: 16, weight: .semibold)).foregroundStyle(titleColor)
                    if let subtitle { Text(subtitle).font(.orbitCaption).foregroundStyle(OrbitStyle.ink3) }
                }
                Spacer(minLength: 8)
                trailing
                if let action { Text(action).font(.system(size: 14, weight: .semibold)).foregroundStyle(OrbitStyle.accentInk) }
                if chevron { Image(systemName: "chevron.right").font(.system(size: 13, weight: .semibold)).foregroundStyle(OrbitStyle.ink3) }
            }
            .padding(.vertical, 11).frame(minHeight: 53)
            .contentShape(Rectangle())
            // Only rows that do something take the tap (a ShareLink around a row needs it).
            if let onTap { row.onTapGesture(perform: onTap) } else { row }
        }
    }
}

extension GroupRow where Trailing == EmptyView {
    init(title: String, subtitle: String? = nil, icon: String? = nil, tint: Color = OrbitStyle.accentInk, tile: Color = OrbitStyle.accentSoft,
         titleColor: Color = OrbitStyle.ink, divider: Bool = false, chevron: Bool = false, action: String? = nil, onTap: (() -> Void)? = nil) {
        self.init(title: title, subtitle: subtitle, icon: icon, tint: tint, tile: tile, titleColor: titleColor, divider: divider,
                  chevron: chevron, action: action, onTap: onTap, trailing: { EmptyView() })
    }
}

/// Page frame: back button, big title, grey subtitle, scrolling content, optional pinned bottom.
struct PageFrame<Content: View, Bottom: View>: View {
    let title: String
    var subtitle: String? = nil
    let close: () -> Void
    @ViewBuilder let content: Content
    @ViewBuilder var bottom: Bottom

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Button(action: close) {
                    Image(systemName: "chevron.left").font(.system(size: 16, weight: .semibold))
                        .frame(width: 36, height: 36).background(Circle().fill(OrbitStyle.screen2))
                }
                .foregroundStyle(OrbitStyle.ink).accessibilityLabel("Back")
                Spacer()
            }
            .padding(.horizontal, 18).padding(.top, 6)
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    Text(title).font(.orbitScreenTitle).foregroundStyle(OrbitStyle.ink)
                    if let subtitle { Text(subtitle).font(.orbitCaption).foregroundStyle(OrbitStyle.ink3).padding(.top, 6) }
                    content
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 22).padding(.top, 14).padding(.bottom, 20)
            }
            bottom.padding(.horizontal, 22).padding(.bottom, 12)
        }
        .background(OrbitStyle.screen.ignoresSafeArea())
    }
}

extension PageFrame where Bottom == EmptyView {
    init(title: String, subtitle: String? = nil, close: @escaping () -> Void, @ViewBuilder content: () -> Content) {
        self.init(title: title, subtitle: subtitle, close: close, content: content, bottom: { EmptyView() })
    }
}

/// Appearance picker: three preview tiles (System / Light / Dark), the selected one ringed in accent.
struct AppearancePicker: View {
    @Binding var selection: String
    var body: some View {
        HStack(spacing: 10) {
            ForEach([("system", "System"), ("light", "Light"), ("dark", "Dark")], id: \.0) { opt in
                let key = opt.0, label = opt.1
                let on = key == selection
                Button { selection = key } label: {
                    VStack(spacing: 8) {
                        Group {
                            switch key {
                            case "light": ThemeTile(dark: false)
                            case "dark": ThemeTile(dark: true)
                            default: HStack(spacing: 0) { ThemeTile(dark: false); ThemeTile(dark: true) }
                            }
                        }
                        .frame(maxWidth: .infinity).aspectRatio(0.8, contentMode: .fit)
                        .clipShape(RoundedRectangle(cornerRadius: 12))
                        .padding(on ? 4 : 3)
                        .overlay(RoundedRectangle(cornerRadius: 15).stroke(on ? OrbitStyle.accent : OrbitStyle.line2, lineWidth: on ? 2 : 1))
                        HStack(spacing: 6) {
                            Image(systemName: on ? "checkmark.circle.fill" : "circle").font(.system(size: 14))
                                .foregroundStyle(on ? OrbitStyle.accent : OrbitStyle.ink3)
                            Text(label).font(.system(size: 14, weight: on ? .bold : .medium)).foregroundStyle(OrbitStyle.ink)
                        }
                    }
                }
                .buttonStyle(.plain).accessibilityAddTraits(on ? .isSelected : [])
            }
        }
    }
}

private struct ThemeTile: View {
    let dark: Bool
    var body: some View {
        let bg = dark ? Color(red: 0.055, green: 0.063, blue: 0.075) : .white
        let land = dark ? Color(red: 0.09, green: 0.106, blue: 0.125) : Color(red: 0.933, green: 0.945, blue: 0.925)
        let bar = dark ? Color.white.opacity(0.16) : Color.black.opacity(0.10)
        VStack(spacing: 0) {
            land.overlay(Circle().fill(OrbitStyle.accent).frame(width: 12, height: 12))
            VStack(alignment: .leading, spacing: 4) {
                Capsule().fill(bar).frame(width: 30, height: 5)
                Capsule().fill(bar).frame(width: 44, height: 5)
            }
            .frame(maxWidth: .infinity, alignment: .leading).padding(8).background(bg)
        }
    }
}

/// A labelled field (spec: label above the value, on screen-2, radius 17).
struct LabeledField: View {
    let label: String
    @Binding var text: String
    var placeholder = ""
    var keyboard: UIKeyboardType = .default
    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(label).font(.system(size: 12, weight: .semibold)).foregroundStyle(OrbitStyle.ink3)
            TextField(placeholder, text: $text).font(.system(size: 17)).foregroundStyle(OrbitStyle.ink)
                .keyboardType(keyboard).textInputAutocapitalization(.never).autocorrectionDisabled()
        }
        .padding(.horizontal, 15).padding(.vertical, 10)
        .background(RoundedRectangle(cornerRadius: 17).fill(OrbitStyle.screen2))
        .overlay(RoundedRectangle(cornerRadius: 17).stroke(OrbitStyle.line, lineWidth: 1))
    }
}

// MARK: - 17 Settings

struct SettingsPage: View {
    @EnvironmentObject var model: AppModel
    let circle: CircleSummary?
    let close: () -> Void
    let open: (Page) -> Void
    let onPlaces: () -> Void
    @AppStorage("appearance") private var appearance = "system"
    @State private var crash = true
    @State private var phone: String?
    @State private var editPhone = false

    var body: some View {
        PageFrame(title: "Settings", subtitle: "Everything here stays on this phone unless it says otherwise.", close: close) {
            SectionHeader(text: "Appearance")
            AppearancePicker(selection: $appearance)
            SectionHeader(text: "Safety")
            OrbitGroup {
                GroupRow(title: "Crash detection", subtitle: "Asks if you're OK after a hard impact in a car", icon: "car.fill",
                         tint: OrbitStyle.amber, tile: OrbitStyle.amber.opacity(0.18)) {
                    Toggle("", isOn: Binding(get: { crash }, set: { v in crash = v; let c = model.client; Task.detached { try? c.setCrashDetection(enabled: v) } }))
                        .labelsHidden().tint(OrbitStyle.accent)
                }
                GroupRow(title: "Your phone number", subtitle: "\(phone ?? "Not set") · shared with your circles", icon: "phone.fill",
                         divider: true, chevron: true, onTap: { editPhone = true })
                GroupRow(title: "Test crash alert", subtitle: "Runs the real alert, marked as a test", icon: "bell.fill",
                         divider: true, chevron: true, onTap: { model.crash.startTest(); close() })
            }
            SectionHeader(text: "Sharing")
            OrbitGroup {
                GroupRow(title: "Pause sharing", subtitle: "For 15 min, 1 hour or until tomorrow", icon: "pause.fill",
                         tint: OrbitStyle.ink, tile: OrbitStyle.screen, chevron: true, onTap: { open(.pause) })
                if let c = circle {
                    GroupRow(title: "Places", subtitle: "\(c.places.count) \(c.places.count == 1 ? "place" : "places") in \(c.name)",
                             icon: "mappin", divider: true, chevron: true, onTap: onPlaces)
                }
            }
            SectionHeader(text: "Privacy")
            OrbitGroup {
                GroupRow(title: "Privacy & data", subtitle: "Location history, relay server, app version", icon: "lock.fill", chevron: true, onTap: { open(.privacy) })
            }
            OfflineMapsSection()
        }
        .onAppear { crash = model.client.crashDetectionEnabled(); phone = model.client.myPhone() }
        .sheet(isPresented: $editPhone) {
            PhoneSheet(current: phone ?? "") { phone = $0 }
                .presentationDetents([.medium]).presentationCornerRadius(24).presentationBackground(OrbitStyle.screen)
        }
    }
}

private struct PhoneSheet: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.dismiss) private var dismiss
    let current: String
    let saved: (String?) -> Void
    @State private var phone = ""
    @State private var error: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            SheetTitle(title: "Your phone number")
            Text("Shared end-to-end encrypted with your circles so they can call or text you after a crash alert.")
                .font(.orbitCaption).foregroundStyle(OrbitStyle.ink3)
            LabeledField(label: "Phone number", text: $phone, placeholder: "+1 415 555 0134", keyboard: .phonePad)
            if let error { Text(error).font(.footnote).foregroundStyle(OrbitStyle.sos) }
            Button("Save phone number") {
                let p = phone, c = model.client
                Task.detached {
                    do {
                        try c.setMyPhone(phone: p.isEmpty ? nil : p)
                        await MainActor.run { saved(p.isEmpty ? nil : p); dismiss() }
                        await model.sync()
                    } catch { await MainActor.run { self.error = "That doesn't look like a phone number" } }
                }
            }
            .buttonStyle(PillButtonStyle())
        }
        .padding(.horizontal, 22).padding(.top, 24)
        .onAppear { phone = current }
    }
}

// MARK: - 18 Privacy & data

struct PrivacyPage: View {
    @EnvironmentObject var model: AppModel
    let close: () -> Void
    @AppStorage("historyDays") private var days = "30"
    @State private var confirmDelete = false
    @State private var editRelay = false

    var body: some View {
        PageFrame(title: "Privacy & data", subtitle: "Your own history stays on your phone. The relay only holds padded, encrypted messages for 7 days.", close: close) {
            SectionHeader(text: "Location history")
            OrbitGroup {
                VStack(alignment: .leading, spacing: 10) {
                    Text("Keep my history for").font(.system(size: 16, weight: .semibold)).foregroundStyle(OrbitStyle.ink)
                    Segmented(options: [("1", "1 day"), ("7", "7 days"), ("30", "30 days")],
                              selection: Binding(get: { days }, set: { v in
                                  days = v; let c = model.client
                                  Task.detached { try? c.setHistoryRetentionDays(days: UInt32(v) ?? 30) }
                              }), track: OrbitStyle.screen, thumb: OrbitStyle.screen2)
                }
                .padding(.vertical, 12)
                GroupRow(title: "Delete my history", icon: "trash", tint: OrbitStyle.sos, tile: OrbitStyle.sos.opacity(0.12),
                         titleColor: OrbitStyle.sos, divider: true, onTap: { confirmDelete = true })
            }
            SectionHeader(text: "Relay")
            OrbitGroup {
                GroupRow(title: "Relay server", subtitle: short(AppModel.relay), icon: "server.rack", action: "Change", onTap: { editRelay = true })
                if AppModel.relay.hasSuffix(".onion"), let link = relayLink(relay: AppModel.relay), let url = URL(string: link) {
                    Hairline()
                    ShareLink(item: url, message: Text("Join me on Orbit. Tap to set it up (you'll only need to enter your name):")) {
                        GroupRow(title: "Share setup link", subtitle: "Friends only need to enter their name", icon: "square.and.arrow.up", chevron: true)
                    }
                    .buttonStyle(.plain)
                }
            }
            SectionHeader(text: "App")
            OrbitGroup {
                GroupRow(title: "App version \(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "")", icon: "arrow.down.circle")
            }
        } bottom: {
            HStack(spacing: 5) {
                Image(systemName: "lock.fill").font(.system(size: 11))
                Text("End-to-end encrypted · routed through Tor").font(.system(size: 12))
            }
            .foregroundStyle(OrbitStyle.ink3).frame(maxWidth: .infinity)
        }
        .confirmationDialog("Delete your history?", isPresented: $confirmDelete, titleVisibility: .visible) {
            Button("Delete my history", role: .destructive) { let c = model.client; Task.detached { try? c.deleteMyHistory() } }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Your past locations and trips are removed from this phone. This can't be undone.")
        }
        .sheet(isPresented: $editRelay) {
            RelaySheet().presentationDetents([.medium]).presentationCornerRadius(24).presentationBackground(OrbitStyle.screen)
        }
    }

    private func short(_ r: String) -> String {
        let s = r.replacingOccurrences(of: "http://", with: "")
        return s.count > 26 ? String(s.prefix(10)) + "…" + String(s.suffix(12)) : s
    }
}

private struct RelaySheet: View {
    @State private var relay = AppModel.relay
    @State private var saved = false
    var body: some View {
        let clean = normalizeRelayAddress(input: relay)
        VStack(alignment: .leading, spacing: 14) {
            SheetTitle(title: "Relay server")
            Text("The .onion address of your relay. Everyone in a circle must use the same one.")
                .font(.orbitCaption).foregroundStyle(OrbitStyle.ink3)
            LabeledField(label: "Relay address", text: $relay, placeholder: "http://…onion", keyboard: .URL)
            Button("Use this relay") {
                if let clean { UserDefaults.standard.set(clean, forKey: "relay"); saved = true }
            }
            .buttonStyle(PillButtonStyle()).disabled(clean == nil || clean == AppModel.relay)
            if saved {
                Text("Saved. Close Orbit from the app switcher and open it again to connect to the new relay.")
                    .font(.orbitCaption).foregroundStyle(OrbitStyle.ink3)
            }
        }
        .padding(.horizontal, 22).padding(.top, 24)
    }
}

// MARK: - 11 Circles

struct CirclesPage: View {
    @EnvironmentObject var model: AppModel
    @Binding var selected: Int
    let close: () -> Void
    let onInvite: () -> Void
    @State private var text = ""
    @State private var removing: Member?

    private var circle: CircleSummary? { model.circles.indices.contains(selected) ? model.circles[selected] : nil }
    private var isInvite: Bool { text.trimmingCharacters(in: .whitespaces).hasPrefix("orbit1:") }

    var body: some View {
        PageFrame(title: "Circles", subtitle: "Each circle has its own key. Removing someone rotates it, so they can't read anything new.", close: close) {
            Spacer().frame(height: 18)
            if !model.circles.isEmpty {
                OrbitGroup {
                    ForEach(Array(model.circles.enumerated()), id: \.element.id) { i, c in
                        let sharing = c.members.filter { if case .paused = $0.sharing { return false } else { return true } }.count
                        GroupRow(title: c.name, subtitle: "\(c.members.count) \(c.members.count == 1 ? "person" : "people") · \(sharing) sharing",
                                 icon: "person.2.fill", tint: i == selected ? OrbitStyle.accentInk : OrbitStyle.ink2,
                                 tile: i == selected ? OrbitStyle.accentSoft : OrbitStyle.screen, divider: i > 0, onTap: { selected = i }) {
                            if i == selected { Image(systemName: "checkmark").font(.system(size: 15, weight: .bold)).foregroundStyle(OrbitStyle.accent) }
                        }
                    }
                }
                Spacer().frame(height: 12)
            }
            LabeledField(label: "New circle name, or paste an invite", text: $text, placeholder: "Name, or paste an invite")
            Button(isInvite ? "Join circle" : "Create circle") {
                let t = text.trimmingCharacters(in: .whitespaces)
                if isInvite { model.join(invite: t) } else { model.run { _ = try $0.createCircle(name: t) } }
                close()
            }
            .buttonStyle(PillButtonStyle()).disabled(text.trimmingCharacters(in: .whitespaces).isEmpty).padding(.top, 12)
            if let c = circle {
                SectionHeader(text: "In \(c.name)")
                OrbitGroup {
                    let mine = c.members.sorted { ($0.id == model.myId ? 1 : 0) < ($1.id == model.myId ? 1 : 0) }
                    ForEach(Array(mine.enumerated()), id: \.element.id) { i, m in
                        let me = m.id == model.myId
                        VStack(spacing: 0) {
                            if i > 0 { Hairline() }
                            HStack(spacing: 13) {
                                InitialsAvatar(initials: OrbitStyle.initials(m.displayName), color: Color(uiColor: OrbitStyle.uiColor(for: m.id)), size: 36)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(me ? "You" : m.displayName).font(.system(size: 16, weight: .semibold)).foregroundStyle(OrbitStyle.ink).lineLimit(1)
                                    Text(me ? "That's you" : m.lastSeenMs.map { "Updated " + ago($0) } ?? "Member")
                                        .font(.orbitCaption).foregroundStyle(OrbitStyle.ink3)
                                }
                                Spacer()
                                if !me {
                                    Button("Remove") { removing = m }.font(.system(size: 14, weight: .semibold)).foregroundStyle(OrbitStyle.sos).buttonStyle(.plain)
                                }
                            }
                            .padding(.vertical, 9)
                        }
                    }
                    GroupRow(title: "Invite to \(c.name)", subtitle: "A link that works for 24 hours", icon: "plus", divider: true, chevron: true, onTap: onInvite)
                }
            }
        } bottom: {
            if let c = circle {
                Button("Leave \(c.name)", role: .destructive) { model.run { try $0.leaveCircle(circleId: c.id) }; close() }
                    .font(.orbitButton).foregroundStyle(OrbitStyle.sos).frame(maxWidth: .infinity, minHeight: 44)
            }
        }
        .confirmationDialog(removing.map { "Remove \($0.displayName)?" } ?? "", isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }),
                            titleVisibility: .visible) {
            Button("Remove", role: .destructive) {
                if let m = removing, let c = circle { model.run { try $0.removeMember(circleId: c.id, memberId: m.id) } }
                removing = nil
            }
            Button("Cancel", role: .cancel) { removing = nil }
        } message: {
            Text("They stop seeing \(circle?.name ?? "this circle"), and the circle gets a new key so they can't read anything new.")
        }
    }

    private func ago(_ ms: UInt64) -> String {
        RelativeDateTimeFormatter().localizedString(for: Date(timeIntervalSince1970: Double(ms) / 1000), relativeTo: Date())
    }
}

// MARK: - 08 Invite

struct InvitePage: View {
    @EnvironmentObject var model: AppModel
    let circle: CircleSummary
    let close: () -> Void
    @State private var invite: String?
    @State private var until = Date().addingTimeInterval(86_400)
    @State private var failed: String?

    var body: some View {
        PageFrame(title: "Invite to \(circle.name)", subtitle: "Invites are valid for 24 hours. Share them only with the person you're inviting.", close: close) {
            HStack {
                Spacer()
                Group {
                    if let invite, let img = Self.qr(invite) {
                        Image(uiImage: img).interpolation(.none).resizable().scaledToFit().accessibilityLabel("Invite code")
                    } else if let failed {
                        Text(failed).foregroundStyle(OrbitStyle.sos).multilineTextAlignment(.center)
                    } else {
                        ProgressView()
                    }
                }
                .padding(18).frame(width: 250, height: 250)
                .background(RoundedRectangle(cornerRadius: 22).fill(.white))
                .overlay(RoundedRectangle(cornerRadius: 22).stroke(OrbitStyle.line, lineWidth: 1))
                .shadow(color: .black.opacity(0.15), radius: 14, y: 8)
                Spacer()
            }
            .padding(.top, 24)
            if let invite {
                ShareLink(item: invite) { Text("Share invite") }.buttonStyle(PillButtonStyle()).padding(.top, 22)
                TimelineView(.periodic(from: .now, by: 30)) { ctx in
                    let left = max(0, Int(until.timeIntervalSince(ctx.date) / 60))
                    HStack(spacing: 5) {
                        Image(systemName: "lock.fill").font(.system(size: 11))
                        Text("Expires in \(left / 60) h \(left % 60) m").font(.system(size: 13))
                    }
                    .foregroundStyle(OrbitStyle.ink3).frame(maxWidth: .infinity).padding(.top, 12)
                }
            }
        }
        .onAppear {
            do {
                invite = try model.client.createInvite(circleId: circle.id, validForS: 86_400, nowMs: AppModel.nowMs())
                until = Date().addingTimeInterval(86_400)
            } catch { failed = "\(error)" }
        }
    }

    static func qr(_ text: String) -> UIImage? {
        let f = CIFilter.qrCodeGenerator()
        f.message = Data(text.utf8)
        f.correctionLevel = "M"
        guard let out = f.outputImage, let cg = CIContext().createCGImage(out, from: out.extent) else { return nil }
        return UIImage(cgImage: cg)
    }
}

// MARK: - 07 Pause

struct PausePage: View {
    @EnvironmentObject var model: AppModel
    let close: () -> Void
    @State private var choice = "60"

    private var pausedUntil: UInt64?? { if case .paused(let u) = model.sharing { return .some(u) } else { return nil } }

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Button(action: close) {
                    Image(systemName: "chevron.left").font(.system(size: 16, weight: .semibold))
                        .frame(width: 36, height: 36).background(Circle().fill(OrbitStyle.screen2))
                }
                .foregroundStyle(OrbitStyle.ink).accessibilityLabel("Back")
                Spacer()
            }
            Spacer().frame(height: 40)
            Image(systemName: "pause.fill").font(.system(size: 34, weight: .bold)).foregroundStyle(.white)
                .frame(width: 86, height: 86)
                .background(Circle().fill(LinearGradient(colors: [Color(red: 0.64, green: 0.66, blue: 0.70), Color(red: 0.42, green: 0.45, blue: 0.50)], startPoint: .top, endPoint: .bottom)))
                .shadow(color: .black.opacity(0.2), radius: 14, y: 8)
            Text(pausedUntil != nil ? "Sharing paused" : "Pause sharing").font(.orbitScreenTitle).foregroundStyle(OrbitStyle.ink).padding(.top, 22)
            Text(pausedUntil != nil
                 ? "Your circles can't see where you are. They see “Paused”, never a fake location."
                 : "Your circles will see “Paused”, never a fake location. SOS and crash alerts still work.")
                .font(.orbitBody).foregroundStyle(OrbitStyle.ink2).multilineTextAlignment(.center).padding(.top, 8)
            if let until = pausedUntil {
                Hairline().padding(.top, 26)
                HStack {
                    Text("Resumes automatically").font(.orbitBody).foregroundStyle(OrbitStyle.ink2)
                    Spacer()
                    if let u = until {
                        Text(Date(timeIntervalSince1970: Double(u) / 1000), style: .relative).font(.system(size: 14.5, weight: .bold))
                    } else {
                        Text("when you resume").font(.system(size: 14.5, weight: .bold))
                    }
                }
                .foregroundStyle(OrbitStyle.ink).padding(.vertical, 14)
                Hairline()
            } else {
                Segmented(options: [("15", "15 min"), ("60", "1 hour"), ("tomorrow", "Until tomorrow")], selection: $choice).padding(.top, 26)
            }
            Spacer()
            if pausedUntil != nil {
                Button("Resume now") { model.run { try $0.resumeSharing() }; close() }.buttonStyle(PillButtonStyle())
            } else {
                Button("Pause sharing") {
                    let until: Date
                    switch choice {
                    case "15": until = Date().addingTimeInterval(15 * 60)
                    case "60": until = Date().addingTimeInterval(60 * 60)
                    default:
                        let cal = Calendar.current
                        let tomorrow = cal.date(byAdding: .day, value: 1, to: Date()) ?? Date()
                        until = cal.date(bySettingHour: 8, minute: 0, second: 0, of: tomorrow) ?? tomorrow
                    }
                    let ms = UInt64(until.timeIntervalSince1970 * 1000)
                    model.run { try $0.pauseSharing(untilMs: ms) }
                    close()
                }
                .buttonStyle(PillButtonStyle())
            }
        }
        .padding(.horizontal, 31).padding(.vertical, 12)
        .background(OrbitStyle.screen.ignoresSafeArea())
    }
}

// MARK: - 13 SOS active

struct SosActiveView: View {
    @EnvironmentObject var model: AppModel
    let started: Date?
    let hide: () -> Void
    @State private var hold: CGFloat = 0
    @State private var held = false
    static let holdSeconds = 2.0

    var body: some View {
        ZStack {
            LinearGradient(colors: [Color(red: 0.165, green: 0.059, blue: 0.071), Color(red: 0.071, green: 0.027, blue: 0.035)], startPoint: .top, endPoint: .bottom)
                .ignoresSafeArea()
            RadialGradient(colors: [OrbitStyle.sos.opacity(0.45), .clear], center: .center, startRadius: 0, endRadius: 320).ignoresSafeArea()
            VStack(spacing: 0) {
                HStack {
                    Button("Map", action: hide).font(.system(size: 16, weight: .semibold)).foregroundStyle(.white.opacity(0.8))
                    Spacer()
                }
                TimelineView(.periodic(from: .now, by: 1)) { ctx in
                    let s = started.map { max(0, Int(ctx.date.timeIntervalSince($0))) }
                    HStack(spacing: 6) {
                        Circle().fill(.white).frame(width: 7, height: 7)
                        Text("SOS ACTIVE" + (s.map { String(format: " · %d:%02d", $0 / 60, $0 % 60) } ?? ""))
                            .font(.system(size: 13, weight: .bold)).tracking(0.5)
                    }
                    .foregroundStyle(.white).padding(.horizontal, 12).padding(.vertical, 5)
                    .background(Capsule().fill(OrbitStyle.sos))
                }
                .padding(.top, 8)
                Text("Your circles can see you").font(.system(size: 23, weight: .bold)).foregroundStyle(.white).padding(.top, 16)
                Text("Your circles see your live, high-accuracy location until you stop. This works even while sharing is paused.")
                    .font(.orbitBody).foregroundStyle(.white.opacity(0.75)).multilineTextAlignment(.center).padding(.top, 8)
                VStack(spacing: 2) {
                    Text("STOP").font(.system(size: 34, weight: .heavy)).tracking(0.7)
                    Text("Hold to cancel").font(.system(size: 13)).opacity(0.7)
                }
                .foregroundStyle(.white)
                .frame(width: 162, height: 162)
                .background(Circle().fill(RadialGradient(colors: [Color(red: 0.23, green: 0.24, blue: 0.26), Color(red: 0.08, green: 0.09, blue: 0.10)],
                                                          center: .center, startRadius: 0, endRadius: 90)))
                .padding(14)
                // While held, the ring fills clockwise; letting go early resets it.
                .overlay(Circle().stroke(.white.opacity(0.25), lineWidth: 6))
                .overlay(Circle().trim(from: 0, to: hold).stroke(.white, style: StrokeStyle(lineWidth: 6, lineCap: .round)).rotationEffect(.degrees(-90)))
                .shadow(color: OrbitStyle.sos.opacity(0.6), radius: 24)
                .onLongPressGesture(minimumDuration: Self.holdSeconds, perform: {
                    held = true
                    UINotificationFeedbackGenerator().notificationOccurred(.warning)
                    model.run { try $0.cancelSos() }
                }, onPressingChanged: { pressing in
                    if pressing { held = false; withAnimation(.linear(duration: Self.holdSeconds)) { hold = 1 } }
                    else if !held { withAnimation(.easeOut(duration: 0.25)) { hold = 0 } }
                })
                .accessibilityLabel("Stop SOS, hold to cancel")
                .padding(.top, 34)
                VStack(spacing: 8) {
                    ForEach(model.circles, id: \.id) { c in
                        HStack(spacing: 10) {
                            Image(systemName: "person.2.fill").font(.system(size: 13)).foregroundStyle(.white.opacity(0.8))
                            Text(c.name).font(.system(size: 15, weight: .semibold)).foregroundColor(.white)
                            + Text(" · \(c.members.count) \(c.members.count == 1 ? "person" : "people")").font(.system(size: 15)).foregroundColor(.white.opacity(0.6))
                            Spacer()
                            Text("seeing you live").font(.system(size: 12)).foregroundStyle(.white.opacity(0.6))
                        }
                        .padding(.horizontal, 14).padding(.vertical, 12)
                        .background(RoundedRectangle(cornerRadius: 12).fill(.white.opacity(0.07)))
                    }
                }
                .padding(.top, 34)
                Spacer()
                Text("Location updates every few seconds over Tor").font(.system(size: 12.5)).foregroundStyle(.white.opacity(0.55))
            }
            .padding(.horizontal, 24).padding(.vertical, 12)
        }
    }
}
