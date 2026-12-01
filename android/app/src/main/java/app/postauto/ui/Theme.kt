package app.postauto.ui

import app.postauto.core.*
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val Light = lightColorScheme(
    primary = Color(0xFF2B4C7E),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E3FF),
    onPrimaryContainer = Color(0xFF001B3E),
    secondary = Color(0xFF7A5900),
    secondaryContainer = Color(0xFFFFDF9E),
    onSecondaryContainer = Color(0xFF261A00),
    tertiary = Color(0xFF1B6D3A),
    background = Color(0xFFFFFBF2),
    surface = Color(0xFFFFFBF2),
    surfaceContainerLow = Color(0xFFF8F3EA),
    surfaceContainer = Color(0xFFF2EDE4),
    surfaceContainerHigh = Color(0xFFECE7DE),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFA9C7FF),
    onPrimary = Color(0xFF003063),
    primaryContainer = Color(0xFF0E3566),
    onPrimaryContainer = Color(0xFFD6E3FF),
    secondary = Color(0xFFF6BE2E),
    secondaryContainer = Color(0xFF5C4300),
    onSecondaryContainer = Color(0xFFFFDF9E),
    tertiary = Color(0xFF8BD89C),
    background = Color(0xFF14161C),
    surface = Color(0xFF14161C),
)

/** Status colours used for live/delay indicators (readable in light and dark). */
object StatusColors {
    @Composable fun onTime() = if (isSystemInDarkTheme()) Color(0xFF7EDC93) else Color(0xFF1B7F3B)
    @Composable fun late() = if (isSystemInDarkTheme()) Color(0xFFFF9C8A) else Color(0xFFC62828)
}

/** Times line up in columns. */
val Tabular = TextStyle(fontFeatureSettings = "tnum")

@Composable
fun PostautoTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> Dark
        else -> Light
    }
    val base = MaterialTheme.typography
    val typography = base.copy(
        headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 22.sp),
    )
    MaterialTheme(colorScheme = scheme, typography = typography, content = content)
}
