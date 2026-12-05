import BackgroundTasks
import Foundation
import Shared

/// Background app refresh, best effort (iOS decides when, and not at all after the user swipes the app away or turns
/// Background App Refresh off): reminders due soon follow live delays (their notification moves), and disruption
/// alerts are checked about hourly. The schedule comes from Kotlin (`IosApp.backgroundRefreshDelay()`).
enum BackgroundRefresh {
    /// Also listed under BGTaskSchedulerPermittedIdentifiers in project.yml.
    static let identifier = "app.postauto.refresh"

    /// Call once, before the app finishes launching.
    static func register() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: identifier, using: nil) { task in
            guard let refresh = task as? BGAppRefreshTask else {
                task.setTaskCompleted(success: false)
                return
            }
            handle(refresh)
        }
    }

    /// Asks for the next run when there is something to do (replaces an earlier request), else cancels it. Call after
    /// a change to reminders or the disruption-alerts setting, and when the app goes to the background.
    static func sync() {
        let delay = IosApp.shared.backgroundRefreshDelay()
        guard delay >= 0 else {
            BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: identifier)
            return
        }
        let request = BGAppRefreshTaskRequest(identifier: identifier)
        request.earliestBeginDate = Date(timeIntervalSinceNow: TimeInterval(delay))
        do {
            try BGTaskScheduler.shared.submit(request)
        } catch {
            // Simulator, or Background App Refresh turned off: nothing to do.
            Bridge.shared.logInfo(tag: "refresh", message: "background refresh not scheduled: \(error)")
        }
    }

    private static func handle(_ task: BGAppRefreshTask) {
        let work = Task { @MainActor in
            try? await IosApp.shared.backgroundRefresh()
            // Each run asks for the next one (after this run's changes).
            sync()
            task.setTaskCompleted(success: !Task.isCancelled)
        }
        task.expirationHandler = { work.cancel() }
    }
}
