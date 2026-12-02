package app.postauto.ui

import app.postauto.presentation.*
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable

data class LatLon(val lat: Double, val lon: Double)

/** One-shot position for "stops near me". */
interface Locator {
    fun hasPermission(): Boolean

    suspend fun current(): LatLon?
}

