package app.ferry.ui.phone

import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import app.ferry.ui.common.openNotificationSettings
import app.ferry.ui.common.notificationsMissing
import app.ferry.ui.common.MissingPermissionBanner
import app.ferry.ui.common.MissingPermission
import app.ferry.ui.common.PhoneTopBar
import app.ferry.ui.common.logDialog
import app.ferry.ui.common.onClickLogged
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.device.Device
import app.ferry.core.upload.EngineState
import app.ferry.core.upload.ItemRow
import app.ferry.core.upload.ItemStatus
import app.ferry.core.upload.Phase
import app.ferry.media.SendCoordinator
import app.ferry.send.Run
import app.ferry.send.RunState
import app.ferry.send.SendRuns
import app.ferry.ui.common.Format
import app.ferry.ui.common.TransferMath
import app.ferry.ui.common.TransferText
import app.ferry.ui.common.WrongDialog
import app.ferry.media.MediaThumb
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import coil.request.ImageRequest
import app.ferry.ui.common.TransferWords
import app.ferry.ui.nav.Navigator
import app.ferry.ui.phone.send.DeleteOffer
import app.ferry.ui.phone.send.DeleteOverlays
import app.ferry.ui.phone.send.DeleteSection
import app.ferry.ui.phone.send.deleteOffer
import app.ferry.ui.common.FerryButton
import app.ferry.ui.common.FerryTonalButton
import app.ferry.ui.theme.FerryTokens

class TransferViewModel : ViewModel() {
    val runs = AppGraph.transfers.runs
    val retryLost = AppGraph.transfers.retryLost
}

/**
 * Transfer screen (design §4.1.3, plan §4.3): overall bar, "Sending 5 of 20 · 18.2 MB/s · about 1 min left",
 * per-file rows (§4.12 wording), Cancel with a confirmation, "Waiting for <PC>… (continues automatically)", and at the
 * end the summary with **Retry** and **Send anyway** [A2]. Notifications are asked for here, when the first
 * transfer starts [H23].
 */
@Composable
fun TransferScreen(nav: Navigator, vm: TransferViewModel = viewModel()) {
    BackHandler(enabled = nav.stack.size > 1) { nav.pop() }
    val ctx = LocalContext.current
    // 2.3 (design §1.7): the send that runs, else the one that ended last; below it what is in line and older ones.
    val runs by vm.runs.collectAsState()
    val front = SendRuns.front(runs)
    val words = remember(ctx) { TransferWords(ctx.resources) }
    var confirmCancel by remember { mutableStateOf<Long?>(null) } // the run it is for
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp).testTag("transfer"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Back during a send goes Home; the send continues (design §5.1).
        val away = front?.target?.takeIf { it.type != Device.PC } // 2.3 Ph50: a phone or TV is called by its name
        PhoneTopBar(if (away == null) stringResource(R.string.transfer_title) else stringResource(R.string.transfer_title_to, away.key.name), showBack = nav.stack.size > 1)
        // Notifications refused at setup (U2, PO16b): one line with Fix, never a pop-up.
        var notifMissing by remember { mutableStateOf(notificationsMissing(ctx)) }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { notifMissing = notificationsMissing(ctx) }
        if (notifMissing) MissingPermissionBanner(MissingPermission.Notifications) { openNotificationSettings(ctx) }
        StopCardView("transfer")
        val st = front?.engine
        if (front == null || st == null) {
            val lost by vm.retryLost.collectAsState()
            Text(
                stringResource(if (lost) R.string.transfer_retry_lost else R.string.transfer_nothing),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag(if (lost) "transfer-retry-lost" else "transfer-nothing"),
            )
        } else {
            TransferBody(front.id, st, words, runs, onCancel = { confirmCancel = it }, onDone = {
                nav.home()
                AppGraph.transfers.done(front.id)
                AppGraph.deletes.forget(front.id)
            })
        }
    }
    val wrongAsked by AppGraph.wrongFromNotification.collectAsState()
    if (wrongAsked) WrongDialog("send_notification") { AppGraph.wrongFromNotification.value = false }
    DeleteOverlays() // 2.3 Ph52
    confirmCancel?.let { run ->
        val to = runs.firstOrNull { it.id == run }?.target
        app.ferry.ui.overlay.CancelConfirmOverlay(onYes = { SendCoordinator.cancel(ctx, run) }, onClose = { confirmCancel = null },
            device = to?.takeIf { it.type != Device.PC }?.key?.name)
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.TransferBody(run: Long, st: EngineState, words: TransferWords, runs: List<Run>, onCancel: (Long) -> Unit, onDone: () -> Unit) {
    val running = !st.phase.ended
    Text(words.headline(st), Modifier.testTag("transfer-headline"), style = MaterialTheme.typography.titleMedium)
    val detail = words.detail(st)
    if (detail.isNotEmpty()) Text(detail, Modifier.testTag("transfer-detail"), style = MaterialTheme.typography.bodyMedium)
    if (running) {
        LinearProgressIndicator(progress = { TransferMath.fraction(st) }, modifier = Modifier.fillMaxWidth())
        FerryTonalButton(onClick = onClickLogged("transfer.cancel") { onCancel(run) }, Modifier.testTag("transfer-cancel")) { Text(stringResource(R.string.cancel)) }
    } else {
        // U3: a primary Done button back to Home.
        FerryButton(onClick = onClickLogged("transfer.done", onDone), Modifier.testTag("transfer-done")) { Text(stringResource(R.string.done)) }
        SummaryCard(run, st, words, runs.firstOrNull { it.id == run }?.let { deleteOffer(it, runs) })
    }
    for (r in runs) if (r.state == RunState.InLine || r.state == RunState.Parked) NextLine(r) { onCancel(r.id) }
    HorizontalDivider()
    LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(st.items, key = { it.id }) { row -> RowLine(run, row, words, st, finished = !running) }
        // Older sends stand below the files of this one: above them they looked like the heading of these files.
        items(runs.filter { it.state == RunState.Finished && it.id != run }.sortedByDescending { it.ended }, key = { "run-${it.id}" }) { r -> FinishedCard(r, words, deleteOffer(r, runs)) }
    }
}

/** 2.3 (design §1.7): a send in line, "Next: 5 files to Mia's phone", with a Cancel of its own. */
@Composable
private fun NextLine(r: Run, onCancel: () -> Unit) {
    val name = r.target.key.name.ifBlank { stringResource(R.string.your_pc) }
    Row(Modifier.fillMaxWidth().testTag("next-line-${r.id}"), verticalAlignment = Alignment.CenterVertically) {
        Text(pluralStringResource(R.plurals.next_files, r.files, r.files, name), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        TextButton(onClick = onClickLogged("transfer.next_cancel", onCancel), Modifier.testTag("next-cancel-${r.id}")) { Text(stringResource(R.string.cancel)) }
    }
}

/** An older send of this session: it stays until its Done, so that Retry never goes to another device. */
@Composable
private fun FinishedCard(r: Run, words: TransferWords, delete: DeleteOffer?) {
    val st = r.engine ?: return
    val ctx = LocalContext.current
    val already = st.items.filter { TransferText.offersSendAnyway(it) }.map { it.id }
    Card(Modifier.fillMaxWidth().testTag("run-card-${r.id}")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(words.headline(st), style = MaterialTheme.typography.titleSmall)
            st.summary?.let { sum -> for (line in words.summaryExtras(sum, words.pcName(st), st.deviceType)) Text(line, style = MaterialTheme.typography.bodyMedium) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onClickLogged("transfer.run_done") { AppGraph.transfers.done(r.id); AppGraph.deletes.forget(r.id) }, Modifier.testTag("run-done-${r.id}")) { Text(stringResource(R.string.done)) }
                if (st.summary?.let { TransferMath.retryable(it) > 0 } == true) {
                    TextButton(onClick = onClickLogged("transfer.run_retry") { SendCoordinator.retry(ctx, r.id) }, Modifier.testTag("run-retry-${r.id}")) { Text(stringResource(R.string.retry)) }
                }
                if (already.isNotEmpty()) {
                    TextButton(onClick = onClickLogged("transfer.run_send_anyway") { SendCoordinator.sendAnyway(ctx, r.id, already) }, Modifier.testTag("run-send-anyway-${r.id}")) { Text(stringResource(R.string.send_anyway)) }
                }
            }
            delete?.let { DeleteSection(it, "transfer.run_delete") }
        }
    }
}

@Composable
private fun SummaryCard(run: Long, st: EngineState, words: TransferWords, delete: DeleteOffer?) {
    val sum = st.summary ?: return
    val ctx = LocalContext.current
    // The summary line itself is the headline above; the card holds the extras and the actions.
    val extras = words.summaryExtras(sum, words.pcName(st), st.deviceType)
    val already = st.items.filter { TransferText.offersSendAnyway(it) }.map { it.id }
    val actions = already.isNotEmpty() || TransferMath.retryable(sum) > 0
    if (extras.isEmpty() && !actions && delete == null) return
    Card(Modifier.fillMaxWidth().testTag("transfer-summary")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (line in extras) Text(line, style = MaterialTheme.typography.bodyMedium)
            if (actions) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (TransferMath.retryable(sum) > 0) {
                    FerryButton(onClick = onClickLogged("transfer.retry") { SendCoordinator.retry(ctx, run) }, Modifier.testTag("transfer-retry")) { Text(stringResource(R.string.retry)) }
                }
                if (already.isNotEmpty()) {
                    FerryTonalButton(onClick = onClickLogged("transfer.send_anyway_all") { SendCoordinator.sendAnyway(ctx, run, already) }, Modifier.testTag("send-anyway-all")) {
                        Text(stringResource(R.string.send_anyway))
                    }
                }
            }
            delete?.let { DeleteSection(it) }
        }
    }
}

@Composable
private fun RowLine(runId: Long, row: ItemRow, words: TransferWords, run: EngineState, finished: Boolean) {
    val ctx = LocalContext.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RowThumb(row)
        Column(Modifier.weight(1f)) {
            Text(row.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            Text(Format.size(row.size) + " · " + words.row(row, run), Modifier.testTag("row-status-${row.id}"),
                style = MaterialTheme.typography.bodyMedium,
                color = if (TransferText.warnsWithoutLocation(row)) FerryTokens.warning else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (finished && TransferText.offersSendAnyway(row)) {
            TextButton(onClick = onClickLogged("transfer.send_anyway") { SendCoordinator.sendAnyway(ctx, runId, listOf(row.id)) }) { Text(stringResource(R.string.send_anyway)) }
        }
        // 2.2 (M244(3)): a program/script refused in a chosen folder → one tap re-sends it to the Ferry inbox.
        val st = row.status
        if (st is app.ferry.core.upload.ItemStatus.Failed && st.reason == app.ferry.core.upload.FailReason.ProgramRefused) {
            TextButton(onClick = onClickLogged("transfer.send_to_inbox") { SendCoordinator.sendToInbox(ctx, runId, listOf(row.id)) },
                Modifier.testTag("send-to-inbox-${row.id}")) { Text(stringResource(R.string.send_to_inbox_instead)) }
        }
    }
}

/** What `TransferDoneTest` reads in-process: thumbnails drawn on the Transfer screen (P11). */
object TransferProbe {
    @Volatile var thumbsShown = 0
}

/** P11: a 48 dp thumbnail (MediaStore thumbnail through the picker's Coil loader) or a file icon. */
@Composable
private fun RowThumb(row: ItemRow) {
    val ctx = LocalContext.current
    val t = row.meta?.thumb
    val thumb = t?.substringAfter(':')?.toLongOrNull()?.let { MediaThumb(it, t.startsWith("video:")) }
    Box(
        Modifier.size(48.dp).clip(FerryTokens.shapeXs).background(MaterialTheme.colorScheme.surfaceContainer)
            .testTag("row-thumb-${row.id}"),
        contentAlignment = Alignment.Center,
    ) {
        if (thumb != null) {
            AsyncImage(
                model = ImageRequest.Builder(ctx).data(thumb).build(),
                imageLoader = AppGraph.thumbnails,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onSuccess = { TransferProbe.thumbsShown++ },
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(painterResource(R.drawable.ic_draft), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
