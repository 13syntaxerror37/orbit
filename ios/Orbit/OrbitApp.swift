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

    private var valid: Bool {
        let r = relay.trimmingCharacters(in: .whitespaces)
        let onion = r.range(of: #"^http://[a-z2-7]{56}\.onion(:\d+)?/?$"#, options: .regularExpression) != nil
        let local = r.range(of: #"^http://(127\.0\.0\.1|localhost):\d+/?$"#, options: .regularExpression) != nil
        return !name.trimmingCharacters(in: .whitespaces).isEmpty && (onion || local)
    }

    var body: some View {
        Form {
            Section {
                Text("Welcome to Orbit").font(.largeTitle).bold()
                Text("Orbit shares your location only with circles you choose to join. You'll always see when you're sharing, and you can pause or leave at any time.")
            }
            Section("You") { TextField("Your name", text: $name) }
            Section {
                TextField("Relay address (http://…onion)", text: $relay)
                    .textInputAutocapitalization(.never).autocorrectionDisabled()
            } header: { Text("Relay") } footer: { Text("Everyone in a circle must use the same relay.") }
            Button("Continue") {
                UserDefaults.standard.set(name.trimmingCharacters(in: .whitespaces), forKey: "displayName")
                UserDefaults.standard.set(relay.trimmingCharacters(in: .whitespaces), forKey: "relay")
                done()
            }.disabled(!valid)
        }
    }
}
