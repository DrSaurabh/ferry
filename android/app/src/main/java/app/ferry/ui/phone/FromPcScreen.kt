package app.ferry.ui.phone

import app.ferry.core.device.DeviceKey
import app.ferry.ui.common.PhoneTopBar
import app.ferry.ui.common.onClickLogged
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.ferry.AppGraph
import app.ferry.install.ApkCheck
import app.ferry.install.ApkVerdict
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import app.ferry.R
import app.ferry.core.FerryJson
import app.ferry.core.download.DownloadFail
import app.ferry.core.download.DownloadStatus
import app.ferry.core.model.OutFile
import app.ferry.install.ApkInstaller
import app.ferry.media.DownloadSinks
import app.ferry.net.ConnectionState
import app.ferry.service.Downloads
import app.ferry.service.TransferService
import app.ferry.ui.common.Format
import app.ferry.ui.common.InstallFlow
import app.ferry.ui.common.rememberInstallFlow
import app.ferry.ui.common.statusText
import app.ferry.ui.nav.Navigator
import app.ferry.ui.nav.Screen
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import app.ferry.ui.common.FerryButton
import app.ferry.ui.common.FerryTonalButton

/** From PC state (plan §4.3): the outbox list, the download queue, the connection. */
class OutboxViewModel : ViewModel() {
    val connection = AppGraph.connection.state
    val outbox = AppGraph.outbox
    val downloads = AppGraph.downloads.state
    val waiting = AppGraph.downloads.waitingForPc

    suspend fun refresh() = AppGraph.refreshOutbox()
}

/** Starting and cancelling downloads: work runs in `TransferService` (survives the screen off, design §4.5). */
object FromPcActions {
    /** [from] = whose list the files stand in (2.3, rule 0). */
    fun download(ctx: Context, files: List<OutFile>, from: DeviceKey?) {
        if (files.isEmpty() || from == null) return
        val device = FerryJson.encodeToString(DeviceKey.serializer(), from)
        AppGraph.log("download", "download tapped: ${files.joinToString { it.name }}")
        val json = FerryJson.encodeToString(ListSerializer(OutFile.serializer()), files)
        app.ferry.ui.common.withSavePermission(ctx) {
            ContextCompat.startForegroundService(
                ctx,
                Intent(ctx, TransferService::class.java).setAction(TransferService.ACTION_DOWNLOAD).putExtra(TransferService.EXTRA_FILES, json)
                    .putExtra(TransferService.EXTRA_DEVICE, device),
            )
        }
    }

    fun cancel(ctx: Context, id: Int) {
        ContextCompat.startForegroundService(
            ctx,
            Intent(ctx, TransferService::class.java).setAction(TransferService.ACTION_CANCEL_DOWNLOADS).putExtra(TransferService.EXTRA_FILE_ID, id),
        )
    }

    /** "Open" (ACTION_VIEW with a read grant [A16]) or "Install" for APKs (system installer, design §4.6). */
    fun open(ctx: Context, f: OutFile, uri: String, installer: InstallFlow) {
        val u = Uri.parse(uri)
        if (f.kind == "apk" || f.name.endsWith(".apk", ignoreCase = true)) {
            installChecked(ctx, f, u, installer)
            return
        }
        try {
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(u, DownloadSinks.mimeFor(f.name))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(ctx, R.string.no_app_to_open, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * 2.2 (S4, M214): an APK from the outbox goes to the installer only when it is Ferry's own. The saved file is
     * copied into Ferry's own `files/apk/check.apk` (the check needs a path), checked, and THAT file is what the
     * installer gets (the same bytes that were checked); otherwise "This isn't a Ferry update — not installed".
     */
    private fun installChecked(ctx: Context, f: OutFile, saved: Uri, installer: InstallFlow) {
        val app = ctx.applicationContext
        AppGraph.scope.launch {
            val copy = File(File(app.filesDir, "apk"), "check.apk")
            val verdict = withContext(Dispatchers.IO) {
                try {
                    copy.parentFile?.mkdirs()
                    app.contentResolver.openInputStream(saved)!!.use { i -> copy.outputStream().use { o -> i.copyTo(o) } }
                    ApkCheck.check(app, copy)
                } catch (e: Exception) {
                    AppGraph.log("install", "apk check: can't copy ${f.name}: $e")
                    ApkVerdict.Unreadable
                }
            }
            withContext(Dispatchers.Main) {
                if (verdict is ApkVerdict.Ok) {
                    installer.install(ApkInstaller.uriFor(app, copy))
                } else {
                    copy.delete()
                    Toast.makeText(app, R.string.apk_not_ferry, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** Busy: queued, running or checking (2.2, S2). */
    fun active(st: DownloadStatus?) = st is DownloadStatus.Queued || st is DownloadStatus.Running || st is DownloadStatus.Checking
}

/**
 * From PC (design §4.1.4, plan §4.3) [P7]: the PC's outbox (kind, name, size, age), refreshed every 5 s while
 * visible and with a Refresh button (no pull-to-refresh, plan's fallback [PA15]); tap a file → download to
 * `Download/Ferry` (progress per row); **Download all**; then **Open** / **Install**. On Android 9 and older the list
 * is shown with "Downloading from the PC needs Android 10 or newer." and no download action [CP17].
 */
@Composable
fun FromPcScreen(nav: Navigator, vm: OutboxViewModel = viewModel()) {
    BackHandler(enabled = nav.stack.size > 1) { nav.pop() }
    val ctx = LocalContext.current
    val conn by vm.connection.collectAsState()
    val outbox by vm.outbox.collectAsState()
    val downloads by vm.downloads.collectAsState()
    val waiting by vm.waiting.collectAsState()
    val installer = rememberInstallFlow()
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val connected = conn as? ConnectionState.Connected
    LaunchedEffect(connected?.api) {
        if (connected == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                vm.refresh()
                delay(5_000)
            }
        }
    }
    val shown = outbox?.takeIf { it.from == connected?.key } // the last list may be another PC's
    val files = if (connected != null) shown?.files.orEmpty() else emptyList()
    val row = { f: OutFile -> shown?.from?.let { Downloads.outId(it, f.id) } ?: -1 } // the files of this PC only (CS301)
    val start = { list: List<OutFile> ->
        FromPcActions.download(ctx, list, shown?.from)
    }
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp).testTag("from-pc"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PhoneTopBar(stringResource(R.string.from_pc_title), showBack = nav.stack.size > 1, actions = {
            TextButton(onClick = onClickLogged("from_pc.refresh") { scope.launch { vm.refresh() } }) { Text(stringResource(R.string.refresh)) }
        })
        if (connected == null) {
            // 2.2 (N1): the 2.1 Home's status card lives on the PC tab: "Looking for <PC>…" (B19), "not found" with
            // Try again / Enter address, the M232 other-network message.
            Row(verticalAlignment = Alignment.CenterVertically) {
                app.ferry.ui.common.StatusDot(conn)
                Text(statusText(conn), Modifier.padding(start = 12.dp).testTag("status"), style = MaterialTheme.typography.bodyLarge)
            }
            if (conn !is ConnectionState.Looking) {
                app.ferry.ui.common.LogError(statusText(conn))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FerryTonalButton(onClick = onClickLogged("pc.try_again") { AppGraph.connection.refresh() }) { Text(stringResource(R.string.try_again)) }
                    if (conn !is ConnectionState.OldPc) {
                        FerryTonalButton(onClick = onClickLogged("pc.enter_address") { nav.push(Screen.Settings) }) { Text(stringResource(R.string.enter_address)) }
                    }
                }
            }
        } else {
            Text(stringResource(R.string.from_pc_where, connected.name), style = MaterialTheme.typography.bodyMedium)
        }
        if (waiting) Text(stringResource(R.string.waiting_for_pc, AppGraph.downloads.device?.name?.ifBlank { null } ?: stringResource(R.string.your_pc)))
        if (connected != null && shown != null && files.isEmpty()) {
            Text(stringResource(R.string.from_pc_empty), style = MaterialTheme.typography.bodyLarge)
        }
        if (files.size > 1) {
            FerryButton(onClick = onClickLogged("from_pc.download_all") { start(files.filter { !FromPcActions.active(downloads[row(it)]) }) }, Modifier.testTag("download-all")) {
                Text(stringResource(R.string.download_all))
            }
        }
        HorizontalDivider()
        LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(files, key = { it.id }) { f ->
                OutboxRow(f, downloads[row(f)],
                    onDownload = { start(listOf(f)) },
                    onCancel = { FromPcActions.cancel(ctx, row(f)) },
                    onOpen = { uri -> FromPcActions.open(ctx, f, uri, installer) })
            }
        }
    }
    installer.Overlay()
}

@Composable
private fun OutboxRow(
    f: OutFile,
    st: DownloadStatus?,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onOpen: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val active = FromPcActions.active(st)
    Row(
        Modifier.fillMaxWidth().testTag("outbox-${f.id}")
            .clickable(enabled = !active, onClick = onClickLogged("from_pc.download", onDownload)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KindBadge(f)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(f.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            val age = Format.age(f.mtime, System.currentTimeMillis())
            Text(Format.size(f.size) + (if (age.isNotEmpty()) " · $age" else ""),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val line = downloadText(ctx.resources, st, f)
            if (line != null) Text(line, Modifier.testTag("dl-status-${f.id}"), style = MaterialTheme.typography.bodyMedium,
                color = if (st is DownloadStatus.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            if (st is DownloadStatus.Running) {
                LinearProgressIndicator(progress = { if (st.total > 0) st.got.toFloat() / st.total else 0f }, Modifier.fillMaxWidth())
            }
        }
        when {
            active -> TextButton(onClick = onClickLogged("from_pc.cancel", onCancel)) { Text(stringResource(R.string.cancel)) }
            st is DownloadStatus.Done && st.openUri.isNotEmpty() -> FerryTonalButton(onClick = onClickLogged("from_pc.open") { onOpen(st.openUri) }, Modifier.testTag("open-${f.id}")) {
                Text(stringResource(if (f.kind == "apk") R.string.install else R.string.open))
            }
        }
    }
}

/** A small label by kind (PDF, MP4, JPG…): no icon library needed. */
@Composable
private fun KindBadge(f: OutFile) {
    val ext = f.name.substringAfterLast('.', "").uppercase().take(4).ifEmpty { "FILE" }
    val color = when (f.kind) {
        // Ferry Night (M235): violet means only "the TV", so kinds differ by text, not by colour.
        "apk" -> MaterialTheme.colorScheme.primaryContainer
        "image", "video", "video_playable" -> MaterialTheme.colorScheme.surfaceContainerHigh
        else -> MaterialTheme.colorScheme.surfaceContainer
    }
    Surface(color = color, shape = RoundedCornerShape(6.dp), modifier = Modifier.size(52.dp)) {
        Box(contentAlignment = Alignment.Center) { Text(ext, style = MaterialTheme.typography.labelLarge) }
    }
}

/** The row's download line (plan §4.12 + Ph7 strings); null when it was never downloaded. [other] = the phone or TV it comes from (CO310). */
fun downloadText(res: Resources, st: DownloadStatus?, f: OutFile, other: String? = null): String? = when (st) {
    null -> null
    DownloadStatus.Queued -> res.getString(R.string.row_waiting)
    is DownloadStatus.Running -> res.getString(R.string.dl_downloading, if (st.total > 0) (st.got * 100 / st.total).toInt() else 0)
    DownloadStatus.Checking -> res.getString(R.string.dl_checking)
    is DownloadStatus.Done -> res.getString(R.string.dl_saved_as, st.savedAs)
    DownloadStatus.Cancelled -> res.getString(R.string.row_cancelled)
    is DownloadStatus.Failed -> when (st.message) {
        DownloadFail.NOT_ENOUGH_SPACE -> res.getString(R.string.phone_storage_full, Format.size(f.size))
        DownloadFail.PC_NOT_FOUND -> if (other != null) res.getString(R.string.save_failed_away, other) else res.getString(R.string.dl_failed_pc)
        DownloadFail.KEPT_DROPPING -> res.getString(R.string.row_failed_drops)
        DownloadFail.GONE_FROM_PC -> if (other != null) res.getString(R.string.save_failed_gone, other) else res.getString(R.string.dl_failed_gone)
        DownloadFail.CHANGED_ON_PC -> if (other != null) res.getString(R.string.save_failed_changed, other) else res.getString(R.string.dl_failed_changed)
        DownloadFail.NOT_INTACT -> res.getString(R.string.dl_failed_intact)
        DownloadFail.NOT_CHECKED -> res.getString(R.string.dl_failed_not_checked, f.name)
        else -> res.getString(R.string.download_failed)
    }
}
