package app.ferry.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/** True inside the TV layout: components pick the TV focus language (M235) and sizes. */
val LocalFerryTv = staticCompositionLocalOf { false }

/** The one M3 dark scheme of "Ferry Night" (design §1.1). No dynamic colour, no light theme. */
val FerryColorScheme = darkColorScheme(
    primary = Color(FerryPalette.primary),
    onPrimary = Color(FerryPalette.onPrimary),
    primaryContainer = Color(FerryPalette.primaryContainer),
    onPrimaryContainer = Color(FerryPalette.onPrimaryContainer),
    inversePrimary = Color(FerryPalette.primaryContainer),
    secondary = Color(FerryPalette.secondary),
    onSecondary = Color(FerryPalette.onSecondary),
    secondaryContainer = Color(FerryPalette.secondaryContainer),
    onSecondaryContainer = Color(FerryPalette.onSecondaryContainer),
    tertiary = Color(FerryPalette.success),
    onTertiary = Color(FerryPalette.onSuccess),
    tertiaryContainer = Color(FerryPalette.surfaceContainerHigh),
    // Not green: `Card` has this very surface, and Material takes the first pair that fits it for the text, so "6 failed"
    // stood in the colour of success (2.3 Ph61, B685).
    onTertiaryContainer = Color(FerryPalette.onSurface),
    background = Color(FerryPalette.background),
    onBackground = Color(FerryPalette.onSurface),
    surface = Color(FerryPalette.surface),
    onSurface = Color(FerryPalette.onSurface),
    surfaceVariant = Color(FerryPalette.surfaceContainer),
    onSurfaceVariant = Color(FerryPalette.onSurfaceVariant),
    surfaceTint = Color(FerryPalette.primary),
    inverseSurface = Color(FerryPalette.onSurface),
    inverseOnSurface = Color(FerryPalette.background),
    error = Color(FerryPalette.error),
    onError = Color(FerryPalette.onError),
    errorContainer = Color(FerryPalette.surfaceContainerHigh),
    onErrorContainer = Color(FerryPalette.error),
    outline = Color(FerryPalette.outline),
    outlineVariant = Color(FerryPalette.outlineVariant),
    scrim = Color(FerryPalette.black),
    surfaceBright = Color(FerryPalette.surfaceContainerHigh),
    surfaceDim = Color(FerryPalette.background),
    surfaceContainer = Color(FerryPalette.surfaceContainer),
    surfaceContainerHigh = Color(FerryPalette.surfaceContainerHigh),
    surfaceContainerHighest = Color(FerryPalette.surfaceContainerHigh),
    surfaceContainerLow = Color(FerryPalette.surface),
    surfaceContainerLowest = Color(FerryPalette.background),
)

private fun style(size: TextUnit, weight: Int, spacing: TextUnit = 0.sp, tnum: Boolean = false) = TextStyle(
    fontSize = size,
    lineHeight = size * 1.25f,
    fontWeight = FontWeight(weight),
    letterSpacing = spacing,
    fontFeatureSettings = if (tnum) "tnum" else null,
)

/**
 * The two type scales of §1.2 (phone sp / TV sp; TV never below 20 sp). M3 roles map onto Ferry's six styles:
 * display, headline, title (Large = card title), body, label (buttons, chips) and caption (`labelSmall`); the
 * Medium/Small variants stay one step smaller so the 2.1 layouts keep their hierarchy until Ph23/Ph24a redraw them.
 */
fun ferryTypography(tv: Boolean): Typography = if (tv) Typography(
    displayLarge = style(56.sp, 700, tnum = true), displayMedium = style(56.sp, 700, tnum = true), displaySmall = style(48.sp, 700, tnum = true),
    headlineLarge = style(34.sp, 700), headlineMedium = style(34.sp, 700), headlineSmall = style(30.sp, 700),
    titleLarge = style(26.sp, 600), titleMedium = style(24.sp, 600), titleSmall = style(22.sp, 600),
    bodyLarge = style(22.sp, 400), bodyMedium = style(22.sp, 400), bodySmall = style(20.sp, 400),
    labelLarge = style(20.sp, 600, 0.2.sp), labelMedium = style(20.sp, 600, 0.2.sp), labelSmall = style(20.sp, 500),
) else Typography(
    displayLarge = style(44.sp, 700, tnum = true), displayMedium = style(44.sp, 700, tnum = true), displaySmall = style(36.sp, 700, tnum = true),
    headlineLarge = style(26.sp, 700), headlineMedium = style(26.sp, 700), headlineSmall = style(24.sp, 700),
    titleLarge = style(19.sp, 600), titleMedium = style(16.sp, 600), titleSmall = style(14.sp, 600),
    bodyLarge = style(16.sp, 400), bodyMedium = style(14.sp, 400), bodySmall = style(12.sp, 400),
    labelLarge = style(14.sp, 600, 0.2.sp), labelMedium = style(12.sp, 600, 0.2.sp), labelSmall = style(12.sp, 500),
)

/**
 * "Ferry Night" (design §1, D1, M235): one dark theme for phone and TV (replaces 2.1's `FerryTheme` + `TvTheme`);
 * [tv] picks the TV type scale and the TV focus language of the components.
 */
@Composable
fun FerryTheme(tv: Boolean = false, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalFerryTv provides tv) {
        MaterialTheme(colorScheme = FerryColorScheme, typography = ferryTypography(tv), content = content)
    }
}
