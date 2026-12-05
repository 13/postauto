import ActivityKit
import Foundation
import Shared
import WidgetKit

/// The widgets' data. Kotlin builds it (`IosApp.refreshWidget`, `WidgetBundle` in `WidgetSnapshot.kt`) and calls
/// this through `IosApp.shared.widgetSink`; it only writes the JSON where the widget extension reads it.
enum WidgetData {
    static func write(_ json: String) {
        guard let url = AppGroup.snapshotURL else {
            Bridge.shared.logInfo(tag: "widget", message: "no App Group container")
            return
        }
        do {
            try Data(json.utf8).write(to: url, options: .atomic)
            WidgetCenter.shared.reloadAllTimelines()
        } catch {
            Bridge.shared.logInfo(tag: "widget", message: "write failed")
        }
    }
}

/// Tells Kotlin which widgets are on the home and lock screens: whether there are any (background refreshes keep
/// them current) and the favourites those set to one show (loaded besides the automatic choice).
@MainActor
enum WidgetConfigs {
    static func report() {
        WidgetCenter.shared.getCurrentConfigurations { result in
            guard case .success(let widgets) = result else { return }
            let keys = widgets.compactMap { $0.widgetConfigurationIntent(of: SelectFavoriteIntent.self)?.favorite?.id }
            let shown = !widgets.isEmpty
            Task { @MainActor in
                IosApp.shared.setWidgets(shown: shown, favoriteKeys: keys)
                BackgroundRefresh.sync()
            }
        }
    }
}

/// Live Activities for rides with a departure reminder (lock screen and Dynamic Island, drawn by the widget
/// extension). Kotlin decides which rides and their live times (`IosApp.rideActivities()`); this starts one when a
/// reminder is set, updates it when the app sees a new live time and ends it when the reminder is removed or the bus
/// has left. Without the app running, the activity turns "Departed" by itself (stale date).
@MainActor
enum RideActivities {
    /// Reminder keys that already got an activity: one the user swiped away does not come back.
    private static let startedKey = "rideActivitiesStarted"

    /// A Live Activity lasts at most 8 hours; a ride further away gets one when the app is opened closer to it.
    private static let horizon: TimeInterval = 8 * 3600

    /// Call when the reminders change, on the minute tick and when Kotlin reports a new live time.
    static func sync() {
        let rides = IosApp.shared.rideActivities()
        var byKey: [String: RideActivity] = [:]
        for ride in rides where byKey[ride.key] == nil { byKey[ride.key] = ride }

        let running = Activity<RideAttributes>.activities
        for activity in running {
            if let ride = byKey[activity.attributes.key] {
                let content = content(for: ride)
                if activity.content.state != content.state {
                    Task { await activity.update(content) }
                }
            } else {
                // Reminder removed, or the bus has left.
                Task { await activity.end(nil, dismissalPolicy: .immediate) }
            }
        }

        let defaults = UserDefaults.standard
        var started = Set(defaults.stringArray(forKey: startedKey) ?? []).intersection(Set(byKey.keys))
        let runningKeys = Set(running.map { $0.attributes.key })
        if ActivityAuthorizationInfo().areActivitiesEnabled {
            let now = Date()
            for ride in rides where !started.contains(ride.key) && !runningKeys.contains(ride.key) && !ride.cancelled {
                guard Date(timeIntervalSince1970: ride.expected).timeIntervalSince(now) < horizon else { continue }
                do {
                    _ = try Activity<RideAttributes>.request(
                        attributes: attributes(for: ride),
                        content: content(for: ride),
                        pushType: nil
                    )
                    started.insert(ride.key)
                } catch {
                    Bridge.shared.logInfo(tag: "activity", message: "start failed: \(error.localizedDescription)")
                }
            }
        }
        defaults.set(Array(started), forKey: startedKey)
    }

    private static func attributes(for ride: RideActivity) -> RideAttributes {
        RideAttributes(
            key: ride.key,
            line: ride.line,
            color: Int(ride.color),
            destination: ride.destination,
            stop: ride.stop,
            planned: Date(timeIntervalSince1970: ride.planned),
            stationId: ride.stationId
        )
    }

    private static func content(for ride: RideActivity) -> ActivityContent<RideAttributes.ContentState> {
        let expected = Date(timeIntervalSince1970: ride.expected)
        let state = RideAttributes.ContentState(
            expected: expected,
            delayMinutes: Int(ride.delayMinutes),
            cancelled: ride.cancelled
        )
        // From a minute after leaving, the views say "Departed" even if the app is not opened again.
        return ActivityContent(state: state, staleDate: expected.addingTimeInterval(60))
    }
}
