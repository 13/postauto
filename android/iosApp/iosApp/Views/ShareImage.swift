import SwiftUI
import UIKit
import Shared

// "Share" as an image: the shared ShareCard (built in Kotlin, words filled in) drawn by SwiftUI's ImageRenderer,
// always in light colours (the image is looked at in other apps, whose background the sender does not know), and
// handed to the share sheet with its text, as on Android.

extension ShareWords {
    /// The words of the share image and the board text, in the app language.
    static var current: ShareWords {
        ShareWords(
            ride: RideWords(platform: L("platform"), track: L("track"), transfer: L("transfer"), walk: L("walk"), cancelled: L("cancelled")),
            departures: L("departures"),
            connections: L("connections"),
            onTime: L("on_time"),
            now: L("now_short"),
            departed: L("departed_short"),
            noLiveData: L("no_live_data"),
            strikeGuaranteed: L("strike_guaranteed"),
            strikeMayBeCancelled: L("strike_may_be_cancelled"),
            platformChanged: L("platform_changed"),
            trackChanged: L("track_changed"),
            minutes: { L("minutes_short", $0.int64Value) },
            duration: { $0.hours == 0 ? L("minutes_short", $0.minutes) : L("hours_minutes", $0.hours, String(format: "%02lld", $0.minutes)) },
            changes: { Texts.transfers($0.int32Value) },
            stops: { L("share_stops_between", $0.int64Value) },
            date: { Bridge.shared.day(d: $0).formatted(.dateTime.weekday(.abbreviated).day().month(.abbreviated)) }
        )
    }
}

enum Sharing {
    /// Shares [card] as a PNG (1080 px wide) with [text] as its caption; without a card, or if drawing fails, the text
    /// alone. Files from earlier shares older than a few minutes are deleted on the way.
    @MainActor static func share(card: ShareCard?, text: String) {
        var items: [Any] = []
        if let card, let url = writeImage(card) { items.append(url) }
        items.append(text)
        let sheet = UIActivityViewController(activityItems: items, applicationActivities: nil)
        guard let root = UIApplication.shared.connectedScenes
            .compactMap({ ($0 as? UIWindowScene)?.keyWindow }).first?.rootViewController else { return }
        var top = root
        while let presented = top.presentedViewController { top = presented } // e.g. the details sheet
        if let popover = sheet.popoverPresentationController { // iPad
            popover.sourceView = top.view
            popover.sourceRect = CGRect(x: top.view.bounds.midX, y: top.view.bounds.midY, width: 0, height: 0)
            popover.permittedArrowDirections = []
        }
        top.present(sheet, animated: true)
    }

    @MainActor private static func writeImage(_ card: ShareCard) -> URL? {
        let renderer = ImageRenderer(content: ShareCardView(card: card))
        renderer.scale = 1080 / ShareCardView.width
        guard let png = renderer.uiImage?.pngData() else { return nil }
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("share", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let now = Date()
        let old = (try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: [.contentModificationDateKey])) ?? []
        for url in old {
            let modified = (try? url.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate ?? .distantPast
            if now.timeIntervalSince(modified) > 5 * 60 { try? FileManager.default.removeItem(at: url) }
        }
        let url = dir.appendingPathComponent("postauto-\(Int(now.timeIntervalSince1970 * 1000)).png")
        do {
            try png.write(to: url)
            return url
        } catch {
            return nil
        }
    }
}

/// The share image's light palette (the app's light colours), the same values as on Android.
private enum P {
    static let bg = Color(argb: 0xFFFFFBF2)
    static let text = Color(argb: 0xFF1D1B16)
    static let muted = Color(argb: 0xFF5F5B53)
    static let divider = Color(argb: 0xFFE3DDD2)
    static let dayBg = Color(argb: 0xFFF2EDE4)
    static let late = Color(argb: 0xFFC62828)
    static let onTime = Color(argb: 0xFF1B7F3B)
    static let accent = Color(argb: 0xFF2B4C7E)

    static func tone(_ t: ShareTone) -> Color {
        switch t {
        case .muted: return muted
        case .late: return late
        case .onTime: return onTime
        case .accent: return accent
        default: return text
        }
    }
}

/// The image: kicker, times, from → to, subtitle, badges and chips; the rows; "postauto" and when it was made.
struct ShareCardView: View {
    let card: ShareCard
    /// Points; rendered at 1080 / 400 = 2.7 px per point.
    static let width: CGFloat = 400

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(card.kicker).font(.system(size: 13, weight: .medium)).foregroundStyle(P.muted)
            if card.departs != nil || card.arrives != nil {
                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    if let t = card.departs { HeaderTime(t: t) }
                    if card.arrives != nil { Text("→").font(.system(size: 30)).foregroundStyle(P.muted) }
                    if let t = card.arrives { HeaderTime(t: t) }
                }
                .padding(.top, 6)
            }
            Text(card.title).font(.system(size: 19, weight: .bold)).lineLimit(4).padding(.top, 4)
            if let subtitle = card.subtitle {
                Text(subtitle).font(.system(size: 14)).foregroundStyle(P.muted).padding(.top, 4)
            }
            if !card.badges.isEmpty || !card.chips.isEmpty {
                ChipFlow(badges: card.badges, chips: card.chips).padding(.top, 10)
            }
            Rectangle().fill(P.divider).frame(height: 1.5).padding(.top, 12).padding(.bottom, 4)
            ForEach(Array(card.rows.enumerated()), id: \.offset) { i, row in
                ShareRowView(row: row, prev: i > 0 ? card.rows[i - 1] : nil)
            }
            Rectangle().fill(P.divider).frame(height: 1.5).padding(.top, 8)
            HStack {
                Text("postauto").font(.system(size: 14, weight: .bold)).foregroundStyle(P.accent)
                Spacer()
                Text(card.stamp).font(.system(size: 13)).monospacedDigit().foregroundStyle(P.muted)
            }
            .padding(.top, 14)
        }
        .padding(20)
        .frame(width: Self.width, alignment: .leading)
        .foregroundStyle(P.text)
        .background(P.bg)
        .environment(\.colorScheme, .light)
    }
}

/// "07:07 07:05": the live time in the warning colour before the struck-out planned one.
private struct HeaderTime: View {
    let t: ShareTime

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 6) {
            Text(t.live ?? t.planned)
                .font(.system(size: 30, weight: .bold)).monospacedDigit()
                .strikethrough(t.cancelled)
                .foregroundStyle(t.live != nil ? P.late : (t.cancelled ? P.muted : P.text))
            if t.live != nil {
                Text(t.planned).font(.system(size: 16)).monospacedDigit().strikethrough().foregroundStyle(P.muted)
            }
        }
    }
}

/// A time as a column: the live time over the struck-out planned one, or the planned time alone.
private struct TimeStack: View {
    let t: ShareTime
    let size: CGFloat

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if let live = t.live {
                Text(live).font(.system(size: size, weight: .bold)).monospacedDigit().foregroundStyle(P.late)
                Text(t.planned).font(.system(size: size * 0.72)).monospacedDigit().strikethrough().foregroundStyle(P.muted)
            } else {
                Text(t.planned).font(.system(size: size, weight: .bold)).monospacedDigit()
                    .strikethrough(t.cancelled).foregroundStyle(t.cancelled ? P.muted : P.text)
            }
        }
    }
}

private struct BadgeView: View {
    let badge: ShareBadge

    var body: some View {
        HStack(spacing: 4) {
            Image(systemName: badge.mode.symbol).font(.system(size: 13, weight: .bold))
            if let line = badge.line { Text(line).font(.system(size: 15, weight: .bold)).monospacedDigit() }
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 7)
        .frame(minWidth: 48, minHeight: 26)
        .background(Color(argb: badge.argb), in: RoundedRectangle(cornerRadius: 8))
    }
}

private struct ChipView: View {
    let chip: ShareChip

    var body: some View {
        let color = P.tone(chip.tone)
        let bold = chip.boxed || chip.tone == .late || chip.tone == .onTime
        Text(chip.text)
            .font(.system(size: 14, weight: bold ? .bold : .regular))
            .foregroundStyle(color)
            .padding(.horizontal, chip.boxed ? 7 : 0)
            .frame(minHeight: 24)
            .background(chip.boxed ? color.opacity(0.14) : .clear, in: RoundedRectangle(cornerRadius: 6))
    }
}

/// Badges, then chips, left to right, wrapping.
private struct ChipFlow: View {
    let badges: [ShareBadge]
    let chips: [ShareChip]

    var body: some View {
        FlowLayout(spacing: 8, lineSpacing: 6) {
            ForEach(Array(badges.enumerated()), id: \.offset) { BadgeView(badge: $0.element) }
            ForEach(Array(chips.enumerated()), id: \.offset) { ChipView(chip: $0.element) }
        }
    }
}

/// Lays out its views in rows, wrapping at the proposed width, each row's views centred on one another.
private struct FlowLayout: Layout {
    var spacing: CGFloat
    var lineSpacing: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let rows = arrange(proposal.width ?? .infinity, subviews)
        let width = rows.map { $0.width }.max() ?? 0
        let height = rows.map { $0.height }.reduce(0, +) + lineSpacing * CGFloat(max(rows.count - 1, 0))
        return CGSize(width: width, height: height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var y = bounds.minY
        for row in arrange(bounds.width, subviews) {
            var x = bounds.minX
            for i in row.indices {
                let size = subviews[i].sizeThatFits(.unspecified)
                subviews[i].place(at: CGPoint(x: x, y: y + (row.height - size.height) / 2), proposal: .unspecified)
                x += size.width + spacing
            }
            y += row.height + lineSpacing
        }
    }

    private struct Row { var indices: [Int] = []; var width: CGFloat = 0; var height: CGFloat = 0 }

    private func arrange(_ maxWidth: CGFloat, _ subviews: Subviews) -> [Row] {
        var rows: [Row] = [Row()]
        for i in subviews.indices {
            let size = subviews[i].sizeThatFits(.unspecified)
            let needed = rows[rows.count - 1].indices.isEmpty ? size.width : rows[rows.count - 1].width + spacing + size.width
            if needed > maxWidth && !rows[rows.count - 1].indices.isEmpty {
                rows.append(Row())
            }
            var row = rows[rows.count - 1]
            row.width = row.indices.isEmpty ? size.width : row.width + spacing + size.width
            row.height = max(row.height, size.height)
            row.indices.append(i)
            rows[rows.count - 1] = row
        }
        return rows.filter { !$0.indices.isEmpty }
    }
}

private let timeCol: CGFloat = 56
private let lineCol: CGFloat = 24

/// One row of the image (see ShareRow in Kotlin).
private struct ShareRowView: View {
    let row: any ShareRow
    let prev: (any ShareRow)?

    var body: some View {
        if let r = row as? ShareRowLegHead {
            HStack(alignment: .top, spacing: 12) {
                BadgeView(badge: r.badge)
                // The chips beside a one-line direction when they fit, else under it.
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 10) {
                        Text(r.direction).font(.system(size: 17, weight: .bold)).lineLimit(1).frame(minHeight: 26)
                        if !r.chips.isEmpty { ChipFlow(badges: [], chips: r.chips).fixedSize() }
                    }
                    .fixedSize()
                    VStack(alignment: .leading, spacing: 4) {
                        Text(r.direction).font(.system(size: 17, weight: .bold)).lineLimit(2).frame(minHeight: 26)
                        if !r.chips.isEmpty { ChipFlow(badges: [], chips: r.chips) }
                    }
                }
            }
            .padding(.top, prev == nil ? 12 : 10)
            .padding(.bottom, 8)
        } else if let r = row as? ShareRowStop {
            StopRowView(r: r)
        } else if let r = row as? ShareRowSkipped {
            HStack(spacing: 0) {
                Color.clear.frame(width: timeCol)
                Path { p in
                    p.move(to: CGPoint(x: lineCol / 2, y: 0))
                    p.addLine(to: CGPoint(x: lineCol / 2, y: 30))
                }
                .stroke(Color(argb: r.argb), style: StrokeStyle(lineWidth: 4, dash: [4, 5]))
                .frame(width: lineCol, height: 30)
                Text(r.text).font(.system(size: 14)).italic().foregroundStyle(P.muted).padding(.leading, 12)
            }
        } else if let r = row as? ShareRowBetween {
            HStack(alignment: .top, spacing: 0) {
                Color.clear.frame(width: timeCol, height: 1)
                Group {
                    if r.walk { Image(systemName: Mode.walk.symbol).font(.system(size: 15)).foregroundStyle(P.muted) } else { Color.clear }
                }
                .frame(width: lineCol)
                Text(r.text).font(.system(size: 14, weight: .medium)).foregroundStyle(P.muted).lineLimit(2).padding(.leading, 12)
            }
            .padding(.vertical, 8)
        } else if let r = row as? ShareRowDay {
            Text(r.text).font(.system(size: 13, weight: .medium)).foregroundStyle(P.muted)
                .frame(maxWidth: .infinity, minHeight: 30, alignment: .leading)
                .padding(.horizontal, 20)
                .background(P.dayBg)
                .padding(.horizontal, -20)
        } else if let r = row as? ShareRowDeparture {
            VStack(spacing: 0) {
                RowDivider(prev: prev)
                HStack(alignment: .top, spacing: 0) {
                    TimeStack(t: r.time, size: 18).frame(width: 66, alignment: .leading)
                    BadgeView(badge: r.badge)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(r.destination).font(.system(size: 17, weight: .medium)).lineLimit(2)
                            .strikethrough(r.cancelled).foregroundStyle(r.cancelled ? P.muted : P.text)
                        if !r.chips.isEmpty { ChipFlow(badges: [], chips: r.chips) }
                    }
                    .padding(.leading, 12)
                    Spacer(minLength: 8)
                    if let clock = r.clock { ClockView(chip: clock) }
                }
                .padding(.vertical, 12)
            }
        } else if let r = row as? ShareRowConnection {
            VStack(alignment: .leading, spacing: 0) {
                RowDivider(prev: prev)
                VStack(alignment: .leading, spacing: 8) {
                    HStack(alignment: .top, spacing: 8) {
                        TimeStack(t: r.departs, size: 20)
                        Text("→").font(.system(size: 18)).foregroundStyle(P.muted)
                        TimeStack(t: r.arrives, size: 20)
                        Text(r.summary).font(.system(size: 14)).foregroundStyle(P.muted).lineLimit(2).padding(.leading, 8).padding(.top, 3)
                        Spacer(minLength: 8)
                        if let clock = r.clock { ClockView(chip: clock) }
                    }
                    ChipFlow(badges: r.badges, chips: r.chips)
                }
                .padding(.vertical, 12)
            }
        }
    }
}

private struct RowDivider: View {
    let prev: (any ShareRow)?

    var body: some View {
        if prev is ShareRowDeparture || prev is ShareRowConnection {
            Rectangle().fill(P.divider).frame(height: 1)
        }
    }
}

/// "8 min" in the accent colour, or "departed" small and grey.
private struct ClockView: View {
    let chip: ShareChip

    var body: some View {
        if chip.tone == .accent {
            Text(chip.text).font(.system(size: 17, weight: .bold)).monospacedDigit().foregroundStyle(P.accent)
        } else {
            Text(chip.text).font(.system(size: 13)).foregroundStyle(P.tone(chip.tone))
        }
    }
}

/// A stop: time, the line with its dot (an open circle at the ends), name and platform.
private struct StopRowView: View {
    let r: ShareRowStop

    var body: some View {
        let endpoint = r.first || r.last
        let vpad: CGFloat = endpoint ? 9 : 5
        let dotY: CGFloat = vpad + (endpoint ? 10.5 : 10) // the middle of the name's first line
        let radius: CGFloat = endpoint ? 7.5 : 4.5
        let color = Color(argb: r.argb)
        HStack(alignment: .top, spacing: 0) {
            Group {
                if let t = r.time { TimeStack(t: t, size: 15) } else { Color.clear.frame(height: 1) }
            }
            .frame(width: timeCol, alignment: .leading)
            .padding(.top, vpad)
            ZStack(alignment: .top) {
                VStack(spacing: 0) {
                    Rectangle().fill(r.first ? Color.clear : color).frame(width: 4, height: dotY)
                    Rectangle().fill(r.last ? Color.clear : color).frame(width: 4).frame(maxHeight: .infinity)
                }
                Circle().fill(color).frame(width: radius * 2, height: radius * 2)
                    .overlay { if endpoint { Circle().fill(.white).padding(3.2) } }
                    .padding(.top, dotY - radius)
            }
            .frame(width: lineCol)
            VStack(alignment: .leading, spacing: 1) {
                Text(r.name).font(.system(size: endpoint ? 16 : 15, weight: endpoint ? .bold : .regular)).lineLimit(2)
                if let d = r.detail { Text(d.text).font(.system(size: 13)).foregroundStyle(P.tone(d.tone)) }
            }
            .padding(.leading, 12)
            .padding(.vertical, vpad)
            Spacer(minLength: 0)
        }
        .fixedSize(horizontal: false, vertical: true)
    }
}
