package app.ferry.ui.phone.controller

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.ferry.ui.common.TapLog

/**
 * The touch pad (design §2, M20, M25-C5): arrows drawn in the thin edge band, OK in the centre; taps, swipes
 * (hold repeats), one-finger pan while the TV's picture is zoomed, pinch zoom. All decisions are [PadGestures];
 * this composable only reads pointers. It consumes every pointer event (the screen does not scroll, by design).
 * Each sent key gives a haptic tick and a `tap id=controller.pad_<key>` line.
 */
@Composable
fun TouchPad(
    zoomLevel: Double,
    description: String,
    modifier: Modifier = Modifier,
    onKey: (String) -> Unit,
    onPan: (Double, Double) -> Unit,
    onZoom: (String) -> Unit,
    /** 2.2 (R21, v3 TV): continuous pinch — the finger-distance ratio since the pinch began, null when it ends. */
    onPinch: ((Float?) -> Unit)? = null,
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current.density
    val pans by rememberUpdatedState(PadGestures.pans(zoomLevel))
    val key by rememberUpdatedState(onKey)
    val pan by rememberUpdatedState(onPan)
    val zoom by rememberUpdatedState(onZoom)
    val pinchC by rememberUpdatedState(onPinch)
    val arrow = MaterialTheme.colorScheme.onSurfaceVariant
    fun send(k: String) {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        TapLog.tap("controller.pad_$k")
        key(k)
    }
    Box(
        modifier.clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
            .semantics { contentDescription = description }.testTag("touch-pad")
            .drawBehind {
                val band = PadGestures.bandPx(size.width, size.height, density)
                val a = band * 0.32f
                fun tri(cx: Float, cy: Float, dx: Float, dy: Float) {
                    // a triangle pointing (dx, dy)
                    val p = Path()
                    p.moveTo(cx + dx * a, cy + dy * a)
                    p.lineTo(cx - dx * a + dy * a, cy - dy * a + dx * a)
                    p.lineTo(cx - dx * a - dy * a, cy - dy * a - dx * a)
                    p.close()
                    drawPath(p, arrow)
                }
                tri(size.width / 2, band / 2, 0f, -1f)
                tri(size.width / 2, size.height - band / 2, 0f, 1f)
                tri(band / 2, size.height / 2, -1f, 0f)
                tri(size.width - band / 2, size.height / 2, 1f, 0f)
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val w = size.width.toFloat()
                    val h = size.height.toFloat()
                    val minSwipe = PadGestures.SWIPE_DP * density
                    var swiped: String? = null
                    var moved = false
                    var multi = false
                    var panFrom = down.position
                    var pinchBase = 0f
                    var pinchStart = 0f
                    down.consume()
                    while (true) {
                        val ev = withTimeoutOrNull(PadGestures.REPEAT_MS) { awaitPointerEvent() }
                        if (ev == null) { // held still: a swipe repeats
                            swiped?.let { send(it) }
                            continue
                        }
                        val pressed = ev.changes.filter { it.pressed }
                        ev.changes.forEach { it.consume() }
                        if (pressed.isEmpty()) break
                        if (pressed.size >= 2) {
                            multi = true
                            val d = (pressed[0].position - pressed[1].position).getDistance()
                            val cont = pinchC
                            if (cont != null) { // continuous: the ratio since the pinch began
                                if (pinchStart <= 0f) {
                                    pinchStart = d
                                    TapLog.tap("controller.pad_pinch")
                                } else if (d > 0f) {
                                    cont(d / pinchStart)
                                }
                                continue
                            }
                            if (pinchBase <= 0f) {
                                pinchBase = d
                            } else {
                                PadGestures.pinch(d / pinchBase)?.let {
                                    TapLog.tap("controller.pad_zoom_$it")
                                    zoom(it)
                                    pinchBase = d
                                }
                            }
                            continue
                        }
                        if (multi) continue
                        val p = pressed[0].position
                        if (pans) {
                            val step = p - panFrom
                            if (moved || (p - down.position).getDistance() >= minSwipe / 2) {
                                moved = true
                                if (step.getDistance() >= 8 * density) {
                                    val (dx, dy) = PadGestures.pan(step.x, step.y, w, h)
                                    pan(dx, dy)
                                    panFrom = p
                                }
                            }
                        } else if (swiped == null) {
                            val t: Offset = p - down.position
                            PadGestures.swipe(t.x, t.y, minSwipe)?.let {
                                swiped = it
                                moved = true
                                send(it)
                            }
                        }
                    }
                    if (pinchStart > 0f) pinchC?.invoke(null)
                    if (!moved && !multi) send(PadGestures.tap(down.position.x, down.position.y, w, h, PadGestures.bandPx(w, h, density)))
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text("OK", style = MaterialTheme.typography.titleLarge, color = arrow)
    }
}


