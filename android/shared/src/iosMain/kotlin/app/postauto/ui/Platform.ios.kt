package app.postauto.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import platform.CoreLocation.CLLocation
import platform.CoreLocation.CLLocationManager
import platform.CoreLocation.CLLocationManagerDelegateProtocol
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedAlways
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedWhenInUse
import platform.CoreLocation.kCLAuthorizationStatusNotDetermined
import platform.CoreLocation.kCLLocationAccuracyHundredMeters
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.timeIntervalSinceDate
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNUserNotificationCenter
import platform.darwin.NSObject
import kotlin.coroutines.resume

private fun CLLocationManager.allowed() =
    authorizationStatus == kCLAuthorizationStatusAuthorizedWhenInUse || authorizationStatus == kCLAuthorizationStatusAuthorizedAlways

@OptIn(ExperimentalForeignApi::class)
private fun CLLocation.toLatLon() = coordinate.useContents { LatLon(latitude, longitude) }

/** Receives CoreLocation callbacks; CLLocationManager holds its delegate weakly, so owners keep a reference. */
private class LocationDelegate : NSObject(), CLLocationManagerDelegateProtocol {
    var onLocation: ((CLLocation?) -> Unit)? = null
    var onAuthorization: ((CLLocationManager) -> Unit)? = null

    override fun locationManager(manager: CLLocationManager, didUpdateLocations: List<*>) {
        onLocation?.invoke(didUpdateLocations.lastOrNull() as? CLLocation)
        onLocation = null
    }

    override fun locationManager(manager: CLLocationManager, didFailWithError: NSError) {
        onLocation?.invoke(null)
        onLocation = null
    }

    override fun locationManagerDidChangeAuthorization(manager: CLLocationManager) {
        if (manager.authorizationStatus != kCLAuthorizationStatusNotDetermined) onAuthorization?.invoke(manager)
    }
}

private class IosLocator : Locator {
    val manager = CLLocationManager().apply { desiredAccuracy = kCLLocationAccuracyHundredMeters }
    val delegate = LocationDelegate().also { manager.delegate = it }

    override fun hasPermission() = manager.allowed()

    override suspend fun current(): LatLon? {
        // A fix from the last few minutes is good enough for "stops near me" and instant.
        manager.location?.takeIf { NSDate().timeIntervalSinceDate(it.timestamp) < 300 }?.let { return it.toLatLon() }
        return withTimeoutOrNull(10_000) {
            suspendCancellableCoroutine { cont ->
                delegate.onLocation = { loc -> if (cont.isActive) cont.resume(loc?.toLatLon()) }
                manager.requestLocation()
                cont.invokeOnCancellation { delegate.onLocation = null }
            }
        }
    }
}

@Composable
actual fun rememberLocator(): Locator? = remember { IosLocator() }

@Composable
actual fun rememberLocationPermission(onResult: (Boolean) -> Unit): () -> Unit {
    val locator = remember { IosLocator() }
    return {
        if (locator.manager.authorizationStatus == kCLAuthorizationStatusNotDetermined) {
            locator.delegate.onAuthorization = { onResult(it.allowed()) }
            locator.manager.requestWhenInUseAuthorization()
        } else {
            onResult(locator.manager.allowed())
        }
    }
}

@Composable
actual fun rememberNotificationPermission(onResult: (Boolean) -> Unit): (() -> Unit)? {
    val scope = rememberCoroutineScope()
    return {
        UNUserNotificationCenter.currentNotificationCenter()
            .requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionSound) { granted, _ ->
                scope.launch(Dispatchers.Main) { onResult(granted) }
            }
    }
}

@Composable
actual fun platformColorScheme(dark: Boolean): ColorScheme? = null
