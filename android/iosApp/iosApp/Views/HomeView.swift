import SwiftUI
import Shared

struct HomeView: View {
    @Environment(AppModel.self) private var model
    @State private var lastDetails: Details?
    @State private var showTime = false
    /// The notices of a tapped ⚠ or strike chip.
    @State private var noticeSheet: NoticeList?
    /// Notices just swiped away: "Notices hidden · Undo" shows for a few seconds.
    @State private var hiddenNotices: [Notice]?
    /// Counts hides, so an older hide's timer does not take down a newer Undo.
    @State private var hideCount = 0
    /// Taps on the star and the line chips: each gives a tick of haptic feedback.
    @State private var favoriteTaps = 0
    @State private var chipTaps = 0

    var body: some View {
        let s = model.state
        List {
            searchSection(s)
            if !model.favorites.isEmpty { favoritesSection }
            if model.dataStatus is TimetableStoreStatusMissing { offlineSection }
            if let end = Bridge.shared.timetableEnd(status: model.dataStatus, today: model.now.date) { timetableEndSection(end) }
            if s.from == nil {
                emptyState
            } else if s.needsDestination {
                // A place has no departure board: say what is missing instead of an empty list.
                Section {
                    Label(L("choose_destination_hint"), systemImage: "mappin.and.ellipse").foregroundStyle(.secondary)
                }
            } else {
                resultsSection(s)
            }
        }
        .listStyle(.insetGrouped)
        // The title stays for the back button of pushed screens, but is not shown: the bar holds only the buttons.
        .navigationTitle(L("app_name"))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .principal) { EmptyView() }
            ToolbarItem(placement: .topBarTrailing) {
                // What is on screen as an image, with the same rows as text.
                if Bridge.shared.canShareBoard(s: s) {
                    Button {
                        let validTo = (model.dataStatus as? TimetableStoreStatusReady)?.validTo
                        let words = ShareWords.current
                        let card = Bridge.shared.boardCard(s: s, source: Texts.source(s, validTo: validTo), words: words)
                        Sharing.share(card: card, text: Bridge.shared.boardShareText(s: s, words: words))
                    } label: {
                        Image(systemName: "square.and.arrow.up")
                    }
                    .accessibilityLabel(L("share"))
                }
            }
            ToolbarItem(placement: .topBarTrailing) {
                if s.from != nil && s.canFavorite { // the current location cannot be saved
                    Button {
                        model.vm.toggleFavorite()
                        favoriteTaps += 1
                    } label: {
                        Image(systemName: model.isFavorite ? "star.fill" : "star")
                    }
                    .accessibilityLabel(L(model.isFavorite ? "unsave" : "save"))
                }
            }
            ToolbarItem(placement: .topBarTrailing) {
                Button { model.vm.open(screen: ScreenSettings.shared) } label: { Image(systemName: "gearshape") }
                    .accessibilityLabel(L("settings"))
            }
        }
        .sensoryFeedback(.selection, trigger: favoriteTaps)
        .sensoryFeedback(.selection, trigger: chipTaps)
        .refreshable { await refresh() }
        .task {
            // Live refresh every 30 s while the screen is visible (the task ends when it disappears).
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(30))
                if !Task.isCancelled { model.vm.autoRefresh() }
            }
        }
        .sheet(isPresented: $showTime) { TimePickerSheet() }
        .sheet(item: $noticeSheet) { NoticesSheet(notices: $0.notices) }
        .safeAreaInset(edge: .bottom) {
            if let hidden = hiddenNotices {
                HStack {
                    Text(L("notices_hidden"))
                    Spacer()
                    Button(L("undo")) {
                        model.vm.undismissNotices(notices: hidden)
                        withAnimation { hiddenNotices = nil }
                    }
                    .bold()
                }
                .padding()
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14))
                .padding(.horizontal)
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .onChange(of: model.details) { _, d in if let d { lastDetails = d } }
        .sheet(isPresented: Binding(get: { model.details != nil }, set: { if !$0 { model.vm.hideDetails() } })) {
            if let d = model.details ?? lastDetails { DetailsSheet(d: d) } // last one stays while the sheet slides away
        }
    }

    /// Keeps the pull-to-refresh spinner until the load ends (read from Kotlin directly: the mirror updates a turn later).
    private func refresh() async {
        model.vm.refresh()
        var waited = 0
        repeat {
            try? await Task.sleep(for: .milliseconds(100))
            waited += 1
        } while ((model.vm.state.value_ as? UiState)?.loading ?? false) && waited < 150
    }

    // MARK: sections

    private func searchSection(_ s: UiState) -> some View {
        Section {
            stationButton(label: L("from"), station: s.from, placeholder: L("from_placeholder"), target: PickTarget.from, walk: model.walkToFrom)
            HStack {
                stationButton(label: L("to"), station: s.to, placeholder: L("to_placeholder"), target: PickTarget.to)
                if s.to != nil {
                    Button { model.vm.clearTo() } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary) }
                        .buttonStyle(.borderless)
                        .accessibilityLabel(L("clear_destination"))
                }
                if s.from != nil && s.to != nil {
                    Button { model.vm.swap() } label: { Image(systemName: "arrow.up.arrow.down") }
                        .buttonStyle(.borderless)
                        .accessibilityLabel(L("swap"))
                }
            }
            Button { showTime = true } label: {
                LabeledContent(L(s.arriveBy ? "arrival_time" : "departure_time")) {
                    Text(s.time.map { Texts.day($0.date, today: model.now.date) + ", " + Texts.time($0) } ?? L("now"))
                }
            }
            .foregroundStyle(.primary)
        }
    }

    /// [walk]: the estimated minutes on foot to the stop ("~6 min walk" under the label), nil for none.
    private func stationButton(label: String, station: Station?, placeholder: String, target: PickTarget, walk: Int? = nil) -> some View {
        Button { model.vm.open(screen: ScreenPicker(target: target)) } label: {
            LabeledContent {
                Text(station?.name ?? placeholder)
                    .foregroundStyle(station == nil ? .secondary : .primary)
                    .lineLimit(1)
            } label: {
                VStack(alignment: .leading, spacing: 1) {
                    Text(label)
                    if let walk {
                        Label(L("walk_approx", Int64(walk)), systemImage: "figure.walk")
                            .font(.caption)
                            .foregroundStyle(.tint)
                            .accessibilityLabel(L("walk_approx_desc", Int64(walk)))
                    }
                }
            }
        }
        .foregroundStyle(.primary)
        .accessibilityIdentifier(target == PickTarget.from ? "station-from" : "station-to") // UITests
    }

    /// Edit (header) reorders and deletes: the first favourite is the widget's, the first four the quick actions.
    private var favoritesSection: some View {
        Section {
            ForEach(model.favorites, id: \.key) { f in
                Button { model.vm.openFavorite(f: f) } label: {
                    Label { FromToText(from: f.from.name, to: f.to?.name) } icon: { Image(systemName: "star.fill") }
                }
                .foregroundStyle(.primary)
            }
            .onDelete { idx in idx.map { model.favorites[$0] }.forEach { model.vm.removeFavorite(f: $0) } }
            .onMove { source, destination in
                // One row at a time; SwiftUI's destination counts the moved row still in place.
                guard let from = source.first else { return }
                let to = destination > from ? destination - 1 : destination
                model.favorites.move(fromOffsets: source, toOffset: destination) // at once, the watcher confirms it
                model.vm.moveFavorite(from: Int32(from), to: Int32(to))
            }
        } header: {
            HStack {
                Text(L("favorites"))
                Spacer()
                EditButton().textCase(nil).font(.subheadline)
            }
        }
    }

    /// One quiet line once the offline timetable has ended.
    private func timetableEndSection(_ end: TimetableEnd) -> some View {
        Section {
            Label(L("timetable_ended", Texts.weekdayDate(end.lastDay)), systemImage: "exclamationmark.triangle")
                .font(.footnote)
                .foregroundStyle(.red)
        }
    }

    private var offlineSection: some View {
        Section {
            VStack(alignment: .leading, spacing: 6) {
                Text(L("offline_missing_title")).font(.headline)
                if let p = model.dataProgress {
                    Text(L(p.phase == TimetableStore.Phase.downloading ? "offline_downloading" : "offline_importing"))
                        .font(.subheadline)
                    if let f = p.fraction { ProgressView(value: f.floatValue) } else { ProgressView() }
                } else {
                    Text(L("offline_missing_body")).font(.subheadline).foregroundStyle(.secondary)
                    Button(L("download_now")) { model.vm.downloadTimetable() }.buttonStyle(.bordered)
                }
            }
            .padding(.vertical, 4)
        }
    }

    @ViewBuilder private var emptyState: some View {
        Section {
            ContentUnavailableView(L("empty_title"), systemImage: "bus", description: Text(L("empty_body")))
            Button { model.locator.locate(model.vm, pickFor: PickTarget.from) } label: {
                if model.nearby is NearbyStateLocating {
                    Label { Text(L("nearby_locating")) } icon: { ProgressView() }
                } else {
                    Label(L("nearest_stop"), systemImage: "location.fill")
                }
            }
            if let failed = model.nearby as? NearbyStateFailed {
                Text(Texts.nearbyProblem(failed.reason)).font(.footnote).foregroundStyle(.secondary)
            }
        }
        if !model.recents.isEmpty {
            Section(L("recent")) {
                ForEach(model.recents, id: \.id) { st in
                    Button { model.vm.pick(target: PickTarget.from, station: st) } label: {
                        StationRow(station: st, symbol: st.isPlace ? Texts.placeSymbol(st) : "clock.arrow.circlepath")
                    }
                    .foregroundStyle(.primary)
                }
            }
        }
    }

    @ViewBuilder private func resultsSection(_ s: UiState) -> some View {
        let validTo = (model.dataStatus as? TimetableStoreStatusReady)?.validTo
        // Swiped-away notices stay hidden until they change or expire; the rows keep their ⚠ and chips.
        let notices = Bridge.shared.bannerNotices(s: s, dismissed: model.dismissedNotices)
        Section {
            if let p = s.problem {
                problem(p)
            }
            if !notices.isEmpty {
                DisclosureGroup(L("notices", Int64(notices.count))) {
                    ForEach(Array(notices.enumerated()), id: \.offset) { _, n in
                        VStack(alignment: .leading, spacing: 4) {
                            Text(n.title).font(.subheadline.weight(.semibold))
                            Text(n.text).font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                }
                .swipeActions(edge: .trailing) { hideNoticesButton(notices) }
                .swipeActions(edge: .leading) { hideNoticesButton(notices) }
                .accessibilityAction(named: L("hide_notices")) { hideNotices(notices) }
            }
            if s.loading && s.departures.isEmpty && s.connections.isEmpty {
                HStack { Spacer(); ProgressView(); Spacer() }.padding()
            }
            let chips = s.lineChips
            if chips.count > 1 || !s.lines.isEmpty {
                lineChipsRow(chips, allSelected: s.lines.isEmpty)
            }
            // Walking From → To when it is short: always the first row, above "Earlier" (it is not a timed row).
            if s.to != nil, let w = s.walk {
                Button { model.vm.showWalk() } label: { WalkRow(w: w, arriveBy: s.arriveBy && s.time != nil) }
                    .foregroundStyle(.primary)
            }
            if !(s.departures.isEmpty && s.connections.isEmpty) && s.canLoadEarlier {
                // Earlier rows are inserted below this one: the list keeps its place, they appear under the button.
                HStack {
                    Spacer()
                    if s.loadingEarlier { ProgressView() } else { Button(L("earlier")) { model.vm.loadEarlier() } }
                    Spacer()
                }
                // A separator starts under a row's first text, here the centred button: start it at the row's edge.
                .alignmentGuide(.listRowSeparatorLeading) { $0[.leading] }
            }
            if s.to == nil {
                let shown = s.shownDepartures
                ForEach(Keyed.rows(shown, key: rowKey)) { row in
                    let d = row.item
                    if let day = Bridge.shared.departureDayHeader(s: s, index: Int32(row.index)) {
                        DayHeader(label: Texts.dayHeader(day, today: model.now.date))
                    }
                    // A Button for the list's tap highlight; the ⚠/strike button inside (borderless) keeps its own taps.
                    let notices = { showNotices(Bridge.shared.departureNotices(s: s, d: d)) }
                    Button { model.vm.showDetails(d: d) } label: {
                        DepartureRow(
                            d: d, now: model.now, live: model.live, timeChosen: s.time != nil, notice: s.departureNotice(d: d),
                            onNotices: notices
                        )
                    }
                    .foregroundStyle(.primary)
                    .accessibilityActions { if s.departureNotice(d: d) || d.strike != nil { Button(L("show_notice"), action: notices) } }
                }
                if !s.departures.isEmpty && shown.isEmpty {
                    // Rows are loaded, just none of the chosen lines: "Later" below fetches more.
                    Text(L("filter_no_match")).foregroundStyle(.secondary)
                }
            } else {
                ForEach(Keyed.rows(s.shownConnections, key: rowKey)) { row in
                    let c = row.item
                    if let day = Bridge.shared.connectionDayHeader(s: s, index: Int32(row.index)) {
                        DayHeader(label: Texts.dayHeader(day, today: model.now.date))
                    }
                    let notices = { showNotices(Bridge.shared.connectionNotices(s: s, c: c)) }
                    Button { model.vm.showDetails(c: c) } label: {
                        ConnectionRow(
                            c: c, now: model.now, live: model.live, timeChosen: s.time != nil, notice: s.connectionNotice(c: c),
                            onNotices: notices
                        )
                    }
                    .foregroundStyle(.primary)
                    .accessibilityActions { if s.connectionNotice(c: c) || c.strike != nil { Button(L("show_notice"), action: notices) } }
                }
            }
            let empty = s.departures.isEmpty && s.connections.isEmpty
            if !s.loading && empty && s.problem == nil && s.source != nil {
                Text(L(s.to == nil ? "no_departures" : s.walkOnly ? "walk_quicker" : "no_connections")).foregroundStyle(.secondary)
            }
            if !empty && s.canLoadLater {
                HStack {
                    Spacer()
                    if s.loadingMore { ProgressView() } else { Button(L("later")) { model.vm.loadMore() } }
                    Spacer()
                }
            }
        } header: {
            HStack {
                Text(L(s.to == nil ? "departures" : "connections"))
                Spacer()
                if let src = Texts.source(s, validTo: validTo) {
                    HStack(spacing: 4) {
                        if model.live { Circle().fill(s.stale ? Color.secondary : Color.onTime).frame(width: 7, height: 7) }
                        Text(src)
                    }
                    .textCase(nil)
                }
            }
        }
    }

    private func showNotices(_ notices: [Notice]) {
        if !notices.isEmpty { noticeSheet = NoticeList(notices: notices) }
    }

    private func hideNoticesButton(_ notices: [Notice]) -> some View {
        Button(L("hide_notices"), systemImage: "eye.slash") { hideNotices(notices) }.tint(.gray)
    }

    /// Hides [notices] until they change or expire, and offers Undo for a few seconds.
    private func hideNotices(_ notices: [Notice]) {
        model.vm.dismissNotices(notices: notices)
        hideCount += 1
        let count = hideCount
        withAnimation { hiddenNotices = notices }
        UIAccessibility.post(notification: .announcement, argument: L("notices_hidden"))
        Task {
            try? await Task.sleep(for: .seconds(6))
            withAnimation { if hideCount == count { hiddenNotices = nil } }
        }
    }

    /// Line + direction filter of a departure board; nothing selected ("All lines") shows every row.
    private func lineChipsRow(_ chips: [LineChip], allSelected: Bool) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ChipButton(selected: allSelected) { model.vm.clearLines(); chipTaps += 1 } label: { Text(L("all_lines")) }
                ForEach(chips, id: \.key) { c in
                    ChipButton(selected: c.selected) { model.vm.toggleLine(key: c.key); chipTaps += 1 } label: {
                        HStack(spacing: 6) {
                            LineBadge(line: c.line, mode: c.mode)
                            Text(c.destination).lineLimit(1)
                        }
                    }
                    .accessibilityElement(children: .combine)
                    .accessibilityLabel(L("line_to", c.line, c.destination))
                    .accessibilityAddTraits(c.selected ? .isSelected : [])
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 6)
        }
        .listRowInsets(EdgeInsets())
    }

    private func problem(_ p: Problem) -> some View {
        let (title, body): (String, String?) = switch p {
        case .noDataOffline: (L("problem_offline_title"), L("problem_offline_body"))
        case .outOfRange: (L("problem_range_title"), L("problem_range_body"))
        case .needsInternet: (L("problem_internet_title"), L("problem_internet_body"))
        default: (L("problem_failed_title"), nil)
        }
        return ContentUnavailableView {
            Label(title, systemImage: "wifi.exclamationmark")
        } description: {
            if let body { Text(body) }
        } actions: {
            Button(L("retry")) { model.vm.refresh() }.buttonStyle(.bordered)
        }
    }
}

/// A capsule toggle: prominent when selected.
private struct ChipButton<Content: View>: View {
    let selected: Bool
    let action: () -> Void
    @ViewBuilder let label: () -> Content

    var body: some View {
        if selected {
            Button(action: action, label: label).buttonStyle(.borderedProminent).buttonBorderShape(.capsule)
        } else {
            Button(action: action, label: label).buttonStyle(.bordered).buttonBorderShape(.capsule)
        }
    }
}
