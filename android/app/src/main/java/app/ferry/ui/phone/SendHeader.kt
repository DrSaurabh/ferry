package app.ferry.ui.phone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.ui.common.TransferMath
import app.ferry.ui.common.TransferWords
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.nav.Navigator
import app.ferry.ui.nav.Screen

/**
 * 2.2 (N1, design §2.1): what the 2.1 Home showed about sending now sits at the top of the Send tab — "1 send waiting
 * for <PC> · Cancel" (+ battery Fix), the running/last transfer card ("Sending 3 of 10 · View"), the "phone stopped
 * the send" card. A running cast's card lives on the TV tab now (the controller), so it is not repeated here.
 */
@Composable
fun SendHeader(nav: Navigator) {
    val ctx = LocalContext.current
    val transfer by AppGraph.transfers.state.collectAsState()
    val conn by AppGraph.connection.state.collectAsState()
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Where the photos go: "Connected to <PC>" / "Looking for <PC>…" (B19) / not found (Try again on the PC tab).
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 8.dp)) {
            app.ferry.ui.common.StatusDot(conn, 10.dp)
            Text(app.ferry.ui.common.statusText(conn), Modifier.padding(start = 8.dp).testTag("status"),
                style = MaterialTheme.typography.bodyMedium, maxLines = 2)
        }
        PcChooserChip("send") // M3 (Ph32): more than one PC at home → "PC: <name> ▾"
        // Ph15 (M5, PO16b): a send waits in the queue: "1 send waiting for <PC> · Cancel" (+ battery Fix). 2.3 (PR4): a line for
        // each PC that something waits for; not for what is being sent or in line right now (the Transfer screen shows that).
        val queues by AppGraph.sendQueues.queues.collectAsState()
        val runs by AppGraph.transfers.runs.collectAsState()
        val waiting = queues.filter { (k, q) -> q.sendable.isNotEmpty() && runs.none { it.queue == k } }.toList().sortedBy { it.second.createdMs }
        if (waiting.isNotEmpty()) {
            var exempt by remember { mutableStateOf(true) }
            LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { exempt = app.ferry.ui.common.Battery.isIgnoringOptimizations(ctx) }
            // A7 (CO18, V6): Cancel deletes the waiting files' copies: ask first, as the Transfer screen does.
            var confirm by remember { mutableStateOf<String?>(null) }
            waiting.forEachIndexed { i, (k, q) ->
                WaitingBanner(q.pc.name.ifBlank { stringResource(R.string.your_pc) }, exempt || i > 0, onCancel = { confirm = k }, onFix = { app.ferry.ui.common.Battery.request(ctx) })
            }
            confirm?.let { k ->
                app.ferry.ui.overlay.CancelConfirmOverlay(onYes = { app.ferry.media.SendCoordinator.cancelQueue(ctx, k) }, onClose = { confirm = null })
            }
        }
        transfer?.takeIf { !it.phase.ended }?.let { t ->
            // A send is running → its Transfer screen (design §2.1 "Sending 3 of 10 · View").
            val words = remember(ctx) { TransferWords(ctx.resources) }
            Card(Modifier.fillMaxWidth().clickable(onClick = onClickLogged("send.transfer_card") { nav.push(Screen.Transfer) }).testTag("send-transfer")) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(words.headline(t), style = MaterialTheme.typography.titleSmall)
                    LinearProgressIndicator(progress = { TransferMath.fraction(t) }, Modifier.fillMaxWidth())
                    Text(stringResource(R.string.transfer_card_open), color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        // After the phone stopped a send: "Your phone stopped the send" (U9, M23).
        if (transfer == null) StopCardView("send")
    }
}

/** Ph15: "1 send waiting for <PC>" with Cancel; without the battery exemption a second line with Fix (PO16b). */
@Composable
private fun WaitingBanner(pc: String, exempt: Boolean, onCancel: () -> Unit, onFix: () -> Unit) {
    Surface(
        color = app.ferry.ui.theme.FerryTokens.warning,
        contentColor = app.ferry.ui.theme.FerryTokens.onWarning,
        shape = app.ferry.ui.theme.FerryTokens.shapeM,
        modifier = Modifier.fillMaxWidth().testTag("waiting-banner"),
    ) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    pluralStringResource(R.plurals.waiting_banner, 1, 1, pc),
                    style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                )
                TextButton(onClick = onClickLogged("send.waiting_cancel", onCancel), Modifier.testTag("waiting-cancel")) {
                    Text(stringResource(R.string.cancel), color = app.ferry.ui.theme.FerryTokens.onWarning)
                }
            }
            if (!exempt) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.waiting_battery, pc),
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).padding(bottom = 8.dp),
                    )
                    TextButton(onClick = onClickLogged("send.waiting_fix_battery", onFix), Modifier.testTag("waiting-fix")) {
                        Text(stringResource(R.string.fix), color = app.ferry.ui.theme.FerryTokens.onWarning)
                    }
                }
            }
        }
    }
}
