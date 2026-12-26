package app.ferry.ui.tv

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.ZoomInfo
import app.ferry.ui.common.ZoomState
import java.util.Locale
import app.ferry.ui.theme.FerryTokens

/** What a remote key does in zoom mode (design §3 [H68]). */
enum class ZoomAction { PAN_UP, PAN_DOWN, PAN_LEFT, PAN_RIGHT, ZOOM_IN, ZOOM_OUT, FIT }

/**
 * Zoom mode's keys (design §3, M22; `ZoomModeKeysTest`): arrows pan by 15 % of the view, Rewind / Fast-forward zoom
 * out / in, OK fits. Every other key (Play/Pause, Menu) is not zoom mode's: null, the screen handles it as in 2.0.
 * Back is never a key here (each screen's `BackHandler`: zoom mode → Back leaves it, keeping the zoom).
 */
object ZoomModeKeys {
    const val PAN_FRACTION = 0.15f

    fun action(code: Int): ZoomAction? = when (code) {
        KeyEvent.KEYCODE_DPAD_UP -> ZoomAction.PAN_UP
        KeyEvent.KEYCODE_DPAD_DOWN -> ZoomAction.PAN_DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> ZoomAction.PAN_LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> ZoomAction.PAN_RIGHT
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> ZoomAction.ZOOM_IN
        KeyEvent.KEYCODE_MEDIA_REWIND -> ZoomAction.ZOOM_OUT
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> ZoomAction.FIT
        else -> null
    }

    /**
     * The content's move for a pan, as a fraction of the view: an arrow moves the **view** over the picture (Right
     * shows more of the right side, so the picture moves left).
     */
    fun panFraction(a: ZoomAction): Pair<Float, Float> = when (a) {
        ZoomAction.PAN_RIGHT -> -PAN_FRACTION to 0f
        ZoomAction.PAN_LEFT -> PAN_FRACTION to 0f
        ZoomAction.PAN_DOWN -> 0f to -PAN_FRACTION
        ZoomAction.PAN_UP -> 0f to PAN_FRACTION
        else -> 0f to 0f
    }

    /** Design §5.2.2: holding ⏪/⏩ zooms ×1.5 per second (from the key-repeat events). */
    const val HOLD_PER_SECOND = 1.5
    /** A gap longer than this between two repeats counts as this (a stalled repeat must not jump). */
    const val HOLD_MAX_GAP_MS = 200L

    /** The scale after holding for [gapMs] more (zoom in or out), clamped 1–4×. Pure (`ZoomModeKeysTest`). */
    fun holdScale(scale: Float, gapMs: Long, zoomIn: Boolean): Float {
        val f = Math.pow(HOLD_PER_SECOND, gapMs.coerceIn(0, HOLD_MAX_GAP_MS) / 1000.0).toFloat()
        return app.ferry.ui.common.ZoomMath.clampScale(if (zoomIn) scale * f else scale / f)
    }

    /** "2×", "1.5×". */
    fun levelText(level: Float): String =
        if (level % 1f == 0f) "${level.toInt()}×" else String.format(Locale.US, "%.1f×", level)
}

/**
 * One screen's zoom (viewer, player; design §3, T7, R8): [state] (scale / offset over [ZoomState]) and zoom [mode].
 * Remote keys in zoom mode ([key]) and the phone's `zoom` action ([control]) both end here; every level change is
 * logged `zoom level= src=`. [onZoomStart] is called when zooming starts (the slideshow pauses, R10). While shown,
 * [Shown] keeps [current] = this screen's zoom for the state of a cast ([CastSinkImpl.state]).
 */
class TvZoom(val owner: String, /** Back at 1× (OK, the phone's Fit). */ private val onFit: () -> Unit = {}, private val onZoomStart: () -> Unit = {}) {
    val state = ZoomState()
    var mode by mutableStateOf(false)
        private set
    /** The zoom the screen itself has chosen (2.3 Ph56: a PDF at full width): no badge, not logged. */
    var base by mutableStateOf(1f)
        private set
    private var lastKeyAt = 0L
    private var holding = false
    private var viewW = 0f
    private var viewH = 0f

    val level: Float get() = state.scale
    /** State v3 adds min / max / kind (design §5.3; a view zooms 1–4×). */
    fun info() = ZoomInfo(
        zoomable = true, level = state.scale.toDouble(),
        min = app.ferry.core.cast.ControlV3.ZOOM_VIEW_MIN, max = app.ferry.core.cast.ControlV3.ZOOM_VIEW_MAX,
        kind = app.ferry.core.cast.ControlV3.ZOOM_KIND_VIEW,
    )

    fun setSizes(viewW: Float, viewH: Float, contentW: Float, contentH: Float) {
        this.viewW = viewW
        this.viewH = viewH
        state.setSizes(viewW, viewH, contentW, contentH)
    }

    /** 2.3 Ph56: a new page at [scale], its top (or [bottom]) on show; zoom mode is left. */
    fun startAt(scale: Float, bottom: Boolean) {
        leaveMode()
        state.fit()
        state.zoomTo(scale)
        base = state.scale
        state.panBy(0f, if (bottom) -1e6f else 1e6f)
        publish()
    }

    /** 2.3 Ph56: reading on in a page at full width: down (or up) by [fraction] of the view; false = it is at the end. */
    fun readOn(down: Boolean, fraction: Float): Boolean {
        val before = state.offsetY
        state.panBy(0f, (if (down) -1 else 1) * fraction * viewH)
        publish()
        return kotlin.math.abs(state.offsetY - before) > 1f
    }

    fun enterMode(src: String) {
        if (!mode) AppGraph.log("tv", "$owner: zoom mode on ($src)")
        mode = true
        TvZoomEvidence.mode = true
        onZoomStart()
    }

    fun leaveMode() {
        if (mode) AppGraph.log("tv", "$owner: zoom mode off at ${ZoomModeKeys.levelText(level)}")
        mode = false
        TvZoomEvidence.mode = false
    }

    /** Next / previous photo, a new video: back to fit (design §3), zoom mode left. */
    fun reset() {
        val was = state.scale
        state.fit()
        base = 1f
        leaveMode()
        if (was != 1f) logLevel("reset")
        publish()
    }

    /** A key while in zoom mode: true = taken. */
    fun key(e: KeyEvent): Boolean {
        if (!mode) return false
        val a = ZoomModeKeys.action(e.keyCode) ?: return false
        if (e.action != KeyEvent.ACTION_DOWN) {
            if (holding) { holding = false; logLevel("remote_hold") }
            return true
        }
        val zoomKey = a == ZoomAction.ZOOM_IN || a == ZoomAction.ZOOM_OUT
        if (zoomKey && e.repeatCount > 0) { // held: smooth ×1.5 per second (design §5.2.2, Ph29a)
            val before = state.scale
            state.zoomTo(ZoomModeKeys.holdScale(before, e.eventTime - lastKeyAt, a == ZoomAction.ZOOM_IN))
            lastKeyAt = e.eventTime
            if (state.scale > 1f && before == 1f) onZoomStart()
            holding = true
            publish()
            return true
        }
        lastKeyAt = e.eventTime
        apply(a, "remote")
        return true
    }

    fun apply(a: ZoomAction, src: String) {
        val before = state.scale
        when (a) {
            ZoomAction.ZOOM_IN -> state.zoomTo(app.ferry.ui.common.ZoomMath.stepUp(state.scale))
            ZoomAction.ZOOM_OUT -> state.zoomTo(app.ferry.ui.common.ZoomMath.stepDown(state.scale))
            ZoomAction.FIT -> state.fit()
            else -> {
                val (fx, fy) = ZoomModeKeys.panFraction(a)
                state.panBy(fx * viewW, fy * viewH)
            }
        }
        if (state.scale > 1f && before == 1f) onZoomStart()
        if (state.scale != before) logLevel(src)
        if (state.scale == 1f && before != 1f) fitted()
        publish()
    }

    private fun fitted() {
        base = 1f
        onFit()
    }

    /** The phone's `zoom` action (design §1.1): in / out / fit, or pan_dx / pan_dy as a fraction of the view. */
    fun control(c: ControlRequest) {
        // v3 (design §5.3, R21): an absolute level (1–4× here; zoomTo clamps), continuous like a pinch.
        c.level?.let { lvl ->
            val before = state.scale
            state.zoomTo(lvl.toFloat())
            if (state.scale > 1f && before == 1f) onZoomStart()
            if (state.scale != before) logLevel("phone")
            if (state.scale == 1f && before != 1f) fitted()
            publish()
        }
        when (c.zoom) {
            "in" -> apply(ZoomAction.ZOOM_IN, "phone")
            "out" -> apply(ZoomAction.ZOOM_OUT, "phone")
            "fit" -> apply(ZoomAction.FIT, "phone")
        }
        val dx = c.panDx ?: 0.0
        val dy = c.panDy ?: 0.0
        if (dx != 0.0 || dy != 0.0) {
            state.panBy(dx.toFloat() * viewW, dy.toFloat() * viewH)
            publish()
        }
    }

    private fun logLevel(src: String) {
        AppGraph.event("zoom", "level" to ZoomModeKeys.levelText(state.scale).removeSuffix("×"), "src" to src)
    }

    private fun publish() {
        TvZoomEvidence.level = state.scale
        TvZoomEvidence.offsetX = state.offsetX
        TvZoomEvidence.offsetY = state.offsetY
        if (current === this) currentInfo = info()
    }

    /** While composed: this is the screen's zoom ([current]); a cast's state reads [currentInfo]. */
    @Composable
    fun Shown() {
        DisposableEffect(this) {
            current = this@TvZoom
            publish()
            onDispose {
                if (current === this@TvZoom) {
                    current = null
                    currentInfo = null
                }
                TvZoomEvidence.mode = false
            }
        }
    }

    companion object {
        @Volatile var current: TvZoom? = null
            private set
        /** The zoom of the screen on show (null = nothing zoomable), for the state of a cast (server threads). */
        @Volatile var currentInfo: ZoomInfo? = null
            private set
    }
}

/** Test evidence and the screenshot tour: the zoom on screen (main thread writes). */
object TvZoomEvidence {
    @Volatile var level = 1f
    @Volatile var offsetX = 0f
    @Volatile var offsetY = 0f
    @Volatile var mode = false
    @Volatile var badge: String? = null
}

/**
 * The zoom badge (M22, design §3; texts PO16e): in zoom mode "Zoom 2× — arrows move, ⏪/⏩ zoom, OK fit, Back done";
 * zoomed outside zoom mode "Zoom 2× · ☰ to change"; nothing at 1× outside zoom mode.
 */
@Composable
fun BoxScope.ZoomBadge(zoom: TvZoom) {
    val lvl = ZoomModeKeys.levelText(zoom.state.scale)
    val text = when {
        zoom.mode -> stringResource(R.string.tv_zoom_mode_badge, lvl)
        zoom.state.scale > 1f && zoom.state.scale != zoom.base -> stringResource(R.string.tv_zoom_badge, lvl)
        else -> null
    }
    DisposableEffect(text) {
        TvZoomEvidence.badge = text
        onDispose { TvZoomEvidence.badge = null }
    }
    if (text != null) {
        Box(Modifier.align(Alignment.TopEnd).padding(horizontal = 48.dp, vertical = 27.dp)) {
            Text(
                text,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.background(FerryTokens.scrimStrong, FerryTokens.shapeS).padding(10.dp).testTag("tv-zoom-badge"),
            )
        }
    }
}
