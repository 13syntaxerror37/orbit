import BackgroundTasks
import SwiftUI

@main
struct OrbitApp: App {
    @State private var configured = AppModel.isConfigured
    /// Relay from a tapped setup link (orbit://relay/<address>).
    @State private var linkedRelay: String?

    init() {
        // Periodic background sync when nothing is moving. iOS decides the
        // exact time and batches it with other apps (cheap on battery).
        BGTaskScheduler.shared.register(forTaskWithIdentifier: "app.orbit.sync", using: nil) { task in
            guard AppModel.isConfigured else { task.setTaskCompleted(success: true); return }
            Task { @MainActor in
                AppModel.shared.scheduleBackgroundSync()
                await AppModel.shared.sync()
                task.setTaskCompleted(success: true)
            }
        }
    }

    /// Settings → Appearance: "system", "light" or "dark".
    @AppStorage("appearance") private var appearance = "system"

    var body: some Scene {
        WindowGroup {
            Group {
                if configured {
                    RootView()
                } else {
                    SetupView(linkedRelay: $linkedRelay) { configured = true }
                        .onOpenURL { url in linkedRelay = relayFromLink(link: url.absoluteString) ?? linkedRelay }
                }
            }
            .preferredColorScheme(Appearance.scheme(appearance))
        }
    }
}

struct RootView: View {
    @StateObject private var model = AppModel.shared
    @Environment(\.scenePhase) private var phase
    @State private var askRelay: String?
    @State private var relaySwitched = false

    var body: some View {
        ContentView()
            .environmentObject(model)
            .onOpenURL { url in
                if let r = relayFromLink(link: url.absoluteString) {
                    if r != AppModel.relay { askRelay = r }
                } else {
                    model.join(invite: url.absoluteString)
                }
            }
            .alert("Switch relay?", isPresented: Binding(get: { askRelay != nil }, set: { if !$0 { askRelay = nil } })) {
                Button("Switch") {
                    if let r = askRelay { UserDefaults.standard.set(r, forKey: "relay") }
                    askRelay = nil
                    relaySwitched = true
                }
                Button("Cancel", role: .cancel) { askRelay = nil }
            } message: {
                Text("This link sets your relay to \(askRelay ?? ""). Everyone in your circles needs to use the same relay.")
            }
            .alert("Relay saved", isPresented: $relaySwitched) { Button("OK") {} } message: {
                Text("Close Orbit from the app switcher and open it again to connect to the new relay.")
            }
            .onChange(of: phase) { p in
                // .inactive is still on screen (a permission prompt, Control
                // Center): keep the live dot moving until we're really hidden.
                model.setForeground(p != .background)
                if p == .background { model.scheduleBackgroundSync() }
            }
    }
}

/// First launch: who you are and which relay your circle uses.
struct SetupView: View {
    @Binding var linkedRelay: String?
    let done: () -> Void
    @State private var name = ""
    @State private var relay = "http://"
    @State private var editRelay = false

    /// The Rust core tidies pasted/typed addresses (doubled http://, capitals, spaces, trailing /).
    private var cleanRelay: String? {
        if let l = linkedRelay, !editRelay { return l }
        return normalizeRelayAddress(input: relay)
    }

    private var valid: Bool {
        !name.trimmingCharacters(in: .whitespaces).isEmpty && cleanRelay != nil
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Image(systemName: "location.fill").font(.system(size: 30, weight: .semibold)).foregroundStyle(.white)
                .frame(width: 62, height: 62).background(RoundedRectangle(cornerRadius: 19).fill(OrbitStyle.accent))
                .padding(.bottom, 8)
            Text("Welcome to Orbit").font(.orbitScreenTitle).tracking(-0.78).foregroundStyle(OrbitStyle.ink)
            Text("Share your location privately with the people you choose. End-to-end encrypted and routed through Tor. You'll always see when you're sharing, and you can pause any time.")
                .font(.orbitBody).lineSpacing(6).foregroundStyle(OrbitStyle.ink2)
            TextField("Your name", text: $name).textFieldStyle(RoundedFieldStyle()).padding(.top, 12)
            if let l = linkedRelay, !editRelay {
                HStack(spacing: 10) {
                    Image(systemName: "checkmark.circle.fill").foregroundStyle(OrbitStyle.accentInk)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Relay set from your link").fontWeight(.semibold)
                        Text(l.replacingOccurrences(of: "http://", with: "")).font(.footnote).foregroundStyle(.secondary).lineLimit(1).truncationMode(.middle)
                    }
                    Spacer()
                    Button("Change") { relay = l; editRelay = true }
                }
                .padding(14).background(RoundedRectangle(cornerRadius: 15).fill(OrbitStyle.screen2))
            } else {
                TextField("Relay address (http://…onion)", text: $relay).textFieldStyle(RoundedFieldStyle())
                    .textInputAutocapitalization(.never).autocorrectionDisabled().keyboardType(.URL)
            }
            if relay.count > "http://".count && cleanRelay == nil {
                Text("That doesn't look like a relay address yet. It should end in .onion")
                    .font(.footnote).foregroundStyle(.red)
            }
            Text("Everyone in a circle uses the same relay. It only stores encrypted data it can't read.")
                .font(.orbitCaption).foregroundStyle(OrbitStyle.ink3)
            Spacer()
            Button("Continue") {
                UserDefaults.standard.set(name.trimmingCharacters(in: .whitespaces), forKey: "displayName")
                UserDefaults.standard.set(cleanRelay ?? relay, forKey: "relay")
                done()
            }
            .buttonStyle(PillButtonStyle()).disabled(!valid)
        }
        .padding(.horizontal, 28).padding(.vertical, 40)
        .background(OrbitStyle.screen.ignoresSafeArea())
    }
}
