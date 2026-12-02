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

struct DepartureRow: View {
    let d: Departure
    let now: Kotlinx_datetimeLocalDateTime
    let live: Bool
    let notice: Bool

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            TimeColumn(planned: d.planned, estimated: d.estimated, cancelled: d.cancelled)
                .frame(width: 60, alignment: .leading)
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 8) {
                    LineBadge(line: d.line, mode: d.mode)
                    Text(d.destination).font(.body.weight(.medium)).lineLimit(1).strikethrough(d.cancelled)
                    if notice { Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.orange).font(.caption) }
                }
                HStack(spacing: 8) {
                    if d.cancelled {
                        Text(L("cancelled")).font(.caption.weight(.bold)).foregroundStyle(Color.late)
                    } else if live, let delay = Bridge.shared.delayMinutes(d: d)?.int64Value {
                        Text(delay == 0 ? L("on_time") : (delay > 0 ? "+\(delay)" : "\(delay)"))
                            .font(.caption.weight(.bold))
                            .foregroundStyle(delay > 0 ? Color.late : Color.onTime)
                    }
                    if let p = d.platform {
                        Text(L(d.mode == Mode.train ? "track" : "platform", p)).font(.caption).foregroundStyle(.secondary)
                    }
                }
            }
            Spacer(minLength: 4)
            if !d.cancelled, let cd = Texts.countdown(now: now, to: d.estimated ?? d.planned) {
                Text(cd).font(.subheadline.weight(.semibold)).monospacedDigit().foregroundStyle(.tint)
            }
        }
        .padding(.vertical, 2)
        .contentShape(Rectangle())
    }
}

struct ConnectionRow: View {
    let c: Connection
    let now: Kotlinx_datetimeLocalDateTime
    let live: Bool
    let notice: Bool

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 6) {
                    if let dep = c.departure.planned {
                        TimeColumn(planned: dep, estimated: live ? c.departure.estimated : nil, cancelled: c.cancelled)
                    }
                    Image(systemName: "arrow.right").font(.caption).foregroundStyle(.secondary)
                    if let arr = c.arrival.planned {
                        TimeColumn(planned: arr, estimated: live ? c.arrival.estimated : nil, cancelled: c.cancelled)
                    }
                }
                HStack(spacing: 4) {
                    ForEach(Array(c.legs.enumerated()), id: \.offset) { _, leg in
                        if leg.mode != Mode.walk { LineBadge(line: leg.line, mode: leg.mode) }
                    }
                    if notice { Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.orange).font(.caption) }
                }
                Text([Texts.duration(c), Texts.transfers(c.transfers)].compactMap { $0 }.joined(separator: " · "))
                    .font(.caption)
                    .foregroundStyle(.secondary)
                if c.cancelled { Text(L("cancelled")).font(.caption.weight(.bold)).foregroundStyle(Color.late) }
            }
            Spacer(minLength: 4)
            if !c.cancelled, let dep = c.departure.estimated ?? c.departure.planned, let cd = Texts.countdown(now: now, to: dep) {
                Text(cd).font(.subheadline.weight(.semibold)).monospacedDigit().foregroundStyle(.tint)
            }
        }
        .padding(.vertical, 2)
        .contentShape(Rectangle())
    }
}

struct StationRow: View {
    let station: Station
    let symbol: String
    var trailing: String? = nil

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: symbol).foregroundStyle(.secondary).frame(width: 22)
            VStack(alignment: .leading, spacing: 1) {
                Text(station.name).lineLimit(1)
                if !station.altName.isEmpty && station.altName != station.name {
                    Text(station.altName).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
            }
            Spacer()
            if let trailing { Text(trailing).font(.subheadline).foregroundStyle(.secondary).monospacedDigit() }
        }
        .contentShape(Rectangle())
    }
}
