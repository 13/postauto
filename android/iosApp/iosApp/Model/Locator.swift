import CoreLocation
import Shared
import UIKit

/// One position for "stops near me" (when in use only). Hands it to the shared view model, which finds the stops.
@MainActor
final class Locator: NSObject, CLLocationManagerDelegate {
    private let manager = CLLocationManager()
    private var waiting: (vm: MainViewModel, pickFor: PickTarget?)?
    private var askedPermissionFor: (vm: MainViewModel, pickFor: PickTarget?)?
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
        if manager.authorizationStatus == .restricted { // parental controls: nothing the user can allow here
            vm.locationDenied()
            return
        }
        switch LocationKt.locationStep(granted: authorized, canAsk: manager.authorizationStatus == .notDetermined) {
        case .ask:
            askedPermissionFor = (vm, pickFor)
            manager.requestWhenInUseAuthorization()
        case .openSettings:
            vm.locationDenied()
            if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
        default:
            start(vm, pickFor: pickFor)
        }
    }

    private func start(_ vm: MainViewModel, pickFor: PickTarget?) {
        guard vm.locationRequested() else { return } // already locating
        if let last = manager.location, -last.timestamp.timeIntervalSinceNow < 120 {
            vm.locate(lat: last.coordinate.latitude, lon: last.coordinate.longitude, pickFor: pickFor)
            return
        }
        waiting = (vm, pickFor)
        manager.requestLocation()
        timeout?.cancel()
        timeout = Task { [weak self] in
            try? await Task.sleep(for: .seconds(12))
            if !Task.isCancelled { self?.deliver(nil) }
        }
    }

    private func deliver(_ location: CLLocation?) {
        timeout?.cancel()
        guard let w = waiting else { return }
        waiting = nil
        if let c = location?.coordinate {
            w.vm.locate(lat: c.latitude, lon: c.longitude, pickFor: w.pickFor)
        } else {
            w.vm.locationUnavailable()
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
                asked.vm.locationDenied()
            default:
                self.askedPermissionFor = nil
                self.start(asked.vm, pickFor: asked.pickFor)
            }
        }
    }
}
