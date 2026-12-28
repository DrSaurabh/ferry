package app.ferry.ui.phone.pc

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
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
import app.ferry.core.device.DeviceKey
import app.ferry.core.files.FileTypes
import app.ferry.core.reader.DocRef
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import app.ferry.core.net.FerryException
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
 * the folder's media, "Save to phone"); 2.3 Ph57: PDF, text, book → the reader; other files, and ⋮ on any row → the action sheet. Long-press → selection (files) → "Save N to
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
    var searchFailed by mutableStateOf(false)
}

private val NOBODY = DeviceKey(null, "")

class PcFolderStates : androidx.lifecycle.ViewModel() {
    private val open = HashMap<FsLoc, PcFolderState>()
    private var pc: DeviceKey? = null

    /** R207: another PC than before → nothing is kept (its folders only have the same names). null = not connected now. */
    fun pc(now: DeviceKey?): String? {
        if (now != null && now != pc) {
            if (pc?.fits(now.id, now.name) == false) {
                open.clear()
                places.clear()
            }
            pc = now
        }
        return pc?.key
    }
    fun of(loc: FsLoc, stack: List<Screen>): PcFolderState {
        open.keys.retainAll { l -> stack.any { it is Screen.PcFolder && it.loc == l } } // folders left while another tab was shown
        return open.getOrPut(loc) {
            PcFolderState().also { st -> undone?.takeIf { it.first.key == pc?.key && it.second == loc }?.let { st.selected = it.third; undone = null } }
        }
    }

    /**
     * 2.3 Ph57 (B577): how far each folder of this device is scrolled, by folder: the screens of one depth share their saved
     * state, so a folder opened after another one would start where that one was left.
     */
    private val places = HashMap<Pair<FsLoc, Boolean>, Pair<Int, Int>>()
    fun place(loc: FsLoc, grid: Boolean): Pair<Int, Int> = places[loc to grid] ?: (0 to 0)
    fun keep(loc: FsLoc, grid: Boolean, at: Pair<Int, Int>) { places[loc to grid] = at }

    /** 2.3 Ph51: "Undo" after another device was chosen: the ticks are there again when [loc] of [device] opens. */
    fun restore(device: DeviceKey, loc: FsLoc, names: Set<String>) {
        open.clear()
        places.clear()
        undone = Triple(device, loc, names)
    }
    private var undone: Triple<DeviceKey, FsLoc, Set<String>>? = null

    /** Something is ticked in a folder that is open. */
    val picking: Boolean get() = open.values.any { it.selected.isNotEmpty() }
    fun forget(loc: FsLoc) { open.remove(loc) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PcFolderScreen(nav: Navigator, loc: FsLoc, of: DeviceKey?, onLayer: (Boolean) -> Unit, onTv: (TvOpen.Plan) -> Unit) {
    BackHandler(enabled = nav.stack.size > 1) { nav.pop() }
    val ctx = LocalContext.current
    val conn by AppGraph.connection.state.collectAsState()
    val downloads by AppGraph.downloads.state.collectAsState()
    val look: LookViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val now = looked(look, conn, of)
    val api = now.api
    val scope = rememberCoroutineScope()
    var sort by remember { mutableStateOf(PcExplorer.sort) }
    val states: PcFolderStates = androidx.lifecycle.viewmodel.compose.viewModel()
    val device = now.key
    val pc = states.pc(device)
    // 2.3 (design §1.5): a phone or TV isn't looked into any more (away for long): back to the places
    if (of != null && now.device == null) {
        LaunchedEffect(Unit) { while (nav.stack.size > 1 && nav.pop("device")) Unit }
        return
    }
    val st = remember(loc, pc) { states.of(loc, nav.stack) }
    DisposableEffect(loc) { onDispose { if (nav.stack.none { it is Screen.PcFolder && it.loc == loc }) states.forget(loc) } } // left with Back
    var failed by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    // 2.3 (rule 0): what is open belongs to one PC; its Save must not reach for the same place on the next one
    var sheet by remember(pc) { mutableStateOf<FsEntry?>(null) }
    var preview by remember(pc) { mutableIntStateOf(-1) }
    var sheetLoc by remember(pc) { mutableStateOf<FsLoc?>(null) }
    var sheetNote by remember { mutableStateOf<String?>(null) }
    var tvBusy by remember { mutableStateOf(false) }
    // 2.3 (design §6): the file a shortcut led to, shown over this folder; why one wasn't followed (name, reason)
    var linked by remember(pc) { mutableStateOf<Pair<FsLoc, FsEntry>?>(null) }
    var refused by remember(pc) { mutableStateOf<Pair<String, FerryException.Shortcut?>?>(null) }
    var following by remember(pc) { mutableStateOf(false) }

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
                all = (all + l.entries).distinctBy { it.id } // the folder may change between two pages
                if (all.size == before) break
            } while (!more && all.size < l.total && (all.size < shown || !all.mapTo(HashSet()) { it.id }.containsAll(st.selected)))
            val entries = all
            st.entries = all
            st.listing = l
            st.selected = st.selected.intersect(all.mapTo(HashSet()) { it.id }) // only files gone from the PC drop out
            failed = false
            if (now.isPc) device?.let { PcExplorer.rememberFolder(it, loc) }
            PcProbe.grid = FsRules.gridView(entries) // before `loc`: tests wait for `loc`, then read `grid`
            PcProbe.loc = loc
            PcProbe.listing = l.copy(entries = entries)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = true
            look.failed(a, e)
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
    val media = st.entries.filter { PcExplorer.isMedia(it) }
    // B577, as on the Send tab: without the bottom bar the grid is higher, so near its end it slides back and would stay there
    // when the bar returns. Its place is kept before, and taken again two frames after the bar is there.
    val gridState = remember(st) { states.place(loc, true).let { (i, o) -> LazyGridState(i, o) } }
    val listState = remember(st) { states.place(loc, false).let { (i, o) -> LazyListState(i, o) } }
    fun gridAt() = gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset
    fun listAt() = listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
    var covered by remember(st) { mutableStateOf<Pair<Int, Int>?>(null) }
    val asGrid by rememberUpdatedState(grid)
    DisposableEffect(st) {
        onDispose {
            states.keep(loc, true, covered?.takeIf { asGrid } ?: gridAt())
            states.keep(loc, false, covered?.takeIf { !asGrid } ?: listAt())
        }
    }
    LaunchedEffect(preview >= 0) {
        if (preview >= 0) {
            covered = if (grid) gridAt() else listAt()
            onLayer(true)
            return@LaunchedEffect
        }
        onLayer(false)
        val (index, offset) = covered ?: return@LaunchedEffect
        repeat(2) { withFrameNanos { } }
        covered = null
        if (grid) gridState.scrollToItem(index, offset) else listState.scrollToItem(index, offset)
    }

    // Back order: the preview and the sheet handle their own; then search, then selection, then up (registered last wins).
    BackHandler(enabled = st.selected.isNotEmpty()) { st.selected = emptySet() }
    BackHandler(enabled = st.searching) { st.searching = false; st.searchFailed = false; st.hits = null; st.query = "" }

    fun openSheet(e: FsEntry, at: FsLoc) {
        sheetNote = null
        sheetLoc = at
        sheet = e
    }

    /** 2.3 (design §9): the file itself, if Ferry can show it: preview, reader; anything else gets the sheet. */
    fun show(e: FsEntry, at: FsLoc) {
        PcExplorer.opened(at, e.kind)
        when (PcExplorer.shows(e)) {
            FileTypes.Open.Photo, FileTypes.Open.Video -> {
                val i = if (at.parent() == loc) media.indexOfFirst { it.id == e.id } else -1
                linked = if (i < 0) at to e else null // of another folder: shown alone
                preview = i.coerceAtLeast(0)
            }
            FileTypes.Open.Pdf, FileTypes.Open.Text, FileTypes.Open.Book, FileTypes.Open.Web ->
                nav.push(Screen.Reader(DocRef(e.name, e.size, e.mtimeMs, device, now.isPc, at)))
            FileTypes.Open.Music -> nav.push(Screen.Music(DocRef(e.name, e.size, e.mtimeMs, device, now.isPc, at)))
            FileTypes.Open.Sheet -> openSheet(e, at)
        }
    }

    fun follow(a: FerryApi, e: FsEntry, at: FsLoc) {
        if (following) return
        following = true
        scope.launch {
            try {
                val t = PcExplorer.follow(a, at)
                if (t.kind == FsKind.FOLDER) {
                    nav.push(Screen.PcFolder(t.loc, of)) // Back = this folder again, not the one above the target
                    return@launch
                }
                val f = PcExplorer.entry(a, t.loc) ?: throw FerryException.Shortcut("missing", null)
                show(f, t.loc)
            } catch (x: CancellationException) {
                throw x
            } catch (x: Exception) {
                refused = e.title to (x as? FerryException.Shortcut)
                look.failed(a, x)
            } finally {
                following = false
            }
        }
    }

    fun open(e: FsEntry, at: FsLoc = loc.child(e)) {
        when {
            e.isShortcut -> api?.let { follow(it, e, at) }
            e.isFolder -> nav.push(Screen.PcFolder(at, of))
            else -> show(e, at)
        }
    }

    /** The TV checks a document against the PC in use: one from a phone or another TV would only fail there. */
    fun canShow(e: FsEntry) = TvOpen.castKind(e.kind) != null && (now.isPc || e.isMedia)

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
        st.searchFailed = false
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
                st.hits = null
                st.searchFailed = true
                look.failed(a, e)
            }
        }
    }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).testTag("pc-folder")) {
        val title = st.listing?.path?.lastOrNull() ?: if (now.isPc) loc.name ?: loc.root else ""
        if (st.selected.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                FerryIconButton(onClickLogged("pc.clear") { st.selected = emptySet() }, R.drawable.ic_close, stringResource(R.string.pc_clear))
                Text(stringResource(R.string.pc_selected_n, st.selected.size), Modifier.padding(start = 8.dp).weight(1f),
                    style = MaterialTheme.typography.titleLarge)
            }
        } else if (st.searching) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                FerryIconButton(onClickLogged("pc.search_close") { st.searching = false; st.searchFailed = false; st.hits = null; st.query = "" }, R.drawable.ic_arrow_back,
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
                // a phone or TV has no route for a search (design §2.1)
                if (now.isPc) FerryIconButton(onClickLogged("pc.search") { st.searching = true }, R.drawable.ic_search, stringResource(R.string.pc_search),
                    modifier = Modifier.testTag("pc-search"))
            })
        }
        // Breadcrumb (tap = jump) and the two sort chips (M236(g)).
        val path = st.listing?.path.orEmpty()
        if (!st.searching) {
            LazyRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                item("device") { DeviceChip(nav, look, now, conn, st.selected) }
                itemsIndexed(path) { i, name ->
                    val target = FsLoc(loc.root, loc.parts.take(i))
                    TextButton(onClick = onClickLogged("pc.crumb") { if (target != loc) nav.popTo(Screen.PcFolder(target, of)) }, // tap-id: pc.crumb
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
        if (loading || following || !now.isPc && api == null && !now.gone) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
        if (!now.isPc) LookNote(st.listing?.note, loc.root, Modifier.padding(horizontal = 16.dp))
        Box(Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp)) {
            val h = st.hits
            when {
                now.gone -> DeviceGone(nav, look, now, conn, Modifier.padding(horizontal = 16.dp))
                st.searching && h != null -> SearchResults(h, st.truncated, loc, onMore = { hit -> openSheet(hit.entry(), hit.loc(loc.root)) }) { hit ->
                    val at = hit.loc(loc.root)
                    if (hit.kind == "folder") PcExplorer.openDeep(nav, at, of) else open(hit.entry(), at)
                }
                st.searching && st.searchFailed -> {
                    val words = stringResource(R.string.pc_search_failed)
                    app.ferry.ui.common.LogError(words)
                    Text(words, Modifier.padding(16.dp).testTag("pc-search-failed"), style = MaterialTheme.typography.bodyLarge)
                }
                st.searching -> Unit
                failed -> CantOpen(if (!now.isPc) R.string.look_failed else R.string.pc_cant_open, Modifier.padding(16.dp)) {
                    api?.let { a -> scope.launch { load(a, more = false) } }
                }
                st.listing != null && st.entries.isEmpty() -> Text(stringResource(R.string.pc_empty_folder), Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyLarge)
                st.entries.isEmpty() -> Unit // still loading: a list without rows would forget its place
                else -> {
                    val tap = { e: FsEntry ->
                        if (st.selected.isNotEmpty()) {
                            if (!e.isFolder && !e.isShortcut) st.selected = if (e.id in st.selected) st.selected - e.id else st.selected + e.id
                        } else {
                            open(e)
                        }
                    }
                    val long = { e: FsEntry ->
                        when {
                            e.isShortcut -> Unit // no tick box (H247)
                            !e.isFolder -> st.selected = st.selected + e.id
                            st.selected.isEmpty() -> { // M236(b): the action sheet is for documents and folders
                                sheetNote = null
                                sheetLoc = loc.child(e)
                                sheet = e
                            }
                        }
                    }
                    if (grid) {
                        LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.fillMaxSize().padding(horizontal = 8.dp).testTag("pc-grid"), state = gridState,
                            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            items(st.entries, key = { it.id }) { e ->
                                val gid = app.ferry.service.Downloads.fsId(device ?: NOBODY, loc.child(e))
                                val gst = downloads[gid] // read always: it is what recomposes the cell when a save starts
                                val gf = AppGraph.downloads.file(gid)
                                val status = if (gf != null) PcExplorer.statusText(ctx.resources, gst, gf) else null
                                GridCell(api, loc, e, if (st.selected.isEmpty() || e.isFolder || e.isShortcut) null else e.id in st.selected, status,
                                    Modifier.combinedClickable(onClick = onClickLogged(if (e.isFolder && st.selected.isEmpty()) "fs_folder" else "pc.file") { tap(e) }, // tap-id: fs_folder|pc.file
                                        onLongClick = onClickLogged("pc.select") { long(e) }),
                                    // photos and videos have both buttons in their preview
                                    onMore = if (st.selected.isNotEmpty() || e.isFolder || e.isShortcut || PcExplorer.isMedia(e)) null else ({ openSheet(e, loc.child(e)) }))
                            }
                            if (more) item(span = { GridItemSpan(maxLineSpan) }) { ShowMore { api?.let { scope.launch { load(it, more = true) } } } }
                        }
                    } else {
                        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp).testTag("pc-list"), state = listState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(st.entries, key = { it.id }) { e ->
                                val id = app.ferry.service.Downloads.fsId(device ?: NOBODY, loc.child(e))
                                val f = AppGraph.downloads.file(id)
                                val dl = downloads[id]
                                val sub = (if (f != null) PcExplorer.statusText(ctx.resources, dl, f) else null) ?: subtitle(e)
                                val mark = if (st.selected.isEmpty() || e.isFolder || e.isShortcut) "" else if (e.id in st.selected) "✓ " else "○ "
                                FerryListRow(mark + e.title,
                                    Modifier.testTag("pc-entry-" + e.name).combinedClickable(onClick = onClickLogged(if (e.isFolder && st.selected.isEmpty()) "fs_folder" else "pc.file") { tap(e) }, // tap-id: fs_folder|pc.file
                                        onLongClick = onClickLogged("pc.select") { long(e) }),
                                    subtitle = sub, icon = PcExplorer.icon(e.kind), trailing = when {
                                        st.selected.isNotEmpty() || e.isShortcut -> null
                                        e.isFolder -> ({ Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) })
                                        else -> ({ RowMore(e.name) { openSheet(e, loc.child(e)) } })
                                    })
                            }
                            if (more) item("more") { ShowMore { api?.let { scope.launch { load(it, more = true) } } } }
                        }
                    }
                }
            }
        }
        if (st.selected.isNotEmpty() && api != null && device != null) {
            val chosen = st.entries.filter { it.id in st.selected }
            val picks = TvOpen.picks(chosen.map { it.kind })
            if (picks == TvOpen.Picks.Mixed) Text(stringResource(R.string.tv_pick_one_kind), Modifier.padding(horizontal = 16.dp).testTag("pc-tv-mixed"),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).testTag("pc-bar"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FerryButton(onClick = onClickLogged("pc.save") {
                    PcExplorer.save(ctx, api, device, st.entries.filter { it.id in st.selected }.map { loc.child(it) to it }, !now.isPc)
                    st.selected = emptySet()
                }, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                    Text(stringResource(R.string.pc_save_n, st.selected.size), style = MaterialTheme.typography.titleMedium)
                }
                if ((picks == TvOpen.Picks.Video || picks == TvOpen.Picks.Show) && chosen.all(::canShow)) FerryTonalButton(onClick = onClickLogged("pc.tv") {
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
    if (s != null && api != null && device != null) {
        PcProbe.sheetFor = s.name
        val at = sheetLoc ?: loc.child(s)
        FerryOverlay(
            name = "pc_file", title = s.name, body = listOf(subtitle(s), if (!s.isFolder && PcExplorer.shows(s) == FileTypes.Open.Sheet) stringResource(R.string.preview_unknown) else "", sheetNote.orEmpty()).filter { it.isNotEmpty() }.joinToString("\n"),
            buttons = listOfNotNull(
                OverlayButton("pc.tv", stringResource(when { s.isFolder -> R.string.slideshow_on_tv; s.kind == FsKind.VIDEO -> R.string.picker_play; else -> R.string.show_on_tv }),
                    choice = "tv", tag = "pc-sheet-tv") { showOnTv(api, s, at) }.takeIf { s.isFolder || canShow(s) },
                OverlayButton("pc.save", stringResource(R.string.pc_save), choice = "save", tag = "pc-sheet-save") {
                    PcExplorer.save(ctx, api, device, listOf(at to s), !now.isPc)
                    sheet = null
                }.takeIf { !s.isFolder },
                OverlayButton("pc.sheet_cancel", stringResource(R.string.cancel), choice = "cancel") { sheet = null },
            ),
            dismiss = { sheet = null },
            tag = "pc-sheet",
        )
    } else {
        PcProbe.sheetFor = null
    }

    // The preview overlay over the folder (design §3.3 viewer from the PC URL, M236(b)); a shortcut's file alone.
    val shown = remember(media, linked) { linked?.let { listOf(it) } ?: media.map { loc.child(it) to it } }
    if (preview >= 0 && api != null && device != null && shown.isNotEmpty()) {
        val items = remember(shown) {
            shown.mapIndexed { i, (_, e) -> MediaItem(i.toLong(), PcExplorer.shows(e) == FileTypes.Open.Video, e.name, e.size, e.mtimeMs / 1000, null, null) }
        }
        fun item(m: MediaItem) = shown[m.id.toInt().coerceIn(0, shown.size - 1)]
        PreviewOverlay(
            items = items,
            startIndex = preview.coerceIn(0, items.size - 1),
            sel = emptySet(),
            dayLabel = { sec -> SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(sec * 1000)) },
            onToggle = {},
            actionLabel = { ctx.getString(R.string.pc_save) },
            actionTap = "pc.save",
            onAction = { m -> PcExplorer.save(ctx, api, device, listOf(item(m)), !now.isPc) },
            onClose = { preview = -1; linked = null },
            remote = { m -> api.absoluteUrl(api.fsFileUrl(item(m).first)) },
            // RF2: the same key as the TV's (TvExplorerScreen), from the entry itself: MediaItem has whole seconds only.
            resumeKey = { m -> item(m).second.let { e -> ResumeRule.key(e.name, e.size, e.mtimeMs) } },
            onTv = { m -> item(m).let { (at, e) -> showOnTv(api, e, at) } },
            tvLabel = { m -> ctx.getString(if (m.isVideo) R.string.picker_play else R.string.show_on_tv) },
            tvTap = "pc.tv",
        )
    }

    val no = refused
    PcProbe.refused = no?.let { it.second?.reason ?: "failed" }
    if (no != null) {
        val e = no.second
        FerryOverlay(
            name = "shortcut", title = no.first,
            body = if (e == null) stringResource(R.string.look_cant_open) else stringResource(LookRule.shortcut(e.reason, e.drive), e.drive.orEmpty()),
            buttons = listOf(OverlayButton("shortcut.ok", stringResource(R.string.front_ok_button), choice = "ok", tag = "shortcut-ok") { refused = null }),
            dismiss = { refused = null },
            tag = "shortcut",
        )
    }
}

@Composable
private fun GridCell(api: FerryApi?, loc: FsLoc, e: FsEntry, selected: Boolean?, status: String?, click: Modifier, onMore: (() -> Unit)?) {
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
            if (onMore != null) Box(Modifier.align(Alignment.TopEnd)) { RowMore(e.name, onMore) }
        }
        Text(e.title, Modifier.padding(4.dp), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        // A Save to phone of this file: its line (Saving… / Checking… / Saved on the phone as … / Couldn't …).
        if (status != null) Text(status, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** ⋮ on a file's row (design §9): its sheet, also for the files a tap shows. */
@Composable
private fun RowMore(name: String, onClick: () -> Unit) {
    val says = stringResource(R.string.pc_row_more, name)
    TextButton(onClick = onClickLogged("pc.row_more", onClick), modifier = Modifier.size(48.dp).semantics { contentDescription = says }, contentPadding = PaddingValues(0.dp)) {
        Text("⋮", style = MaterialTheme.typography.titleLarge)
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
private fun SearchResults(hits: List<FsHit>, truncated: Boolean, base: FsLoc, onMore: (FsHit) -> Unit, onOpen: (FsHit) -> Unit) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp).testTag("pc-results"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (hits.isEmpty()) item("none") { Text(stringResource(R.string.pc_search_none), Modifier.padding(8.dp), style = MaterialTheme.typography.bodyLarge) }
        items(hits, key = { it.parts.joinToString("/") }) { h ->
            val where = h.parts.dropLast(1).drop(base.parts.size).joinToString(" › ")
            FerryListRow(h.entry().title, Modifier.testTag("pc-hit-" + h.name), subtitle = where.ifEmpty { null }, icon = PcExplorer.icon(h.kind),
                trailing = if (h.entry().let { it.isFolder || it.isShortcut }) null else ({ RowMore(h.name) { onMore(h) } }),
                onClick = onClickLogged(if (h.kind == "folder") "fs_folder" else "pc.file") { onOpen(h) })
        }
        if (truncated) item("more") { Text(stringResource(R.string.pc_search_more), Modifier.padding(8.dp), style = MaterialTheme.typography.bodyMedium) }
    }
}

private fun subtitle(e: FsEntry): String {
    val date = if (e.mtimeMs > 0) SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(e.mtimeMs)) else ""
    return if (e.isFolder || e.isShortcut) date else listOf(Format.size(e.size), date).filter { it.isNotEmpty() }.joinToString(" · ")
}
