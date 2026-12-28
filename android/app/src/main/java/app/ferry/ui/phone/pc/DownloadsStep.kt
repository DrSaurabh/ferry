package app.ferry.ui.phone.pc

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.share.DownloadsAccess
import app.ferry.ui.overlay.FerryOverlay
import app.ferry.ui.overlay.OverlayButton

/**
 * 2.3 (design §3.4): a phone that was updated from 2.2 never saw the setup step about Downloads: it comes **once**, over the
 * first visit to this tab. Skip, Back and a tap beside it are the same answer; later it is in Settings.
 */
@Composable
fun DownloadsStep() {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(DownloadsAccess.canAsk() && !AppGraph.prefs.downloadsStepSeen && !DownloadsAccess.full(ctx)) }
    var asked by rememberSaveable { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (asked) AppGraph.event("perm", "name" to "all_files", "result" to if (DownloadsAccess.full(ctx)) "granted" else "denied")
        asked = false
    }
    if (!open) return
    fun answered() {
        AppGraph.prefs.downloadsStepSeen = true
        open = false
    }
    fun skip() {
        AppGraph.event("perm", "name" to "all_files", "result" to "skipped")
        answered()
    }
    FerryOverlay(
        name = "downloads_step",
        title = stringResource(R.string.setup_downloads_title),
        body = stringResource(R.string.setup_downloads_text) + "\n\n" + stringResource(R.string.share_note) +
            if (app.ferry.ui.common.mediaAccess(ctx) == app.ferry.ui.common.MediaAccess.Partial) "\n\n" + stringResource(R.string.setup_downloads_partial) else "",
        buttons = listOf(
            OverlayButton("downloads_step.allow", stringResource(R.string.setup_allow), choice = "allow", tag = "downloads-step-allow") {
                AppGraph.event("perm", "name" to "all_files", "ask" to 1)
                answered()
                asked = DownloadsAccess.openPage(ctx)
            },
            OverlayButton("downloads_step.skip", stringResource(R.string.setup_skip), choice = "skip", tag = "downloads-step-skip") { skip() },
        ),
        dismiss = { skip() },
        tag = "downloads-step",
    )
}
