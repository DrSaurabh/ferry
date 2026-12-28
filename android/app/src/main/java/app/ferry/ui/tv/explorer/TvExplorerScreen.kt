package app.ferry.ui.tv.explorer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.fs.FsEntry
import app.ferry.core.fs.FsKind
import app.ferry.core.fs.FsListing
import app.ferry.core.fs.FsLoc
import app.ferry.core.fs.FsRoot
import app.ferry.core.fs.FsSort
import app.ferry.core.fs.child
import app.ferry.core.files.FileTypes
import app.ferry.core.net.FerryApi
import app.ferry.core.net.FerryException
import app.ferry.player.ResumeRule
import app.ferry.ui.common.FerryButton
import app.ferry.ui.common.FerryTonalButton
import app.ferry.ui.common.LogError
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.common.requestFocusSoon
import app.ferry.ui.common.tvFocusRing
import app.ferry.ui.common.tvClickable
import app.ferry.ui.nav.Navigator
import app.ferry.ui.nav.Screen
import app.ferry.ui.overlay.FerryOverlay
import app.ferry.ui.overlay.OverlayButton
import app.ferry.ui.phone.pc.LookRule
import app.ferry.ui.phone.pc.PcExplorer
import app.ferry.ui.theme.FerryTokens
import app.ferry.ui.tv.PlayItem
import app.ferry.ui.tv.TvLook
import app.ferry.ui.tv.TvMenu
import app.ferry.ui.tv.TvMenuItem
import app.ferry.ui.tv.TvMenuKind
import app.ferry.ui.tv.TvPhoto
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Where the TV explorer is (Ph28a, X4): kept outside the screen so a video / photo / document opened from a folder
 * comes back to the same folder and tile. [reset] when it is opened from the TV home.
 */
object TvExplorer {
    val loc = mutableStateOf<FsLoc?>(null)
    /** The tile or place to focus when the screen shows again: `item:<FsEntry.id>` or `root:<id>`. */
    var focusKey: String? = null

    /** 2.3 Ph54 (design §6): a shortcut at [from] ([key] = its tile) led to the folder [to]: Back from there is [from] again. */
    class Jump(val from: FsLoc, val key: String, val to: FsLoc)
    val jumps = mutableListOf<Jump>()

    fun reset() {
        loc.value = null
        focusKey = null
        jumps.clear()
    }
}

/** What the instrumented tests read (Ph28a). */
object TvExplorerProbe {
    @Volatile var roots: List<FsRoot>? = null
    @Volatile var loc: FsLoc? = null
    @Volatile var listing: FsListing? = null
    @Volatile var focused: String? = null
    @Volatile var message: String? = null
    /** 2.3 Ph54: the note under the title, why a shortcut wasn't followed, the focus of "doesn't answer". */
    @Volatile var note: String? = null
    @Volatile var refused: String? = null
    @Volatile var gone = false
}

/** 2.3 Ph54 (design §4.2): whose files the explorer shows. [api] null = it is being looked for, or [gone]. */
class TvLooked(val name: String, val api: FerryApi?, val isPc: Boolean, val gone: Boolean = false)

/**
 * The TV explorer (Ph28a, X4, design §4.4, mockup `tv-explorer`, M236(f)): left the PC's quick links and drives
 * (280 dp, the same list as the phone), right the folder as a grid of 4 tiles (B343; photo thumbnails, icons, names
 * on two lines). OK: folder → open; video → the player with the folder's videos as its playlist (B17); photo → the viewer
 * over the folder's photos; PDF / text → the document screen; anything else → a line (H96: one OK = one click).
 * Back = up one folder; on a place's top → the TV home. Read-only: nothing here changes the PC (S3).
 * 2.3 Ph54 (design §4.2, §6): any device that shows its files; the ending of a name decides what OK does ([FileTypes]); shortcuts.
 */
@Composable
fun TvExplorerScreen(look: TvLooked, nav: Navigator) {
    val ctx = LocalContext.current
    val api = look.api
    if (api == null && look.isPc) { // a 2.1 PC has no explorer (the home shows no tile for it); never stay on an empty screen
        LaunchedEffect(Unit) { nav.pop() }
        return
    }
    val loc by TvExplorer.loc
    var sort by remember { mutableStateOf(PcExplorer.sort) }
    var roots by remember { mutableStateOf<List<FsRoot>?>(null) }
    var rootsFailed by remember { mutableStateOf(false) }
    var listing by remember { mutableStateOf<FsListing?>(null) }
    var listFailed by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val requesters = remember { mutableMapOf<String, FocusRequester>() }
    fun req(key: String) = requesters.getOrPut(key) { FocusRequester() }
    var focused by remember { mutableStateOf<String?>(null) }

    /** The other device stopped answering: that is said instead of the folder. */
    fun failed(a: FerryApi, e: Exception) { if (!look.isPc) TvLook.failed(a, e) }

    var rootsNote by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(api) {
        rootsFailed = false
        roots = if (api == null) null else try {
            api.fsRoots().also { rootsNote = it.note }.roots
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppGraph.log("tv", "explorer roots failed: $e")
            rootsFailed = true
            failed(api, e)
            null
        }
        TvExplorerProbe.roots = roots
    }
    val scope = rememberCoroutineScope()
    val grid = rememberLazyGridState()
    var loads by remember { mutableStateOf(0) } // a folder was read (not: one more page of it): place the focus
    var paging by remember { mutableStateOf(false) }

    /** B7 (CO202): the next 500 entries of the folder on show (the PC lists that many at a time); false = no more. */
    suspend fun nextPage(): Boolean {
        val l = listing ?: return false
        val at = loc ?: return false
        val a = api ?: return false
        if (paging || l.entries.size >= l.total) return false
        paging = true
        try {
            val p = PcExplorer.list(a, at, sort, l.entries.size)
            if (listing !== l) return false // another folder or order meanwhile
            val all = (l.entries + p.entries).distinctBy { it.id }
            listing = l.copy(entries = all, total = if (all.size == l.entries.size) all.size else p.total)
            TvExplorerProbe.listing = listing
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return false // logged by `list`; asked again with the next move of the focus
        } finally {
            paging = false
        }
    }
    LaunchedEffect(if (look.isPc) Unit else api, loc, sort) { // the PC in use may get a new address: the folder stays as it is
        listing = null
        listFailed = false
        TvExplorerProbe.loc = loc
        TvExplorerProbe.listing = null
        val l = loc ?: return@LaunchedEffect
        if (api == null) return@LaunchedEffect
        listing = try {
            // The tile to come back to may be on a later page.
            var got = PcExplorer.list(api, l, sort, 0)
            val want = TvExplorer.focusKey?.takeIf { it.startsWith("item:") }?.removePrefix("item:")
            while (want != null && got.entries.size < got.total && got.entries.none { it.id == want }) {
                val p = PcExplorer.list(api, l, sort, got.entries.size)
                val all = (got.entries + p.entries).distinctBy { it.id }
                if (all.size == got.entries.size) break
                got = got.copy(entries = all, total = p.total)
            }
            got
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            listFailed = true
            failed(api, e)
            null
        }
        TvExplorerProbe.listing = listing
        loads++
    }
    /** Every further page of the folder on show; false = another folder was opened meanwhile. */
    suspend fun loadAll(): Boolean {
        val here = loc
        while (true) if (paging) kotlinx.coroutines.delay(50) else if (!nextPage()) break
        return loc == here
    }
    val entries = listing?.entries.orEmpty()
    // The focus comes near the end of what is loaded → the next page.
    LaunchedEffect(focused, entries.size) {
        val i = if (focused?.startsWith("item:") == true) entries.indexOfFirst { "item:" + it.id == focused } else -1
        if (i >= entries.size - PAGE_AHEAD && i >= 0) scope.launch { nextPage() }
    }

    // Focus: the remembered tile / place, else the folder's first tile, else the place in the left list.
    LaunchedEffect(roots, loads) {
        val r = roots ?: return@LaunchedEffect
        val want = TvExplorer.focusKey
        val key = when {
            want != null && (want.startsWith("root:") || entries.any { "item:" + it.id == want }) -> want
            loc != null && listing == null -> return@LaunchedEffect // still loading
            entries.isNotEmpty() -> "item:" + entries.first().id
            loc != null -> "root:" + loc!!.root
            r.isNotEmpty() -> "root:" + r.first().id
            else -> return@LaunchedEffect
        }
        val i = entries.indexOfFirst { "item:" + it.id == key }
        if (i >= 0 && grid.layoutInfo.visibleItemsInfo.none { it.index == i }) grid.scrollToItem(i)
        requestFocusSoon(req(key)) { focused == key }
    }

    fun cardOk(kind: String, opened: String? = null, shown: String? = null) {
        val kv = listOfNotNull("kind" to kind, opened?.let { "opened" to it }, shown?.let { "shown" to it })
        AppGraph.event("card.ok", *kv.toTypedArray()) // B20: what one OK on a tile did
    }

    fun opens(e: FsEntry, o: FileTypes.Open) = !e.isFolder && !e.isShortcut && PcExplorer.shows(e) == o

    fun photo(a: FerryApi, dir: FsLoc, e: FsEntry) =
        TvPhoto(e.name, a.absoluteUrl(a.fsFileUrl(dir.child(e))), ResumeRule.key(e.name, e.size, e.mtimeMs), dateMs = e.mtimeMs)

    /** 2.3 (design §9): the ending decides, on every device the same; [entries] = what ← and → go through. */
    fun openFile(a: FerryApi, dir: FsLoc, e: FsEntry, entries: List<FsEntry>) {
        val target = dir.child(e)
        val url = a.absoluteUrl(a.fsFileUrl(target))
        val kind = FileTypes.kind(e.name)
        when (val open = PcExplorer.shows(e)) {
            FileTypes.Open.Video -> {
                val videos = entries.filter { opens(it, open) }
                val list = videos.map { PlayItem(it.name, a.absoluteUrl(a.fsFileUrl(dir.child(it))), ResumeRule.key(it.name, it.size, it.mtimeMs)) }
                val i = videos.indexOfFirst { it.id == e.id }.coerceAtLeast(0)
                nav.push(Screen.TvPlayer(e.name, list[i].url, list[i].resumeKey, list, i))
                cardOk(kind, opened = "tv_player")
            }
            FileTypes.Open.Photo -> {
                val photos = entries.filter { opens(it, open) }
                nav.push(Screen.TvViewer(photos.map { photo(a, dir, it) }, photos.indexOfFirst { it.id == e.id }.coerceAtLeast(0), slideshow = false))
                cardOk(kind, opened = "tv_viewer")
            }
            FileTypes.Open.Pdf, FileTypes.Open.Text -> {
                nav.push(Screen.TvDoc(e.name, url, if (open == FileTypes.Open.Pdf) Screen.TvDoc.PDF else Screen.TvDoc.TEXT))
                cardOk(kind, opened = "tv_doc")
            }
            FileTypes.Open.Book -> { // Ph30 (T21): the reader; the download is checked with the device's fs/hash (S2)
                nav.push(Screen.TvBook(e.name, url, fsLoc = target, size = e.size, mtimeMs = e.mtimeMs))
                cardOk(kind, opened = "tv_book")
            }
            FileTypes.Open.Music, FileTypes.Open.Web, FileTypes.Open.Sheet -> { // music and web pages are the phone's (design §9); programs and other files are never opened on the TV
                val m = ctx.getString(R.string.tv_doc_kinds)
                message = m
                TvExplorerProbe.message = m
                cardOk(kind, shown = "message")
                return
            }
        }
        PcExplorer.opened(target, kind)
    }

    var opening by remember { mutableStateOf(false) }
    var refused by remember { mutableStateOf<Pair<String, FerryException.Shortcut?>?>(null) }

    /** 2.3 (design §6): where the shortcut leads is asked now, and opened by the normal calls, so every rule is checked again. */
    fun follow(a: FerryApi, here: FsLoc, e: FsEntry) {
        if (opening) return
        opening = true
        scope.launch {
            try {
                val to = PcExplorer.follow(a, here.child(e))
                if (loc != here) return@launch // another folder was opened meanwhile
                if (to.kind == FsKind.FOLDER) {
                    TvExplorer.jumps += TvExplorer.Jump(here, "item:" + e.id, to.loc)
                    TvExplorer.focusKey = null
                    TvExplorer.loc.value = to.loc
                    cardOk(FsKind.SHORTCUT, opened = "tv_explorer")
                    return@launch
                }
                val f = PcExplorer.entry(a, to.loc)
                val dir = to.loc.parent()
                if (f == null || dir == null) throw FerryException.Shortcut("missing", null)
                if (loc == here) openFile(a, dir, f, listOf(f))
            } catch (x: CancellationException) {
                throw x
            } catch (x: Exception) {
                refused = e.title to (x as? FerryException.Shortcut)
                cardOk(FsKind.SHORTCUT, shown = "message")
                failed(a, x)
            } finally {
                opening = false
            }
        }
    }

    /** R202: a photo or video opens with the whole folder as its list, so the rest of a big folder is read first. */
    fun open(e: FsEntry) {
        val l = listing ?: return
        val a = api ?: return
        val here = loc ?: return
        if (opening) return // a second OK while the first one still reads
        TvExplorer.focusKey = "item:" + e.id
        message = null
        if (e.isFolder) {
            TvExplorer.focusKey = null
            TvExplorer.loc.value = here.child(e)
            return cardOk(e.kind, opened = "tv_explorer")
        }
        if (e.isShortcut) return follow(a, here, e)
        val many = opens(e, FileTypes.Open.Photo) || opens(e, FileTypes.Open.Video)
        if (!many || l.entries.size >= l.total) return openFile(a, here, e, l.entries)
        opening = true
        scope.launch {
            try {
                // R209: a new sort order chosen meanwhile empties or reorders the list; then OK is simply pressed again
                val all = if (loadAll()) listing?.entries.orEmpty() else emptyList()
                if (all.any { it.id == e.id }) openFile(a, here, e, all)
            } finally {
                opening = false
            }
        }
    }

    // state v2: screen "explorer" (design §4.4); state v3 (Ph29a): `path` "C: › Videos" for the phone's status line
    val statePath = listing?.path?.takeIf { it.isNotEmpty() }?.joinToString(" › ")
    app.ferry.ui.tv.TvStates.Publish("explorer", EXPLORER_STATE.copy(path = statePath))
    // Menu (☰, design §4.4): Sort Name ↔ Date (stays open showing the new value), Slideshow this folder.
    val res = ctx.resources
    TvMenu.Items(
        "tv_explorer", TvMenuKind.EXPLORER,
        label = { item ->
            if (item == TvMenuItem.SORT) {
                res.getString(R.string.tv_menu_sort_value, res.getString(if (sort == FsSort.Date) R.string.tv_sort_date else R.string.tv_sort_name))
            } else {
                null
            }
        },
    ) { item ->
        when (item) {
            TvMenuItem.SORT -> {
                sort = if (sort == FsSort.Name) FsSort.Date else FsSort.Name
                PcExplorer.sort = sort
                AppGraph.log("tv", "explorer sort ${sort.query}")
            }
            TvMenuItem.SLIDESHOW -> scope.launch {
                val here = loc
                if (!loadAll()) return@launch // the whole folder, not only the pages seen so far
                val photos = listing?.entries.orEmpty().filter { opens(it, FileTypes.Open.Photo) }
                if (here == null || api == null || photos.isEmpty()) {
                    message = res.getString(R.string.tv_explorer_no_photos)
                    TvExplorerProbe.message = message
                } else {
                    nav.push(Screen.TvViewer(photos.map { photo(api, here, it) }, 0, slideshow = true))
                }
            }
            else -> {}
        }
    }

    BackHandler {
        val l = loc
        val j = TvExplorer.jumps.lastOrNull()?.takeIf { it.to == l }
        if (j != null && !look.gone) { // back to the folder of the shortcut, not to the one above its target
            TvExplorer.jumps.removeAt(TvExplorer.jumps.lastIndex)
            TvExplorer.focusKey = j.key
            TvExplorer.loc.value = j.from
        } else if (l == null || l.parts.isEmpty() || look.gone) {
            nav.pop()
        } else {
            TvExplorer.focusKey = "item:" + l.parts.last()
            TvExplorer.loc.value = l.parent()
        }
    }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 27.dp).testTag("tv-explorer"),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Text(look.name, style = MaterialTheme.typography.headlineMedium)
            val crumbs = listing?.path.orEmpty()
            if (crumbs.isNotEmpty()) {
                Text(
                    crumbs.joinToString(" › "),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.background(MaterialTheme.colorScheme.surfaceVariant, FerryTokens.shapeXl)
                        .padding(horizontal = 18.dp, vertical = 8.dp).testTag("tv-explorer-path"),
                )
            }
        }
        // 2.3 (design §3.4): what the other device can't show, and why
        val lookNote = if (look.isPc || look.gone) null
            else LookRule.note(if (loc == null) rootsNote else listing?.note, loc?.root)?.let { stringResource(it) }
        androidx.compose.runtime.SideEffect { TvExplorerProbe.note = lookNote; TvExplorerProbe.gone = look.gone }
        if (lookNote != null) Text(
            lookNote, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("tv-explorer-look-note"),
        )
        if (look.gone) Gone(look.name) { nav.pop() } else Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            LazyColumn(
                Modifier.width(280.dp).fillMaxHeight().testTag("tv-explorer-places"),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(4.dp),
            ) {
                val r = roots.orEmpty()
                items(r.filter { !it.isDrive } + r.filter { it.isDrive }, key = { "root:" + it.id }) { root ->
                    val key = "root:" + root.id
                    PlaceRow(
                        root, selected = loc?.root == root.id,
                        modifier = Modifier.focusRequester(req(key)),
                        onFocus = { if (it) { focused = key; TvExplorerProbe.focused = key } },
                    ) {
                        TvExplorer.focusKey = null
                        TvExplorer.jumps.clear()
                        message = null
                        TvExplorer.loc.value = FsLoc(root.id)
                    }
                }
            }
            // B395 (Ph34): the hint line has its own place under the grid (it was drawn over the last row's names).
            Column(Modifier.weight(1f).fillMaxHeight()) {
                val note = when {
                    rootsFailed || listFailed -> stringResource(if (look.isPc) R.string.tv_explorer_failed else R.string.look_cant_open)
                    roots == null || (loc != null && listing == null) -> stringResource(R.string.tv_explorer_loading)
                    loc == null -> stringResource(R.string.tv_explorer_choose)
                    entries.isEmpty() -> stringResource(R.string.tv_explorer_empty)
                    else -> null
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (note != null) {
                        Text(note, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(12.dp).testTag("tv-explorer-note"))
                    } else {
                        val here = loc!!
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(COLUMNS),
                            state = grid,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                            contentPadding = PaddingValues(8.dp),
                            modifier = Modifier.fillMaxSize().testTag("tv-explorer-grid"),
                        ) {
                            itemsIndexed(entries, key = { _, e -> "item:" + e.id }) { _, e ->
                                val key = "item:" + e.id
                                if (api != null) Tile(
                                    api, here, e,
                                    modifier = Modifier.focusRequester(req(key)),
                                    onFocus = { if (it) { focused = key; TvExplorerProbe.focused = key } },
                                ) { open(e) }
                            }
                        }
                    }
                    message?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.align(Alignment.BottomCenter)
                                .background(FerryTokens.scrimStrong, FerryTokens.shapeS).padding(16.dp).testTag("tv-explorer-message"),
                        )
                    }
                }
                if (note == null) { // mockup `tv-explorer`: what the remote's keys do here
                    Text(
                        stringResource(R.string.tv_explorer_hint),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.padding(start = 8.dp, top = 8.dp).testTag("tv-explorer-hint"),
                    )
                }
            }
        }
    }

    var closed by remember { mutableStateOf(0) }
    LaunchedEffect(closed) { TvExplorer.focusKey?.takeIf { closed > 0 }?.let { k -> requestFocusSoon(req(k)) { focused == k } } }
    androidx.compose.runtime.SideEffect { TvExplorerProbe.refused = refused?.let { it.second?.reason ?: "failed" } }
    refused?.let { no ->
        val e = no.second
        fun close() {
            refused = null
            closed++
        }
        FerryOverlay(
            name = "shortcut", title = no.first,
            body = if (e == null) stringResource(R.string.look_cant_open) else stringResource(LookRule.shortcut(e.reason, e.drive), e.drive.orEmpty()),
            buttons = listOf(OverlayButton("shortcut.ok", stringResource(R.string.front_ok_button), choice = "ok") { close() }),
            dismiss = ::close,
        )
    }
}

/** 2.3 (design §4.2): "Mia's phone doesn't answer. …" with **Look again** (has the focus) and **Back**. */
@Composable
private fun Gone(name: String, onBack: () -> Unit) {
    val words = stringResource(R.string.look_gone, name)
    LogError(words)
    val first = remember { FocusRequester() }
    var has by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { requestFocusSoon(first) { has } }
    val shape = FerryTokens.shapeXl
    Column(Modifier.testTag("tv-explorer-gone"), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Text(words, style = MaterialTheme.typography.titleLarge)
        FerryButton(
            onClick = onClickLogged("tv_explorer.look_again") { TvLook.look() },
            modifier = Modifier.tvFocusRing(shape) { has = it; TvExplorerProbe.focused = if (it) "look_again" else null }.focusRequester(first),
        ) { Text(stringResource(R.string.look_again)) }
        FerryTonalButton(
            onClick = onClickLogged("tv_explorer.back") { onBack() },
            modifier = Modifier.tvFocusRing(shape) { if (it) TvExplorerProbe.focused = "back" },
        ) { Text(stringResource(R.string.tv_look_back)) }
    }
}

/** B343: 4 tiles a row as the mockup (design §4.4 said 5: names were cut to 3 letters on a 1080p TV). */
private const val COLUMNS = 4

/** B7 (CO202): the next page is asked when the focus is this close to the last loaded tile (6 rows). */
private const val PAGE_AHEAD = 24

private val EXPLORER_STATE = app.ferry.core.model.TvStateV2(screen = app.ferry.core.model.TvStateV2.SCREEN_EXPLORER)

/** One quick link or drive in the left list (focus ring and scale from [tvClickable]). */
@Composable
private fun PlaceRow(root: FsRoot, selected: Boolean, modifier: Modifier, onFocus: (Boolean) -> Unit, onClick: () -> Unit) {
    val shape = FerryTokens.shapeM
    Surface(
        color = if (selected) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface.copy(alpha = 0f),
        shape = shape,
        modifier = modifier.fillMaxWidth().tvClickable(id = "tv_explorer.place", shape, onFocus, onClick), // tap-id: tv_explorer.place
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(
                painterResource(placeIcon(root)), contentDescription = null,
                colorFilter = ColorFilter.tint(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant),
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.width(16.dp))
            Text(
                root.label,
                style = MaterialTheme.typography.titleLarge,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 2, // "Photos and videos" of a phone
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun placeIcon(root: FsRoot): Int = when {
    root.isDrive -> R.drawable.ic_sd_card
    root.id == "inbox" || root.id == "outbox" -> R.drawable.ic_send
    root.id == "desktop" -> R.drawable.ic_desktop_windows
    root.id == "downloads" -> R.drawable.ic_download
    root.id == "pictures" || root.id == "photos" -> R.drawable.ic_photo
    root.id == "received" -> R.drawable.ic_download
    root.id == "videos" -> R.drawable.ic_movie
    root.id == "documents" -> R.drawable.ic_description
    else -> R.drawable.ic_folder
}

/** A folder / file tile: the photo's thumbnail (EXIF, `fs/thumb`) or the kind's icon, the name over a scrim. */
@Composable
private fun Tile(api: FerryApi, here: FsLoc, e: FsEntry, modifier: Modifier, onFocus: (Boolean) -> Unit, onClick: () -> Unit) {
    val shape = FerryTokens.shapeM
    var thumbFailed by remember(e.id) { mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = shape,
        modifier = modifier.aspectRatio(1f).tvClickable(id = "tv_explorer.item", shape, onFocus, onClick), // tap-id: tv_explorer.item
    ) {
        Box(Modifier.fillMaxSize()) {
            if (e.thumb && !thumbFailed) {
                AsyncImage(
                    model = api.absoluteUrl(api.fsThumbUrl(here.child(e))),
                    contentDescription = e.name,
                    imageLoader = app.ferry.ui.tv.TvThumbnails.loader(LocalContext.current),
                    contentScale = ContentScale.Crop,
                    onError = { thumbFailed = true }, // a 404 on a `thumb:true` entry is normal (B269): the icon
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Image(
                    painterResource(PcExplorer.icon(e.kind)), contentDescription = null,
                    colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.primary),
                    modifier = Modifier.padding(top = 14.dp).size(40.dp).align(Alignment.TopCenter),
                )
            }
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().fillMaxHeight(0.5f).background(FerryTokens.scrimTile))
            Text(
                e.title, // a shortcut without its ending
                style = MaterialTheme.typography.titleSmall, // B343: 22 sp on two lines (TV floor 20 sp), not 26 sp on one
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 4.dp, vertical = 10.dp), // B395: "Documents" on one line
            )
        }
    }
}
