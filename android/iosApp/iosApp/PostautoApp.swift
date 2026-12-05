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
        BackgroundRefresh.register()
        BackgroundRefresh.sync()
        _model = State(initialValue: AppModel())
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environment(model)
                .preferredColorScheme(model.colorScheme)
                // A tap on the widget or a Live Activity: its board.
                .onOpenURL { url in
                    if let link = BoardLink.parse(url) { model.vm.openBoardByIds(fromId: link.from, toId: link.to) }
                }
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active {
                IosApp.shared.resumed()
                WidgetConfigs.report() // a widget may have been added or set to another favourite meanwhile
            }
            if phase == .background {
                WidgetConfigs.report() // then asks for the next background refresh
                BackgroundRefresh.sync()
            }
            // Bus positions are only polled while the app is on screen.
            model.vm.setVisible(visible: phase == .active)
        }
    }
}

/// Shows a reminder as a banner also while the app is open (iOS hides notifications of the foreground app by default),
/// and opens the board of a tapped reminder or disruption alert (as on Android).
final class ForegroundNotifications: NSObject, UNUserNotificationCenterDelegate {
    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification
    ) async -> UNNotificationPresentationOptions {
        [.banner, .list, .sound]
    }

    /// Keys from Kotlin (`NOTIFICATION_FROM`, `NOTIFICATION_TO` in IosReminderAlarms.kt).
    func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse) async {
        guard response.actionIdentifier == UNNotificationDefaultActionIdentifier else { return }
        let info = response.notification.request.content.userInfo
        guard let from = info["from"] as? String else { return }
        let to = info["to"] as? String
        await MainActor.run { IosApp.shared.viewModel.openBoardByIds(fromId: from, toId: to) }
    }
}
