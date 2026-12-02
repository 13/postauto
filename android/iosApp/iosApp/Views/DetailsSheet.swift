import SwiftUI
import UserNotifications
import Shared

/// Stops of a departure or of each ride of a connection, with the reminder button.
struct DetailsSheet: View {
    @Environment(AppModel.self) private var model
    let d: Details
    @State private var denied = false

    var body: some View {
        let legs = Bridge.shared.legs(d: d)
        let shown: [LegStops] = legs.isEmpty ? (d.title.map { [LegStops(leg: $0, stops: [])] } ?? []) : legs
        NavigationStack {
            List {
                if model.vm.remindersAvailable, let r = model.vm.reminderFor(d: d) {
                    reminderSection(r)
                }
                ForEach(Array(shown.enumerated()), id: \.offset) { i, ls in
                    Section {
                        legHeader(ls.leg)
                        if ls.leg.mode != Mode.walk {
                            let stops = ls.stops.isEmpty ? [ls.leg.from, ls.leg.to].filter { $0.planned != nil } : ls.stops
                            let color = Color(argb: Bridge.shared.lineColor(line: ls.leg.line, mode: ls.leg.mode))
                            let vehicle = Bridge.shared.vehicle(d: d, leg: Int32(i))
                            if let vehicle {
                                Text(Texts.vehicle(vehicle, mode: ls.leg.mode, now: model.now))
                                    .font(.subheadline).foregroundStyle(.secondary)
                                    .listRowSeparator(.hidden)
                            }
                            let vehicleAt = vehicle.map { Int(Bridge.shared.vehicleStopIndex(stops: stops, state: $0.state)) } ?? -1
                            let stopped = vehicle?.state.status == VehicleStatus.stoppedAt
                            // Estimates also from backup delays (GTFS-RT) on a timetable board, as the row showed them.
                            let legLive = model.live || (d.departure?.tracked ?? false) || ls.leg.tracked
                            ForEach(Array(stops.enumerated()), id: \.offset) { j, st in
                                if !stopped && j == vehicleAt {
                                    VehicleBetween(mode: ls.leg.mode, color: color, first: j == 0)
                                }
                                StopRow(st: st, mode: ls.leg.mode, first: j == 0, last: j == stops.count - 1, color: color, live: legLive,
                                        vehicleMode: stopped && j == vehicleAt ? ls.leg.mode : nil)
                            }
                            if ls.stops.isEmpty && !d.loading && ls.leg.stops.isEmpty && stops.count < 2 {
                                Text(L("no_stop_list")).font(.footnote).foregroundStyle(.secondary)
                            }
                        }
                    } header: {
                        if i > 0, let wait = transferWait(shown[i - 1].leg, ls.leg) { Text(wait) }
                    }
                }
                if d.loading {
                    HStack { Spacer(); ProgressView(); Spacer() }
                }
            }
            .listStyle(.insetGrouped)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button(L("ok")) { model.vm.hideDetails() } }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    /// "Transfer · 7 min" between two rides (not around walks).
    private func transferWait(_ prev: Leg, _ next: Leg) -> String? {
        guard prev.mode != Mode.walk, next.mode != Mode.walk else { return nil }
        let wait = Bridge.shared.minutes(from: prev.to.planned, to: next.from.planned)?.int64Value
        return L("transfer") + (wait.map { " · " + L("minutes_short", $0) } ?? "")
    }

    @ViewBuilder private func legHeader(_ leg: Leg) -> some View {
        if leg.mode == Mode.walk {
            let mins = Bridge.shared.minutes(from: leg.from.planned, to: leg.to.planned)?.int64Value
            Label(L("walk") + (mins.map { " · " + L("minutes_short", $0) } ?? "") + " → " + leg.to.name, systemImage: "figure.walk")
                .foregroundStyle(.secondary)
        } else {
            HStack(spacing: 10) {
                LineBadge(line: leg.line, mode: leg.mode)
                Text(leg.direction).font(.headline)
                if leg.cancelled { Text(L("cancelled")).font(.subheadline.weight(.bold)).foregroundStyle(Color.late) }
            }
        }
    }

    private func reminderSection(_ r: Reminder) -> some View {
        let active = model.reminders.contains(r.key)
        return Section {
            Button {
                if active {
                    model.vm.toggleReminder(r: r)
                } else {
                    Task { await askThenSet(r) }
                }
            } label: {
                Label(active ? L("reminder_set") : L("remind_me", Int64(r.leadMinutes)), systemImage: active ? "bell.fill" : "bell")
            }
        } footer: {
            if denied { Text(L("reminder_no_permission")).foregroundStyle(Color.late) }
        }
    }

    private func askThenSet(_ r: Reminder) async {
        let granted = (try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound])) ?? false
        IosApp.shared.notificationPermissionChanged()
        denied = !granted
        if granted { model.vm.toggleReminder(r: r) }
    }
}

/// One stop on the line: time, a line dot (open circle at the ends) and the name.
private struct StopRow: View {
    let st: StopTime
    let mode: Mode
    let first: Bool
    let last: Bool
    let color: Color
    let live: Bool
    var vehicleMode: Mode? = nil

    var body: some View {
        let planned = last ? (st.arrPlanned ?? st.depPlanned) : (st.depPlanned ?? st.arrPlanned)
        let est = last ? (st.arrEstimated ?? st.depEstimated) : (st.depEstimated ?? st.arrEstimated)
        let endpoint = first || last
        HStack(spacing: 10) {
            Group {
                if let planned { TimeColumn(planned: planned, estimated: live ? est : nil, cancelled: false, big: false) }
            }
            .frame(width: 48, alignment: .leading)
            ZStack {
                VStack(spacing: 0) {
                    Rectangle().fill(first ? .clear : color).frame(width: 4)
                    Rectangle().fill(last ? .clear : color).frame(width: 4)
                }
                Circle().fill(color).frame(width: endpoint ? 14 : 9)
                if endpoint { Circle().fill(.white).frame(width: 8) }
                if let vehicleMode { VehicleMark(mode: vehicleMode, color: color) }
            }
            .frame(width: 20)
            VStack(alignment: .leading, spacing: 1) {
                Text(st.name).font(endpoint ? .body.weight(.semibold) : .subheadline)
                if endpoint, let p = st.platform {
                    Text(Texts.platform(mode, p, planned: st.plannedPlatform)).font(.caption)
                        .foregroundStyle(Bridge.shared.platformChanged(platform: p, plannedPlatform: st.plannedPlatform) ? Color.late : Color.secondary)
                }
            }
            Spacer()
        }
        .listRowSeparator(.hidden)
        .listRowInsets(EdgeInsets(top: 0, leading: 16, bottom: 0, trailing: 16))
        .frame(minHeight: endpoint ? 44 : 32)
    }
}

/// The vehicle marker: a coloured disc with the mode's symbol.
private struct VehicleMark: View {
    let mode: Mode
    let color: Color

    var body: some View {
        Image(systemName: mode.symbol)
            .font(.system(size: 11))
            .foregroundStyle(.white)
            .frame(width: 22, height: 22)
            .background(color, in: Circle())
    }
}

/// The vehicle on the line between the previous stop and the one it is heading to.
private struct VehicleBetween: View {
    let mode: Mode
    let color: Color
    let first: Bool

    var body: some View {
        HStack(spacing: 10) {
            Spacer().frame(width: 48)
            ZStack {
                VStack(spacing: 0) {
                    Rectangle().fill(first ? .clear : color).frame(width: 4)
                    Rectangle().fill(color).frame(width: 4)
                }
                VehicleMark(mode: mode, color: color)
            }
            .frame(width: 20)
            Spacer()
        }
        .listRowSeparator(.hidden)
        .listRowInsets(EdgeInsets(top: 0, leading: 16, bottom: 0, trailing: 16))
        .frame(height: 28)
    }
}
