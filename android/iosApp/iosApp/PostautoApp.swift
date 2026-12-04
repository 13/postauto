import SwiftUI
import Shared
import UserNotifications

@main
struct PostautoApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
    @State private var model: AppModel
    @Environment(\.scenePhase) private var scenePhase
    private static let notifications = ForegroundNotifications()

    init() {
        UNUserNotificationCenter.current().delegate = Self.notifications
        // Kotlin calls these on the main thread: the widget's data changed; a ride's live time changed.
        IosApp.shared.widgetSink = { json in WidgetData.write(json) }
        IosApp.shared.ridesChanged = { _ = Task { @MainActor in RideActivities.sync() } }
        IosApp.shared.start()
        // Background tasks must be registered before launch finishes.
        DisruptionRefresh.register()
        DisruptionRefresh.sync(on: IosApp.shared.disruptionAlertsOn)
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
            if phase == .background { DisruptionRefresh.sync(on: model.disruptionAlerts) }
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
