import BackgroundTasks
import Foundation
import Shared

/// Background app refresh for disruption alerts: about hourly at best, when iOS allows it (best effort; iOS decides
/// when, and not at all after the user swipes the app away or turns Background App Refresh off).
enum DisruptionRefresh {
    /// Also listed under BGTaskSchedulerPermittedIdentifiers in project.yml.
    static let identifier = "app.postauto.disruptions"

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

    /// Asks for the next run in about an hour when [on] (replaces an earlier request), else cancels it.
    static func sync(on: Bool) {
        guard on else {
            BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: identifier)
            return
        }
        let request = BGAppRefreshTaskRequest(identifier: identifier)
        request.earliestBeginDate = Date(timeIntervalSinceNow: 60 * 60)
        do {
            try BGTaskScheduler.shared.submit(request)
        } catch {
            // Simulator, or Background App Refresh turned off: nothing to do.
            Bridge.shared.logInfo(tag: "disruptions", message: "background refresh not scheduled: \(error)")
        }
    }

    private static func handle(_ task: BGAppRefreshTask) {
        // Each run asks for the next one.
        sync(on: IosApp.shared.disruptionAlertsOn)
        let work = Task { @MainActor in
            try? await IosApp.shared.checkDisruptions()
            task.setTaskCompleted(success: !Task.isCancelled)
        }
        task.expirationHandler = { work.cancel() }
    }
}
