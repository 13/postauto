import SwiftUI
import Shared

struct LineBadge: View {
    let line: String?
    let mode: Mode

    var body: some View {
        HStack(spacing: 3) {
            Image(systemName: mode.symbol).font(.caption2)
            if let line, !line.isEmpty { Text(line).font(.subheadline.weight(.bold)).monospacedDigit() }
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 7)
        .padding(.vertical, 3)
        .background(Color(argb: Bridge.shared.lineColor(line: line, mode: mode)), in: RoundedRectangle(cornerRadius: 6))
    }
}

/// Planned time, with the live estimate underneath when it differs.
struct TimeColumn: View {
    let planned: Kotlinx_datetimeLocalDateTime
    let estimated: Kotlinx_datetimeLocalDateTime?
    let cancelled: Bool
    var big = true

    var body: some View {
        let delay = Bridge.shared.minutes(from: planned, to: estimated)?.int64Value ?? 0
        VStack(alignment: .leading, spacing: 0) {
            Text(Texts.time(planned))
                .font(big ? .title3.weight(.semibold) : .subheadline)
                .monospacedDigit()
                .strikethrough(cancelled || (estimated != nil && delay != 0))
                .foregroundStyle(cancelled || delay != 0 ? .secondary : .primary)
            if let estimated, delay != 0, !cancelled {
                Text(Texts.time(estimated))
                    .font(big ? .subheadline.weight(.semibold) : .caption)
                    .monospacedDigit()
                    .foregroundStyle(delay > 0 ? Color.late : Color.onTime)
            }
        }
    }
}

/// "No live data" for a row that is due soon but not tracked by the live feed.
private struct NoLiveDataText: View {
    var body: some View { Text(L("no_live_data")).font(.caption).foregroundStyle(.secondary) }
}

/// Platform label, in the warning colour when the platform changed.
private struct PlatformText: View {
    let mode: Mode
    let platform: String
    let planned: String?
    var font: Font = .caption

    var body: some View {
        let changed = Bridge.shared.platformChanged(platform: platform, plannedPlatform: planned)
        Text(Texts.platform(mode, platform, planned: planned)).font(font).foregroundStyle(changed ? Color.late : Color.secondary)
    }
}

/// Small wheelchair and bike symbols, each only when the ride says yes (Kotlin `Boolean?` arrives as `KotlinBoolean?`).
struct AccessMarks: View {
    let wheelchair: KotlinBoolean?
    let bikes: KotlinBoolean?
    var font: Font = .caption

    var body: some View {
        if wheelchair?.boolValue == true {
            Image(systemName: "figure.roll").font(font).foregroundStyle(.secondary)
                .accessibilityLabel(L("wheelchair_accessible"))
        }
        if bikes?.boolValue == true {
            Image(systemName: "bicycle").font(font).foregroundStyle(.secondary)
                .accessibilityLabel(L("bikes_allowed"))
        }
    }
}

/// "Guaranteed" (green) or "May be cancelled" (the warning colour of delays) during a strike; worked out in shared code.
struct StrikeChip: View {
    let status: StrikeStatus
    var font: Font = .caption

    var body: some View {
        let guaranteed = status == StrikeStatus.guaranteed
        let color = guaranteed ? Color.onTime : Color.late
        Text(L(guaranteed ? "strike_guaranteed" : "strike_may_be_cancelled"))
            .font(font.weight(.bold))
            .foregroundStyle(color)
            .lineLimit(1)
            .padding(.horizontal, 6)
            .padding(.vertical, 1)
            .background(color.opacity(0.14), in: RoundedRectangle(cornerRadius: 6))
            .accessibilityLabel(L(guaranteed ? "strike_guaranteed_desc" : "strike_may_be_cancelled_desc"))
    }
}

/// A row's ⚠ ([notice]) and strike chip side by side; with [onTap] one button (44 pt to touch) that opens the
/// notices behind them.
struct NoticeBadges: View {
    let notice: Bool
    let strike: StrikeStatus?
    var onTap: (() -> Void)? = nil

    var body: some View {
        if notice || strike != nil {
            let badges = HStack(spacing: 6) {
                if notice {
                    Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.orange).font(.caption)
                        .accessibilityLabel(L("notice"))
                }
                if let strike { StrikeChip(status: strike) }
            }
            if let onTap {
                Button(action: onTap) {
                    badges.frame(minHeight: 44).contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .accessibilityElement(children: .combine)
                .accessibilityHint(L("show_notice"))
            } else {
                badges
            }
        }
    }
}

/// A board row with an id that stays with it while rows above it come and go (buses leave, "Earlier" adds some), so
/// SwiftUI moves rows instead of redrawing every one in place. [index]: its place on the board (day headers).
struct Keyed<T>: Identifiable {
    let id: String
    let index: Int
    let item: T

    /// A counter keeps the rare exact repeat apart.
    static func rows(_ items: [T], key: (T) -> String) -> [Keyed<T>] {
        var seen: [String: Int] = [:]
        return items.enumerated().map { i, item in
            let k = key(item)
            let n = seen[k, default: 0]
            seen[k] = n + 1
            return Keyed(id: n == 0 ? k : "\(k)#\(n)", index: i, item: item)
        }
    }
}

/// A departure's [Keyed] id: line, destination and planned time (the same ride when its live time changes).
func rowKey(_ d: Departure) -> String { "\(d.line)|\(d.destination)|\(d.planned)" }

/// A connection's [Keyed] id: each leg's line and planned departure.
func rowKey(_ c: Connection) -> String {
    c.legs.map { "\($0.line ?? "")@\($0.from.planned.map { "\($0)" } ?? "")" }.joined(separator: ",")
}

struct DepartureRow: View {
    let d: Departure
    let now: Kotlinx_datetimeLocalDateTime
    let live: Bool
    let timeChosen: Bool
    let notice: Bool
    /// The ⚠ or strike chip was tapped; nil: not tappable.
    var onNotices: (() -> Void)? = nil
    /// Wide enough for "16:12" at the row's text size, also with larger text.
    @ScaledMetric(relativeTo: .title3) private var timeWidth: CGFloat = 60

    var body: some View {
        let noLive = Bridge.shared.showNoLiveData(tracked: d.tracked, cancelled: d.cancelled, departs: d.estimated ?? d.planned, now: now, liveBoard: live, timeChosen: timeChosen)
        HStack(alignment: .top, spacing: 12) {
            TimeColumn(planned: d.planned, estimated: d.estimated, cancelled: d.cancelled)
                .frame(width: timeWidth, alignment: .leading)
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 8) {
                    LineBadge(line: d.line, mode: d.mode)
                    Text(d.destination).font(.body.weight(.medium)).lineLimit(1).strikethrough(d.cancelled)
                }
                HStack(spacing: 8) {
                    NoticeBadges(notice: notice, strike: d.strike, onTap: onNotices)
                    if d.cancelled {
                        Text(L("cancelled")).font(.caption.weight(.bold)).foregroundStyle(Color.late)
                    } else if noLive {
                        NoLiveDataText()
                    } else if live || d.tracked, let delay = Bridge.shared.delayMinutes(d: d)?.int64Value {
                        Text(delay == 0 ? L("on_time") : (delay > 0 ? "+\(delay)" : "\(delay)"))
                            .font(.caption.weight(.bold))
                            .foregroundStyle(delay > 0 ? Color.late : Color.onTime)
                    }
                    if let p = d.platform { PlatformText(mode: d.mode, platform: p, planned: d.plannedPlatform) }
                    AccessMarks(wheelchair: d.wheelchair, bikes: d.bikes)
                }
            }
            Spacer(minLength: 4)
            RowClock(now: now, departs: d.estimated ?? d.planned, cancelled: d.cancelled)
        }
        .padding(.vertical, 2)
        .opacity(!d.cancelled && Bridge.shared.departed(now: now, t: d.estimated ?? d.planned) ? departedOpacity : 1)
        .contentShape(Rectangle())
    }
}

/// "From → To" on one line when it fits; otherwise "From" and "→ To" on two lines, so the break falls between the two
/// names, never inside one (as on Android). A name too long for a line by itself takes up to two lines.
struct FromToText: View {
    let from: String
    let to: String?

    var body: some View {
        if let to {
            ViewThatFits(in: .horizontal) {
                Text(from + " → " + to).lineLimit(1).fixedSize(horizontal: true, vertical: false)
                VStack(alignment: .leading, spacing: 0) {
                    Text(from).lineLimit(2)
                    Text("→\u{00A0}" + to).lineLimit(2)
                }
            }
        } else {
            Text(from).lineLimit(2)
        }
    }
}

/// A board's day header ("Yesterday, Fri, Dec 4", "Today") above the first row of each day when rows span days.
struct DayHeader: View {
    let label: String

    var body: some View {
        Text(label)
            .font(.footnote.weight(.semibold))
            .foregroundStyle(.secondary)
            .accessibilityAddTraits(.isHeader)
    }
}

/// Departed rows are drawn at this opacity (as on Android).
private let departedOpacity = 0.5

/// The end of a board row: the countdown ("8 min", "now"), "departed" once it has left, or nothing.
private struct RowClock: View {
    let now: Kotlinx_datetimeLocalDateTime
    let departs: Kotlinx_datetimeLocalDateTime
    let cancelled: Bool

    var body: some View {
        if cancelled {
            EmptyView()
        } else if Bridge.shared.departed(now: now, t: departs) {
            Text(L("departed_short")).font(.caption).foregroundStyle(.secondary)
        } else if let cd = Texts.countdown(now: now, to: departs) {
            Text(cd).font(.subheadline.weight(.semibold)).monospacedDigit().foregroundStyle(.tint)
        }
    }
}

struct ConnectionRow: View {
    let c: Connection
    let now: Kotlinx_datetimeLocalDateTime
    let live: Bool
    let timeChosen: Bool
    let notice: Bool
    /// As in DepartureRow.
    var onNotices: (() -> Void)? = nil

    var body: some View {
        let firstRide = c.legs.first { $0.mode != Mode.walk }
        let tracked = firstRide?.tracked ?? false
        let departs = c.departure.estimated ?? c.departure.planned
        let noLive = departs.map {
            Bridge.shared.showNoLiveData(tracked: tracked, cancelled: c.cancelled, departs: $0, now: now, liveBoard: live, timeChosen: timeChosen)
        } ?? false
        HStack(alignment: .top, spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 6) {
                    if let dep = c.departure.planned {
                        TimeColumn(planned: dep, estimated: live || tracked ? c.departure.estimated : nil, cancelled: c.cancelled)
                    }
                    Image(systemName: "arrow.right").font(.caption).foregroundStyle(.secondary)
                    if let arr = c.arrival.planned {
                        TimeColumn(planned: arr, estimated: live || tracked ? c.arrival.estimated : nil, cancelled: c.cancelled)
                    }
                }
                // "221 › 🚶 3 min": rides and walks in order, like the official STA app; a walk is not a change.
                HStack(spacing: 4) {
                    ForEach(Array(Bridge.shared.rowParts(c: c).enumerated()), id: \.offset) { i, p in
                        if i > 0 {
                            Image(systemName: "chevron.right").font(.caption2).foregroundStyle(.secondary).accessibilityHidden(true)
                        }
                        if p.walk { WalkChip(minutes: p.walkMinutes.map { Int64($0.intValue) }) } else { LineBadge(line: p.leg.line, mode: p.leg.mode) }
                    }
                    NoticeBadges(notice: notice, strike: c.strike, onTap: onNotices)
                }
                Text([Texts.duration(c), Texts.transfers(c.transfers)].compactMap { $0 }.joined(separator: " · "))
                    .font(.caption)
                    .foregroundStyle(.secondary)
                if c.cancelled {
                    Text(L("cancelled")).font(.caption.weight(.bold)).foregroundStyle(Color.late)
                } else if noLive {
                    NoLiveDataText()
                }
                if let firstRide, let p = firstRide.from.platform {
                    PlatformText(mode: firstRide.mode, platform: p, planned: firstRide.from.plannedPlatform)
                }
            }
            Spacer(minLength: 4)
            if let departs { RowClock(now: now, departs: departs, cancelled: c.cancelled) }
        }
        .padding(.vertical, 2)
        .opacity(!c.cancelled && departs.map { Bridge.shared.departed(now: now, t: $0) } == true ? departedOpacity : 1)
        .contentShape(Rectangle())
    }
}

/// A walk within a connection's row: the walk icon and its minutes ("🚶 3 min"), read out as "3 minutes on foot".
struct WalkChip: View {
    let minutes: Int64?

    var body: some View {
        HStack(spacing: 2) {
            Image(systemName: "figure.walk").font(.caption2)
            if let minutes { Text(L("minutes_short", minutes)).font(.subheadline).monospacedDigit() }
        }
        .foregroundStyle(.secondary)
        .padding(.horizontal, 6)
        .padding(.vertical, 3)
        .background(Color.secondary.opacity(0.15), in: RoundedRectangle(cornerRadius: 6))
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(minutes.map { L("walk_exact_desc", $0) } ?? L("walk"))
    }
}

/// The walk above the connections: "Walk · ~12 min · 950 m" ("~" when estimated), and for "arrive by" when to set off.
/// Not a departure: no countdown and no live state. Read out as one element.
struct WalkRow: View {
    let w: Walk
    let arriveBy: Bool

    var body: some View {
        let distance = Texts.distance(w.meters)
        let minutes = w.estimated ? L("walk_minutes_approx", Int64(w.minutes)) : L("minutes_short", Int64(w.minutes))
        let leaveBy: String? = arriveBy ? w.leaves.map { L("walk_leave_by", Texts.time($0)) } : nil
        let desc = [L("walk"), w.estimated ? L("walk_approx_desc", Int64(w.minutes)) : L("walk_exact_desc", Int64(w.minutes)), distance, leaveBy]
            .compactMap { $0 }.joined(separator: ", ")
        HStack(spacing: 12) {
            Image(systemName: "figure.walk")
                .frame(width: 36, height: 36)
                .background(Circle().fill(Color.secondary.opacity(0.2)))
            VStack(alignment: .leading, spacing: 2) {
                Text(L("walk") + " · " + minutes + " · " + distance).font(.headline)
                if let leaveBy { Text(leaveBy).font(.subheadline).foregroundStyle(.secondary) }
            }
            Spacer(minLength: 4)
            Image(systemName: "chevron.right").font(.caption).foregroundStyle(.secondary)
        }
        .padding(.vertical, 4)
        .contentShape(Rectangle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(desc)
        .accessibilityAddTraits(.isButton)
    }
}

struct StationRow: View {
    let station: Station
    let symbol: String
    var trailing: String? = nil
    var alert: String? = nil
    /// A quiet line under the name (the estimated walk of a nearby stop).
    var detail: String? = nil

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: symbol).foregroundStyle(.secondary).frame(width: 22)
            VStack(alignment: .leading, spacing: 1) {
                Text(station.name).lineLimit(1)
                if !station.altName.isEmpty && station.altName != station.name {
                    Text(station.altName).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
                if let detail { Text(detail).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
                if let alert { Text(alert).font(.caption).foregroundStyle(Color.late).lineLimit(2) }
            }
            Spacer()
            if let trailing { Text(trailing).font(.subheadline).foregroundStyle(.secondary).monospacedDigit() }
        }
        .contentShape(Rectangle())
    }
}
