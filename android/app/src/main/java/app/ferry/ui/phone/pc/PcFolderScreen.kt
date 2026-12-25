package app.ferry.ui.phone.pc

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.cast.TvOpen
import app.ferry.core.fs.FsEntry
import app.ferry.core.fs.FsHit
import app.ferry.core.fs.FsKind
import app.ferry.core.fs.FsListing
import app.ferry.core.fs.FsLoc
import app.ferry.core.fs.FsRules
import app.ferry.core.fs.FsSort
import app.ferry.core.fs.child
import app.ferry.core.net.FerryApi
import app.ferry.media.MediaItem
import app.ferry.player.ResumeRule
import app.ferry.ui.common.FerryButton
import app.ferry.ui.common.FerryChip
import app.ferry.ui.common.FerryIconButton
import app.ferry.ui.common.FerryListRow
import app.ferry.ui.common.FerryTonalButton
import app.ferry.ui.common.Format
import app.ferry.ui.common.PhoneTopBar
import app.ferry.ui.common.Thumb
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.nav.Navigator
import app.ferry.ui.nav.Screen
import app.ferry.ui.overlay.FerryOverlay
import app.ferry.ui.overlay.OverlayButton
import app.ferry.ui.phone.send.PreviewOverlay
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One PC folder (Ph27a, design §4.1, M236(b, g), mockup `phone-pc`): breadcrumb chips (tap = jump), two sort chips
 * (Name ↑ / Date ↓, remembered), search below this folder (X5), folders first; the grid when at least half are
 * photos/videos, else the list. Tap: folder → open; photo/video → the preview overlay from the PC URL (pager across
 * the folder's media, "Save to phone"); other files → the action sheet. Long-press → selection (files) → "Save N to
 * phone" (M238: no zip). Ph35 (X2): "Play on TV" / "Show on TV" in the sheet, the preview and the selection bar;
 * long-press on a folder → its sheet with the slideshow of its photos ([TvOpen]). Back: search → selection → up one folder (the tab's stack is the folder path). Read-only (S3).
 */
/**
 * B7 (CO211, V6): what the person did in one PC folder: picks, the pages loaded with "Show more", the search. Kept while
 * the folder is on the PC tab's stack, so another tab, the lock screen or a new connection to the PC loses nothing.
 */
class PcFolderState {
    var listing by mutableStateOf<FsListing?>(null)
    var entries by mutableStateOf<List<FsEntry>>(emptyList())
    var selected by mutableStateOf<Set<String>>(emptySet())
    var searching by mutableStateOf(false)
    var query by mutableStateOf("")
    var hits by mutableStateOf<List<FsHit>?>(null)
    var truncated by mutableStateOf(false)
}

class PcFolderStates : androidx.lifecycle.ViewModel() {
    private val open = HashMap<FsLoc, PcFolderState>()
    private var pc: String? = null

    /** R207: another PC than before → nothing is kept (its folders only have the same names). null = not connected now. */
    fun pc(name: String?): String? {
        if (name != null && name != pc) {
            if (pc != null) open.clear()
            pc = name
        }
        return pc
    }
    fun of(loc: FsLoc, stack: List<Screen>): PcFolderState {
        open.keys.retainAll { Screen.PcFolder(it) in stack } // folders left while another tab was shown
        return open.getOrPut(loc) { PcFolderState() }
    }
    fun forget(loc: FsLoc) { open.remove(loc) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PcFolderScreen(nav: Navigator, loc: FsLoc, onLayer: (Boolean) -> Unit, onTv: (TvOpen.Plan) -> Unit) {
    BackHandler(enabled = nav.stack.size > 1) { nav.pop() }
    val ctx = LocalContext.current
    val conn by AppGraph.connection.state.collectAsState()
    val downloads by AppGraph.downloads.state.collectAsState()
    val api = PcExplorer.api(conn)
    val scope = rememberCoroutineScope()
    var sort by remember { mutableStateOf(PcExplorer.sort) }
    val states: PcFolderStates = androidx.lifecycle.viewmodel.compose.viewModel()
    val pc = states.pc((conn as? app.ferry.net.ConnectionState.Connected)?.name)
    val st = remember(loc, pc) { states.of(loc, nav.stack) }
    DisposableEffect(loc) { onDispose { if (Screen.PcFolder(loc) !in nav.stack) states.forget(loc) } } // left with Back
    var failed by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<FsEntry?>(null) }
    var preview by remember { mutableIntStateOf(-1) }
    var sheetLoc by remember { mutableStateOf<FsLoc?>(null) }
    var sheetNote by remember { mutableStateOf<String?>(null) }
    var tvBusy by remember { mutableStateOf(false) }
    val canSave = app.ferry.media.DownloadSinks.supported

    /** The next page ([more]), or the folder again: as many pages as were shown, and on until every pick is in them. */
    suspend fun load(a: FerryApi, more: Boolean) {
        loading = true
        try {
            val shown = st.entries.size
            var all = if (more) st.entries else emptyList()
            var l: FsListing
            do {
                l = PcExplorer.list(a, loc, sort, all.size)
                val before = all.size
                all = (all + l.entries).distinctBy { it.name } // the folder may change between two pages
                if (all.size == before) break
            } while (!more && all.size < l.total && (all.size < shown || !all.mapTo(HashSet()) { it.name }.containsAll(st.selected)))
            val entries = all
            st.entries = all
            st.listing = l
            st.selected = st.selected.intersect(all.mapTo(HashSet()) { it.name }) // only files gone from the PC drop out
            failed = false
            PcExplorer.lastFolder = loc
            PcProbe.grid = FsRules.gridView(entries) // before `loc`: tests wait for `loc`, then read `grid`
            PcProbe.loc = loc
            PcProbe.listing = l.copy(entries = entries)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }
    LaunchedEffect(api, sort, st) {
        if (api == null) return@LaunchedEffect
        load(api, more = false)
    }
    val grid = FsRules.gridView(st.entries)
    PcProbe.grid = grid
    PcProbe.selected = st.selected
    val media = st.entries.filter { it.isMedia }
    LaunchedEffect(preview >= 0) { onLayer(preview >= 0) }

    // Back order: the preview and the sheet handle their own; then search, then selection, then up (registered last wins).
    BackHandler(enabled = st.selected.isNotEmpty()) { st.selected = emptySet() }
    BackHandler(enabled = st.searching) { st.searching = false; st.hits = null; st.query = "" }

    fun open(e: FsEntry, at: FsLoc = loc.child(e)) {
        when {
            e.isFolder -> nav.push(Screen.PcFolder(at))
            e.isMedia && at.parent() == loc -> {
                PcExplorer.opened(at, e.kind)
                preview = media.indexOfFirst { it.name == e.name }
            }
            else -> {
                PcExplorer.opened(at, e.kind)
                sheetNote = null
                sheetLoc = at
                sheet = e
            }
        }
    }

    val interval = AppGraph.prefs.slideshowSeconds.coerceIn(1, 60) * 1000L
    val more = (st.listing?.total ?: 0) > st.entries.size

    /** The file or folder [e] at [at] on the TV; the list comes from its own folder (a search hit's, a folder's: asked now). */
    fun showOnTv(a: FerryApi, e: FsEntry, at: FsLoc) {
        val dir = if (e.isFolder) at else at.parent() ?: at
        fun go(list: List<FsEntry>, rest: Boolean) {
            val url = { x: FsEntry -> a.absoluteUrl(a.fsFileUrl(dir.child(x))) }
            val p = if (e.isFolder) TvOpen.folder(e.name, list, interval, rest, url) else TvOpen.one(e, list, interval, rest, url)
            if (p == null) {
                sheetNote = ctx.getString(R.string.pc_no_photos)
            } else {
                sheet = null
                onTv(p)
            }
        }
        if (!e.isFolder && (dir == loc || !e.isMedia)) return go(st.entries, more)
        if (tvBusy) return
        tvBusy = true
        scope.launch {
            try {
                val l = PcExplorer.list(a, dir, sort, 0)
                go(l.entries, l.total > l.entries.size)
            } catch (x: CancellationException) {
                throw x
            } catch (x: Exception) {
                sheetNote = ctx.getString(R.string.pc_cant_open)
            } finally {
                tvBusy = false
            }
        }
    }

    fun search(a: FerryApi) {
        val q = st.query.trim()
        if (q.isEmpty()) return
        scope.launch {
            val t0 = System.currentTimeMillis()
            try {
                val r = a.fsSearch(loc, q)
                st.hits = r.results
                st.truncated = r.truncated
                PcProbe.searchHits = r.results.map { it.parts }
                AppGraph.event("fs.search", "root" to loc.root, "depth" to loc.parts.size, "results" to r.results.size,
                    "ms" to System.currentTimeMillis() - t0, "result" to if (r.truncated) "truncated" else "ok")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppGraph.log("pc", "search failed: $e")
                AppGraph.event("fs.search", "root" to loc.root, "depth" to loc.parts.size, "ms" to System.currentTimeMillis() - t0,
                    "result" to "failed")
                st.hits = emptyList()
            }
        }
    }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).testTag("pc-folder")) {
        val title = st.listing?.path?.lastOrNull() ?: loc.name ?: loc.root
        if (st.selected.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                FerryIconButton(onClickLogged("pc.clear") { st.selected = emptySet() }, R.drawable.ic_close, stringResource(R.string.pc_clear))
                Text(stringResource(R.string.pc_selected_n, st.selected.size), Modifier.padding(start = 8.dp).weight(1f),
                    style = MaterialTheme.typography.titleLarge)
            }
        } else if (st.searching) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                FerryIconButton(onClickLogged("pc.search_close") { st.searching = false; st.hits = null; st.query = "" }, R.drawable.ic_arrow_back,
                    stringResource(R.string.back))
                OutlinedTextField(
                    value = st.query, onValueChange = { st.query = it.take(100) }, singleLine = true,
                    placeholder = { Text(stringResource(R.string.pc_search_hint, title)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { app.ferry.ui.common.TapLog.tap("fs_search"); api?.let { search(it) } }),
                    trailingIcon = {
                        FerryIconButton(onClickLogged("fs_search") { api?.let { search(it) } }, R.drawable.ic_search,
                            stringResource(R.string.pc_search), modifier = Modifier.testTag("pc-search-go"))
                    },
                    modifier = Modifier.weight(1f).padding(start = 8.dp).testTag("pc-search-field"),
                )
            }
        } else {
            PhoneTopBar(title, showBack = nav.stack.size > 1, modifier = Modifier.padding(start = 8.dp, end = 4.dp, top = 4.dp), actions = {
                FerryIconButton(onClickLogged("pc.search") { st.searching = true }, R.drawable.ic_search, stringResource(R.string.pc_search),
                    modifier = Modifier.testTag("pc-search"))
            })
        }
        // Breadcrumb (tap = jump) and the two sort chips (M236(g)).
        val path = st.listing?.path.orEmpty()
        if (path.isNotEmpty() && !st.searching) {
            LazyRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                itemsIndexed(path) { i, name ->
                    val target = FsLoc(loc.root, loc.parts.take(i))
                    TextButton(onClick = onClickLogged("pc.crumb") { if (target != loc) nav.popTo(Screen.PcFolder(target)) }, // tap-id: pc.crumb
                        modifier = Modifier.testTag("pc-crumb-$i")) {
                        Text(if (i < path.size - 1) "$name ›" else name, maxLines = 1)
                    }
                }
            }
        }
        if (!st.searching) {
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FerryChip(sort == FsSort.Name, onClickLogged("pc.sort_name") { sort = FsSort.Name; PcExplorer.sort = FsSort.Name },
                    stringResource(R.string.pc_sort_name), Modifier.testTag("pc-sort-name"))
                FerryChip(sort == FsSort.Date, onClickLogged("pc.sort_date") { sort = FsSort.Date; PcExplorer.sort = FsSort.Date },
                    stringResource(R.string.pc_sort_date), Modifier.testTag("pc-sort-date"))
            }
        }
        // CP17 (2.1 From PC): saving needs Android 10; browsing and the preview still work on older phones.
        if (!canSave) Text(stringResource(R.string.downloads_need_android10), Modifier.padding(horizontal = 16.dp).testTag("need-android10"),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
        Box(Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp)) {
            val h = st.hits
            when {
                st.searching && h != null -> SearchResults(h, st.truncated, loc) { hit ->
                    val at = hit.loc(loc.root)
                    if (hit.kind == "folder") PcExplorer.openDeep(nav, at) else open(hit.entry(), at)
                }
                st.searching -> Unit
                failed -> Text(stringResource(R.string.pc_cant_open), Modifier.padding(16.dp).testTag("pc-cant-open"),
                    style = MaterialTheme.typography.bodyLarge)
                st.listing != null && st.entries.isEmpty() -> Text(stringResource(R.string.pc_empty_folder), Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyLarge)
                else -> {
                    val tap = { e: FsEntry ->
                        if (st.selected.isNotEmpty()) {
                            if (!e.isFolder) st.selected = if (e.name in st.selected) st.selected - e.name else st.selected + e.name
                        } else {
                            open(e)
                        }
                    }
                    val long = { e: FsEntry ->
                        when {
                            !e.isFolder -> if (canSave || TvOpen.castKind(e.kind) != null) st.selected = st.selected + e.name
                            st.selected.isEmpty() -> { // M236(b): the action sheet is for documents and folders
                                sheetNote = null
                                sheetLoc = loc.child(e)
                                sheet = e
                            }
                        }
                    }
                    if (grid) {
                        LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.fillMaxSize().padding(horizontal = 8.dp).testTag("pc-grid"),
                            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            items(st.entries, key = { it.name }) { e ->
                                val gid = app.ferry.service.Downloads.fsId(loc.child(e))
                                val gst = downloads[gid] // read always: it is what recomposes the cell when a save starts
                                val gf = AppGraph.downloads.file(gid)
                                val status = if (gf != null) PcExplorer.statusText(ctx.resources, gst, gf) else null
                                GridCell(api, loc, e, if (st.selected.isEmpty() || e.isFolder) null else e.name in st.selected, status,
                                    Modifier.combinedClickable(onClick = onClickLogged(if (e.isFolder && st.selected.isEmpty()) "fs_folder" else "pc.file") { tap(e) }, // tap-id: fs_folder|pc.file
                                        onLongClick = onClickLogged("pc.select") { long(e) }))
                            }
                            if (more) item(span = { GridItemSpan(maxLineSpan) }) { ShowMore { api?.let { scope.launch { load(it, more = true) } } } }
                        }
                    } else {
                        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp).testTag("pc-list"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(st.entries, key = { it.name }) { e ->
                                val id = app.ferry.service.Downloads.fsId(loc.child(e))
                                val f = AppGraph.downloads.file(id)
                                val dl = downloads[id]
                                val sub = (if (f != null) PcExplorer.statusText(ctx.resources, dl, f) else null) ?: subtitle(e)
                                val mark = if (st.selected.isEmpty() || e.isFolder) "" else if (e.name in st.selected) "✓ " else "○ "
                                FerryListRow(mark + e.name,
                                    Modifier.testTag("pc-entry-" + e.name).combinedClickable(onClick = onClickLogged(if (e.isFolder && st.selected.isEmpty()) "fs_folder" else "pc.file") { tap(e) }, // tap-id: fs_folder|pc.file
                                        onLongClick = onClickLogged("pc.select") { long(e) }),
                                    subtitle = sub, icon = PcExplorer.icon(e.kind))
                            }
                            if (more) item("more") { ShowMore { api?.let { scope.launch { load(it, more = true) } } } }
                        }
                    }
                }
            }
        }
        if (st.selected.isNotEmpty() && api != null) {
            val chosen = st.entries.filter { it.name in st.selected }
            val picks = TvOpen.picks(chosen.map { it.kind })
            if (picks == TvOpen.Picks.Mixed) Text(stringResource(R.string.tv_pick_one_kind), Modifier.padding(horizontal = 16.dp).testTag("pc-tv-mixed"),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).testTag("pc-bar"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (canSave) FerryButton(onClick = onClickLogged("pc.save") {
                    PcExplorer.save(ctx, api, st.entries.filter { it.name in st.selected }.map { loc.child(it) to it })
                    st.selected = emptySet()
                }, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                    Text(stringResource(R.string.pc_save_n, st.selected.size), style = MaterialTheme.typography.titleMedium)
                }
                if (picks == TvOpen.Picks.Video || picks == TvOpen.Picks.Show) FerryTonalButton(onClick = onClickLogged("pc.tv") {
                    TvOpen.picked(chosen, st.entries, interval, more) { a -> api.absoluteUrl(api.fsFileUrl(loc.child(a))) }?.let {
                        onTv(it) // the picks stay, as in the Send tab (B402, B7)
                    }
                }, modifier = Modifier.weight(1f).heightIn(min = 56.dp).testTag("pc-bar-tv")) {
                    Text(stringResource(if (picks == TvOpen.Picks.Video) R.string.picker_play else R.string.show_on_tv), style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }

    // The action sheet for documents and folders (M236(b)): Show on TV (Ph35, X2) and Save to phone (files).
    val s = sheet
    if (s != null && api != null) {
        PcProbe.sheetFor = s.name
        val at = sheetLoc ?: loc.child(s)
        FerryOverlay(
            name = "pc_file", title = s.name, body = listOf(subtitle(s), sheetNote.orEmpty()).filter { it.isNotEmpty() }.joinToString("\n"),
            buttons = listOfNotNull(
                OverlayButton("pc.tv", stringResource(when { s.isFolder -> R.string.slideshow_on_tv; s.kind == FsKind.VIDEO -> R.string.picker_play; else -> R.string.show_on_tv }),
                    choice = "tv", tag = "pc-sheet-tv") { showOnTv(api, s, at) }.takeIf { s.isFolder || TvOpen.castKind(s.kind) != null },
                OverlayButton("pc.save", stringResource(R.string.pc_save), choice = "save", tag = "pc-sheet-save") {
                    PcExplorer.save(ctx, api, listOf(at to s))
                    sheet = null
                }.takeIf { canSave && !s.isFolder },
                OverlayButton("pc.sheet_cancel", stringResource(R.string.cancel), choice = "cancel") { sheet = null },
            ),
            dismiss = { sheet = null },
            tag = "pc-sheet",
        )
    } else {
        PcProbe.sheetFor = null
    }

    // The preview overlay over the folder (design §3.3 viewer from the PC URL, M236(b)).
    if (preview >= 0 && api != null && media.isNotEmpty()) {
        val items = remember(media) {
            media.mapIndexed { i, e -> MediaItem(i.toLong(), e.kind == "video", e.name, e.size, e.mtimeMs / 1000, null, null) }
        }
        PreviewOverlay(
            items = items,
            startIndex = preview.coerceIn(0, items.size - 1),
            sel = emptySet(),
            dayLabel = { sec -> SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(sec * 1000)) },
            onToggle = {},
            actionLabel = { ctx.getString(R.string.pc_save) },
            actionTap = "pc.save",
            onAction = { m -> media.getOrNull(m.id.toInt())?.let { e -> PcExplorer.save(ctx, api, listOf(loc.child(e) to e)) } },
            onClose = { preview = -1 },
            remote = { m -> api.absoluteUrl(api.fsFileUrl(media.getOrNull(m.id.toInt())?.let { loc.child(it) } ?: loc.child(m.name))) },
            // RF2: the same key as the TV's (TvExplorerScreen), from the entry itself: MediaItem has whole seconds only.
            resumeKey = { m -> media.getOrNull(m.id.toInt())?.let { e -> ResumeRule.key(e.name, e.size, e.mtimeMs) } },
            onTv = { m -> media.getOrNull(m.id.toInt())?.let { e -> showOnTv(api, e, loc.child(e)) } },
            tvLabel = { m -> ctx.getString(if (m.isVideo) R.string.picker_play else R.string.show_on_tv) },
            tvTap = "pc.tv",
        )
    }
}

@Composable
private fun GridCell(api: FerryApi?, loc: FsLoc, e: FsEntry, selected: Boolean?, status: String?, click: Modifier) {
    Column(click.testTag("pc-entry-" + e.name)) {
        Thumb(Modifier.fillMaxWidth().aspectRatio(1f), selected = selected) {
            if (e.thumb && api != null) {
                // No EXIF thumbnail (404) → the type icon (design §8.4).
                AsyncImage(model = api.absoluteUrl(api.fsThumbUrl(loc.child(e))), contentDescription = e.name,
                    contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                    error = painterResource(PcExplorer.icon(e.kind)))
            } else {
                Icon(painterResource(PcExplorer.icon(e.kind)), contentDescription = e.name,
                    modifier = Modifier.align(Alignment.Center).size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text(e.name, Modifier.padding(4.dp), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        // A Save to phone of this file: its line (Saving… / Checking… / Saved on the phone as … / Couldn't …).
        if (status != null) Text(status, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ShowMore(onClick: () -> Unit) {
    TextButton(onClick = onClickLogged("pc.more", onClick), modifier = Modifier.fillMaxWidth().testTag("pc-more")) {
        Text(stringResource(R.string.pc_show_more))
    }
}

/** Search results (X5): each with its folder path; tap = open (folder) or the file's action. */
@Composable
private fun SearchResults(hits: List<FsHit>, truncated: Boolean, base: FsLoc, onOpen: (FsHit) -> Unit) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp).testTag("pc-results"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (hits.isEmpty()) item("none") { Text(stringResource(R.string.pc_search_none), Modifier.padding(8.dp), style = MaterialTheme.typography.bodyLarge) }
        items(hits, key = { it.parts.joinToString("/") }) { h ->
            val where = h.parts.dropLast(1).drop(base.parts.size).joinToString(" › ")
            FerryListRow(h.name, Modifier.testTag("pc-hit-" + h.name), subtitle = where.ifEmpty { null }, icon = PcExplorer.icon(h.kind),
                onClick = onClickLogged(if (h.kind == "folder") "fs_folder" else "pc.file") { onOpen(h) })
        }
        if (truncated) item("more") { Text(stringResource(R.string.pc_search_more), Modifier.padding(8.dp), style = MaterialTheme.typography.bodyMedium) }
    }
}

private fun subtitle(e: FsEntry): String {
    val date = if (e.mtimeMs > 0) SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(e.mtimeMs)) else ""
    return if (e.isFolder) date else listOf(Format.size(e.size), date).filter { it.isNotEmpty() }.joinToString(" · ")
}
