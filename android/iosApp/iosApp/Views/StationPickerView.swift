import SwiftUI
import Shared

/// Choosing a stop: search, stops near you, favourites and recent stops.
struct StationPickerView: View {
    @Environment(AppModel.self) private var model
    let target: PickTarget
    @State private var query = ""
    /// The search field is active (cursor in it, Cancel shown).
    @State private var searchActive = false
    /// A stop was chosen: the list keeps showing what it showed for [leavingQuery] while the search closes and the
    /// view slides away (closing the search empties [query]).
    @State private var leaving = false
    @State private var leavingQuery = ""
    /// The pick that waits for the search to close (cancelled if the view goes away first).
    @State private var pickDelay: Task<Void, Never>?
    @State private var results: [Station] = []
    @State private var pending: (any Shared.Cancellable)?
    @State private var searching = false
    @State private var places: [Station] = []
    @State private var pendingPlaces: (any Shared.Cancellable)?
    @State private var placesDelay: Task<Void, Never>?
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        let query = leaving ? leavingQuery : self.query
        List {
            if query.trimmingCharacters(in: .whitespaces).isEmpty {
                // Nothing that the other field holds; for To no "Current location" and no nearby stops (shared logic).
                let sug = Bridge.shared.pickerSuggestions(target: target, s: model.state, favorites: model.favorites, recents: model.recents, nearby: model.nearby)
                if sug.here { hereSection }
                if sug.nearby { nearbySection(sug.nearbyStops) }
                if !sug.favorites.isEmpty {
                    Section(L("favorites")) {
                        ForEach(sug.favorites, id: \.id) { st in pickRow(st, symbol: "star.fill") }
                    }
                }
                if !sug.recents.isEmpty {
                    Section(L("recent")) {
                        ForEach(sug.recents, id: \.id) { st in
                            pickRow(st, symbol: st.isPlace ? Texts.placeSymbol(st) : "clock.arrow.circlepath")
                        }
                    }
                }
                if sug.favorites.isEmpty && sug.recents.isEmpty {
                    Text(L("search_hint")).foregroundStyle(.secondary)
                }
            } else if shownResults.isEmpty && shownPlaces.isEmpty && searching {
                HStack { Spacer(); ProgressView(); Spacer() }
            } else if shownResults.isEmpty && shownPlaces.isEmpty {
                ContentUnavailableView.search(text: query)
            } else {
                ForEach(shownResults, id: \.id) { st in pickRow(st, symbol: "mappin") }
                if !shownPlaces.isEmpty {
                    Section(L("places_section")) {
                        ForEach(shownPlaces, id: \.id) { st in pickRow(st, symbol: Texts.placeSymbol(st)) }
                    }
                }
            }
        }
        .navigationTitle(L(target == PickTarget.from ? "from" : "to"))
        .navigationBarTitleDisplayMode(.inline)
        .searchable(text: $query, isPresented: $searchActive, placement: .navigationBarDrawer(displayMode: .always), prompt: L(target == PickTarget.from ? "search_from" : "search_to"))
        .onSubmit(of: .search) { if let first = shownResults.first ?? shownPlaces.first { choose(first) } }
        .onChange(of: self.query) { _, q in
            guard !leaving else { return }
            search(q)
            searchPlaces(q)
        }
        .onAppear {
            leaving = false
            // Permission already given earlier: show nearby stops right away (only From shows them).
            if target == PickTarget.from && model.locator.authorized { model.locator.locate(model.vm, pickFor: nil) }
        }
        .onChange(of: scenePhase) { _, phase in
            // Back from Settings with location now allowed: show the stops without another tap.
            if phase == .active, target == PickTarget.from, model.locator.authorized, model.nearby is NearbyStateFailed {
                model.locator.locate(model.vm, pickFor: nil)
            }
        }
        .onDisappear {
            pickDelay?.cancel()
            pending?.cancel()
            placesDelay?.cancel()
            pendingPlaces?.cancel()
        }
    }

    /// Search results without what the other field holds (picking it would only swap the two).
    private var shownResults: [Station] { Bridge.shared.withoutOtherField(results: results, target: target, s: model.state) }
    private var shownPlaces: [Station] { Bridge.shared.withoutOtherField(results: places, target: target, s: model.state) }

    private func search(_ q: String) {
        pending?.cancel()
        guard !q.trimmingCharacters(in: .whitespaces).isEmpty else {
            results = []
            searching = false
            return
        }
        searching = true
        pending = model.vm.searchAsync(q: q) { found in
            MainActor.assumeIsolated {
                results = found
                searching = false
            }
        }
    }

    /// Addresses and places (EFA, online): their own, slower request after a short pause in typing. A new query
    /// cancels the pause and the request of the old one; the stop results never wait for it.
    private func searchPlaces(_ q: String) {
        placesDelay?.cancel()
        pendingPlaces?.cancel()
        guard !q.trimmingCharacters(in: .whitespaces).isEmpty else {
            places = []
            return
        }
        placesDelay = Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(350))
            guard !Task.isCancelled else { return }
            pendingPlaces = model.vm.searchPlacesAsync(q: q) { found in
                MainActor.assumeIsolated { places = found }
            }
        }
    }

    private func pickRow(_ st: Station, symbol: String, trailing: String? = nil, detail: String? = nil) -> some View {
        Button { choose(st) } label: {
            StationRow(station: st, symbol: symbol, trailing: trailing, alert: Texts.stationAlert(model.vm, st, now: model.now), detail: detail)
        }
        .foregroundStyle(.primary)
        .accessibilityIdentifier("station-row") // UITests
    }

    /// Picking pops this view. If the search is still active then, UIKit's search controller stays active with it
    /// and takes the keyboard back on a later update of Home (e.g. when the timetable has loaded): close the search
    /// first, not only the keyboard, and pop once it has closed.
    private func choose(_ st: Station) {
        guard !leaving else { return } // a second tap while the first pick waits
        guard searchActive else {
            model.vm.pick(target: target, station: st)
            return
        }
        leavingQuery = query
        leaving = true
        hideKeyboard()
        searchActive = false
        pickDelay = Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(350))
            guard !Task.isCancelled else { return }
            model.vm.pick(target: target, station: st)
        }
    }

    private func hideKeyboard() {
        UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
    }

    /// "Current location": the position itself becomes From or To.
    @ViewBuilder private var hereSection: some View {
        Section {
            if model.here == .locating {
                Label { Text(L("nearby_locating")) } icon: { ProgressView() }
            } else {
                Button {
                    // The position becomes the stop and pops this view: close the search (its query is empty
                    // here) so it does not take the keyboard back on Home, as in choose().
                    hideKeyboard()
                    searchActive = false
                    model.locator.locateHere(model.vm, target: target, name: L("current_location"))
                } label: {
                    switch model.here {
                    case .noLocation: Label(Texts.nearbyProblem(.noLocation), systemImage: "location.circle")
                    case .denied: Label(Texts.nearbyProblem(.denied), systemImage: "location.circle")
                    default: Label(L("current_location"), systemImage: "location.circle")
                    }
                }
            }
        }
    }

    /// [stops]: the found stops near the user (shared: at most five, without the chosen ones), else nil.
    @ViewBuilder private func nearbySection(_ stops: [NearbyStop]?) -> some View {
        Section(L("nearby")) {
            if let stops {
                ForEach(stops, id: \.station.id) { n in
                    // "~4 min walk · 300 m": an offline estimate of the walk, the distance as the crow flies.
                    pickRow(n.station, symbol: "location.fill", detail: L("walk_approx", Int64(n.walkMinutes)) + " · " + Texts.distance(n.meters))
                }
            } else if model.nearby is NearbyStateLocating {
                Label { Text(L("nearby_locating")) } icon: { ProgressView() }
            } else {
                Button { model.locator.locate(model.vm, pickFor: nil) } label: {
                    if let failed = model.nearby as? NearbyStateFailed {
                        Label(Texts.nearbyProblem(failed.reason), systemImage: "location")
                    } else {
                        Label(L("nearby_show"), systemImage: "location")
                    }
                }
            }
        }
    }
}
