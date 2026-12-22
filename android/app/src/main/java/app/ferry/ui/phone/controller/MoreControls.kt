package app.ferry.ui.phone.controller

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.ferry.R
import app.ferry.core.cast.ControlV3
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.TvStateV2
import app.ferry.player.ResumeRule
import app.ferry.ui.common.FerryChip
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.theme.FerryTokens

/**
 * M230 (design §5.2.1, §5.2.4, mockups `phone-tv`, `phone-tv-more`): the video card ends with one line "More
 * controls ▾". Closed (default, remembered): only status chips for a non-1× speed ("1.5×") and an active loop
 * ("Loop 0:16–0:45"); tapping one opens the row. Open: `◀ 1 frame · 1 frame ▶` (always enabled; pressing while
 * playing pauses first, §5.2.4) and `Speed · Loop` (Loop opens Set start / Set end / Clear loop). Only for a v3 TV.
 */
@Composable
fun MoreControls(st: TvStateV2, open: Boolean, onOpen: (Boolean) -> Unit, send: (ControlRequest) -> Unit, trailing: @Composable () -> Unit = {}) {
    val speed = st.speed ?: 1.0
    val loop = st.loop
    var loopRow by remember { mutableStateOf(false) }
    // B365: no extra gap between the rows (the buttons' 48 dp touch height already spaces their 40 dp outlines).
    Column(Modifier.fillMaxWidth().testTag("ctl-more")) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(onClick = onClickLogged(if (open) "controller.more_close" else "controller.more_open") { onOpen(!open) }, modifier = Modifier.testTag("ctl-more-toggle")) {
                Text(stringResource(R.string.ctl_more) + if (open) " ▴" else " ▾")
            }
            if (!open) {
                if (speed != 1.0) FerryChip(selected = true, onClick = onClickLogged("controller.speed_chip") { onOpen(true) }, label = stringResource(R.string.ctl_speed_value, speedText(speed)))
                if (loop != null) LoopChip(loop.aMs, loop.bMs) { onOpen(true); loopRow = true }
            }
            Spacer(Modifier.weight(1f))
            trailing()
        }
        if (!open) return@Column
        // B363: frame buttons, Speed and Loop in one row (no scrolling at 360×800; the mockup has two rows).
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            FrameButton("controller.frame_back", R.string.ctl_frame_back_short, R.string.ctl_frame_back, Modifier.weight(1f)) {
                if (st.playing) send(ControlRequest(ControlRequest.PAUSE))
                send(ControlRequest(ControlV3.FRAME, dir = -1))
            }
            FrameButton("controller.frame_fwd", R.string.ctl_frame_fwd_short, R.string.ctl_frame_fwd, Modifier.weight(1f)) {
                if (st.playing) send(ControlRequest(ControlRequest.PAUSE))
                send(ControlRequest(ControlV3.FRAME, dir = 1))
            }
            var sheet by remember { mutableStateOf(false) }
            Box {
                FerryChip(
                    selected = speed != 1.0,
                    onClick = onClickLogged("controller.speed") { sheet = true },
                    label = if (speed != 1.0) stringResource(R.string.ctl_speed_value, speedText(speed)) else stringResource(R.string.ctl_speed),
                    modifier = Modifier.testTag("ctl-speed"),
                )
                DropdownMenu(expanded = sheet, onDismissRequest = { sheet = false }) {
                    for (v in ControlV3.SPEEDS) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.ctl_speed_value, speedText(v))) },
                            onClick = onClickLogged("controller.speed_${speedText(v)}") { sheet = false; send(ControlRequest(ControlV3.SPEED, value = v)) },
                        )
                    }
                }
            }
            if (loop != null) LoopChip(loop.aMs, loop.bMs) { loopRow = !loopRow }
            else FerryChip(selected = loopRow, onClick = onClickLogged("controller.loop") { loopRow = !loopRow }, label = stringResource(R.string.ctl_loop), modifier = Modifier.testTag("ctl-loop"))
        }
        if (loopRow) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                LoopButton("controller.loop_set_a", R.string.ctl_loop_set_a, Modifier.weight(1f)) { send(ControlRequest(ControlV3.LOOP, op = ControlV3.LOOP_SET_A)) }
                LoopButton("controller.loop_set_b", R.string.ctl_loop_set_b, Modifier.weight(1f)) { send(ControlRequest(ControlV3.LOOP, op = ControlV3.LOOP_SET_B)) }
                LoopButton("controller.loop_clear", R.string.ctl_loop_clear, Modifier.weight(1f)) { send(ControlRequest(ControlV3.LOOP, op = ControlV3.LOOP_CLEAR)) }
            }
        }
    }
}

/** "1.5" / "0.75" / "1" for the speed chip and sheet. */
fun speedText(v: Double): String = if (v == Math.floor(v)) v.toInt().toString() else v.toString()

/** M235: the loop chip is amber with dark text. */
@Composable
private fun LoopChip(aMs: Long, bMs: Long, onClick: () -> Unit) {
    val label = stringResource(R.string.ctl_loop_value, ResumeRule.clock(aMs), ResumeRule.clock(bMs))
    androidx.compose.material3.Surface(
        onClick = onClickLogged("controller.loop_chip", onClick),
        color = FerryTokens.loop,
        contentColor = FerryTokens.onWarning,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.heightIn(min = 32.dp).testTag("ctl-loop-chip"),
    ) {
        Box(Modifier.heightIn(min = 32.dp).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) { Text(label, style = MaterialTheme.typography.labelLarge) }
    }
}

@Composable
private fun FrameButton(id: String, label: Int, desc: Int, modifier: Modifier, onClick: () -> Unit) {
    val d = stringResource(desc)
    // B365: small side padding and labelMedium so "◀ 1 frame" / "1 frame ▶" fit unclipped at 360 dp width.
    OutlinedButton(onClick = onClickLogged(id, onClick), modifier = modifier.heightIn(min = 40.dp).semantics { contentDescription = d }.testTag(id),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)) { Text(stringResource(label), style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false) }
}

@Composable
private fun LoopButton(id: String, label: Int, modifier: Modifier, onClick: () -> Unit) {
    OutlinedButton(onClick = onClickLogged(id, onClick), modifier = modifier.heightIn(min = 40.dp).testTag(id),
        contentPadding = ButtonDefaults.TextButtonContentPadding) { Text(stringResource(label), maxLines = 1) }
}
