import ActivityKit
import Foundation

/// A Live Activity for a ride with a departure reminder. Started, updated and ended by the app
/// (iosApp/Model/HomeWidgets.swift), drawn by the widget extension (Widgets/RideLiveActivity.swift).
/// This file is in both targets.
struct RideAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        /// When the bus leaves by the last known live time (the timetable time without one).
        var expected: Date
        /// Minutes late; 0 when on time or unknown.
        var delayMinutes: Int
        var cancelled: Bool
    }

    /// The reminder's key (Kotlin `Reminder.key`).
    var key: String
    var line: String
    /// The line's colour, 0xRRGGBB.
    var color: Int
    var destination: String
    /// Where the ride starts.
    var stop: String
    var planned: Date
    /// The stop the ride leaves from: tapping the activity opens its board. Optional, so an activity started by an
    /// older build still decodes.
    var stationId: String?
}
