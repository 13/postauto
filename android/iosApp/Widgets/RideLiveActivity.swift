import ActivityKit
import SwiftUI
import WidgetKit

/// The Live Activity of a ride with a departure reminder: lock screen and Dynamic Island. The app starts, updates and
/// ends it (iosApp/Model/HomeWidgets.swift); a minute after the bus left it turns stale and says "Departed".
struct RideLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: RideAttributes.self) { context in
            RideLockScreen(context: context)
                .padding(16)
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    LineBadge(line: context.attributes.line, color: context.attributes.color)
                        .padding(.leading, 4)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    RideCountdown(context: context)
                        .font(.title3.weight(.semibold))
                        .frame(maxWidth: 96, alignment: .trailing)
                        .padding(.trailing, 4)
                }
                DynamicIslandExpandedRegion(.center) {
                    Text(context.attributes.destination)
                        .font(.headline)
                        .lineLimit(1)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    RideDetail(context: context)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            } compactLeading: {
                LineBadge(line: context.attributes.line, color: context.attributes.color)
            } compactTrailing: {
                RideCountdown(context: context)
                    .font(.caption.weight(.semibold))
                    .frame(maxWidth: 56, alignment: .trailing)
            } minimal: {
                Text(context.attributes.line)
                    .font(.caption2.weight(.bold))
                    .minimumScaleFactor(0.5)
                    .lineLimit(1)
                    .foregroundStyle(Color(rgb: context.attributes.color))
            }
            .keylineTint(Color(rgb: context.attributes.color))
        }
    }
}

private struct RideLockScreen: View {
    let context: ActivityViewContext<RideAttributes>

    var body: some View {
        HStack(spacing: 12) {
            LineBadge(line: context.attributes.line, color: context.attributes.color)
            VStack(alignment: .leading, spacing: 2) {
                Text(context.attributes.destination)
                    .font(.headline)
                    .lineLimit(1)
                RideDetail(context: context)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
            }
            Spacer(minLength: 8)
            RideCountdown(context: context)
                .font(.title2.weight(.semibold))
                .frame(maxWidth: 110, alignment: .trailing)
        }
    }
}

/// "Departs at 07:05 from Dorf Tirol +3"
private struct RideDetail: View {
    let context: ActivityViewContext<RideAttributes>

    var body: some View {
        let state = context.state
        HStack(spacing: 4) {
            Text(L("reminder_text", hm(state.expected), context.attributes.stop))
                .lineLimit(1)
            if state.delayMinutes > 0 && !state.cancelled {
                Text("+\(state.delayMinutes)")
                    .fontWeight(.semibold)
                    .foregroundStyle(Color.late)
            }
        }
    }
}

/// Minutes and seconds to go (counting by itself), or "Departed" / "Cancelled".
private struct RideCountdown: View {
    let context: ActivityViewContext<RideAttributes>

    var body: some View {
        let now = Date()
        let state = context.state
        if state.cancelled {
            Text(L("cancelled"))
                .foregroundStyle(.red)
                .lineLimit(1)
                .minimumScaleFactor(0.6)
        } else if context.isStale || state.expected <= now {
            Text(L("ride_departed"))
                .lineLimit(1)
                .minimumScaleFactor(0.6)
        } else {
            Text(timerInterval: now...state.expected, countsDown: true)
                .monospacedDigit()
                .multilineTextAlignment(.trailing)
                .foregroundStyle(state.delayMinutes > 0 ? Color.late : Color.primary)
        }
    }
}
