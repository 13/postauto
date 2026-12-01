package app.postauto.ui

import app.postauto.core.*
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** One-shot position for "stops near me". No Play Services; no background location. */
class AndroidLocator(private val context: Context) : Locator {
    override fun hasPermission() = hasPermission(context)

    override suspend fun current(): LatLon? = current(context)?.let { LatLon(it.latitude, it.longitude) }

    companion object {
        val PERMISSIONS = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

        fun hasPermission(context: Context) = PERMISSIONS.any {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }

        /** A recent last-known fix if there is one (instant), otherwise a fresh fix (up to [timeoutMs]). */
        @SuppressLint("MissingPermission")
        suspend fun current(context: Context, timeoutMs: Long = 12_000): Location? {
            if (!hasPermission(context)) return null
            val lm = context.getSystemService(LocationManager::class.java) ?: return null
            val last = lastKnown(lm)
            if (last != null && ageMs(last) < 2 * 60_000) return last
            val provider = providers(lm).firstOrNull() ?: return last
            val fresh = withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine { cont ->
                    val signal = CancellationSignal()
                    cont.invokeOnCancellation { signal.cancel() }
                    LocationManagerCompat.getCurrentLocation(lm, provider, signal, ContextCompat.getMainExecutor(context)) {
                        if (cont.isActive) cont.resume(it)
                    }
                }
            }
            return fresh ?: last
        }

        private fun providers(lm: LocationManager): List<String> = buildList {
            if (Build.VERSION.SDK_INT >= 31 && lm.hasProvider(LocationManager.FUSED_PROVIDER)) add(LocationManager.FUSED_PROVIDER)
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) add(LocationManager.NETWORK_PROVIDER)
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) add(LocationManager.GPS_PROVIDER)
        }

        @SuppressLint("MissingPermission")
        private fun lastKnown(lm: LocationManager): Location? = lm.getProviders(true)
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .minByOrNull(::ageMs)

        private fun ageMs(l: Location) = (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000
    }
}
