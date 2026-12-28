package app.ferry.ui.phone.pc

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import app.ferry.core.files.FileTypes
import app.ferry.core.reader.DocRef
import app.ferry.ui.theme.FerryTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.download.DownloadStatus
import app.ferry.core.fs.FsLoc
import app.ferry.core.fs.FsRoot
import app.ferry.net.ConnectionState
import app.ferry.ui.common.FerryListRow
import app.ferry.ui.common.FerryTonalButton
import app.ferry.ui.common.Format
import app.ferry.ui.common.PhoneTopBar
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.common.rememberInstallFlow
import app.ferry.ui.common.statusText
import app.ferry.ui.nav.Navigator
import app.ferry.ui.nav.Screen
import app.ferry.ui.phone.FromPcActions
import app.ferry.ui.phone.send.UndoBar
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException

/**
 * The root of the tab **Devices** (2.3 Ph51, design §1.6; until 2.2 "PC"): the chip says which device; a phone or TV shows its
 * places here in the same way. The PC's (Ph27a, design §4.1, mockup `phone-pc`): "Last folder" (X1), **Quick links** (Desktop, Downloads,
 * Pictures, Videos, Documents, Ferry inbox, Ferry outbox — what the PC offers), **Drives** with free space, and the
 * **Saved to phone** rows (design §4.2). Not connected: the connection status (2.1 From PC, N1); a 2.1 PC: the M223
 * words. Back at the root → Send (the tab rule, `PhoneRoot`).
 */
@Composable
fun PcRootScreen(nav: Navigator) {
    BackHandler(enabled = nav.stack.size > 1) { nav.pop() }
    val ctx = LocalContext.current
    val conn by AppGraph.connection.state.collectAsState()
    val downloads by AppGraph.downloads.state.collectAsState()
    val installer = rememberInstallFlow()
    val look: LookViewModel = viewModel()
    val now = looked(look, conn, null, any = true)
    val api = now.api
    val received by AppGraph.received.items.collectAsState()
    val undo by look.undo.collectAsState()
    val states: PcFolderStates = viewModel()
    var roots by remember(now.key?.key) { mutableStateOf<List<FsRoot>?>(null) } // never one device's places under another's name
    var note by remember(now.key?.key) { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var again by remember { mutableIntStateOf(0) }
    LaunchedEffect(api, again) {
        if (api == null) return@LaunchedEffect
        failed = false
        roots = try {
            api.fsRoots().also { note = it.note }.roots
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppGraph.log("pc", "roots failed: $e")
            failed = true
            look.failed(api, e)
            null
        }
    }
    var docs by remember { mutableStateOf<List<DocRef>>(emptyList()) }
    LaunchedEffect(Unit) { docs = withContext(Dispatchers.IO) { AppGraph.docs.list() } }
    val last = remember(now.key) { if (now.isPc) PcExplorer.lastFolder(now.key) else null }
    // Every download of this run (Save to phone and the 2.1 outbox list), newest id first.
    val saves = downloads.keys.filter { AppGraph.downloads.file(it) != null }.sortedDescending()
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp).testTag("pc-root"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PhoneTopBar(stringResource(R.string.tab_pc), showBack = nav.stack.size > 1, modifier = Modifier.padding(top = 4.dp))
        DeviceChip(nav, look, now, conn) // 2.3 Ph51 (design §1.6): whose places these are
        if (!now.isPc) LookNote(note, null)
        when {
            now.gone -> DeviceGone(nav, look, now, conn)
            !now.isPc && api == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            now.isPc && now.device == null && now.key != null -> LinearProgressIndicator(Modifier.fillMaxWidth()) // a PC that was just picked
            !now.isPc && failed -> CantOpen(R.string.look_failed) { again++ }
            !now.isPc -> if (roots == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            conn !is ConnectionState.Connected -> {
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
            }
            api == null -> {
                val words = stringResource(R.string.pc_old)
                app.ferry.ui.common.LogError(words)
                Text(words, Modifier.testTag("pc-old"), style = MaterialTheme.typography.bodyLarge)
                // B282: a 2.1 PC still offers its outbox the 2.1 way (list + download); nothing new is added.
                FerryListRow(stringResource(R.string.from_pc_title), Modifier.testTag("pc-old-outbox"), icon = R.drawable.ic_send,
                    onClick = onClickLogged("pc.old_outbox") { nav.push(Screen.FromPc) })
            }
            roots == null && !failed -> LinearProgressIndicator(Modifier.fillMaxWidth())
            failed -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.pc_cant_open), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                TextButton(onClick = onClickLogged("pc.retry") { AppGraph.connection.refresh() }) { Text(stringResource(R.string.try_again)) }
            }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // 2.3 (H245, Ph57): the documents whose copies are still here, whichever device they came from
            if (docs.isNotEmpty()) {
                item("reading-h") { Header(stringResource(R.string.continue_reading)) }
                item("reading") {
                    LazyRow(Modifier.fillMaxWidth().testTag("continue-reading"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(docs, key = { it.key.orEmpty() }) { d -> ReadingCard(d) { nav.push(Screen.Reader(d)) } }
                    }
                }
            }
            // 2.3 (H245): what other devices sent to this phone, whichever device is looked into
            if (received.isNotEmpty()) item("received") {
                FerryListRow(stringResource(R.string.received_title), Modifier.testTag("pc-received"), icon = R.drawable.ic_download,
                    onClick = onClickLogged("pc.received") { nav.show(Screen.Received) })
            }
            val r = roots
            if (api != null && r != null) {
                if (last != null && r.any { it.id == last.root }) {
                    item("last") {
                        val label = r.first { it.id == last.root }.let { if (it.isDrive) it.id + ":" else it.label }
                        FerryListRow(
                            stringResource(R.string.pc_last_folder, (listOf(label) + last.parts).joinToString(" › ")),
                            Modifier.testTag("pc-last"), icon = R.drawable.ic_folder_open,
                            onClick = onClickLogged("fs_last") { PcExplorer.openDeep(nav, last) },
                        )
                    }
                }
                val links = r.filter { !it.isDrive }
                if (links.isNotEmpty() && now.isPc) item("links-h") { Header(stringResource(R.string.pc_quick_links)) }
                items(links, key = { "l-" + it.id }) { root ->
                    FerryListRow(root.label, Modifier.testTag("pc-root-" + root.id), icon = linkIcon(root.id),
                        onClick = onClickLogged("fs_root") { nav.push(Screen.PcFolder(FsLoc(root.id), now.key.takeIf { !now.isPc })) })
                }
                val drives = r.filter { it.isDrive }
                if (drives.isNotEmpty()) item("drives-h") { Header(stringResource(R.string.pc_drives)) }
                items(drives, key = { "d-" + it.id }) { root ->
                    FerryListRow(root.label, Modifier.testTag("pc-root-" + root.id),
                        subtitle = root.free?.let { stringResource(R.string.pc_drive_free, Format.size(it)) },
                        icon = R.drawable.ic_sd_card,
                        onClick = onClickLogged("fs_root") { nav.push(Screen.PcFolder(FsLoc(root.id), now.key.takeIf { !now.isPc })) })
                }
            }
            if (saves.isNotEmpty()) item("saves-h") { Header(stringResource(R.string.pc_saved_to_phone)) }
            items(saves, key = { "s-$it" }) { id ->
                val f = AppGraph.downloads.file(id) ?: return@items
                val st = downloads[id]
                FerryListRow(f.name, Modifier.testTag("pc-save-$id"), subtitle = PcExplorer.statusText(ctx.resources, st, f),
                    icon = PcExplorer.icon(f.kind), trailing = {
                        when {
                            FromPcActions.active(st) -> TextButton(onClick = onClickLogged("pc.cancel_save") { FromPcActions.cancel(ctx, id) }) {
                                Text(stringResource(R.string.cancel))
                            }
                            st is DownloadStatus.Done && st.openUri.isNotEmpty() ->
                                TextButton(onClick = onClickLogged("pc.open_saved") { FromPcActions.open(ctx, f, st.openUri, installer) }) {
                                    Text(stringResource(if (f.kind == "apk") R.string.install else R.string.open))
                                }
                        }
                    })
            }
        }
        undo?.let { u ->
            UndoBar(u.names.size, Modifier) {
                look.undo.value = null
                states.restore(u.device.key, u.stack.last().loc, u.names)
                look.choose(u.device)
                u.stack.forEach { nav.push(it) }
            }
            LaunchedEffect(u) {
                kotlinx.coroutines.delay(app.ferry.ui.phone.send.UndoTime.ms)
                look.undo.value = null
            }
        }
    }
    installer.Overlay()
    DownloadsStep()
}

/** One document of **Continue reading**: icon, name, how far. */
@Composable
private fun ReadingCard(d: DocRef, onClick: () -> Unit) {
    val at = remember(d.key) { d.key?.let { AppGraph.books.get(it) }?.percent ?: 0 }
    Row(
        Modifier.width(220.dp).heightIn(min = 64.dp).clip(FerryTokens.shapeM).background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onClickLogged("pc.continue_reading", onClick)).padding(12.dp).testTag("reading-" + d.name),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(painterResource(PcExplorer.icon(d.kind)), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column {
            Text(d.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (d.open != FileTypes.Open.Web) Text(stringResource(R.string.reader_size, at), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Header(text: String) {
    Text(text, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun linkIcon(id: String): Int = when (id) {
    "desktop" -> R.drawable.ic_desktop_windows
    "downloads", "inbox" -> R.drawable.ic_download
    "pictures", "photos" -> R.drawable.ic_photo
    "videos" -> R.drawable.ic_movie
    "documents" -> R.drawable.ic_description
    "outbox" -> R.drawable.ic_send
    else -> R.drawable.ic_folder
}
