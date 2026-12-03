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
                hereSection
                nearbySection
                let favStations = uniqueStations(model.favorites.flatMap { [$0.from] + ($0.to.map { [$0] } ?? []) })
                if !favStations.isEmpty {
                    Section(L("favorites")) {
                        ForEach(favStations, id: \.id) { st in pickRow(st, symbol: "star.fill") }
                    }
                }
                if !model.recents.isEmpty {
                    Section(L("recent")) {
                        ForEach(model.recents, id: \.id) { st in
                            pickRow(st, symbol: st.isPlace ? Texts.placeSymbol(st) : "clock.arrow.circlepath")
                        }
                    }
                }
                if favStations.isEmpty && model.recents.isEmpty {
                    Text(L("search_hint")).foregroundStyle(.secondary)
                }
            } else if results.isEmpty && places.isEmpty && searching {
                HStack { Spacer(); ProgressView(); Spacer() }
            } else if results.isEmpty && places.isEmpty {
                ContentUnavailableView.search(text: query)
            } else {
                ForEach(results, id: \.id) { st in pickRow(st, symbol: "mappin") }
                if !places.isEmpty {
                    Section(L("places_section")) {
                        ForEach(places, id: \.id) { st in pickRow(st, symbol: Texts.placeSymbol(st)) }
                    }
                }
            }
        }
        .navigationTitle(L(target == PickTarget.from ? "from" : "to"))
        .navigationBarTitleDisplayMode(.inline)
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: L(target == PickTarget.from ? "search_from" : "search_to"))
        .onSubmit(of: .search) { if let first = results.first ?? places.first { model.vm.pick(target: target, station: first) } }
        .onChange(of: query) { _, q in
            search(q)
            searchPlaces(q)
        }
        .onAppear {
            // Permission already given earlier: show nearby stops right away.
            if model.locator.authorized { model.locator.locate(model.vm, pickFor: nil) }
        }
        .onChange(of: scenePhase) { _, phase in
            // Back from Settings with location now allowed: show the stops without another tap.
            if phase == .active, model.locator.authorized, model.nearby is NearbyStateFailed {
                model.locator.locate(model.vm, pickFor: nil)
            }
        }
        .onDisappear {
            pending?.cancel()
            placesDelay?.cancel()
            pendingPlaces?.cancel()
        }
    }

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

    private func pickRow(_ st: Station, symbol: String, trailing: String? = nil) -> some View {
        Button { model.vm.pick(target: target, station: st) } label: {
            StationRow(station: st, symbol: symbol, trailing: trailing, alert: Texts.stationAlert(model.vm, st, now: model.now))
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

    @ViewBuilder private var nearbySection: some View {
        Section(L("nearby")) {
            if let stops = Bridge.shared.foundStops(n: model.nearby) {
                ForEach(stops.prefix(5), id: \.station.id) { sd in
                    pickRow(sd.station, symbol: "location.fill", trailing: Texts.distance(sd.meters))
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
