import BackgroundTasks
import SwiftUI

@main
struct OrbitApp: App {
    @StateObject private var model = AppModel.shared
    @Environment(\.scenePhase) private var phase

    init() {
        // Periodic background sync when nothing is moving. iOS decides the
        // exact time and batches it with other apps (cheap on battery).
        BGTaskScheduler.shared.register(forTaskWithIdentifier: "app.orbit.sync", using: nil) { task in
            AppModel.shared.scheduleBackgroundSync()
            let work = Task.detached { await AppModel.shared.sync() }
            task.expirationHandler = { work.cancel() }
            Task { _ = await work.value; task.setTaskCompleted(success: true) }
        }
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environmentObject(model)
                .onOpenURL { url in model.join(invite: url.absoluteString) }
        }
        .onChange(of: phase) { p in
            model.setForeground(p == .active)
            if p == .background { model.scheduleBackgroundSync() }
        }
    }
}
