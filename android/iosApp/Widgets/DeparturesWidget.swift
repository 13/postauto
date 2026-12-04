import SwiftUI
import WidgetKit

/// Next departures (or connections) of the first favourite, from the snapshot the app writes. The app reloads the
/// timelines whenever it writes one; between, one entry a minute lets departed buses drop off and minutes count down.
struct DeparturesWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "Departures", provider: DeparturesProvider()) { entry in
            DeparturesWidgetView(entry: entry)
        }
        .configurationDisplayName(L("widget_name"))
        .description(L("widget_auto_hint"))
        .supportedFamilies([.systemSmall, .systemMedium])
    }
}

struct DeparturesEntry: TimelineEntry {
    let date: Date
    let snapshot: Snapshot?
}

struct DeparturesProvider: TimelineProvider {
    func placeholder(in context: Context) -> DeparturesEntry {
        DeparturesEntry(date: Date(), snapshot: .preview)
    }

    func getSnapshot(in context: Context, completion: @escaping (DeparturesEntry) -> Void) {
        let snapshot = Snapshot.load()
        // The gallery shows sample rows until the app has something to show.
        let shown = context.isPreview && snapshot?.title == nil ? Snapshot.preview : snapshot
        completion(DeparturesEntry(date: Date(), snapshot: shown))
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<DeparturesEntry>) -> Void) {
        let now = Date()
        let snapshot = Snapshot.load()
        var entries = [DeparturesEntry(date: now, snapshot: snapshot)]
        guard let snapshot, let last = snapshot.upcoming(at: now).map(\.leaves).max() else {
            // Nothing to count down: the app reloads the widget when it writes new data.
            completion(Timeline(entries: entries, policy: .after(now.addingTimeInterval(3600))))
            return
        }
        // One entry per minute, on the minute, until a minute after the last bus has left (then the view asks to
        // open the app). At most 4 hours of entries; WidgetKit asks again at the end.
        let end = min(last.addingTimeInterval(60), now.addingTimeInterval(4 * 3600))
        var t = Calendar.current.dateInterval(of: .minute, for: now)?.end ?? now.addingTimeInterval(60)
        while t <= end.addingTimeInterval(60) {
            entries.append(DeparturesEntry(date: t, snapshot: snapshot))
            t = t.addingTimeInterval(60)
        }
        completion(Timeline(entries: entries, policy: .atEnd))
    }
}

struct DeparturesWidgetView: View {
    @Environment(\.widgetFamily) private var family
    let entry: DeparturesEntry

    var body: some View {
        content
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .containerBackground(.background, for: .widget)
    }

    @ViewBuilder private var content: some View {
        if let s = entry.snapshot {
            if let title = s.title {
                let rows = s.upcoming(at: entry.date)
                if s.isOld(at: entry.date) || (rows.isEmpty && !s.rows.isEmpty) {
                    message(L("ios_widget_open_app"), title: title)
                } else if rows.isEmpty {
                    message(L("no_departures"), title: title) // a quiet stop, freshly loaded
                } else {
                    board(s, title: title, rows: rows)
                }
            } else {
                message(L("widget_tap_to_setup"), title: nil)
            }
        } else {
            message(L("ios_widget_open_app"), title: nil)
        }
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
            } else if row.leaves > now, row.leaves.timeIntervalSince(now) < 3600 {
                // Counts down by itself between timeline entries.
                Text(timerInterval: now...row.leaves, countsDown: true)
                    .font(.title2.weight(.semibold))
                    .monospacedDigit()
                    .foregroundStyle((row.delay ?? 0) > 0 ? Color.late : Color.primary)
            } else {
                Text(countdown(from: now, to: row.leaves) ?? hm(row.leaves))
                    .font(.title2.weight(.semibold))
                    .monospacedDigit()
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

