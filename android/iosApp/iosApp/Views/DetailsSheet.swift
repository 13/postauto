import SwiftUI
import UserNotifications
import EventKit
import EventKitUI
import Shared

/// Stops of a departure or of each ride of a connection, with the reminder buttons, share and add to calendar.
struct DetailsSheet: View {
    @Environment(AppModel.self) private var model
    let d: Details
    @State private var denied = false
    /// The stop tapped for a get-off alarm (asks to set or remove it).
    @State private var alarmChoice: Reminder?
    /// The calendar entry being edited in the system's event editor.
    @State private var editing: CalendarEvent?
    @State private var showMap = false

    private static let eventStore = EKEventStore()

    var body: some View {
        let legs = Bridge.shared.legs(d: d)
        let shown: [LegStops] = legs.isEmpty ? (d.title.map { [LegStops(leg: $0, stops: [])] } ?? []) : legs
        let words = rideWords
        let event = Bridge.shared.calendarEvent(d: d, words: words)
        // Positions come with the stops; the button appears once two of them are known.
        let rideMap = Bridge.shared.rideMap(d: d)
        NavigationStack {
            List {
                if model.vm.remindersAvailable {
                    reminderSection()
                }
                ForEach(Array(shown.enumerated()), id: \.offset) { i, ls in
                    Section {
                        legHeader(ls.leg)
                        if ls.leg.mode != Mode.walk {
                            let stops = ls.stops.isEmpty ? [ls.leg.from, ls.leg.to].filter { $0.planned != nil } : ls.stops
                            let color = Color(argb: Bridge.shared.lineColor(line: ls.leg.line, mode: ls.leg.mode))
                            let vehicle = Bridge.shared.vehicle(d: d, leg: Int32(i))
                            if let vehicle {
                                Text(Texts.vehicle(vehicle, mode: ls.leg.mode))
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
                                let alarm = j > 0 && model.vm.remindersAvailable ? model.vm.arrivalReminderFor(d: d, leg: Int32(i), stop: st) : nil
                                StopRow(st: st, mode: ls.leg.mode, first: j == 0, last: j == stops.count - 1, color: color, live: legLive,
                                        vehicleMode: stopped && j == vehicleAt ? ls.leg.mode : nil,
                                        alarm: alarm.map { model.reminders.contains($0.key) } ?? false)
                                    .contentShape(Rectangle())
                                    .onTapGesture { if let alarm { alarmChoice = alarm } }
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
                ToolbarItemGroup(placement: .topBarLeading) {
                    ShareLink(item: Bridge.shared.shareText(d: d, words: words)) {
                        Label(L("share"), systemImage: "square.and.arrow.up")
                    }
                    Button {
                        if let event { Task { await addToCalendar(event) } }
                    } label: {
                        Label(L("add_to_calendar"), systemImage: "calendar.badge.plus")
                    }
                    .disabled(event == nil)
                    if rideMap != nil {
                        Button {
                            showMap = true
                            // A departure's way along the streets is fetched now (shared view model).
                            model.vm.mapOpened()
                        } label: {
                            Label(L("map"), systemImage: "map")
                        }
                    }
                }
                ToolbarItem(placement: .confirmationAction) { Button(L("ok")) { model.vm.hideDetails() } }
            }
            .confirmationDialog(
                alarmChoice?.stationName ?? "",
                isPresented: Binding(get: { alarmChoice != nil }, set: { if !$0 { alarmChoice = nil } }),
                titleVisibility: .hidden,
                presenting: alarmChoice
            ) { r in
                Button(model.reminders.contains(r.key) ? L("get_off_remove", r.stationName) : L("get_off_alarm", r.stationName)) {
                    toggle(r)
                }
            }
            // Closing the map stops fetching the line's other vehicles.
            .fullScreenCover(isPresented: $showMap, onDismiss: { model.vm.mapClosed() }) {
                NavigationStack {
                    Group {
                        // Rebuilt every second while open (ages tick, the rider's bus moves on) and with each poll.
                        TimelineView(.periodic(from: .now, by: 1)) { _ in
                            if let m = Bridge.shared.rideMap(d: d) {
                                RideMapView(
                                    map: m, d: d,
                                    live: model.live || (d.departure?.tracked ?? false),
                                    notices: model.state.notices,
                                    arrivalReminderFor: { leg, st in
                                        model.vm.remindersAvailable ? model.vm.arrivalReminderFor(d: d, leg: leg, stop: st) : nil
                                    },
                                    onToggleReminder: { toggle($0) },
                                    onDeparturesFrom: { id in
                                        showMap = false
                                        model.vm.departuresFrom(stationId: id)
                                    }
                                )
                            } else {
                                ProgressView()
                            }
                        }
                    }
                    .ignoresSafeArea(edges: .bottom)
                    .navigationTitle(L("map"))
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .confirmationAction) { Button(L("ok")) { showMap = false } }
                    }
                }
            }
            .sheet(isPresented: Binding(get: { editing != nil }, set: { if !$0 { editing = nil } })) {
                if let editing {
                    EventEditor(event: editing, store: Self.eventStore) { self.editing = nil }
                        .ignoresSafeArea()
                }
            }
        }
        // Always full height, like Android: no half-height stop for the sheet to settle into.
        .presentationDetents([.large])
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
                AccessMarks(wheelchair: leg.wheelchair, bikes: leg.bikes, font: .subheadline)
                if let strike = leg.strike { StrikeChip(status: strike) }
                if leg.cancelled { Text(L("cancelled")).font(.subheadline.weight(.bold)).foregroundStyle(Color.late) }
            }
        }
    }

    /// Words of the shared ride text and calendar notes ("Platform %1$@" … filled in shared code).
    private var rideWords: RideWords {
        RideWords(platform: L("platform"), track: L("track"), transfer: L("transfer"), walk: L("walk"), cancelled: L("cancelled"))
    }

    /// The departure reminder, the get-off alarm for where a connection ends, and for a departure the hint that
    /// tapping a stop sets one.
    @ViewBuilder private func reminderSection() -> some View {
        let r = model.vm.reminderFor(d: d)
        let destination = model.vm.destinationReminderFor(d: d)
        let hint = d.departure != nil && !d.loading
        if r != nil || destination != nil || hint || denied {
            Section {
                if let r {
                    let active = model.reminders.contains(r.key)
                    Button { toggle(r) } label: {
                        Label(active ? L("reminder_set") : L("remind_me", Int64(r.leadMinutes)), systemImage: active ? "bell.fill" : "bell")
                    }
                }
                if let destination {
                    let active = model.reminders.contains(destination.key)
                    Button { toggle(destination) } label: {
                        Label(L(active ? "get_off_alarm_set" : "get_off_alarm", destination.stationName), systemImage: active ? "bell.fill" : "bell")
                    }
                }
            } footer: {
                VStack(alignment: .leading, spacing: 4) {
                    if denied { Text(L("reminder_no_permission")).foregroundStyle(Color.late) }
                    if hint { Text(L("get_off_hint")) }
                }
            }
        }
    }

    /// Removes a set reminder, or asks for notifications and then sets it.
    private func toggle(_ r: Reminder) {
        if model.reminders.contains(r.key) {
            model.vm.toggleReminder(r: r)
        } else {
            Task { await askThenSet(r) }
        }
    }

    /// Write-only access is enough to add an event; the editor is shown either way (it lets the user pick and save).
    private func addToCalendar(_ e: CalendarEvent) async {
        _ = try? await Self.eventStore.requestWriteOnlyAccessToEvents()
        editing = e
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
    /// A get-off alarm is set for this stop.
    var alarm: Bool = false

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
            if alarm { Image(systemName: "bell.fill").font(.footnote).foregroundStyle(.tint) }
        }
        .listRowSeparator(.hidden)
        .listRowInsets(EdgeInsets(top: 0, leading: 16, bottom: 0, trailing: 16))
        .frame(minHeight: endpoint ? 44 : 32)
    }
}

/// The vehicle marker: a coloured disc with the mode's symbol (also on the ride map).
struct VehicleMark: View {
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

/// The system's "new event" editor, filled with a ride; it saves to the calendar the user picks.
private struct EventEditor: UIViewControllerRepresentable {
    let event: CalendarEvent
    let store: EKEventStore
    let onDone: () -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onDone: onDone) }

    func makeUIViewController(context: Context) -> EKEventEditViewController {
        let e = EKEvent(eventStore: store)
        e.title = event.title
        e.startDate = Bridge.shared.date(t: event.start)
        e.endDate = Bridge.shared.date(t: event.end)
        e.location = event.location
        e.notes = event.notes
        let vc = EKEventEditViewController()
        vc.eventStore = store
        vc.event = e
        vc.editViewDelegate = context.coordinator
        return vc
    }

    func updateUIViewController(_ vc: EKEventEditViewController, context: Context) {}

    final class Coordinator: NSObject, EKEventEditViewDelegate {
        let onDone: () -> Void
        init(onDone: @escaping () -> Void) { self.onDone = onDone }

        func eventEditViewController(_ controller: EKEventEditViewController, didCompleteWith action: EKEventEditViewAction) {
            onDone()
        }
    }
}
