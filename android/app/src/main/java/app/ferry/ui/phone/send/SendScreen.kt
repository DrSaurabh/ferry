package app.ferry.ui.phone.send

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.media.Album
import app.ferry.media.GridEntry
import app.ferry.media.MediaPick
import app.ferry.media.MediaThumb
import app.ferry.media.PickerBack
import app.ferry.media.PickerLogic
import app.ferry.media.PickerMode
import app.ferry.media.Prepared
import app.ferry.media.SendRequest
import app.ferry.core.FerryJson
import app.ferry.core.device.Device
import app.ferry.core.fs.SendDest
import app.ferry.net.ConnectionState
import app.ferry.ui.common.FerryButton
import app.ferry.ui.common.FerryTonalButton
import app.ferry.ui.common.FerryChip
import app.ferry.ui.common.FerryIconButton
import app.ferry.ui.common.LogDialog
import app.ferry.ui.common.MediaAccess
import app.ferry.ui.common.MissingPermission
import app.ferry.ui.common.MissingPermissionBanner
import app.ferry.ui.common.PartialAccessBanner
import app.ferry.ui.common.PhoneTopBar
import app.ferry.ui.common.SendFlow
import app.ferry.ui.common.logDialog
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.common.rememberMediaGate
import app.ferry.ui.common.rememberSendFlow
import app.ferry.ui.nav.Navigator
import app.ferry.ui.nav.Screen
import app.ferry.ui.theme.FerryTokens
import coil.compose.AsyncImage
import kotlinx.coroutines.delay

/**
 * The Send tab (design §3.1–§3.3, P21, B15, M216, M233, M236c/d; mockups `phone-send`, `phone-select`,
 * `phone-preview`) — also the cast pickers (Browse → "Choose a video / photos", [PickerMode]).
 *
 * Not selecting: title + "Other files" (B257, Send only) + the album chip ("All photos ▾" → album list), the send
 * header (status line, waiting banner, running send, stop card; Send root only), the grid. **Tap** opens the
 * preview overlay at that item, **long-press** selects it and enters selection mode, **long-press + drag** selects
 * a range (M216). Selecting: the bar ✕ · "7 selected" · Select all replaces the top; taps toggle; the big
 * "Send 7" pill (cast pickers: "Play on TV") sits at the bottom. Back: preview → closes; album list → closes;
 * selection mode → clears with "7 picks cleared · Undo" for 5 s (M233); an album → All photos; else leaves (the
 * Send root leaves Ferry). No search on Send (M236d). [onLayer] tells the tab host a full-screen layer (the
 * preview) is shown, so the bottom bar hides (design §3.3).
 */
@Composable
fun SendScreen(
    nav: Navigator,
    mode: PickerMode,
    onCast: ((List<MediaPick>) -> Unit)? = null,
    header: (@Composable () -> Unit)? = null,
    onLayer: (Boolean) -> Unit = {},
    /** Ph35 (design §3.1/§3.3, B262): "Play on TV" of the Send tab; the picks (one kind) and the first one's name. */
    onTv: ((List<MediaPick>, String) -> Unit)? = null,
    /** 2.3 Ph50: the device Send goes to; null = the cast pickers, which never send. */
    to: SendToViewModel? = null,
    /** 2.3 Ph50: these files go to a TV that still has 2.2 (its copy, as today). */
    onCopy: (Device, Prepared) -> Unit = { _, _ -> },
) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as Application
    val vm: PickerViewModel = viewModel(key = "picker-$mode") { PickerViewModel(app, mode) }
    val lib by vm.library.collectAsState()
    val loading by vm.loading.collectAsState()
    val sel by vm.selection.collectAsState()
    val album by vm.album.collectAsState()
    val access by vm.access.collectAsState()
    val previewId by vm.preview.collectAsState()
    val undo by vm.undo.collectAsState()
    val selecting = sel.isNotEmpty()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.onResume() }
    DisposableEffect(Unit) {
        onDispose {
            onLayer(false)
            if (nav.stack.none { it is Screen.Picker }) vm.reset()
            to?.picking = vm.selection.value.isNotEmpty() // picks survive another tab
        }
    }
    LaunchedEffect(selecting) { to?.picking = selecting }
    var albumsOpen by remember { mutableStateOf(false) }
    // Back (top or system, one path H69; M233). The album list and the preview register their own handlers later.
    BackHandler {
        when (PickerLogic.back(selecting, album != null)) {
            PickerBack.ClearPicks -> vm.clear("back")
            PickerBack.CloseAlbum -> vm.openAlbum(null)
            PickerBack.Leave -> nav.back() // 2.2: at the Send tab's root → leaves Ferry (design §2.1)
        }
    }
    // Refused at setup (U2): a banner with Fix runs the permission flow; never a pop-up by itself.
    val gate = rememberMediaGate(onReady = { vm.onResume() })
    // Send started: the picks are done (design §3.2); at the Send tab's root the grid stays under Transfer.
    val flow = rememberSendFlow(
        onStarted = { vm.sent(); to?.picking = false; nav.pop(); nav.push(Screen.Transfer) },
        // 2.2 (X3, Ph27b): the Send tab sends to the chosen PC folder; the cast pickers never send.
        dest = if (mode == PickerMode.Send) ({ to?.settled(); SendTarget.resolve(AppGraph.connection.state.value) }) else null,
        to = { to?.target() },
        onCopy = { tv, p -> vm.sent(); to?.picking = false; onCopy(tv, p) },
    )
    val conn by AppGraph.connection.state.collectAsState()
    val pcName = (conn as? ConnectionState.Connected)?.name
    val pc = (conn as? ConnectionState.Connected)?.key
    var chosenDest by remember(pc?.key) { mutableStateOf(SendTarget.chosen(pc)) }
    var chooserOpen by remember { mutableStateOf(false) }
    var sheetOpen by remember { mutableStateOf(false) }
    // 2.3 Ph50: the chosen phone or TV, or the PC that is being connected to, by the name its row has in the sheet
    val device = to?.device?.collectAsState()?.value
    val switching = to?.switching?.collectAsState()?.value
    val found by AppGraph.devices.list.collectAsState()
    val deviceName = device?.let { d ->
        val rows = SendTargetRule.rows(found, conn.pcRow()).let { r -> if (r.any { it.key.key == d.key.key }) r else r + d }
        SendTargetRule.names(rows)[SendTargetRule.ticked(rows, d.key)]
    }
    // Design §3.4: a remembered folder that is gone → the chip shows the inbox and a one-line note.
    var destGone by remember(pc?.key) { mutableStateOf(false) }
    LaunchedEffect(pc?.key) {
        if (mode == PickerMode.Send && pc != null) {
            SendTarget.checked(conn) { destGone = true }?.let { chosenDest = it }
        }
    }
    val root = nav.stack.size == 1
    val otherFiles = rememberOtherFiles(to, onCopy, onStarted = { nav.push(Screen.Transfer) })
    val shownAlbum = album?.let { id -> lib.albums.firstOrNull { it.bucketId == id } }
    val entries = remember(lib, album) { vm.grid(lib, album) }
    val cells = remember(entries) { entries.mapNotNull { (it as? GridEntry.Cell)?.item } }
    // B15: one scroll position per album, kept in the ViewModel (preview, Back, tab and album switches, rotation).
    val gridState = key(album) {
        remember(album) { vm.scrollOf(album).let { (i, o) -> LazyGridState(i, o) } }
    }
    DisposableEffect(album, gridState) {
        onDispose { vm.saveScroll(album, gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset) }
    }
    val previewIndex = previewId?.let { id -> cells.indexOfFirst { it.id == id } }?.takeIf { it >= 0 }
    // Without the bottom bar the grid is higher, so near its end it slides back, and would stay there when the bar returns
    // (B577): its place is kept and taken again two frames later, when the bar is there.
    var covered by remember(gridState) { mutableStateOf<Pair<Int, Int>?>(null) }
    var lastSeen by remember(gridState) { mutableStateOf<String?>(null) }
    LaunchedEffect(previewIndex != null, chooserOpen) {
        if (previewIndex != null || chooserOpen) {
            if (covered == null) covered = gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset
            onLayer(true)
            return@LaunchedEffect
        }
        onLayer(false)
        val (index, offset) = covered ?: return@LaunchedEffect
        repeat(2) { withFrameNanos { } }
        covered = null
        gridState.scrollToItem(index, offset)
        // The grid shows the last viewed item (scrolls only if it is off-screen, design §3.3).
        val at = entries.indexOfFirst { it.key == lastSeen }
        if (at >= 0 && gridState.layoutInfo.visibleItemsInfo.none { it.key == lastSeen }) gridState.scrollToItem(at)
        lastSeen = null
    }

    fun send(picks: List<MediaPick>) {
        AppGraph.log("picker", "send ${picks.size} picked item(s)")
        AppGraph.event("pick", "count" to picks.size, "kind" to mode.name.lowercase())
        when {
            mode == PickerMode.Send -> flow.send(SendRequest.Picks(picks))
            onCast != null -> onCast(picks)
            else -> {}
        }
    }

    // Ph35 (B262, B402): a cast is one kind, so a mix of photos and videos is not offered; a line says why.
    val picksVideo = sel.any { lib.byId[it]?.isVideo == true }
    val picksMixed = onTv != null && picksVideo && sel.any { lib.byId[it]?.isVideo == false }

    fun toTv(picks: List<MediaPick>) {
        val first = picks.firstOrNull() ?: return
        AppGraph.event("pick", "count" to picks.size, "kind" to "tv")
        onTv?.invoke(picks, lib.byId[first.id]?.name.orEmpty())
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).testTag("picker")) {
            if (selecting) {
                SelectionBar(
                    count = sel.size,
                    allPicked = cells.isNotEmpty() && sel.containsAll(cells.map { it.id }),
                    single = mode.single,
                    onClear = { vm.clear("clear") },
                    onAll = { select -> vm.selectAll(cells.map { it.id }, select, "bar") },
                )
            } else {
                val title = when (mode) {
                    PickerMode.Send -> if (root) R.string.tab_send else R.string.btn_send_photos
                    PickerMode.CastVideo -> R.string.picker_title_video
                    PickerMode.CastPhotos -> R.string.picker_title_photos
                }
                PhoneTopBar(stringResource(title), showBack = !root || album != null, modifier = Modifier.padding(start = 8.dp, end = 4.dp, top = 4.dp), actions = {
                    // 2.2 (N1): "Other files" moved here from the 2.1 Home (B257): the system chooser, any type.
                    if (mode == PickerMode.Send) {
                        TextButton(onClick = onClickLogged("send.send_files") { otherFiles.second() }, Modifier.testTag("send-files")) {
                            Text(stringResource(R.string.btn_other_files))
                        }
                    }
                })
            }
            // The album chip stays in selection mode too (B260): picks survive album switches (P21).
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FerryChip(
                    selected = album != null,
                    onClick = onClickLogged("picker.albums") { albumsOpen = true },
                    label = (shownAlbum?.name ?: stringResource(R.string.picker_all_photos)) + " ▾",
                    modifier = Modifier.testTag("album-chip"),
                )
                // 2.2 (X3): "To: <PC> › <folder> ▾" next to the album chip (carry-note Ph24a); not for a 2.1 PC.
                if (to != null) DestinationChip(conn, chosenDest, deviceName ?: switching?.name, Modifier.weight(1f, fill = false)) { sheetOpen = true }
            }
            if (destGone && device == null && mode == PickerMode.Send) {
                Text(stringResource(R.string.dest_fallback_note), Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag("dest-note"),
                    style = MaterialTheme.typography.bodySmall)
            }
            if (!selecting) header?.invoke()
            if (access == MediaAccess.Partial) PartialAccessBanner(Modifier.padding(8.dp))
            if (access == MediaAccess.None) MissingPermissionBanner(MissingPermission.Media, Modifier.padding(8.dp)) { gate.open() }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            Box(Modifier.weight(1f).fillMaxWidth()) {
                PickerGrid(
                    entries = entries,
                    sel = sel,
                    selecting = selecting,
                    state = gridState,
                    tag = if (album == null) "grid-recent" else "grid-album",
                    onTap = { item, i -> if (selecting) vm.toggle(item.id, "grid") else vm.openPreview(item, i) },
                    onRangeStart = vm::rangeStart,
                    onRangeMove = vm::rangeMove,
                    onRangeEnd = vm::rangeEnd,
                    onDay = { ids, select -> vm.selectAll(ids, select, "day") },
                )
                if (!loading && lib.items.isEmpty() && access != MediaAccess.None) {
                    Text(stringResource(R.string.picker_empty), Modifier.align(Alignment.Center).padding(24.dp),
                        style = MaterialTheme.typography.bodyLarge)
                }
                if (undo != null) UndoBar(undo!!.picks.size, Modifier.align(Alignment.BottomCenter)) { vm.undoClear() }
            }
            if (selecting) {
                if (picksMixed) Text(stringResource(R.string.tv_pick_one_media), Modifier.padding(horizontal = 16.dp).testTag("picker-tv-mixed"),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).testTag("picker-bar"), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val sendMode = mode == PickerMode.Send
                    FerryButton(onClick = onClickLogged(if (sendMode) "send" else "cast") { send(vm.picks()) }, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                        Text(when {
                            !sendMode -> stringResource(R.string.picker_play)
                            deviceName != null -> stringResource(R.string.picker_send_n_to, sel.size, deviceName)
                            else -> stringResource(R.string.picker_send_n, sel.size)
                        }, style = MaterialTheme.typography.titleMedium)
                    }
                    if (onTv != null && !picksMixed) FerryTonalButton(onClick = onClickLogged("send.tv") { toTv(vm.picks()) },
                        modifier = Modifier.weight(1f).heightIn(min = 56.dp).testTag("picker-tv")) {
                        Text(stringResource(if (picksVideo) R.string.picker_play else R.string.show_on_tv), style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
        LaunchedEffect(undo) {
            if (undo != null) {
                delay(UndoTime.ms)
                vm.undo.value = null
            }
        }
        if (albumsOpen) {
            AlbumSheet(lib.albums, lib.items.size, album, onPick = { a ->
                albumsOpen = false
                logDialog("albums", if (a == null) "all" else "album")
                vm.openAlbum(a?.bucketId)
            }, onDismiss = {
                albumsOpen = false
                logDialog("albums", "dismiss")
            })
        }
        val chooserApi = SendTarget.api(conn)
        if (sheetOpen && to != null) {
            SendToSheet(to, conn, onFolder = if (chooserApi == null) null else { { chooserOpen = true } }, onClose = { sheetOpen = false })
        }
        if (chooserOpen && chooserApi != null && pc != null && pcName != null) {
            val firstMs = sel.firstOrNull()?.let { id -> lib.byId[id]?.dateModifiedS?.times(1000) }
            FolderChooser(
                api = chooserApi, pc = pc, pcName = pcName, start = chosenDest,
                prefill = SendDest.newFolderName(firstMs, System.currentTimeMillis()),
                onChosen = { chosenDest = it; chooserOpen = false; destGone = false },
                onClose = { chooserOpen = false },
            )
        }
        if (previewIndex != null) {
            PreviewOverlay(
                items = cells,
                startIndex = previewIndex,
                sel = sel,
                dayLabel = vm::dayLabel,
                onToggle = { vm.toggle(it.id, "preview") },
                actionLabel = { n ->
                    if (mode != PickerMode.Send) ctx.getString(R.string.picker_play)
                    else if (deviceName != null) { if (n > 0) ctx.getString(R.string.picker_send_n_to, n, deviceName) else ctx.getString(R.string.picker_send_to, deviceName) }
                    else if (n > 0) ctx.getString(R.string.picker_send_n, n) else ctx.getString(R.string.picker_send)
                },
                actionTap = if (mode == PickerMode.Send) "send" else "cast",
                // "Send" sends the picks, or this item if nothing is picked (design §3.3).
                onAction = { item -> send(vm.picks().ifEmpty { listOf(MediaPick(item.id, item.isVideo)) }) },
                onTv = if (onTv == null || picksMixed) null else { item -> toTv(vm.picks().ifEmpty { listOf(MediaPick(item.id, item.isVideo)) }) },
                tvLabel = { item -> ctx.getString(if (if (selecting) picksVideo else item.isVideo) R.string.picker_play else R.string.show_on_tv) },
                tvTap = "send.tv",
                note = if (picksMixed) ctx.getString(R.string.tv_pick_one_media) else null,
                onClose = { i ->
                    lastSeen = cells.getOrNull(i)?.let { "m${it.id}" }
                    vm.closePreview(i)
                },
            )
        }
        flow.Overlay()
        otherFiles.first.Overlay()
        gate.Overlay()
    }
}

/** Selection mode's top bar (design §3.1, mockup `phone-select`): ✕ · "7 selected" · Select all (and the ⋮, L4). */
@Composable
private fun SelectionBar(count: Int, allPicked: Boolean, single: Boolean, onClear: () -> Unit, onAll: (Boolean) -> Unit) {
    PhoneTopBar(
        showBack = false,
        modifier = Modifier.padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 4.dp).testTag("selection-bar"),
        actions = {
            if (!single) {
                TextButton(onClick = onClickLogged("picker.select_all") { onAll(!allPicked) }, Modifier.testTag("select-all")) {
                    Text(stringResource(if (allPicked) R.string.picker_unselect_all else R.string.picker_select_all))
                }
            }
        },
    ) {
        FerryIconButton(onClickLogged("picker.clear") { onClear() }, R.drawable.ic_close, stringResource(R.string.picker_clear),
            modifier = Modifier.testTag("picker-clear"))
        Text(stringResource(R.string.picker_count, count), style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(start = 12.dp).testTag("picker-count"))
    }
}

/** "7 picks cleared · Undo" (M233), 5 s. */
@Composable
internal fun UndoBar(n: Int, modifier: Modifier, onUndo: () -> Unit) {
    val ctx = LocalContext.current
    Surface(
        color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        shape = FerryTokens.shapeS, modifier = modifier.padding(16.dp).fillMaxWidth().testTag("undo-bar"),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(ctx.resources.getQuantityString(R.plurals.picks_cleared, n, n), modifier = Modifier.weight(1f))
            TextButton(onClick = onClickLogged("picker.undo") { onUndo() }, Modifier.testTag("undo")) {
                Text(stringResource(R.string.undo), color = MaterialTheme.colorScheme.inversePrimary)
            }
        }
    }
}

/**
 * The album switcher (design §3.1): an in-window list from the bottom — All photos, then the albums with cover and
 * count. Back or a tap on the scrim closes it (the shown album stays).
 */
@Composable
private fun AlbumSheet(albums: List<Album>, total: Int, current: String?, onPick: (Album?) -> Unit, onDismiss: () -> Unit) {
    LogDialog("albums")
    BackHandler { onDismiss() }
    Box(Modifier.fillMaxSize().background(FerryTokens.scrim).clickable(onClick = onClickLogged("albums.scrim") { onDismiss() })) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer, shape = FerryTokens.shapeL,
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.7f)
                .clickable(onClick = onClickLogged("albums.sheet") { }) // tap-id: albums.sheet (keeps taps off the scrim)
                .windowInsetsPadding(WindowInsets.safeDrawing).testTag("album-list"),
        ) {
            LazyColumn(Modifier.fillMaxSize().padding(vertical = 8.dp)) {
                item(key = "all") {
                    AlbumRow(stringResource(R.string.picker_all_photos), total, null, current == null) { onPick(null) }
                }
                items(albums, key = { it.bucketId }) { a ->
                    AlbumRow(a.name, a.count, a, current == a.bucketId) { onPick(a) }
                }
            }
        }
    }
}

@Composable
private fun AlbumRow(name: String, count: Int, a: Album?, chosen: Boolean, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClickLogged("picker.album") { onOpen() })
            .background(if (chosen) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(Modifier.size(56.dp).clip(FerryTokens.shapeS).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
            if (a != null) {
                AsyncImage(
                    model = MediaThumb(a.newest.id, a.newest.isVideo),
                    contentDescription = null,
                    imageLoader = AppGraph.thumbnails,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(LocalContext.current.resources.getQuantityString(R.plurals.picker_album_count, count, count), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** "Other files" (2.1 Home's "Send other files", A19): documents, APKs… through the system chooser. */
@Composable
private fun rememberOtherFiles(to: SendToViewModel?, onCopy: (Device, Prepared) -> Unit, onStarted: () -> Unit): Pair<SendFlow, () -> Unit> {
    val flow = rememberSendFlow(onStarted = { onStarted() }, to = { to?.target() }, onCopy = onCopy)
    // 2.3 Ph50 (rule 0): the device shown when the chooser was opened; it may stay open for long, and Ferry may end meanwhile
    var tapped by rememberSaveable { mutableStateOf("") }
    val choose = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        AppGraph.log("send", "documents chosen: ${uris.size}")
        val device = tapped.takeIf { it.isNotEmpty() }?.let { runCatching { FerryJson.decodeFromString(Device.serializer(), it) }.getOrNull() }
        if (uris.isNotEmpty()) flow.send(SendRequest.Uris(uris, "documents"), device?.let { to?.of(it) })
    }
    return flow to {
        tapped = to?.device?.value?.let { FerryJson.encodeToString(Device.serializer(), it) } ?: ""
        choose.launch(arrayOf("*/*"))
    }
}
