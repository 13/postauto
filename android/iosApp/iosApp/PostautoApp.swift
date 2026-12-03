import SwiftUI
import Shared
import UserNotifications

@main
struct PostautoApp: App {
    @State private var model: AppModel
    @Environment(\.scenePhase) private var scenePhase
    private static let notifications = ForegroundNotifications()

    init() {
        UNUserNotificationCenter.current().delegate = Self.notifications
        IosApp.shared.start()
        _model = State(initialValue: AppModel())
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environment(model)
                .preferredColorScheme(model.colorScheme)
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { IosApp.shared.resumed() }
            // Bus positions are only polled while the app is on screen.
            model.vm.setVisible(visible: phase == .active)
        }
    }
}

/// Shows a reminder as a banner also while the app is open (iOS hides notifications of the foreground app by default).
final class ForegroundNotifications: NSObject, UNUserNotificationCenterDelegate {
    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification
    ) async -> UNNotificationPresentationOptions {
        [.banner, .list, .sound]
    }
}
