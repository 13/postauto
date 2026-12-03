import CoreLocation
import Shared
import UIKit

/// One position for "stops near me" or "Current location" (when in use only). Hands it to the shared view model,
/// which finds the stops or picks the position.
@MainActor
final class Locator: NSObject, CLLocationManagerDelegate {
    /// What a position is for: nearby stops ([pickFor]: use the nearest directly), or the current location itself as
    /// From or To, named with the localized "Current location".
    private enum Purpose {
        case nearby(pickFor: PickTarget?)
        case here(target: PickTarget, name: String)
    }

    private let manager = CLLocationManager()
    /// Every request waiting for the one position being fetched (the picker may ask for nearby stops and the
    /// current location at the same time; neither may be left "locating").
    private var waiting: [(vm: MainViewModel, purpose: Purpose)] = []
    private var askedPermissionFor: (vm: MainViewModel, purpose: Purpose)?
    private var timeout: Task<Void, Never>?

    override init() {
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
    }

    var authorized: Bool {
        manager.authorizationStatus == .authorizedWhenInUse || manager.authorizationStatus == .authorizedAlways
    }

    /// Locates; asks for permission the first time; after a refusal opens the app's Settings page (iOS asks only once).
    /// [pickFor]: use the nearest stop directly.
    func locate(_ vm: MainViewModel, pickFor: PickTarget?) {
        request(vm, .nearby(pickFor: pickFor))
    }

    /// "Current location" in the stop picker: the position becomes [target] (same permission steps as [locate]).
    func locateHere(_ vm: MainViewModel, target: PickTarget, name: String) {
        request(vm, .here(target: target, name: name))
    }

    private func request(_ vm: MainViewModel, _ purpose: Purpose) {
        if manager.authorizationStatus == .restricted { // parental controls: nothing the user can allow here
            denied(vm, purpose)
            return
        }
        switch LocationKt.locationStep(granted: authorized, canAsk: manager.authorizationStatus == .notDetermined) {
        case .ask:
            askedPermissionFor = (vm, purpose)
            manager.requestWhenInUseAuthorization()
        case .openSettings:
            denied(vm, purpose)
            if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
        default:
            start(vm, purpose)
        }
    }

    private func denied(_ vm: MainViewModel, _ purpose: Purpose) {
        switch purpose {
        case .nearby: vm.locationDenied()
        case .here: vm.hereDenied()
        }
    }

    private func start(_ vm: MainViewModel, _ purpose: Purpose) {
        let began: Bool
        switch purpose {
        case .nearby: began = vm.locationRequested()
        case .here: began = vm.hereRequested()
        }
        guard began else { return } // already locating for this purpose
        if let last = manager.location, -last.timestamp.timeIntervalSinceNow < 120 {
            found(vm, purpose, last.coordinate)
            return
        }
        waiting.append((vm, purpose))
        guard waiting.count == 1 else { return } // a position is already on its way
        manager.requestLocation()
        timeout?.cancel()
        timeout = Task { [weak self] in
            try? await Task.sleep(for: .seconds(12))
            if !Task.isCancelled { self?.deliver(nil) }
        }
    }

    private func found(_ vm: MainViewModel, _ purpose: Purpose, _ c: CLLocationCoordinate2D) {
        switch purpose {
        case .nearby(let pickFor):
            vm.locate(lat: c.latitude, lon: c.longitude, pickFor: pickFor)
        case .here(let target, let name):
            vm.hereFound(target: target, lat: c.latitude, lon: c.longitude, name: name)
        }
    }

    private func deliver(_ location: CLLocation?) {
        timeout?.cancel()
        let all = waiting
        waiting = []
        for w in all {
            if let c = location?.coordinate {
                found(w.vm, w.purpose, c)
            } else {
                switch w.purpose {
                case .nearby: w.vm.locationUnavailable()
                case .here: w.vm.hereUnavailable()
                }
            }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        let last = locations.last
        Task { @MainActor in self.deliver(last) }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        Task { @MainActor in self.deliver(nil) }
    }

    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        Task { @MainActor in
            guard let asked = self.askedPermissionFor else { return }
            switch self.manager.authorizationStatus {
            case .notDetermined: return
            case .denied, .restricted:
                self.askedPermissionFor = nil
                self.denied(asked.vm, asked.purpose)
            default:
                self.askedPermissionFor = nil
                self.start(asked.vm, asked.purpose)
            }
        }
    }
}
