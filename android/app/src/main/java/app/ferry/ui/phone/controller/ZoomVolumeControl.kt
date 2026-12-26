package app.ferry.ui.phone.controller

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import app.ferry.R
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.TvStateV2
import app.ferry.ui.common.FerrySegmented
import app.ferry.ui.common.SegmentTone
import app.ferry.ui.common.TapLog
import app.ferry.ui.common.onClickLogged
import kotlinx.coroutines.delay

/**
 * R21 / B18 (design §5.2.2, M219(1), M229, M230): one Zoom | Fire TV volume control for a v3 TV — a switch above one
 * big slider with − / + at its ends and a big label naming what it changes ("Zoom 2.3×", "Fire TV volume 7 / 15").
 * Dragging the thumb sends absolute levels through the latest slot ([sendLatest], conflated); a tap on the track, −
 * and + move one step (M229). One `slider` log line per gesture (start/end value).
 */
@Composable
fun ZoomVolumeControl(
    st: TvStateV2,
    mode: SliderMode,
    onMode: (SliderMode) -> Unit,
    send: (ControlRequest) -> Unit,
    sendLatest: (ControlRequest) -> Unit,
    onSlider: (SliderMode, String, String) -> Unit,
    /** A pinch on the pad: the level it shows meanwhile (null = none). */
    pinchLevel: Double?,
) {
    val canZoom = st.zoom.zoomable
    val vol = st.volume?.takeIf { it.max > 0 }
    val range = SliderMath.zoomRange(st.zoom.min, st.zoom.max, st.zoom.kind)
    val text = st.zoom.kind == app.ferry.core.cast.ControlV3.ZOOM_KIND_TEXT
    // The value shown: the finger's while it moves (and shortly after, until the TV's state follows), else the TV's.
    var local by remember(mode) { mutableStateOf<Double?>(null) }
    var localAt by remember { mutableStateOf(0L) }
    LaunchedEffect(localAt) {
        if (localAt > 0) {
            delay(1_500)
            local = null
        }
    }
    fun setLocal(v: Double) {
        local = v
        localAt = android.os.SystemClock.elapsedRealtime()
    }
    val zoomNow = pinchLevel ?: (if (mode == SliderMode.Zoom) local else null) ?: st.zoom.level
    val volNow = ((if (mode == SliderMode.Volume) local else null)?.toInt()) ?: vol?.level ?: 0
    val tone = if (mode == SliderMode.Volume) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary

    fun sendZoom(level: Double, latest: Boolean) {
        val c = ControlRequest(ControlRequest.ZOOM, level = level)
        if (latest) sendLatest(c) else send(c)
    }
    fun sendVolume(level: Int, latest: Boolean) {
        val c = ControlRequest(ControlRequest.VOLUME, level = level.toDouble())
        if (latest) sendLatest(c) else send(c)
    }
    fun valueText(m: SliderMode, z: Double, v: Int) = if (m == SliderMode.Zoom) SliderMath.zoomText(z) else v.toString()

    Card(Modifier.fillMaxWidth().testTag("ctl-zv")) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val segs = listOf(stringResource(if (text) R.string.ctl_seg_text_size else R.string.ctl_seg_zoom), stringResource(R.string.ctl_seg_volume))
            if (canZoom && vol != null) {
                FerrySegmented(
                    options = segs,
                    selected = if (mode == SliderMode.Zoom) 0 else 1,
                    onSelect = { i ->
                        val m = if (i == 0) SliderMode.Zoom else SliderMode.Volume
                        TapLog.tap("controller.slider_mode_${m.name.lowercase()}")
                        onMode(m)
                    },
                    tones = listOf(SegmentTone.Normal, SegmentTone.TvVolume),
                    modifier = Modifier.fillMaxWidth().testTag("ctl-zv-switch"),
                )
            } else if (!canZoom) {
                Text(stringResource(R.string.ctl_nothing_to_zoom), style = MaterialTheme.typography.bodySmall)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val label = when {
                    mode == SliderMode.Volume && vol != null -> stringResource(R.string.ctl_volume_label, volNow, vol.max)
                    text -> stringResource(R.string.ctl_text_size_label, SliderMath.percentText(zoomNow))
                    else -> stringResource(R.string.ctl_zoom_label, SliderMath.zoomText(zoomNow))
                }
                Text(label, style = MaterialTheme.typography.titleLarge, color = tone, modifier = Modifier.weight(1f).testTag("ctl-zv-label"))
                if (mode == SliderMode.Volume && vol != null) {
                    // M230: a labelled toggle "Mute" / "Muted" (filled when muted).
                    val muted = vol.muted
                    val toggle = onClickLogged("controller.mute") { send(ControlRequest(ControlRequest.VOLUME, volume = if (muted) "unmute" else "mute")) }
                    if (muted) {
                        FilledTonalButton(onClick = toggle, modifier = Modifier.heightIn(min = 40.dp).testTag("ctl-mute")) { Text(stringResource(R.string.ctl_muted)) } // tap-id: controller.mute
                    } else {
                        OutlinedButton(onClick = toggle, modifier = Modifier.heightIn(min = 40.dp).testTag("ctl-mute")) { Text(stringResource(R.string.ctl_mute)) } // tap-id: controller.mute
                    }
                } else if (!text) { // 2.3 (D§8.5, LR1): text has pages of its own size, there is nothing to fit
                    OutlinedButton(
                        onClick = onClickLogged("controller.zoom_fit") {
                            val from = zoomNow
                            sendZoom(range.start, latest = false) // Fit = 1×
                            onSlider(SliderMode.Zoom, SliderMath.zoomText(from), "fit")
                        },
                        modifier = Modifier.heightIn(min = 40.dp).testTag("ctl-zoom-fit"),
                    ) { Text(stringResource(R.string.ctl_zoom_fit)) }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                fun nudge(dir: Int) {
                    if (mode == SliderMode.Zoom) {
                        val to = SliderMath.zoomNudge(zoomNow, dir, range, text)
                        setLocal(to); sendZoom(to, latest = false)
                        onSlider(mode, SliderMath.zoomText(zoomNow), SliderMath.zoomText(to))
                    } else if (vol != null) {
                        val to = SliderMath.volumeNudge(volNow, dir, vol.max)
                        setLocal(to.toDouble()); sendVolume(to, latest = false)
                        onSlider(mode, volNow.toString(), to.toString())
                    }
                }
                val minusId = if (mode == SliderMode.Zoom) "controller.zoom_out" else "controller.volume_down"
                val plusId = if (mode == SliderMode.Zoom) "controller.zoom_in" else "controller.volume_up"
                val minusDesc = stringResource(if (mode == SliderMode.Zoom) (if (text) R.string.ctl_text_smaller else R.string.ctl_zoom_out) else R.string.ctl_vol_down)
                val plusDesc = stringResource(if (mode == SliderMode.Zoom) (if (text) R.string.ctl_text_larger else R.string.ctl_zoom_in) else R.string.ctl_vol_up)
                OutlinedButton(onClick = onClickLogged(minusId) { nudge(-1) }, modifier = Modifier.size(40.dp).semantics { contentDescription = minusDesc },
                    contentPadding = ButtonDefaults.TextButtonContentPadding) { Text("−", style = MaterialTheme.typography.titleLarge) }
                val fraction = if (mode == SliderMode.Zoom) SliderMath.fraction(zoomNow, range) else vol?.let { volNow.toFloat() / it.max } ?: 0f
                var dragStart by remember { mutableStateOf("") }
                StepSlider(
                    fraction = fraction,
                    ticks = if (mode == SliderMode.Volume) vol?.max ?: 0 else 0,
                    tone = tone,
                    onDragStart = { dragStart = valueText(mode, zoomNow, volNow) },
                    onDrag = { f ->
                        if (mode == SliderMode.Zoom) { val z = SliderMath.zoomAt(f, range, text); setLocal(z); sendZoom(z, latest = true) }
                        else if (vol != null) { val v = SliderMath.volumeAt(f, vol.max); if (v != volNow) { setLocal(v.toDouble()); sendVolume(v, latest = true) } }
                    },
                    onDragEnd = { f ->
                        val end = if (mode == SliderMode.Zoom) SliderMath.zoomText(SliderMath.zoomAt(f, range, text)) else vol?.let { SliderMath.volumeAt(f, it.max).toString() } ?: ""
                        TapLog.tap("controller.slider_drag")
                        onSlider(mode, dragStart, end)
                    },
                    onTapStep = { dir ->
                        TapLog.tap("controller.slider_tap")
                        nudge(dir)
                    },
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(onClick = onClickLogged(plusId) { nudge(1) }, modifier = Modifier.size(40.dp).semantics { contentDescription = plusDesc },
                    contentPadding = ButtonDefaults.TextButtonContentPadding) { Text("+", style = MaterialTheme.typography.titleLarge) }
            }
        }
    }
}

/**
 * The big slider (track 12 dp, thumb 32 dp; design §5.2.2): the thumb follows a drag that starts on it; a tap
 * elsewhere on the track is one step toward the tap (M229). Volume draws its tick marks and gives a haptic tick per
 * step. Accessibility (and UI tests): a progress bar 0…1 whose `setProgress` acts like a drag to that place.
 */
@Composable
private fun StepSlider(
    fraction: Float,
    ticks: Int,
    tone: Color,
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: (Float) -> Unit,
    onTapStep: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val f by rememberUpdatedState(fraction)
    val start by rememberUpdatedState(onDragStart)
    val drag by rememberUpdatedState(onDrag)
    val end by rememberUpdatedState(onDragEnd)
    val tap by rememberUpdatedState(onTapStep)
    val ticksNow by rememberUpdatedState(ticks)
    val haptic = LocalHapticFeedback.current
    var dragF by remember { mutableStateOf<Float?>(null) }
    val shown = dragF ?: fraction
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val tick = MaterialTheme.colorScheme.outline
    val desc = stringResource(R.string.ctl_zv_slider)
    Box(
        modifier.height(40.dp).testTag("ctl-zv-slider")
            .semantics {
                contentDescription = desc
                progressBarRangeInfo = ProgressBarRangeInfo(shown, 0f..1f, ticks.coerceAtLeast(0))
                setProgress { v -> start(); drag(v.coerceIn(0f, 1f)); end(v.coerceIn(0f, 1f)); true }
            }
            .pointerInput(Unit) {
                val thumbR = 16.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val w = size.width.toFloat() - 2 * thumbR
                    fun at(x: Float) = if (w <= 0f) 0f else ((x - thumbR) / w).coerceIn(0f, 1f)
                    val thumbHalf = if (w <= 0f) 1f else (thumbR * 1.5f) / w
                    val onThumb = SliderMath.tapDir(f, at(down.position.x), thumbHalf) == 0
                    down.consume()
                    if (onThumb) {
                        start()
                        var last = f
                        var lastStep = if (ticksNow > 0) kotlin.math.round(f * ticksNow).toInt() else -1
                        while (true) {
                            val ev = awaitPointerEvent()
                            val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!c.pressed) break
                            c.consume()
                            last = at(c.position.x)
                            dragF = last
                            if (ticksNow > 0) {
                                val s = kotlin.math.round(last * ticksNow).toInt()
                                if (s != lastStep) { lastStep = s; haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
                            }
                            drag(last)
                        }
                        dragF = null
                        end(last)
                    } else {
                        val dir = SliderMath.tapDir(f, at(down.position.x), thumbHalf)
                        while (true) {
                            val ev = awaitPointerEvent()
                            val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                            c.consume()
                            if (!c.pressed) break
                        }
                        tap(dir)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxWidth().height(32.dp)) {
            val r = 16.dp.toPx()
            val h = 12.dp.toPx()
            val w = size.width - 2 * r
            val y = size.height / 2
            drawRoundRect(track, Offset(r, y - h / 2), Size(w, h), CornerRadius(h / 2))
            drawRoundRect(tone, Offset(r, y - h / 2), Size(w * shown, h), CornerRadius(h / 2))
            if (ticks in 1..40) for (i in 0..ticks) {
                val x = r + w * i / ticks
                drawCircle(tick, 1.5.dp.toPx(), Offset(x, y))
            }
            drawCircle(tone, r, Offset(r + w * shown, y))
        }
    }
}
