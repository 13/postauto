import Foundation
import SwiftUI

// The widget extension does not link the Kotlin framework: it reads the JSON the app writes into the App Group
// container and takes its words from the app's String Catalog (also in this target).

/// The widgets' file: Kotlin's `WidgetBundle.json()` (shared/src/commonMain/kotlin/app/postauto/presentation/
/// WidgetSnapshot.kt). The rows of widgets left on "Automatic", of each favourite a widget is set to, and the choices.
struct WidgetFile: Decodable {
    let version: Int
    let auto: Snapshot
    /// By favourite key (`FavoriteEntity.id`).
    let snapshots: [String: Snapshot]

    /// Nil before the app first wrote one (or for another version).
    static func load() -> WidgetFile? {
        guard let url = AppGroup.snapshotURL, let data = try? Data(contentsOf: url) else { return nil }
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .secondsSince1970
        guard let f = try? decoder.decode(WidgetFile.self, from: data), f.version == Snapshot.supportedVersion else { return nil }
        return f
    }
}

/// Kotlin's `WidgetSnapshot.json()`: keep the field names in step. Times are seconds since 1970.
struct Snapshot: Codable {
    struct Row: Codable {
        let line: String
        /// 0xRRGGBB
        let color: Int
        /// Destination, or the direction of a connection's first ride.
        let text: String
        let planned: Date
        let expected: Date?
        /// A connection's arrival.
        let arrival: Date?
        /// Minutes late (negative: early); nil when only the timetable is known.
        let delay: Int?
        let cancelled: Bool

        var leaves: Date { expected ?? planned }
    }

    let version: Int
    /// "From → To" or the stop; nil when the app has nothing to show (no favourite, no search).
    let title: String?
    let live: Bool
    let fetchedAt: Date?
    let delaysAt: Date?
    let rows: [Row]
    /// The board's stops: tapping the widget opens it.
    var fromId: String? = nil
    var toId: String? = nil

    static let supportedVersion = 2

    /// What a widget set to [favorite] shows (nil: "Automatic"); nil before the app first wrote the file.
    static func load(for favorite: FavoriteEntity?) -> Snapshot? {
        guard let file = WidgetFile.load() else { return nil }
        guard let favorite else { return file.auto }
        if let s = file.snapshots[favorite.id] { return s }
        // Chosen, but the app has not loaded it yet: its name and "open postauto to update".
        return Snapshot(version: supportedVersion, title: favorite.title, live: false, fetchedAt: nil, delaysAt: nil, rows: [])
    }

    var link: URL? { fromId.flatMap { BoardLink.url(from: $0, to: toId) } }

    /// Rows still worth showing at `date`: until a minute after the bus actually leaves (as on Android).
    func upcoming(at date: Date) -> [Row] {
        rows.filter { date < $0.leaves.addingTimeInterval(60) }
    }

    /// Older than this, the widget asks to open the app instead of showing it.
    static let maxAge: TimeInterval = 6 * 3600

    func isOld(at date: Date) -> Bool {
        guard let fetchedAt else { return true }
        return date.timeIntervalSince(fetchedAt) > Snapshot.maxAge
    }

    /// For the widget gallery.
    static var preview: Snapshot {
        let now = Date()
        func row(_ minutes: Double, _ line: String, _ color: Int, _ text: String, delay: Int?) -> Row {
            let planned = now.addingTimeInterval(minutes * 60)
            return Row(
                line: line, color: color, text: text, planned: planned,
                expected: delay.map { planned.addingTimeInterval(Double($0) * 60) },
                arrival: nil, delay: delay, cancelled: false
            )
        }
        return Snapshot(
            version: supportedVersion,
            title: L("widget_preview_stop"),
            live: true,
            fetchedAt: now,
            delaysAt: nil,
            rows: [
                row(4, "201", 0x1565C0, L("widget_preview_dest1"), delay: 2),
                row(12, "110", 0x2E7D32, L("widget_preview_dest2"), delay: 0),
                row(27, "R", 0xB71C1C, L("widget_preview_dest3"), delay: nil),
                row(34, "201", 0x1565C0, L("widget_preview_dest1"), delay: nil),
            ]
        )
    }
}

/// A localized text from the app's String Catalog; with arguments for `%1$@` (String) and `%1$lld` (Int64).
func L(_ key: String, _ args: CVarArg...) -> String {
    let format = NSLocalizedString(key, comment: "")
    return args.isEmpty ? format : String(format: format, locale: Locale.current, arguments: args)
}

/// "07:05", as in the app.
func hm(_ date: Date) -> String {
    hmFormatter.string(from: date)
}

private let hmFormatter: DateFormatter = {
    let f = DateFormatter()
    f.locale = Locale(identifier: "en_US_POSIX")
    f.dateFormat = "HH:mm"
    return f
}()

/// "now" / "7 min" (whole minutes, as in the app), or nil an hour or more ahead.
func countdown(from now: Date, to date: Date) -> String? {
    let minutes = Int((date.timeIntervalSince(now) / 60).rounded(.up))
    if minutes >= 60 { return nil }
    return minutes <= 0 ? L("now_short") : L("minutes_short", Int64(minutes))
}

extension Color {
    /// 0xRRGGBB, as Kotlin gives a line's colour.
    init(rgb: Int) {
        self.init(
            .sRGB,
            red: Double((rgb >> 16) & 0xFF) / 255,
            green: Double((rgb >> 8) & 0xFF) / 255,
            blue: Double(rgb & 0xFF) / 255,
            opacity: 1
        )
    }

    static let late = Color.orange
    static let onTime = Color.green
}

/// A line number on its colour.
struct LineBadge: View {
    let line: String
    let color: Int

    var body: some View {
        Text(line)
            .font(.caption.weight(.bold))
            .foregroundStyle(.white)
            .lineLimit(1)
            .minimumScaleFactor(0.7)
            .padding(.horizontal, 4)
            .padding(.vertical, 1)
            .frame(minWidth: 28)
            .background(Color(rgb: color), in: RoundedRectangle(cornerRadius: 4))
    }
}
