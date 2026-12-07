package app.ferry.ui.theme

/**
 * "Ferry Night" colour values (design §1.1 + M235) as plain ARGB numbers, so the JVM `TokenContrastTest` can check
 * them without Compose. Every colour of the app comes from here (the `NoColorLiteralTest` allows `Color(0x…)` only
 * in `ui/theme`). [textPairs]/[uiPairs] list every foreground/background pair the screens use: a new pairing on a
 * screen adds a row here, and the test keeps it readable (text ≥ 4.5 : 1, non-text UI parts ≥ 3 : 1).
 */
object FerryPalette {
    const val background = 0xFF0E1116
    const val backgroundTvEnd = 0xFF121826 // TV: vertical gradient background → this
    const val surface = 0xFF161B22
    const val surfaceContainer = 0xFF1C232D
    const val surfaceContainerHigh = 0xFF242D3A
    const val onSurface = 0xFFE8EDF4
    const val onSurfaceVariant = 0xFFA9B4C2
    const val primary = 0xFF3DDCFF
    const val onPrimary = 0xFF00202A
    const val primaryContainer = 0xFF00485A
    const val onPrimaryContainer = 0xFFBFF3FF
    const val secondary = 0xFFA78BFA // violet: only "the TV / TV volume" (M235)
    const val onSecondary = 0xFF1E1240
    const val secondaryContainer = 0xFF3B2A75
    const val onSecondaryContainer = 0xFFE4DBFF
    const val success = 0xFF7CF29A
    const val onSuccess = 0xFF04210F
    const val warning = 0xFFFFC857 // also the loop colour (M235)
    const val onWarning = 0xFF2A1E00
    const val error = 0xFFFF6B6B
    const val onError = 0xFF2A0606
    const val outline = 0xFF7A8AA3
    const val outlineVariant = 0xFF3A4656 // dividers only (decorative)
    const val black = 0xFF000000
    const val scrim = 0x99000000 // 60 % black behind overlays
    const val scrimStrong = 0xB3000000 // 70 %: bottom of a photo tile behind its name (M235 scrimTile), TV badges
    const val pdfPage = 0xFF303030 // behind a PDF page on the TV

    /** Text (and icon-as-text) pairs: foreground to background, must reach 4.5 : 1. */
    val textPairs: List<Pair<Long, Long>> = listOf(
        onSurface to background, onSurface to backgroundTvEnd, onSurface to surface,
        onSurface to surfaceContainer, onSurface to surfaceContainerHigh, onSurface to scrimOnBlack(),
        onSurfaceVariant to background, onSurfaceVariant to surface, onSurfaceVariant to surfaceContainer,
        onSurfaceVariant to surfaceContainerHigh,
        primary to background, primary to surface, primary to surfaceContainer, primary to surfaceContainerHigh,
        onPrimary to primary, onPrimaryContainer to primaryContainer,
        secondary to background, secondary to surfaceContainer, onSecondary to secondary,
        onSecondaryContainer to secondaryContainer,
        success to background, success to surface, success to surfaceContainer, onSuccess to success,
        warning to background, warning to surface, warning to surfaceContainer, onWarning to warning,
        error to background, error to surface, error to surfaceContainer, onError to error,
    )

    /** The loop pair of M235 (amber flags/segment/chip with dark letters), checked by name in the test. */
    val loopPair: Pair<Long, Long> = onWarning to warning

    /** Non-text UI parts (rings, borders, tracks, status dots): ≥ 3 : 1. */
    val uiPairs: List<Pair<Long, Long>> = listOf(
        outline to background, outline to surfaceContainer, outline to surfaceContainerHigh,
        primary to surfaceContainerHigh, // focus ring on a focused fill
        success to surface, error to surface, onSurfaceVariant to surface, // status dots
    )

    /** A 60 % black scrim over the darkest photo is at least black: text on it is checked against black. */
    private fun scrimOnBlack(): Long = black
}
