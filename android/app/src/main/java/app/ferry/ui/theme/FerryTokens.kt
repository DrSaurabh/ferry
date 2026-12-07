package app.ferry.ui.theme

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** The non-M3 values of "Ferry Night" (design §1.1–§1.7, M235): status colours, shapes, spacing, sizes, motion. */
object FerryTokens {
    // Colours that M3's scheme has no slot for.
    val success = Color(FerryPalette.success)
    val onSuccess = Color(FerryPalette.onSuccess)
    val warning = Color(FerryPalette.warning)
    val onWarning = Color(FerryPalette.onWarning)
    val loop = Color(FerryPalette.warning) // M235: the loop is amber with the letters A/B
    val onLoop = Color(FerryPalette.onWarning)
    val tvVolume = Color(FerryPalette.secondary) // violet means only "the TV / TV volume"
    val scrim = Color(FerryPalette.scrim)
    val scrimStrong = Color(FerryPalette.scrimStrong)
    val pdfPage = Color(FerryPalette.pdfPage)
    val black = Color(FerryPalette.black)
    val background = Color(FerryPalette.background)
    val backgroundTvEnd = Color(FerryPalette.backgroundTvEnd)
    val surfaceContainer = Color(FerryPalette.surfaceContainer)
    val surfaceContainerHigh = Color(FerryPalette.surfaceContainerHigh)

    /** M235 `scrimTile`: black 0 → 70 % over the bottom 45 % of a photo tile, behind its name. */
    val scrimTile: Brush = Brush.verticalGradient(0f to Color.Transparent, 0.55f to Color.Transparent, 1f to scrimStrong)

    /** TV background (§1.1): vertical gradient background → backgroundTvEnd. */
    val tvBackground: Brush = Brush.verticalGradient(listOf(background, backgroundTvEnd))

    // Shapes (§1.3).
    val cornerXs = 8.dp
    val cornerS = 12.dp
    val cornerM = 16.dp
    val cornerL = 24.dp
    val cornerXl = 32.dp
    val shapeXs = RoundedCornerShape(cornerXs)
    val shapeS = RoundedCornerShape(cornerS)
    val shapeM = RoundedCornerShape(cornerM)
    val shapeL = RoundedCornerShape(cornerL)
    val shapeXl = RoundedCornerShape(cornerXl)

    // Spacing scale and sizes (§1.3).
    val space4 = 4.dp
    val space8 = 8.dp
    val space12 = 12.dp
    val space16 = 16.dp
    val space24 = 24.dp
    val space32 = 32.dp
    val phoneMargin = 16.dp
    val touchMin = 48.dp
    val buttonHeight = 48.dp
    val buttonHeightTv = 56.dp
    val iconButton = 48.dp
    val iconButtonPrimary = 64.dp
    val iconButtonPlay = 80.dp
    val focusRing = 3.dp
    val tvMarginH = 48.dp
    val tvMarginV = 27.dp

    // Press and focus feedback (§1.6).
    const val focusScaleTile = 1.06f
    const val focusScaleButton = 1.04f
    const val pressScale = 0.96f

    // Motion (§1.7).
    val springFast = spring<Float>(dampingRatio = 0.8f, stiffness = 380f)
    val fadeShort = tween<Float>(durationMillis = 150, easing = FastOutSlowInEasing)
    const val enterOverlayMs = 180
    const val exitOverlayMs = 120
    const val badgeHoldMs = 2_000L
    const val badgeFadeMs = 150
}
