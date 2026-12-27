package app.ferry.ui.phone.guide

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import app.ferry.ui.theme.FerryArt
import app.ferry.ui.theme.FerryPalette
import app.ferry.ui.theme.FerryTokens
import kotlin.math.sin

/*
 * 2.3 Ph58 (design §10): the drawing kit of the guide: phone, TV, PC, folder, photo tile, page, finger, tick. Everything is drawn in
 * the units of one picture of [W] × [H]; [scene] fits it into whatever room there is.
 */

const val W = 360f
const val H = 440f

internal val cyan = Color(FerryPalette.primary)
internal val violet = Color(FerryPalette.secondary)
internal val grey = Color(FerryPalette.onSurfaceVariant)
private val inside = Color(FerryPalette.surface)
internal val raised = Color(FerryPalette.surfaceContainerHigh)
private val chosen = Color(FerryPalette.primaryContainer)
private val dark = Color(FerryPalette.onPrimary)

/** 0 before [a], 1 after [b], soft in between. */
internal fun seg(t: Float, a: Float, b: Float): Float {
    val x = ((t - a) / (b - a)).coerceIn(0f, 1f)
    return x * x * (3 - 2 * x)
}

/** 0 → 1 → 0 between [a] and [b]: a press, a glow. */
internal fun pulse(t: Float, a: Float, b: Float): Float = if (t <= a || t >= b) 0f else sin((t - a) / (b - a) * Math.PI).toFloat()

internal fun mix(a: Float, b: Float, p: Float) = a + (b - a) * p
internal fun mix(a: Rect, b: Rect, p: Float) = Rect(mix(a.left, b.left, p), mix(a.top, b.top, p), mix(a.right, b.right, p), mix(a.bottom, b.bottom, p))
internal fun rect(x: Float, y: Float, w: Float, h: Float) = Rect(x, y, x + w, y + h)

/** Draws [content] in the units of the picture, as large as fits, in the middle. */
internal fun DrawScope.scene(content: DrawScope.() -> Unit) {
    val s = minOf(size.width / W, size.height / H)
    withTransform({
        translate((size.width - W * s) / 2, (size.height - H * s) / 2)
        scale(s, s, Offset.Zero)
    }) { content() }
}

internal fun DrawScope.fill(r: Rect, color: Color, corner: Float = 8f, alpha: Float = 1f) =
    drawRoundRect(color, r.topLeft, r.size, CornerRadius(corner, corner), alpha = alpha)

internal fun DrawScope.edge(r: Rect, color: Color, corner: Float = 8f, width: Float = 4f, alpha: Float = 1f) =
    drawRoundRect(color, r.topLeft, r.size, CornerRadius(corner, corner), style = Stroke(width), alpha = alpha)

/** A phone; returns its screen. [mine] = this phone (cyan), another one is grey. */
internal fun DrawScope.phone(r: Rect, mine: Boolean = true): Rect {
    val c = r.width * 0.13f
    fill(r, inside, c)
    edge(r, if (mine) cyan else grey, c)
    val m = r.width * 0.06f + 4
    return Rect(r.left + m, r.top + m * 1.5f, r.right - m, r.bottom - m * 1.5f)
}

/** A TV (violet, as everywhere in Ferry); returns its screen. */
internal fun DrawScope.tv(r: Rect): Rect {
    fill(r, inside, 12f)
    edge(r, violet, 12f)
    fill(Rect(r.center.x - r.width * 0.17f, r.bottom + 6, r.center.x + r.width * 0.17f, r.bottom + 12), violet, 3f)
    return r.deflate(9f)
}

/** A PC's screen on its foot; returns the screen. */
internal fun DrawScope.pc(r: Rect): Rect {
    fill(r, inside, 8f)
    edge(r, grey, 8f)
    fill(Rect(r.center.x - 6, r.bottom + 2, r.center.x + 6, r.bottom + 13), grey, 0f)
    fill(Rect(r.center.x - r.width * 0.2f, r.bottom + 12, r.center.x + r.width * 0.2f, r.bottom + 18), grey, 3f)
    return r.deflate(8f)
}

/** One of nine little landscapes. */
internal fun DrawScope.photo(r: Rect, n: Int, alpha: Float = 1f) {
    if (alpha <= 0f || r.width <= 1f || r.height <= 1f) return
    val c = FerryArt.tiles[n % FerryArt.tiles.size]
    val round = r.width * 0.1f
    drawRoundRect(Brush.verticalGradient(listOf(c.top, c.bottom), r.top, r.bottom), r.topLeft, r.size, CornerRadius(round, round), alpha = alpha)
    drawCircle(c.sun, r.width * 0.08f, Offset(r.left + r.width * (0.2f + 0.2f * (n % 3)), r.top + r.height * 0.24f), alpha = alpha)
    val ground = Path().apply {
        moveTo(r.left, r.top + r.height * (0.6f + 0.06f * (n % 2)))
        lineTo(r.right, r.top + r.height * (0.66f - 0.06f * (n % 2)))
        lineTo(r.right, r.bottom - round)
        quadraticTo(r.right, r.bottom, r.right - round, r.bottom)
        lineTo(r.left + round, r.bottom)
        quadraticTo(r.left, r.bottom, r.left, r.bottom - round)
        close()
    }
    drawPath(ground, c.ground, alpha = alpha)
}

/** A photo in a grid: [picked] 0..1 = drawn in and ticked. */
internal fun DrawScope.tile(r: Rect, n: Int, picked: Float) {
    if (picked > 0f) fill(r, chosen, r.width * 0.12f, picked)
    photo(r.deflate(r.width * 0.08f * picked), n)
    tick(Offset(r.left + r.width * 0.27f, r.top + r.height * 0.27f), r.width * 0.2f, picked)
}

internal fun DrawScope.tick(at: Offset, radius: Float, p: Float, color: Color = cyan) {
    if (p <= 0f) return
    val k = radius * p
    drawCircle(dark, k * 1.15f, at)
    drawCircle(color, k, at)
    val mark = Path().apply {
        moveTo(at.x - k * 0.45f, at.y + k * 0.02f)
        lineTo(at.x - k * 0.12f, at.y + k * 0.36f)
        lineTo(at.x + k * 0.48f, at.y - k * 0.34f)
    }
    drawPath(mark, dark, style = Stroke(k * 0.2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** The finger: a ring; [down] 0..1 = pressed. */
internal fun DrawScope.finger(at: Offset, down: Float, alpha: Float = 1f) {
    if (alpha <= 0f) return
    val r = 24f - 4f * down
    drawCircle(cyan, r, at, alpha = (0.2f + 0.35f * down) * alpha)
    drawCircle(cyan, r, at, style = Stroke(3f), alpha = alpha)
}

internal fun DrawScope.folder(r: Rect, color: Color = FerryTokens.warning, alpha: Float = 1f) {
    fill(Rect(r.left, r.top, r.left + r.width * 0.45f, r.top + r.height * 0.4f), color, r.width * 0.07f, alpha * 0.75f)
    fill(Rect(r.left, r.top + r.height * 0.16f, r.right, r.bottom), color, r.width * 0.09f, alpha)
}

/** A page of text; [size] 1 = normal letters, larger = fewer and thicker lines. */
internal fun DrawScope.page(r: Rect, size: Float = 1f, seed: Int = 0, alpha: Float = 1f) {
    fill(r, FerryArt.paper, 5f, alpha)
    val gap = r.height * 0.1f * size
    val thick = gap * 0.42f
    var y = r.top + r.height * 0.1f
    var n = seed
    while (y + thick < r.bottom - r.height * 0.06f) {
        val w = r.width * (if (n % 4 == 3) 0.45f else 0.78f)
        fill(Rect(r.left + r.width * 0.11f, y, r.left + r.width * 0.11f + w, y + thick), FerryArt.ink, thick / 2, alpha)
        y += gap
        n++
    }
}

internal fun DrawScope.play(at: Offset, r: Float, color: Color = cyan, alpha: Float = 1f) {
    drawCircle(color, r, at, alpha = alpha)
    val p = Path().apply {
        moveTo(at.x - r * 0.28f, at.y - r * 0.42f)
        lineTo(at.x + r * 0.48f, at.y)
        lineTo(at.x - r * 0.28f, at.y + r * 0.42f)
        close()
    }
    drawPath(p, dark, alpha = alpha)
}

/** A button of the app: a filled pill, brighter while it is pressed. */
internal fun DrawScope.pill(r: Rect, pressed: Float, color: Color = cyan) {
    if (pressed > 0f) fill(r.inflate(5f * pressed), color, r.height, 0.35f * pressed)
    fill(r, color, r.height / 2)
    fill(Rect(r.center.x - r.width * 0.2f, r.center.y - 3, r.center.x + r.width * 0.2f, r.center.y + 3), dark, 3f)
}

/** The dotted way between two devices, with something of it lit up to [lit]. */
internal fun DrawScope.way(a: Offset, b: Offset, lit: Float = 0f, color: Color = cyan) {
    drawLine(raised, a, b, 4f, StrokeCap.Round, PathEffect.dashPathEffect(floatArrayOf(2f, 11f)))
    if (lit > 0f) drawLine(color, a, a + (b - a) * lit, 4f, StrokeCap.Round, PathEffect.dashPathEffect(floatArrayOf(2f, 11f)))
}

/** From [a] to [b] in a small arch. */
internal fun fly(a: Offset, b: Offset, p: Float, arch: Float = 26f) =
    Offset(mix(a.x, b.x, p), mix(a.y, b.y, p) - arch * sin(p * Math.PI).toFloat())

internal fun around(at: Offset, w: Float, h: Float) = Rect(at.x - w / 2, at.y - h / 2, at.x + w / 2, at.y + h / 2)

internal fun DrawScope.eye(at: Offset, w: Float, open: Float) {
    val h = w * 0.62f * open.coerceAtLeast(0.06f)
    val lid = Path().apply {
        moveTo(at.x - w / 2, at.y)
        quadraticTo(at.x, at.y - h, at.x + w / 2, at.y)
        quadraticTo(at.x, at.y + h, at.x - w / 2, at.y)
        close()
    }
    drawPath(lid, inside)
    drawPath(lid, FerryTokens.warning, style = Stroke(3f, join = StrokeJoin.Round))
    if (open > 0.3f) drawCircle(FerryTokens.warning, w * 0.13f * open, at)
}

internal fun DrawScope.within(r: Rect, content: DrawScope.() -> Unit) = clipRect(r.left, r.top, r.right, r.bottom) { content() }

internal fun Rect.at(fx: Float, fy: Float) = Offset(left + width * fx, top + height * fy)
