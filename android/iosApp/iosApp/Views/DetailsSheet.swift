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
    /// "Reminder set for 16:12" / "Reminder removed", shown for a moment after the bell is tapped.
    @State private var toast: String?
    /// The strike notice behind a tapped chip.
    @State private var noticeSheet: NoticeList?
    /// Reminders set and removed here: haptic feedback for each.
    @State private var remindersSet = 0
    @State private var remindersRemoved = 0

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
                // The header with its actions: line and destination of a departure, or the connection's summary.
                Section {
                    header(shown: shown, words: words, event: event, hasMap: rideMap != nil)
                    // The walk row's details: its distance, and that an estimate is only the straight line.
                    if let w = d.walk {
                        Text(w.estimated ? Texts.distance(w.meters) + " · " + L("walk_approximate") : Texts.distance(w.meters))
                            .font(.footnote).foregroundStyle(.secondary)
                    }
                }
                if model.vm.remindersAvailable {
                    reminderSection()
                }
                ForEach(Array(shown.enumerated()), id: \.offset) { i, ls in
                    Section {
                        // A departure's only ride is the header.
                        if d.departure == nil || i > 0 { legHeader(ls.leg) }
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
                                    VehicleBetween(mode: ls.leg.mode, color: color, first: j == 0, hollow: vehicle?.fromTimes ?? false)
                                }
                                let alarm = j > 0 && model.vm.remindersAvailable ? model.vm.arrivalReminderFor(d: d, leg: Int32(i), stop: st) : nil
                                StopRow(st: st, mode: ls.leg.mode, first: j == 0, last: j == stops.count - 1, color: color, live: legLive,
                                        vehicleMode: stopped && j == vehicleAt ? ls.leg.mode : nil,
                                        vehicleHollow: vehicle?.fromTimes ?? false,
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
                ToolbarItem(placement: .confirmationAction) { Button(L("ok")) { model.vm.hideDetails() } }
            }
            .overlay(alignment: .bottom) {
                if let toast {
                    Text(toast)
                        .font(.subheadline)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 10)
                        .background(.regularMaterial, in: Capsule())
                        .padding(.bottom, 24)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                        .accessibilityAddTraits(.updatesFrequently)
                }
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
            .sheet(item: $noticeSheet) { NoticesSheet(notices: $0.notices) }
        }
        .sensoryFeedback(.success, trigger: remindersSet)
        .sensoryFeedback(.impact(weight: .light), trigger: remindersRemoved)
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
            // "Walk · 3 min · 174 m → Meran, Theaterplatz" (EFA's distance along the streets when it gives one;
            // the walk row's details show it in their note instead).
            let mins = Bridge.shared.walkLegMinutes(leg: leg).map { Int64($0.intValue) }
            let distance = d.walk == nil ? leg.meters.map { Texts.distance($0.int32Value) } : nil
            Label([L("walk"), mins.map { L("minutes_short", $0) }, distance].compactMap { $0 }.joined(separator: " · ") + " →\u{00A0}" + leg.to.name, systemImage: "figure.walk")
                .lineLimit(2)
                .foregroundStyle(.secondary)
                .accessibilityLabel([L("walk"), mins.map { L("walk_exact_desc", $0) }, distance, "→ " + leg.to.name].compactMap { $0 }.joined(separator: ", "))
        } else {
            HStack(spacing: 10) {
                LineBadge(line: leg.line, mode: leg.mode)
                Text(leg.direction).font(.headline).lineLimit(2)
                AccessMarks(wheelchair: leg.wheelchair, bikes: leg.bikes, font: .subheadline)
                if let strike = leg.strike { strikeButton(strike, leg) }
                if leg.cancelled { Text(L("cancelled")).font(.subheadline.weight(.bold)).foregroundStyle(Color.late) }
            }
        }
    }

    /// The strike chip as a button (44 pt to touch) that opens the strike notice.
    private func strikeButton(_ strike: StrikeStatus, _ leg: Leg) -> some View {
        Button {
            let notices = Bridge.shared.legStrikeNotices(notices: model.state.notices, leg: leg)
            if !notices.isEmpty { noticeSheet = NoticeList(notices: notices) }
        } label: {
            StrikeChip(status: strike).frame(minHeight: 44).contentShape(Rectangle())
        }
        .buttonStyle(.borderless)
        .accessibilityHint(L("show_notice"))
    }

    /// Words of the shared ride text and calendar notes ("Platform %1$@" … filled in shared code).
    private var rideWords: RideWords {
        RideWords(platform: L("platform"), track: L("track"), transfer: L("transfer"), walk: L("walk"), cancelled: L("cancelled"))
    }

    /// Under the header: notifications being off, and for a departure the quiet hint that tapping a stop sets a
    /// get-off alert (the reminder itself is the header's bell).
    @ViewBuilder private func reminderSection() -> some View {
        let hint = d.departure != nil && !d.loading
        if hint || denied {
            VStack(alignment: .leading, spacing: 4) {
                if denied { Text(L("reminder_no_permission")).foregroundStyle(Color.late) }
                if hint { Text(L("get_off_hint")).foregroundStyle(.secondary) }
            }
            .font(.footnote)
            .listRowBackground(Color.clear)
            .listRowInsets(EdgeInsets(top: 0, leading: 20, bottom: 0, trailing: 20))
        }
    }

    /// The header: a departure's line, destination (up to two lines) and strike chip, or a connection's times, ends,
    /// duration and changes; then Map (when there is one), the reminder bell and ⋮ with Share, Add to calendar and the
    /// get-off alert for where a connection ends.
    @ViewBuilder private func header(shown: [LegStops], words: RideWords, event: CalendarEvent?, hasMap: Bool) -> some View {
        // Actions at the top right, also when from → to or the destination takes two lines.
        HStack(alignment: .top, spacing: 10) {
            if let summary = Bridge.shared.rideSummary(d: d) {
                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: 4) {
                        if let t = summary.departs { TimeColumn(planned: t, estimated: model.live ? summary.departsLive : nil, cancelled: false) }
                        Text("→").font(.title3)
                        if let t = summary.arrives { TimeColumn(planned: t, estimated: model.live ? summary.arrivesLive : nil, cancelled: false) }
                    }
                    // One line when it fits, else from and "→ to" on a line each (never broken inside a name).
                    FromToText(from: summary.from, to: summary.to).font(.subheadline)
                    Text(
                        [summary.duration.map { $0.hours == 0 ? L("minutes_short", $0.minutes) : L("hours_minutes", $0.hours, String(format: "%02lld", $0.minutes)) },
                         summary.walkOnly ? nil : Texts.transfers(Int32(summary.changes))].compactMap { $0 }.joined(separator: " · ")
                    )
                    .font(.caption).foregroundStyle(.secondary)
                }
                .accessibilityElement(children: .combine)
                .accessibilityAddTraits(.isHeader)
            } else if let leg = shown.first?.leg {
                LineBadge(line: leg.line, mode: leg.mode)
                VStack(alignment: .leading, spacing: 2) {
                    Text(leg.direction).font(.headline).lineLimit(2).accessibilityAddTraits(.isHeader)
                    HStack(spacing: 6) {
                        if let strike = leg.strike { strikeButton(strike, leg) }
                        if leg.cancelled { Text(L("cancelled")).font(.subheadline.weight(.bold)).foregroundStyle(Color.late) }
                        AccessMarks(wheelchair: leg.wheelchair, bikes: leg.bikes, font: .subheadline)
                    }
                }
            }
            Spacer(minLength: 4)
            if hasMap {
                Button {
                    showMap = true
                    // A departure's way along the streets is fetched now (shared view model).
                    model.vm.mapOpened()
                } label: {
                    Image(systemName: "map").frame(width: 44, height: 44)
                }
                .buttonStyle(.borderless)
                .accessibilityLabel(L("map"))
                .help(L("map"))
            }
            if model.vm.remindersAvailable, let r = model.vm.reminderFor(d: d) {
                let active = model.reminders.contains(r.key)
                let label = active ? L("reminder_set") : L("remind_me", Int64(r.leadMinutes))
                Button { toggle(r) } label: {
                    Image(systemName: active ? "bell.fill" : "bell")
                        .foregroundStyle(active ? Color.accentColor : Color.primary)
                        .frame(width: 44, height: 44)
                }
                .buttonStyle(.borderless)
                .accessibilityLabel(label)
                .help(label)
            }
            Menu {
                // The ride as an image, with its text as the caption.
                Button {
                    let card = Bridge.shared.rideCard(d: d, live: model.live, notices: model.state.notices, words: ShareWords.current)
                    Sharing.share(card: card, text: Bridge.shared.shareText(d: d, words: words))
                } label: {
                    Label(L("share"), systemImage: "square.and.arrow.up")
                }
                Button {
                    if let event { Task { await addToCalendar(event) } }
                } label: {
                    Label(L("add_to_calendar"), systemImage: "calendar.badge.plus")
                }
                .disabled(event == nil)
                if model.vm.remindersAvailable, let destination = model.vm.destinationReminderFor(d: d) {
                    let active = model.reminders.contains(destination.key)
                    Button { toggle(destination) } label: {
                        Label(L(active ? "get_off_remove" : "get_off_alarm", destination.stationName), systemImage: active ? "bell.fill" : "bell")
                    }
                }
            } label: {
                Image(systemName: "ellipsis.circle").frame(width: 44, height: 44)
            }
            .accessibilityLabel(L("more_options"))
        }
    }

    /// "Reminder set for 16:12" / "Reminder removed" for two seconds.
    private func announce(_ r: Reminder, set: Bool) {
        let text = set ? L("reminder_set_for", Bridge.shared.reminderTime(r: r)) : L("reminder_removed")
        if set { remindersSet += 1 } else { remindersRemoved += 1 }
        withAnimation { toast = text }
        UIAccessibility.post(notification: .announcement, argument: text)
        Task {
            try? await Task.sleep(for: .seconds(2))
            withAnimation { if toast == text { toast = nil } }
        }
    }

    /// Removes a set reminder, or asks for notifications and then sets it.
    private func toggle(_ r: Reminder) {
        if model.reminders.contains(r.key) {
            model.vm.toggleReminder(r: r)
            announce(r, set: false)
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
        if granted {
            model.vm.toggleReminder(r: r)
            announce(r, set: true)
        }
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
    /// The vehicle's place is estimated from live times (no GPS): its mark is hollow.
    var vehicleHollow: Bool = false
    /// A get-off alarm is set for this stop.
    var alarm: Bool = false
    /// The time column, wider with larger text (VehicleBetween keeps the same).
    @ScaledMetric(relativeTo: .subheadline) private var timeWidth: CGFloat = 48

    var body: some View {
        let planned = last ? (st.arrPlanned ?? st.depPlanned) : (st.depPlanned ?? st.arrPlanned)
        let est = last ? (st.arrEstimated ?? st.depEstimated) : (st.depEstimated ?? st.arrEstimated)
        let endpoint = first || last
        HStack(spacing: 10) {
            Group {
                if let planned { TimeColumn(planned: planned, estimated: live ? est : nil, cancelled: false, big: false) }
            }
            .frame(width: timeWidth, alignment: .leading)
            ZStack {
                VStack(spacing: 0) {
                    Rectangle().fill(first ? .clear : color).frame(width: 4)
                    Rectangle().fill(last ? .clear : color).frame(width: 4)
                }
                Circle().fill(color).frame(width: endpoint ? 14 : 9)
                if endpoint { Circle().fill(.white).frame(width: 8) }
                if let vehicleMode { VehicleMark(mode: vehicleMode, color: color, hollow: vehicleHollow) }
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

/// The vehicle marker: a coloured disc with the mode's symbol (also on the ride map); [hollow]: its place is
/// estimated from live times (no GPS), a white disc with a ring and the symbol in the line's colour.
struct VehicleMark: View {
    let mode: Mode
    let color: Color
    var hollow: Bool = false

    var body: some View {
        if hollow {
            Image(systemName: mode.symbol)
                .font(.system(size: 11))
                .foregroundStyle(color)
                .frame(width: 22, height: 22)
                .background(Color.white, in: Circle())
                .overlay(Circle().strokeBorder(color, lineWidth: 2))
                .accessibilityLabel(L("estimated_position"))
        } else {
            Image(systemName: mode.symbol)
                .font(.system(size: 11))
                .foregroundStyle(.white)
                .frame(width: 22, height: 22)
                .background(color, in: Circle())
        }
    }
}

/// The vehicle on the line between the previous stop and the one it is heading to.
private struct VehicleBetween: View {
    let mode: Mode
    let color: Color
    let first: Bool
    var hollow: Bool = false
    /// As StopRow's time column.
    @ScaledMetric(relativeTo: .subheadline) private var timeWidth: CGFloat = 48

    var body: some View {
        HStack(spacing: 10) {
            Spacer().frame(width: timeWidth)
            ZStack {
                VStack(spacing: 0) {
                    Rectangle().fill(first ? .clear : color).frame(width: 4)
                    Rectangle().fill(color).frame(width: 4)
                }
                VehicleMark(mode: mode, color: color, hollow: hollow)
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
