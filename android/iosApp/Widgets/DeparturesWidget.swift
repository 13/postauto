import SwiftUI
import WidgetKit

/// Next departures (or connections) of a favourite chosen in the widget's settings, or of the first favourite
/// ("Automatic"), from the file the app writes. The app reloads the timelines whenever it writes; between, one entry a
/// minute lets departed buses drop off and minutes count down. Home screen (small, medium) and Lock Screen.
struct DeparturesWidget: Widget {
    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: "Departures", intent: SelectFavoriteIntent.self, provider: DeparturesProvider()) { entry in
            DeparturesWidgetView(entry: entry)
        }
        .configurationDisplayName(L("widget_name"))
        .description(L("ios_widget_description"))
        .supportedFamilies([.systemSmall, .systemMedium, .accessoryRectangular, .accessoryInline, .accessoryCircular])
    }
}

struct DeparturesEntry: TimelineEntry {
    let date: Date
    let snapshot: Snapshot?
}

struct DeparturesProvider: AppIntentTimelineProvider {
    func placeholder(in context: Context) -> DeparturesEntry {
        DeparturesEntry(date: Date(), snapshot: .preview)
    }

    func snapshot(for configuration: SelectFavoriteIntent, in context: Context) async -> DeparturesEntry {
        let snapshot = Snapshot.load(for: configuration.favorite)
        // The gallery shows sample rows until the app has something to show.
        let shown = context.isPreview && snapshot?.title == nil ? Snapshot.preview : snapshot
        return DeparturesEntry(date: Date(), snapshot: shown)
    }

    func timeline(for configuration: SelectFavoriteIntent, in context: Context) async -> Timeline<DeparturesEntry> {
        let now = Date()
        let snapshot = Snapshot.load(for: configuration.favorite)
        var entries = [DeparturesEntry(date: now, snapshot: snapshot)]
        guard let snapshot, let last = snapshot.upcoming(at: now).map(\.leaves).max() else {
            // Nothing to count down: the app reloads the widget when it writes new data.
            return Timeline(entries: entries, policy: .after(now.addingTimeInterval(3600)))
        }
        // One entry per minute, on the minute, until a minute after the last bus has left (then the view asks to
        // open the app). At most 4 hours of entries; WidgetKit asks again at the end.
        let end = min(last.addingTimeInterval(60), now.addingTimeInterval(4 * 3600))
        var t = Calendar.current.dateInterval(of: .minute, for: now)?.end ?? now.addingTimeInterval(60)
        while t <= end.addingTimeInterval(60) {
            entries.append(DeparturesEntry(date: t, snapshot: snapshot))
            t = t.addingTimeInterval(60)
        }
        return Timeline(entries: entries, policy: .atEnd)
    }
}

/// What a widget can show at a moment: rows, or a message under the title.
private enum Shown {
    case rows(title: String, rows: [Snapshot.Row])
    case message(String, title: String?)

    init(_ snapshot: Snapshot?, at date: Date) {
        guard let s = snapshot else {
            self = .message(L("ios_widget_open_app"), title: nil)
            return
        }
        guard let title = s.title else {
            self = .message(L("widget_tap_to_setup"), title: nil)
            return
        }
        let rows = s.upcoming(at: date)
        if s.isOld(at: date) || (rows.isEmpty && !s.rows.isEmpty) {
            self = .message(L("ios_widget_open_app"), title: title)
        } else if rows.isEmpty {
            self = .message(L("no_departures"), title: title) // a quiet stop, freshly loaded
        } else {
            self = .rows(title: title, rows: rows)
        }
    }
}

struct DeparturesWidgetView: View {
    @Environment(\.widgetFamily) private var family
    let entry: DeparturesEntry

    var body: some View {
        Group {
            switch family {
            case .accessoryInline: inline
            case .accessoryRectangular: rectangular
            case .accessoryCircular: circular
            default:
                content.frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            }
        }
        .containerBackground(for: .widget) {
            if accessory { Color.clear } else { Color(uiColor: .systemBackground) }
        }
        .widgetURL(entry.snapshot?.link)
    }

    private var accessory: Bool {
        family == .accessoryInline || family == .accessoryRectangular || family == .accessoryCircular
    }

    @ViewBuilder private var content: some View {
        switch Shown(entry.snapshot, at: entry.date) {
        case .rows(let title, let rows): board(entry.snapshot!, title: title, rows: rows)
        case .message(let text, let title): message(text, title: title)
        }
    }

    // MARK: Lock Screen

    /// One line above the clock: "201 Meran · 4 min".
    @ViewBuilder private var inline: some View {
        switch Shown(entry.snapshot, at: entry.date) {
        case .rows(_, let rows): Text(rows[0].line + " " + rows[0].text + " · " + clock(rows[0]))
        case .message(_, let title): Text(title ?? L("widget_name"))
        }
    }

    /// The title and the next two rows.
    @ViewBuilder private var rectangular: some View {
        switch Shown(entry.snapshot, at: entry.date) {
        case .rows(let title, let rows):
            VStack(alignment: .leading, spacing: 0) {
                Text(title).font(.headline).lineLimit(1).widgetAccentable()
                ForEach(Array(rows.prefix(2).enumerated()), id: \.offset) { _, row in
                    HStack(spacing: 4) {
                        Text(row.line).fontWeight(.bold)
                        Text(row.text).lineLimit(1)
                        Spacer(minLength: 2)
                        Text(clock(row)).fontWeight(.semibold).monospacedDigit()
                    }
                    .font(.caption)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        case .message(let text, let title):
            VStack(alignment: .leading, spacing: 0) {
                Text(title ?? L("widget_name")).font(.headline).lineLimit(1).widgetAccentable()
                Text(text).font(.caption).lineLimit(2)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    /// The next ride's line and minutes.
    @ViewBuilder private var circular: some View {
        ZStack {
            AccessoryWidgetBackground()
            switch Shown(entry.snapshot, at: entry.date) {
            case .rows(_, let rows):
                VStack(spacing: 0) {
                    Text(rows[0].line).font(.caption.weight(.bold)).lineLimit(1).minimumScaleFactor(0.6).widgetAccentable()
                    Text(clock(rows[0])).font(.caption2.weight(.semibold)).monospacedDigit().lineLimit(1).minimumScaleFactor(0.6)
                }
                .padding(4)
            case .message:
                Image(systemName: "bus.fill").font(.title3)
            }
        }
    }

    /// "4 min", "now", the time an hour or more ahead, or "Cancelled".
    private func clock(_ row: Snapshot.Row) -> String {
        if row.cancelled { return L("cancelled") }
        return countdown(from: entry.date, to: row.leaves) ?? hm(row.leaves)
    }

    private var small: Bool { family == .systemSmall }

    private func message(_ text: String, title: String?) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title ?? L("widget_name"))
                .font(.caption.weight(.semibold))
                .lineLimit(1)
            Text(text)
                .font(.caption)
                .foregroundStyle(.secondary)
            Spacer(minLength: 0)
        }
    }

    private func board(_ s: Snapshot, title: String, rows: [Snapshot.Row]) -> some View {
        VStack(alignment: .leading, spacing: small ? 3 : 4) {
            Text(title)
                .font(.caption.weight(.semibold))
                .lineLimit(1)
            if small, let first = rows.first {
                NextRide(row: first, now: entry.date)
                ForEach(Array(rows.dropFirst().prefix(2).enumerated()), id: \.offset) { _, row in
                    RowView(row: row, now: entry.date, showTime: false)
                }
            } else {
                ForEach(Array(rows.prefix(4).enumerated()), id: \.offset) { _, row in
                    RowView(row: row, now: entry.date, showTime: true)
                }
            }
            Spacer(minLength: 0)
            Text(footer(s))
                .font(.caption2)
                .foregroundStyle(.secondary)
                .lineLimit(1)
        }
    }

    /// "Live · 07:05", or the offline timetable (with the time of its backup delays).
    private func footer(_ s: Snapshot) -> String {
        if s.live, let at = s.fetchedAt { return L("live_updated", hm(at)) }
        if let at = s.delaysAt { return L("widget_offline_delays", hm(at)) }
        return L("offline_timetable")
    }
}

/// The small widget's first row: the line and where it goes, then a live countdown.
private struct NextRide: View {
    let row: Snapshot.Row
    let now: Date

    var body: some View {
        VStack(alignment: .leading, spacing: 1) {
            HStack(spacing: 4) {
                LineBadge(line: row.line, color: row.color)
                Text(row.text).font(.caption).lineLimit(1)
            }
            if row.cancelled {
                Text(L("cancelled")).font(.headline).foregroundStyle(.red)
            } else {
                // "24 min", as in the medium widget and the app (the timeline has an entry every minute). Not a
                // minutes:seconds timer: "23:07" read as a clock time next to the other rows' clock times.
                Text(countdown(from: now, to: row.leaves) ?? hm(row.leaves))
                    .font(.title2.weight(.semibold))
                    .monospacedDigit()
                    .foregroundStyle((row.delay ?? 0) > 0 ? Color.late : Color.primary)
            }
        }
    }
}

/// Line, destination, (time and delay,) minutes to go.
private struct RowView: View {
    let row: Snapshot.Row
    let now: Date
    let showTime: Bool

    var body: some View {
        HStack(spacing: 6) {
            LineBadge(line: row.line, color: row.color)
            Text(row.text)
                .font(.caption)
                .lineLimit(1)
            Spacer(minLength: 4)
            if row.cancelled {
                Text(L("cancelled"))
                    .font(.caption2.weight(.semibold))
                    .foregroundStyle(.red)
                    .lineLimit(1)
            } else {
                if showTime { time }
                if let c = countdown(from: now, to: row.leaves) {
                    Text(c)
                        .font(.caption.weight(.semibold))
                        .monospacedDigit()
                        .lineLimit(1)
                } else if !showTime {
                    Text(hm(row.leaves)).font(.caption.weight(.semibold)).monospacedDigit()
                }
            }
        }
    }

    /// Planned time; when late or early, struck through with the expected time after it.
    @ViewBuilder private var time: some View {
        let delay = row.delay ?? 0
        HStack(spacing: 3) {
            Text(hm(row.planned))
                .strikethrough(delay != 0)
                .foregroundStyle(delay != 0 ? .secondary : .primary)
            if delay != 0, let expected = row.expected {
                Text(hm(expected)).foregroundStyle(delay > 0 ? Color.late : Color.onTime)
            }
        }
        .font(.caption)
        .monospacedDigit()
    }
}

