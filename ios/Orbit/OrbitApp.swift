import BackgroundTasks
import SwiftUI

@main
struct OrbitApp: App {
    @State private var configured = AppModel.isConfigured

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

    var body: some Scene {
        WindowGroup {
            if configured {
                RootView()
            } else {
                SetupView { configured = true }
            }
        }
    }
}

struct RootView: View {
    @StateObject private var model = AppModel.shared
    @Environment(\.scenePhase) private var phase

    var body: some View {
        ContentView()
            .environmentObject(model)
            .onOpenURL { url in model.join(invite: url.absoluteString) }
            .onChange(of: phase) { p in
                model.setForeground(p == .active)
                if p == .background { model.scheduleBackgroundSync() }
            }
    }
}

/// First launch: who you are and which relay your circle uses.
struct SetupView: View {
    let done: () -> Void
    @State private var name = ""
    @State private var relay = "http://"

    /// The Rust core tidies pasted/typed addresses (doubled http://, capitals, spaces, trailing /).
    private var cleanRelay: String? { normalizeRelayAddress(input: relay) }

    private var valid: Bool {
        !name.trimmingCharacters(in: .whitespaces).isEmpty && cleanRelay != nil
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Image(systemName: "location.fill").font(.system(size: 30, weight: .semibold)).foregroundStyle(.white)
                .frame(width: 64, height: 64).background(RoundedRectangle(cornerRadius: 22).fill(OrbitStyle.accent))
                .padding(.bottom, 8)
            Text("Welcome to Orbit").font(.largeTitle.bold())
            Text("Share your location privately with the people you choose. End-to-end encrypted and routed through Tor. You'll always see when you're sharing, and you can pause any time.")
                .foregroundStyle(.secondary)
            TextField("Your name", text: $name).textFieldStyle(RoundedFieldStyle()).padding(.top, 12)
            TextField("Relay address (http://…onion)", text: $relay).textFieldStyle(RoundedFieldStyle())
                .textInputAutocapitalization(.never).autocorrectionDisabled().keyboardType(.URL)
            if relay.count > "http://".count && cleanRelay == nil {
                Text("That doesn't look like a relay address yet. It should end in .onion")
                    .font(.footnote).foregroundStyle(.red)
            }
            Text("Everyone in a circle uses the same relay. It only stores encrypted data it can't read.")
                .font(.footnote).foregroundStyle(.secondary)
            Spacer()
            Button("Continue") {
                UserDefaults.standard.set(name.trimmingCharacters(in: .whitespaces), forKey: "displayName")
                UserDefaults.standard.set(cleanRelay ?? relay, forKey: "relay")
                done()
            }
            .buttonStyle(PillButtonStyle(color: valid ? OrbitStyle.accent : .gray.opacity(0.5))).disabled(!valid)
        }
        .padding(.horizontal, 28).padding(.vertical, 40)
    }
}
