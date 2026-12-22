package app.ferry.ui.tv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.cast.ReceivedFiles
import app.ferry.core.cast.TvFeatures
import app.ferry.core.model.CastItem
import app.ferry.core.model.CastRequest
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.ControlResult
import app.ferry.core.model.CopyInfo
import app.ferry.core.setup.OkHttpGetter
import app.ferry.install.ApkCheck
import app.ferry.install.ApkInstaller
import app.ferry.install.ApkVerdict
import app.ferry.ui.common.Format
import app.ferry.ui.common.rememberInstallFlow
import app.ferry.ui.overlay.FerryOverlay
import app.ferry.ui.overlay.OverlayButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Ph32 (M2, S2 phone → TV, S4; design §6.6, §7.2, §7.4): what the TV gets from a phone besides a cast.
 *  - **Copy** (`POST /api/v1/cast` `kind:"copy"`, one item): downloaded on an IO thread into `files/received/`
 *    ([ReceivedFiles]: never overwrites, ≤ 2 GB, kept only with the phone's `X-Ferry-Sha256`); shown in the home's
 *    **From phones** row. Nothing is opened or installed by itself (S4).
 *  - **Ferry update** (`{"action":"install"}` with the phone's own APK): downloaded the same way into `files/apk/`,
 *    checked with [ApkCheck] (Ferry's package, same signer, not older), then handed to the system installer, whose
 *    confirm button needs the TV remote (M242; the phone says so). Anything else is deleted ("This isn't a Ferry update").
 * One at a time; [info] is reported in the TV state (`copy`, B388) so the phone can follow it. Logged
 * `copy kind= result= size= [why=]` and `verify dir=copy result=`.
 */
object TvCopy {
    val info = MutableStateFlow<CopyInfo?>(null)

    /** Bumped when a copy was kept: the home's From phones row reads the folder again. */
    val kept = MutableStateFlow(0)

    /** A checked Ferry APK waiting for the overlay to open the installer (main thread, needs an activity). */
    val pendingInstall = MutableStateFlow<File?>(null)

    /** The copy whose overlay the person closed (Hide / OK / Back): not shown again, also after a new activity. */
    val closed = MutableStateFlow(0)

    private val ids = AtomicInteger()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** What the TV state says this TV takes (B388). */
    val accepts: List<String> get() = TvFeatures.OWN

    private fun busy() = info.value?.done == false

    /** From the cast sink (server thread): false = refused (409), e.g. another copy is still running. */
    fun copy(req: CastRequest, fromIp: String): Boolean {
        if (busy()) {
            AppGraph.log("copy", "copy of ${req.items.firstOrNull()?.name} refused: another copy is running")
            return false
        }
        start(CopyInfo.COPY, req.items[0], req.from.ifBlank { fromIp })
        return true
    }

    /** `{"action":"install"}` (validated by `ControlV3`): applied = the download started. */
    fun install(c: ControlRequest): ControlResult {
        if (busy()) return ControlResult.ignored("busy")
        start(CopyInfo.INSTALL, c.items!![0], c.text?.take(60) ?: "") // the phone puts its name in `text`
        return ControlResult.APPLIED
    }

    private fun start(kind: String, item: CastItem, from: String) {
        val id = ids.incrementAndGet()
        val name = if (kind == CopyInfo.INSTALL) "Ferry.apk" else ReceivedFiles.cleanName(item.name)
        info.value = CopyInfo(id, kind, name, CopyInfo.RUNNING, 0, item.size, from = from.ifBlank { null })
        AppGraph.log("copy", "$kind $name (${item.size} B) from '$from'")
        scope.launch { run(id, kind, item, name) }
    }

    private fun update(id: Int, f: (CopyInfo) -> CopyInfo) {
        val cur = info.value ?: return
        if (cur.id == id) info.value = f(cur)
    }

    private fun run(id: Int, kind: String, item: CastItem, name: String) {
        val app = AppGraph.app
        val dir = if (kind == CopyInfo.INSTALL) File(app.filesDir, "apk") else ReceivedFiles.dir(app.filesDir)
        var lastAt = 0L
        val r = ReceivedFiles.receive(
            OkHttpGetter(AppGraph.httpClient()), item.url, name, dir,
            onVerify = { v -> AppGraph.event("verify", "dir" to "copy", "result" to v, "size" to item.size, "name" to name) },
            onProgress = { got, len ->
                val now = System.currentTimeMillis()
                if (now - lastAt >= 300) {
                    lastAt = now
                    update(id) { it.copy(got = got, size = if (len >= 0) len else it.size) }
                }
            },
        )
        when (r) {
            is ReceivedFiles.Result.Failed -> {
                AppGraph.event("copy", "kind" to kind, "result" to "failed", "size" to item.size, "why" to r.why)
                update(id) { it.copy(state = CopyInfo.FAILED, why = r.why) }
            }
            is ReceivedFiles.Result.Ok -> if (kind == CopyInfo.COPY) {
                AppGraph.event("copy", "kind" to kind, "result" to "ok", "size" to r.file.length())
                update(id) { it.copy(state = CopyInfo.OK, got = r.file.length(), size = r.file.length(), name = r.file.name) }
                kept.value++
            } else {
                val verdict = ApkCheck.check(app, r.file) // writes `update.apk` (G17 on a mismatch)
                if (verdict is ApkVerdict.Ok) {
                    AppGraph.event("copy", "kind" to kind, "result" to "ok", "size" to r.file.length())
                    update(id) { it.copy(got = r.file.length(), size = r.file.length()) } // still running: the installer is next
                    pendingInstall.value = r.file
                } else {
                    r.file.delete()
                    AppGraph.event("copy", "kind" to kind, "result" to "not_ferry", "size" to item.size)
                    update(id) { it.copy(state = CopyInfo.NOT_FERRY) }
                }
            }
        }
    }

    /** The overlay opened the installer for [file] (main thread). */
    internal fun installerOpened() {
        val cur = info.value ?: return
        if (cur.kind == CopyInfo.INSTALL && !cur.done) info.value = cur.copy(state = CopyInfo.INSTALLER)
    }

    /** Tests: forget the last copy. */
    fun resetForTest() {
        info.value = null
        pendingInstall.value = null
        closed.value = 0
    }
}

/**
 * Ph32 (M2, CP252): the TV's copy / update overlays — `tv_copy` ("Receiving a.pdf from Pixel…", progress, then "Saved
 * — in From phones" or why not) and `tv_update` ("Updating Ferry from Pixel…", then the system installer; "This isn't a
 * Ferry update — not installed"). While it runs, **Hide** closes the overlay and the copy carries on; when it ends,
 * **OK**. Composed by `TvRoot` over everything (PC or not).
 */
@Composable
fun TvCopyOverlay() {
    val ctx = LocalContext.current
    val info by TvCopy.info.collectAsState()
    val pending by TvCopy.pendingInstall.collectAsState()
    val installer = rememberInstallFlow()
    val hidden by TvCopy.closed.collectAsState() // the id the user closed
    fun hide(id: Int) { TvCopy.closed.value = id }
    LaunchedEffect(pending) {
        val f = pending ?: return@LaunchedEffect
        TvCopy.pendingInstall.value = null
        AppGraph.log("copy", "Ferry update checked: handing it to the installer")
        installer.install(ApkInstaller.uriFor(ctx, f))
        TvCopy.installerOpened()
        TvCopy.info.value?.id?.let { hide(it) }
    }
    val c = info
    if (c != null && c.id != hidden) {
        val install = c.kind == CopyInfo.INSTALL
        val from = c.from ?: stringResource(R.string.tv_copy_a_phone)
        val title = when {
            install && !c.done -> stringResource(R.string.tv_update_title, from)
            install -> stringResource(R.string.tv_update_title_done, from)
            !c.done -> stringResource(R.string.tv_copy_title, c.name, from)
            else -> stringResource(R.string.tv_copy_title_done, c.name, from)
        }
        val line = when (c.state) {
            CopyInfo.RUNNING -> if (c.size > 0) stringResource(R.string.tv_copy_progress, Format.size(c.got), Format.size(c.size)) else Format.size(c.got)
            CopyInfo.OK -> stringResource(R.string.tv_copy_ok)
            CopyInfo.NOT_FERRY -> stringResource(R.string.apk_not_ferry)
            CopyInfo.INSTALLER -> stringResource(R.string.tv_update_installer)
            else -> stringResource(
                when (c.why) {
                    "failed", "no_hash" -> R.string.tv_copy_not_intact
                    "too_big" -> R.string.tv_copy_too_big
                    "disk" -> R.string.tv_copy_disk
                    else -> R.string.tv_copy_failed
                },
            )
        }
        val running = !c.done
        FerryOverlay(
            name = if (install) "tv_update" else "tv_copy",
            title = title,
            body = null,
            buttons = listOf(
                if (running) OverlayButton(if (install) "tv_update.hide" else "tv_copy.hide", stringResource(R.string.tv_copy_hide), choice = "hide", tag = "tv-copy-hide") { hide(c.id) }
                else OverlayButton(if (install) "tv_update.ok" else "tv_copy.ok", stringResource(R.string.ok), choice = "ok", tag = "tv-copy-ok") { hide(c.id) },
            ),
            dismiss = { hide(c.id) },
            tag = "tv-copy",
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(line, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.testTag("tv-copy-status"))
                if (running) {
                    LinearProgressIndicator(
                        progress = { if (c.size > 0) (c.got.toFloat() / c.size).coerceIn(0f, 1f) else 0f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
    installer.Overlay()
}
