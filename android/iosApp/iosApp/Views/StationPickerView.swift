import SwiftUI
import Shared

/// Choosing a stop: search, stops near you, favourites and recent stops.
struct StationPickerView: View {
    @Environment(AppModel.self) private var model
    let target: PickTarget
    @State private var query = ""
    @State private var results: [Station] = []
    @State private var pending: (any Shared.Cancellable)?
    @State private var searching = false
    @State private var places: [Station] = []
    @State private var pendingPlaces: (any Shared.Cancellable)?
    @State private var placesDelay: Task<Void, Never>?
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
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
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: L(target == PickTarget.from ? "search_from" : "search_to"))
        .onSubmit(of: .search) { if let first = shownResults.first ?? shownPlaces.first { model.vm.pick(target: target, station: first) } }
        .onChange(of: query) { _, q in
            search(q)
            searchPlaces(q)
        }
        .onAppear {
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
        Button { model.vm.pick(target: target, station: st) } label: {
            StationRow(station: st, symbol: symbol, trailing: trailing, alert: Texts.stationAlert(model.vm, st, now: model.now), detail: detail)
        }
        .foregroundStyle(.primary)
    }

    private func uniqueStations(_ list: [Station]) -> [Station] {
        var seen = Set<String>()
        return list.filter { seen.insert($0.id).inserted }
    }

    /// "Current location": the position itself becomes From or To.
    @ViewBuilder private var hereSection: some View {
        Section {
            if model.here == .locating {
                Label { Text(L("nearby_locating")) } icon: { ProgressView() }
            } else {
                Button { model.locator.locateHere(model.vm, target: target, name: L("current_location")) } label: {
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
