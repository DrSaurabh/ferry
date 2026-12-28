package app.ferry.ui.phone.send

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.IntentSender
import android.content.res.Resources
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.delete.DeleteFlow
import app.ferry.delete.DeleteFlow.Answer
import app.ferry.delete.DeleteFlow.Step
import app.ferry.delete.DeleteFlow.Why
import app.ferry.delete.Keep
import app.ferry.send.Run
import app.ferry.send.RunState
import app.ferry.ui.common.FerryTonalButton
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.overlay.FerryOverlay
import app.ferry.ui.overlay.OverlayButton
import kotlinx.coroutines.delay

/** The sentences of "Delete from this phone" (design §7). */
class DeleteWords(private val r: Resources) {
    private fun reason(k: Keep, n: Int, pc: String): String = when (k) {
        Keep.NoLocation -> r.getQuantityString(R.plurals.delete_no_location, n, n)
        Keep.Changed -> r.getQuantityString(R.plurals.delete_changed, n, n)
        Keep.NotConfirmed -> r.getQuantityString(R.plurals.delete_not_confirmed, n, n)
        Keep.TooSlow -> r.getQuantityString(R.plurals.delete_too_slow, n, n, pc)
        Keep.NotInGallery -> r.getQuantityString(R.plurals.delete_not_in_gallery, n, n)
        Keep.Waiting -> r.getQuantityString(R.plurals.delete_waiting, n, n)
    }

    /** "2 stay on the phone: 1 was sent without its location, 1 changed after sending."; null = none stays. */
    fun stay(left: Map<Keep, Int>, pc: String): String? {
        val n = left.values.sum()
        if (n == 0) return null
        return r.getQuantityString(R.plurals.delete_stay, n, n, Keep.entries.mapNotNull { k -> left[k]?.takeIf { it > 0 }?.let { reason(k, it, pc) } }.joinToString(", "))
    }

    fun can(n: Int): String = if (n == 0) r.getString(R.string.delete_none) else r.getQuantityString(R.plurals.delete_can, n, n)

    /** How it ended, in one or two sentences. */
    fun outcome(o: DeleteFlow.Outcome, pc: String): String {
        if (o.back > 0) return r.getQuantityString(R.plurals.delete_back, o.back, o.back)
        if (o.moved == 0) return when (o.why) {
            Why.PcOff -> r.getString(R.string.delete_pc_off, pc)
            Why.CantShow -> r.getString(R.string.delete_cant_show)
            else -> r.getString(R.string.delete_nothing)
        }
        val moved = when {
            !o.counted -> r.getString(R.string.delete_confirmed)
            o.stays == 0 -> r.getQuantityString(R.plurals.delete_done, o.moved, o.moved)
            else -> r.getQuantityString(R.plurals.delete_partly, o.stays, o.moved, o.stays)
        }
        val more = when (o.why) {
            Why.PcOff -> r.getString(R.string.delete_pc_off_more, pc)
            Why.CantShow -> r.getString(R.string.delete_cant_show)
            else -> null
        }
        return listOfNotNull(moved, more).joinToString(" ")
    }
}

/** What stands on the Done screen for [run]: the button with its line, or how it ended with Undo; null = nothing (H230). */
class DeleteOffer(val run: Run, val candidates: Int, val outcome: DeleteFlow.Outcome?)

@Composable
fun deleteOffer(run: Run, runs: List<Run>): DeleteOffer? {
    val outcomes by AppGraph.deletes.outcomes.collectAsState()
    val outcome = outcomes[run.id]
    val others = runs.filter { it.state != RunState.Finished }.map { it.id }
    return remember(run.id, run.target, run.engine?.items, outcome, others) {
        val st = run.engine?.takeIf { it.phase.ended && run.state == RunState.Finished } ?: return@remember null
        // a photo that is still on its way to another device is not deleted under that send: the button comes when it is through
        if (others.isNotEmpty() && AppGraph.transfers.refs(run.id).values.toSet().let { mine -> others.any { o -> AppGraph.transfers.refs(o).values.any { it in mine } } }) {
            return@remember outcome?.let { DeleteOffer(run, 0, it) }
        }
        val n = AppGraph.deletes.candidates(run.id, st.items, AppGraph.transfers.refs(run.id), run.target).size
        if (n == 0 && outcome == null) null else DeleteOffer(run, n, outcome)
    }
}

/** The button in a card of the Done screen. [id] keeps the tap ids of the first card and of the older ones apart. */
@Composable
fun DeleteSection(o: DeleteOffer, id: String = "transfer.delete") {
    val ctx = LocalContext.current
    val words = remember(ctx) { DeleteWords(ctx.resources) }
    val run = o.run
    val pc = run.target.key.name.ifBlank { stringResource(R.string.your_pc) }
    Column(Modifier.testTag("delete-section-${run.id}"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        o.outcome?.let { out ->
            Text(words.outcome(out, pc), Modifier.testTag("delete-outcome"), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            if (out.moved > 0) {
                TextButton(onClick = onClickLogged("$id.undo") { AppGraph.deletes.undo(run.id, pc) }, Modifier.testTag("delete-undo")) { Text(stringResource(R.string.undo)) }
            }
        }
        if (o.candidates > 0) {
            Text(stringResource(R.string.delete_line, pc), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            FerryTonalButton(
                onClick = onClickLogged(id) {
                    val st = run.engine ?: return@onClickLogged
                    AppGraph.deletes.check(run.id, st.items, AppGraph.transfers.refs(run.id), run.target)
                },
                modifier = Modifier.fillMaxWidth().testTag("delete-button"),
            ) {
                Icon(painterResource(R.drawable.ic_delete), contentDescription = null, modifier = Modifier.padding(end = 8.dp))
                Text(stringResource(R.string.delete_button))
            }
        }
    }
}

/**
 * Check, numbers, last look and Android's question, over the Transfer screen. Leaving Ferry ends a check or a look; once Android's
 * question is on the screen, only its answer counts. The question is started here and nowhere else, once, while Ferry is in front.
 */
@Composable
fun DeleteOverlays() {
    val flow = AppGraph.deletes
    val active by flow.active.collectAsState()
    val a = active
    val ctx = LocalContext.current
    val activity = remember(ctx) { ctx.activity() }
    val owner = LocalLifecycleOwner.current
    var resumed by remember { mutableIntStateOf(0) }
    DisposableEffect(owner) {
        fun leave() { if (activity?.isChangingConfigurations != true) flow.left() }
        val o = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_STOP) leave()
            if (e == Lifecycle.Event.ON_RESUME) resumed++
        }
        owner.lifecycle.addObserver(o)
        onDispose {
            owner.lifecycle.removeObserver(o)
            leave()
        }
    }
    val launcher = rememberLauncherForActivityResult(StartIntentSenderForResult()) { res ->
        val q = (flow.active.value?.step as? Step.Asking)?.question?.takeIf { it.shown } ?: return@rememberLauncherForActivityResult
        q.answered(
            when {
                res.data?.hasExtra(StartIntentSenderForResult.EXTRA_SEND_INTENT_EXCEPTION) == true -> Answer.CantShow
                res.resultCode == Activity.RESULT_OK -> Answer.Allowed
                else -> Answer.Denied
            },
        )
    }
    val question = (a?.step as? Step.Asking)?.question
    if (question != null) {
        // -1: it was on the screen already when this screen was made anew (the phone was turned)
        val shownAt = remember(question) { if (question.shown) -1 else resumed }
        LaunchedEffect(question) {
            if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || !question.launch()) return@LaunchedEffect
            try {
                launcher.launch(IntentSenderRequest.Builder(question.request as IntentSender).build())
            } catch (e: Exception) {
                AppGraph.log("delete", "question: ${e.javaClass.simpleName}")
                question.answered(Answer.CantShow)
            }
        }
        // The answer comes before Ferry is in front again. If it got lost, what Android did is counted, and nothing more is asked.
        LaunchedEffect(question, resumed) {
            if (!question.shown || resumed == shownAt) return@LaunchedEffect
            delay(3_000)
            if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) question.answered(Answer.Denied)
        }
    }
    when (val s = a?.step) {
        is Step.Checking -> Busy("delete_check", stringResource(R.string.delete_checking, a.pc), stringResource(R.string.delete_progress, s.done, s.total), s.done.toFloat() / maxOf(1, s.total), flow)
        is Step.Ready -> Numbers(s, a.pc, flow)
        null -> {}
        // it stays behind Android's questions until the last one is answered
        else -> if (!a.undo) Busy("delete_looking", stringResource(R.string.delete_looking, a.pc), null, null, flow)
    }
}

/** The check and the last look: they need the screen, so it stays on. */
@Composable
private fun Busy(name: String, title: String, progress: String?, fraction: Float?, flow: DeleteFlow) {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    FerryOverlay(
        name = name,
        title = title,
        body = progress,
        buttons = listOf(OverlayButton("delete.check_cancel", stringResource(R.string.cancel), choice = "cancel", tag = "delete-check-cancel") { flow.cancel() }),
        dismiss = flow::cancel,
        dismissChoice = "cancel",
        tag = name.replace('_', '-'),
    ) {
        if (fraction != null) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
        else LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
private fun Numbers(s: Step.Ready, pc: String, flow: DeleteFlow) {
    val ctx = LocalContext.current
    val words = remember(ctx) { DeleteWords(ctx.resources) }
    FerryOverlay(
        name = "delete_confirm",
        title = stringResource(R.string.delete_title),
        body = null,
        buttons = listOfNotNull(
            OverlayButton("delete.cancel", stringResource(R.string.cancel), choice = "cancel", tag = "delete-cancel") { flow.cancel() },
            if (s.ready == 0) null
            else OverlayButton("delete.move", stringResource(R.string.delete_move, s.ready), choice = "move", tag = "delete-move") { flow.move() },
        ),
        dismiss = flow::cancel,
        dismissChoice = "cancel",
        tag = "delete-confirm",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column {
                Text(words.can(s.ready), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                words.stay(s.left, pc)?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
            }
            if (s.questions > 1) Text(stringResource(R.string.delete_asks, s.questions), style = MaterialTheme.typography.bodyLarge)
            if (s.ready > 0) Text(stringResource(R.string.delete_trash_note), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
