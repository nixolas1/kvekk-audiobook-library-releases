package app.mybooks.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.drawable.ColorDrawable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import app.mybooks.data.ThemeMode

/** Distinct listening and support sections share a boundary gap, independent of the insight's inset border. */
internal object BookDetailSpacing {
    val playbackToEnjoyedInsight = 24.dp
}

// Parchment by day, warm walnut by night; burnt orange keeps actions distinct from the paper.
private val ThemeInk = Color(0xFF38281F)
private val Ember = Color(0xFF9A4C1F)
private val ThemePaper = Color(0xFFF6EBDD)
internal val Brass = Color(0xFFD6AB69)

private val LightScheme = lightColorScheme(
    primary = Ember, onPrimary = Color(0xFFFFF8EF), primaryContainer = Color(0xFFF3D7BD), onPrimaryContainer = Color(0xFF51270F),
    secondary = Color(0xFF705644), onSecondary = Color(0xFFFFF8EF), secondaryContainer = Color(0xFFECDCC9), onSecondaryContainer = ThemeInk,
    tertiary = Color(0xFF786017), onTertiary = Color(0xFFFFF8EF), tertiaryContainer = Color(0xFFF0E0AB), onTertiaryContainer = Color(0xFF3F3107),
    background = ThemePaper, onBackground = ThemeInk, surface = Color(0xFFFFF8EF), onSurface = ThemeInk,
    surfaceVariant = Color(0xFFEDE0CE), onSurfaceVariant = Color(0xFF715B4C),
    surfaceContainerLowest = Color(0xFFFFFBF4), surfaceContainerLow = ThemePaper, surfaceContainer = Color(0xFFF0E4D3),
    surfaceContainerHigh = Color(0xFFEADBC6), surfaceContainerHighest = Color(0xFFE2CEB6),
    outline = Color(0xFF8C7461), outlineVariant = Color(0xFFD1BEA8), surfaceTint = Ember,
    inverseSurface = ThemeInk, inverseOnSurface = Color(0xFFF6EBDD), inversePrimary = Color(0xFFF1B278),
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFFF1B278), onPrimary = Color(0xFF40220F), primaryContainer = Color(0xFF654124), onPrimaryContainer = Color(0xFFFFE4C8),
    secondary = Color(0xFFD0B59A), onSecondary = Color(0xFF35251B), secondaryContainer = Color(0xFF514034), onSecondaryContainer = Color(0xFFF0DDC7),
    tertiary = Color(0xFFDDC183), onTertiary = Color(0xFF34270D), tertiaryContainer = Color(0xFF514221), onTertiaryContainer = Color(0xFFF3E3B7),
    background = Color(0xFF241C17), onBackground = Color(0xFFF2E4D2), surface = Color(0xFF241C17), onSurface = Color(0xFFF2E4D2),
    surfaceVariant = Color(0xFF392D23), onSurfaceVariant = Color(0xFFC8AF98),
    surfaceContainerLowest = Color(0xFF1B1511), surfaceContainerLow = Color(0xFF2A211A), surfaceContainer = Color(0xFF30261E),
    surfaceContainerHigh = Color(0xFF392D23), surfaceContainerHighest = Color(0xFF46372B),
    outline = Color(0xFF9C8170), outlineVariant = Color(0xFF604B3B), surfaceTint = Color(0xFFF1B278),
    error = Color(0xFFFFB4AB), onError = Color(0xFF3B0A06), errorContainer = Color(0xFF5C1A14), onErrorContainer = Color(0xFFFFDAD6),
    inverseSurface = Color(0xFFF2E4D2), inverseOnSurface = Color(0xFF241C17), inversePrimary = Ember,
)

// OLED: true black surfaces with the Dark scheme's warm foregrounds and actions; no tonal tint so sheets and cards stay black.
private val BlackScheme = DarkScheme.copy(
    background = Color.Black, surface = Color.Black, surfaceVariant = Color.Black, surfaceTint = Color.Transparent,
    surfaceDim = Color.Black, surfaceBright = Color.Black,
    surfaceContainerLowest = Color.Black, surfaceContainerLow = Color.Black, surfaceContainer = Color.Black,
    surfaceContainerHigh = Color.Black, surfaceContainerHighest = Color.Black,
)

internal val ColorScheme.isDark get() = background.luminance() < .5f

/** Minimized player surface. Pure OLED black would hide its edges against black content, so it lifts a hair there only. */
internal val ColorScheme.miniPlayerContainer get() = if (background == Color.Black) OledMiniPlayer else surfaceContainer
private val OledMiniPlayer = Color(0xFF1B1511)

/** Applies the chosen theme to Material colors, the system bar icons and the window behind Compose. */
@Composable
fun AppTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) { ThemeMode.SYSTEM -> isSystemInDarkTheme(); ThemeMode.LIGHT -> false; ThemeMode.DARK, ThemeMode.BLACK -> true }
    val scheme = when {
        mode == ThemeMode.BLACK -> BlackScheme
        dark -> DarkScheme
        else -> LightScheme
    }
    val view = LocalView.current
    if (!view.isInEditMode) SideEffect {
        val window = view.context.findActivity()?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark }
        window.setBackgroundDrawable(ColorDrawable(scheme.background.toArgb()))
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

private tailrec fun Context.findActivity(): Activity? = when (this) { is Activity -> this; is ContextWrapper -> baseContext.findActivity(); else -> null }

/** Material 3 1.3's sheet window follows the system theme even when the app has an override. */
@Composable
internal fun SheetSystemBars() {
    val view = LocalView.current
    val dark = MaterialTheme.colorScheme.isDark
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
}
