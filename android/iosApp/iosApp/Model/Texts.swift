import Foundation
import SwiftUI
import Shared

// Words for the shared display values. Keys and texts come from Localizable.xcstrings (generated from shared/strings).

/// A localized text; with arguments for `%1$@` (String) and `%1$lld` (Int64) placeholders and plurals.
func L(_ key: String, _ args: CVarArg...) -> String {
    let format = NSLocalizedString(key, comment: "")
    return args.isEmpty ? format : String(format: format, locale: Locale.current, arguments: args)
}

enum Texts {
    static func time(_ t: Kotlinx_datetimeLocalDateTime) -> String { Bridge.shared.hm(t: t) }

    /// "now" / "7 min", or nil an hour or more ahead, departed, or on another day (rows then show only the time).
    static func countdown(now: Kotlinx_datetimeLocalDateTime, to t: Kotlinx_datetimeLocalDateTime) -> String? {
        guard let m = Bridge.shared.countdown(now: now, t: t)?.int64Value else { return nil }
        return m == 0 ? L("now_short") : L("minutes_short", m)
    }

    static func duration(_ c: Connection) -> String? {
        guard let p = Bridge.shared.durationParts(c: c) else { return nil }
        return p.hours == 0 ? L("minutes_short", p.minutes) : L("hours_minutes", p.hours, String(format: "%02lld", p.minutes))
    }

    static func transfers(_ n: Int32) -> String { n == 0 ? L("direct") : L("transfers", Int64(n)) }

    static func day(_ date: Kotlinx_datetimeLocalDate, today: Kotlinx_datetimeLocalDate) -> String {
        switch Bridge.shared.dayKind(date: date, today: today) {
        case .today: return L("today")
        case .tomorrow: return L("tomorrow")
        default: return Bridge.shared.day(d: date).formatted(date: .abbreviated, time: .omitted)
        }
    }

    /// A board's day header: "Today", "Tomorrow", "Yesterday, Fri, Dec 4" or "Thu, Dec 3" (as on Android).
    static func dayHeader(_ date: Kotlinx_datetimeLocalDate, today: Kotlinx_datetimeLocalDate) -> String {
        let weekdayDate = Bridge.shared.day(d: date).formatted(.dateTime.weekday(.abbreviated).day().month(.abbreviated))
        switch Bridge.shared.dayKind(date: date, today: today) {
        case .today: return L("today")
        case .tomorrow: return L("tomorrow")
        case .yesterday: return L("day_with_date", L("yesterday"), weekdayDate)
        default: return weekdayDate
        }
    }

    /// "Sat, Dec 12", as on Android.
    static func weekdayDate(_ d: Kotlinx_datetimeLocalDate) -> String {
        Bridge.shared.day(d: d).formatted(.dateTime.weekday(.abbreviated).day().month(.abbreviated))
    }

    static func shortDate(_ d: Kotlinx_datetimeLocalDate) -> String {
        Bridge.shared.day(d: d).formatted(date: .numeric, time: .omitted)
    }

    static func distance(_ meters: Int32) -> String {
        Bridge.shared.distance(meters: meters, separator: L("decimal_separator")) // the app language's, as on Android
    }

    static func nearbyProblem(_ reason: NearbyStateReason) -> String {
        switch reason {
        case .noLocation: return L("nearby_no_location")
        case .noTimetable: return L("nearby_no_timetable")
        case .noneClose: return L("nearby_none")
        default: return L("nearby_denied")
        }
    }

    /// Symbol of an address or POI row; stops use their section's symbol.
    static func placeSymbol(_ station: Station) -> String {
        switch station.kind {
        case .poi: return "flag"
        case .location: return "location.circle"
        default: return "house"
        }
    }

    /// "Platform 5" / "Track 5", or "Platform 5 (instead of 3)" when the platform changed.
    static func platform(_ mode: Mode, _ platform: String, planned: String?) -> String {
        if Bridge.shared.platformChanged(platform: platform, plannedPlatform: planned), let planned {
            return L(mode == Mode.train ? "track_changed" : "platform_changed", platform, planned)
        }
        return L(mode == Mode.train ? "track" : "platform", platform)
    }

    /// The app language ("de", "it", "en") for texts that come in several languages from the feed.
    static var language: String { Bundle.main.preferredLocalizations.first.map { String($0.prefix(2)) } ?? "en" }

    /// "⚠ <title>" (+ " · until <date>") for a stop-level service alert, nil when the stop has none.
    static func stationAlert(_ vm: MainViewModel, _ station: Station, now: Kotlinx_datetimeLocalDateTime) -> String? {
        guard let alert = vm.stationAlert(id: station.id) else { return nil }
        let until = Bridge.shared.alertUntil(a: alert, now: now).map { " · " + L("alert_until", shortDate($0)) } ?? ""
        return "⚠ " + Bridge.shared.alertTitle(a: alert, lang: language) + until
    }

    /// Where the vehicle of a ride is: "Bus is 2 stops away", "Train is at X" or "Bus is heading to X".
    static func vehicle(_ v: VehicleView, mode: Mode) -> String {
        let name = L(mode == Mode.train ? "vehicle_train" : (mode == Mode.cableway ? "vehicle_cableway" : "vehicle_bus"))
        let line: String
        switch Bridge.shared.vehicleLine(v: v) {
        case .stopsAway: line = L("vehicle_stops_away", name, Int64(v.stopsAway))
        case .at: line = L("vehicle_at", name, v.state.name)
        default: line = L("vehicle_heading", name, v.state.name)
        }
        // No GPS: placed by its live times, and said so.
        if v.fromTimes { return line + " · " + L("estimated_position") }
        return Bridge.shared.positionIsOld(state: v.state) ? line + " " + L("position_time", time(v.state.at)) : line
    }

    /// Header of the result list: where the times come from.
    static func source(_ s: UiState, validTo: Kotlinx_datetimeLocalDate?) -> String? {
        if s.source == Source.live {
            let t = s.fetchedAt.map(time) ?? ""
            return L("live_updated", t) + (s.stale ? " · " + L("live_stale") : "")
        }
        guard s.source == Source.offline || s.liveLoading else { return nil }
        var text = s.delaysAt.map { L("offline_with_delays", time($0)) } ?? L("offline_timetable")
        if s.liveLoading { text += " · " + L("live_loading") } else if let v = validTo { text += " · " + L("valid_until", shortDate(v)) }
        return text
    }
}

extension Color {
    /// 0xAARRGGBB from Kotlin (`lineColorArgb`), so a line has the same colour as on Android.
    init(argb: Int64) {
        self.init(
            .sRGB,
            red: Double((argb >> 16) & 0xFF) / 255,
            green: Double((argb >> 8) & 0xFF) / 255,
            blue: Double(argb & 0xFF) / 255,
            opacity: Double((argb >> 24) & 0xFF) / 255
        )
    }

    static let late = Color.red
    static let onTime = Color.green
}

extension Mode {
    var symbol: String {
        switch self {
        case .train: return "tram.fill"
        case .cableway: return "cablecar.fill"
        case .walk: return "figure.walk"
        default: return "bus.fill"
        }
    }
}
