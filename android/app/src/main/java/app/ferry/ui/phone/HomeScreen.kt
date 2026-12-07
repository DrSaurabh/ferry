package app.ferry.ui.phone

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import app.ferry.ui.common.LogError
import app.ferry.ui.common.onClickLogged
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.cast.CastPhase
import app.ferry.core.upload.Phase
import app.ferry.net.ConnectionState
import app.ferry.ui.common.TransferMath
import app.ferry.ui.common.TransferWords
import app.ferry.ui.common.StatusDot
import app.ferry.ui.common.UpdateBanner
import app.ferry.ui.common.rememberSendFlow
import app.ferry.media.SendRequest
import app.ferry.ui.common.statusText
import app.ferry.media.PickerMode
import app.ferry.ui.common.MediaAccess
import app.ferry.ui.common.PartialAccessBanner
import app.ferry.ui.common.mediaAccess
import app.ferry.ui.common.PhoneTopBar
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.ferry.ui.nav.Navigator
import app.ferry.ui.nav.Screen
import app.ferry.ui.common.FerryButton
import app.ferry.ui.common.FerryTonalButton

class HomeViewModel : ViewModel() {
    val connection = AppGraph.connection.state
    val update = AppGraph.update
    val transfer = AppGraph.transfers.state
    val outbox = AppGraph.outbox
    val cast = AppGraph.casting.session
    fun tryAgain() = AppGraph.connection.refresh()
}

/**
 * Home (design §4.1, plan §4.3): "→ PC" + status, the four big buttons, banners. "Send other files" works from
 * Ph5b, "Send photos & videos" (permission flow → picker) from Ph6, "From PC" (with the outbox count) and the update
 * banner from Ph7, "Play on TV" (+ a card back to the running cast's Remote) from Ph9.
 */
@Composable
fun HomeScreen(nav: Navigator, vm: HomeViewModel = viewModel()) {
    val ctx = LocalContext.current
    val conn by vm.connection.collectAsState()
    val update by vm.update.collectAsState()
    val transfer by vm.transfer.collectAsState()
    val outbox by vm.outbox.collectAsState()
    val cast by vm.cast.collectAsState()
    // The From PC badge: the outbox is listed once per connection (From PC refreshes it every 5 s itself).
    val connectedApi = (conn as? ConnectionState.Connected)?.api
    LaunchedEffect(connectedApi) { if (connectedApi != null) AppGraph.refreshOutbox() }
    val outboxCount = if (connectedApi != null) outbox?.files?.size ?: 0 else 0
    Box(Modifier.fillMaxSize()) {
        // "Send other files (documents, APKs…)" [A19]: the system chooser (SAF), any type, several files.
        val flow = rememberSendFlow(onStarted = { nav.push(Screen.Transfer) })
        var access by remember { mutableStateOf<MediaAccess?>(null) }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { access = mediaAccess(ctx) }
        val chooseFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            AppGraph.log("send", "documents chosen: ${uris.size}")
            if (uris.isNotEmpty()) flow.send(SendRequest.Uris(uris, "documents"))
        }
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState())
                .padding(16.dp).testTag("home"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // The one top bar (CP138): no Back on Home (Back leaves the app), Settings, ⋮ "Something's wrong".
            PhoneTopBar(showBack = false, actions = {
                TextButton(onClick = onClickLogged("home.settings") { nav.push(Screen.Settings) }) { Text(stringResource(R.string.btn_settings)) }
            }) {
                Text("Ferry", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
                val pc = (conn as? ConnectionState.Connected)?.name
                if (pc != null) Text("  → $pc", style = MaterialTheme.typography.titleMedium, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusDot(conn)
                        Text(statusText(conn), Modifier.padding(start = 12.dp).testTag("status"), style = MaterialTheme.typography.bodyLarge)
                    }
                    if (conn !is ConnectionState.Connected && conn !is ConnectionState.Looking) {
                        LogError(statusText(conn))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FerryTonalButton(onClick = onClickLogged("home.try_again", vm::tryAgain)) { Text(stringResource(R.string.try_again)) }
                            if (conn !is ConnectionState.OldPc) {
                                FerryTonalButton(onClick = onClickLogged("home.enter_address") { nav.push(Screen.Settings) }) { Text(stringResource(R.string.enter_address)) }
                            }
                        }
                    }
                }
            }
            UpdateBanner(update)
            if (access == MediaAccess.Partial) PartialAccessBanner()
            // Ph15 (M5, PO16b): a send waits in the queue: "1 send waiting for <PC> · Cancel" (+ battery Fix).
            val waiting by AppGraph.sendQueue.queue.collectAsState()
            val q = waiting
            if (q != null && q.sendable.isNotEmpty() && transfer?.phase?.ended != false) {
                var exempt by remember { mutableStateOf(true) }
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { exempt = app.ferry.ui.common.Battery.isIgnoringOptimizations(ctx) }
                // A7 (CO18, V6): Cancel deletes the waiting files' copies: ask first, as the Transfer screen does.
                var confirm by remember { mutableStateOf(false) }
                WaitingBanner(q.pc.name, exempt, onCancel = { confirm = true }, onFix = { app.ferry.ui.common.Battery.request(ctx) })
                if (confirm) {
                    app.ferry.ui.common.LogDialog("cancel_confirm")
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = { confirm = false },
                        title = { Text(stringResource(R.string.cancel_confirm_title)) },
                        text = { Text(stringResource(R.string.cancel_confirm_text)) },
                        confirmButton = {
                            TextButton(onClick = onClickLogged("cancel_confirm.yes") {
                                app.ferry.ui.common.logDialog("cancel_confirm", "yes"); confirm = false; app.ferry.media.SendCoordinator.cancel(ctx)
                            }, Modifier.testTag("cancel-confirm")) { Text(stringResource(R.string.cancel_confirm_yes)) }
                        },
                        dismissButton = {
                            TextButton(onClick = onClickLogged("cancel_confirm.no") { app.ferry.ui.common.logDialog("cancel_confirm", "no"); confirm = false }) {
                                Text(stringResource(R.string.cancel_confirm_no))
                            }
                        },
                    )
                }
            }
            transfer?.let { t ->
                // Ongoing (or last) transfer card → Transfer screen (design §4.1)
                val words = remember(ctx) { TransferWords(ctx.resources) }
                Card(Modifier.fillMaxWidth().clickable(onClick = onClickLogged("home.transfer_card") { nav.push(Screen.Transfer) }).testTag("home-transfer")) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(words.headline(t), style = MaterialTheme.typography.titleMedium)
                        if (!t.phase.ended) LinearProgressIndicator(progress = { TransferMath.fraction(t) }, Modifier.fillMaxWidth())
                        Text(stringResource(R.string.transfer_card_open), color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            cast?.takeIf { it.phase != CastPhase.Ended }?.let { c ->
                // A cast is running (Ph9): back to the controller [PS17]
                Card(Modifier.fillMaxWidth().clickable(onClick = onClickLogged("home.cast_card") { nav.push(Screen.Controller) }).testTag("home-cast")) {
                    Text(stringResource(R.string.cast_now, c.tvName), Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
                }
            }
            // After the phone stopped a send: "Your phone stopped the send" (U9, M23).
            if (transfer == null) StopCardView("home")
            // Ph18 (M21, M25-C3): one TV button, always visible (replaces Play on TV and the Remote).
            for (label in listOf(R.string.btn_send_photos, R.string.btn_send_files, R.string.btn_from_pc, R.string.btn_tv)) {
                val tapId = when (label) {
                    R.string.btn_send_files -> "home.send_files"
                    R.string.btn_send_photos -> "home.send_photos"
                    R.string.btn_from_pc -> "home.from_pc"
                    else -> "tv" // catalogue intent O5: tap id=tv → screen name=controller
                }
                FerryButton(
                    onClick = onClickLogged(tapId) {
                        when (label) {
                            R.string.btn_send_files -> chooseFiles.launch(arrayOf("*/*"))
                            // The picker itself shows a banner with Fix when media access was refused (U2).
                            R.string.btn_send_photos -> nav.push(Screen.Picker(PickerMode.Send))
                            R.string.btn_from_pc -> nav.push(Screen.FromPc)
                            else -> nav.push(Screen.Controller)
                        }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
                ) {
                    val text = if (label == R.string.btn_from_pc && outboxCount > 0) stringResource(R.string.btn_from_pc_count, outboxCount)
                    else stringResource(label)
                    Text(text, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
        flow.Overlay()
    }
}


/** Ph15: "1 send waiting for <PC>" with Cancel; without the battery exemption a second line with Fix (PO16b). */
@Composable
private fun WaitingBanner(pc: String, exempt: Boolean, onCancel: () -> Unit, onFix: () -> Unit) {
    Surface(
        color = app.ferry.ui.theme.FerryTokens.warning,
        contentColor = app.ferry.ui.theme.FerryTokens.onWarning,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth().testTag("waiting-banner"),
    ) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    pluralStringResource(R.plurals.waiting_banner, 1, 1, pc),
                    style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                )
                TextButton(onClick = onClickLogged("home.waiting_cancel", onCancel), Modifier.testTag("waiting-cancel")) {
                    Text(stringResource(R.string.cancel), color = app.ferry.ui.theme.FerryTokens.onWarning)
                }
            }
            if (!exempt) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.waiting_battery, pc),
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).padding(bottom = 8.dp),
                    )
                    TextButton(onClick = onClickLogged("home.waiting_fix_battery", onFix), Modifier.testTag("waiting-fix")) {
                        Text(stringResource(R.string.fix), color = app.ferry.ui.theme.FerryTokens.onWarning)
                    }
                }
            }
        }
    }
}
