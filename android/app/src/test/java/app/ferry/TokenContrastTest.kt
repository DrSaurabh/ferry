package app.ferry

import app.ferry.ui.theme.FerryPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/**
 * D1 / M235 (plan Ph22a): every foreground/background pair "Ferry Night" lists is readable — text ≥ 4.5 : 1,
 * non-text UI parts ≥ 3 : 1 (WCAG 2.1 contrast ratio) — and the amber loop pair is the one M235 names.
 */
class TokenContrastTest {
    private fun channel(c: Long, shift: Int): Double {
        val v = ((c shr shift) and 0xFF).toDouble() / 255.0
        return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }

    private fun luminance(c: Long): Double = 0.2126 * channel(c, 16) + 0.7152 * channel(c, 8) + 0.0722 * channel(c, 0)

    private fun ratio(a: Long, b: Long): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun hex(c: Long) = "#%06X".format(c and 0xFFFFFF)

    @Test fun everyTextPairReaches4_5() {
        assertTrue("pairs listed", FerryPalette.textPairs.size >= 20)
        val bad = FerryPalette.textPairs.filter { (fg, bg) -> ratio(fg, bg) < 4.5 }
            .map { (fg, bg) -> "${hex(fg)} on ${hex(bg)}: %.2f".format(ratio(fg, bg)) }
        assertTrue("text pairs below 4.5:1:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun everyUiPairReaches3() {
        val bad = FerryPalette.uiPairs.filter { (fg, bg) -> ratio(fg, bg) < 3.0 }
            .map { (fg, bg) -> "${hex(fg)} on ${hex(bg)}: %.2f".format(ratio(fg, bg)) }
        assertTrue("UI pairs below 3:1:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun amberLoopPairIsM235() {
        val (fg, bg) = FerryPalette.loopPair
        assertEquals("#2A1E00", hex(fg))
        assertEquals("#FFC857", hex(bg))
        assertTrue("loop letters on amber %.2f".format(ratio(fg, bg)), ratio(fg, bg) >= 10.0)
        assertTrue("amber on surface", ratio(FerryPalette.warning, FerryPalette.surface) >= 4.5)
        // Violet stays the TV's colour and is never the loop (M235).
        assertTrue(FerryPalette.loopPair.second != FerryPalette.secondary)
    }

    @Test fun designTableValuesAreKept() {
        // A few ratios the design table states (§1.1), so a token edit that breaks the design is seen here.
        assertEquals(16.1, ratio(FerryPalette.onSurface, FerryPalette.background), 0.1)
        assertEquals(11.6, ratio(FerryPalette.primary, FerryPalette.background), 0.1)
        assertEquals(10.4, ratio(FerryPalette.onPrimary, FerryPalette.primary), 0.1)
        assertEquals(4.5, ratio(FerryPalette.outline, FerryPalette.surfaceContainer), 0.1)
    }

    @Test fun ratioMathIsWcag() {
        assertEquals(21.0, ratio(0xFFFFFFFF, 0xFF000000), 0.01)
        assertEquals(1.0, ratio(0xFF777777, 0xFF777777), 0.001)
    }
}
