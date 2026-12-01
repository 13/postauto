package app.postauto.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable

@Composable
actual fun rememberLocator(): Locator? = null

@Composable
actual fun rememberLocationPermission(onResult: (Boolean) -> Unit): () -> Unit = { onResult(false) }

@Composable
actual fun rememberNotificationPermission(onResult: (Boolean) -> Unit): (() -> Unit)? = null

@Composable
actual fun platformColorScheme(dark: Boolean): ColorScheme? = null
