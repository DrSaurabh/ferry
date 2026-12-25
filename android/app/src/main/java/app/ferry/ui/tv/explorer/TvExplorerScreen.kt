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
import app.ferry.core.net.FerryApi
import app.ferry.net.ConnectionState
import app.ferry.player.ResumeRule
import app.ferry.ui.common.requestFocusSoon
import app.ferry.ui.common.tvClickable
import app.ferry.ui.nav.Navigator
import app.ferry.ui.nav.Screen
import app.ferry.ui.phone.pc.PcExplorer
import app.ferry.ui.theme.FerryTokens
import app.ferry.ui.tv.PlayItem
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
    /** The tile or place to focus when the screen shows again: `item:<name>` or `root:<id>`. */
    var focusKey: String? = null

    fun reset() {
        loc.value = null
        focusKey = null
    }
}

/** What the instrumented tests read (Ph28a). */
object TvExplorerProbe {
    @Volatile var roots: List<FsRoot>? = null
    @Volatile var loc: FsLoc? = null
    @Volatile var listing: FsListing? = null
    @Volatile var focused: String? = null
    @Volatile var message: String? = null
}

/**
 * The TV explorer (Ph28a, X4, design §4.4, mockup `tv-explorer`, M236(f)): left the PC's quick links and drives
 * (280 dp, the same list as the phone), right the folder as a grid of 4 tiles (B343; photo thumbnails, icons, names
 * on two lines). OK: folder → open; video → the player with the folder's videos as its playlist (B17); photo → the viewer
 * over the folder's photos; PDF / text → the document screen; anything else → a line (H96: one OK = one click).
 * Back = up one folder; on a place's top → the TV home. Read-only: nothing here changes the PC (S3).
 */
@Composable
fun TvExplorerScreen(conn: ConnectionState.Connected, nav: Navigator) {
    val ctx = LocalContext.current
    val api = PcExplorer.api(conn)
    if (api == null) { // a 2.1 PC has no explorer (the home shows no tile for it); never stay on an empty screen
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

    LaunchedEffect(api) {
        roots = try {
            api.fsRoots().roots
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppGraph.log("tv", "explorer roots failed: $e")
            rootsFailed = true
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
        if (paging || l.entries.size >= l.total) return false
        paging = true
        try {
            val p = PcExplorer.list(api, at, sort, l.entries.size)
            if (listing !== l) return false // another folder or order meanwhile
            val all = (l.entries + p.entries).distinctBy { it.name }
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
    LaunchedEffect(loc, sort) {
        listing = null
        listFailed = false
        TvExplorerProbe.loc = loc
        TvExplorerProbe.listing = null
        val l = loc ?: return@LaunchedEffect
        listing = try {
            // The tile to come back to may be on a later page.
            var got = PcExplorer.list(api, l, sort, 0)
            val want = TvExplorer.focusKey?.takeIf { it.startsWith("item:") }?.removePrefix("item:")
            while (want != null && got.entries.size < got.total && got.entries.none { it.name == want }) {
                val p = PcExplorer.list(api, l, sort, got.entries.size)
                val all = (got.entries + p.entries).distinctBy { it.name }
                if (all.size == got.entries.size) break
                got = got.copy(entries = all, total = p.total)
            }
            got
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            listFailed = true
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
        val i = if (focused?.startsWith("item:") == true) entries.indexOfFirst { "item:" + it.name == focused } else -1
        if (i >= entries.size - PAGE_AHEAD && i >= 0) scope.launch { nextPage() }
    }

    // Focus: the remembered tile / place, else the folder's first tile, else the place in the left list.
    LaunchedEffect(roots, loads) {
        val r = roots ?: return@LaunchedEffect
        val want = TvExplorer.focusKey
        val key = when {
            want != null && (want.startsWith("root:") || entries.any { "item:" + it.name == want }) -> want
            loc != null && listing == null -> return@LaunchedEffect // still loading
            entries.isNotEmpty() -> "item:" + entries.first().name
            loc != null -> "root:" + loc!!.root
            r.isNotEmpty() -> "root:" + r.first().id
            else -> return@LaunchedEffect
        }
        val i = entries.indexOfFirst { "item:" + it.name == key }
        if (i >= 0 && grid.layoutInfo.visibleItemsInfo.none { it.index == i }) grid.scrollToItem(i)
        requestFocusSoon(req(key)) { focused == key }
    }

    fun absolute(l: FsLoc) = api.absoluteUrl(api.fsFileUrl(l))

    fun cardOk(kind: String, opened: String? = null, shown: String? = null) {
        val kv = listOfNotNull("kind" to kind, opened?.let { "opened" to it }, shown?.let { "shown" to it })
        AppGraph.event("card.ok", *kv.toTypedArray()) // B20: what one OK on a tile did
    }

    fun openNow(e: FsEntry) {
        val entries = listing?.entries.orEmpty()
        val here = loc ?: return
        val target = here.child(e)
        TvExplorer.focusKey = "item:" + e.name
        message = null
        when (e.kind) {
            FsKind.FOLDER -> {
                TvExplorer.focusKey = null
                TvExplorer.loc.value = target
                cardOk(e.kind, opened = "tv_explorer")
                return
            }
            FsKind.VIDEO -> {
                val videos = entries.filter { it.kind == FsKind.VIDEO }
                val list = videos.map { PlayItem(it.name, absolute(here.child(it)), ResumeRule.key(it.name, it.size, it.mtimeMs)) }
                val i = videos.indexOfFirst { it.name == e.name }.coerceAtLeast(0)
                nav.push(Screen.TvPlayer(e.name, list[i].url, list[i].resumeKey, list, i))
                cardOk(e.kind, opened = "tv_player")
            }
            FsKind.PHOTO -> {
                val photos = entries.filter { it.kind == FsKind.PHOTO }
                    .map { TvPhoto(it.name, absolute(here.child(it)), ResumeRule.key(it.name, it.size, it.mtimeMs), dateMs = it.mtimeMs) }
                val i = photos.indexOfFirst { it.name == e.name }.coerceAtLeast(0)
                nav.push(Screen.TvViewer(photos, i, slideshow = false))
                cardOk(e.kind, opened = "tv_viewer")
            }
            FsKind.PDF, FsKind.TEXT -> {
                nav.push(Screen.TvDoc(e.name, absolute(target), if (e.kind == FsKind.PDF) Screen.TvDoc.PDF else Screen.TvDoc.TEXT))
                cardOk(e.kind, opened = "tv_doc")
            }
            FsKind.BOOK -> { // Ph30 (T21): the reader; the download is checked with the PC's fs/hash (S2)
                nav.push(Screen.TvBook(e.name, absolute(target), fsLoc = target, size = e.size, mtimeMs = e.mtimeMs))
                cardOk(e.kind, opened = "tv_book")
            }
            else -> { // programs and other files are never opened on the TV
                val m = ctx.getString(R.string.tv_doc_kinds)
                message = m
                TvExplorerProbe.message = m
                cardOk(e.kind, shown = "message")
                return
            }
        }
        PcExplorer.opened(target, e.kind)
    }

    var opening by remember { mutableStateOf(false) }

    /** R202: a photo or video opens with the whole folder as its list, so the rest of a big folder is read first. */
    fun open(e: FsEntry) {
        val l = listing
        if ((e.kind != FsKind.PHOTO && e.kind != FsKind.VIDEO) || l == null || l.entries.size >= l.total) return openNow(e)
        if (opening) return // a second OK while the first one still reads
        opening = true
        scope.launch {
            try {
                // R209: a new sort order chosen meanwhile empties or reorders the list; then OK is simply pressed again
                if (loadAll() && listing?.entries?.any { it.name == e.name } == true) openNow(e)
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
                val photos = listing?.entries.orEmpty().filter { it.kind == FsKind.PHOTO }
                if (here == null || photos.isEmpty()) {
                    message = res.getString(R.string.tv_explorer_no_photos)
                    TvExplorerProbe.message = message
                } else {
                    val list = photos.map { TvPhoto(it.name, absolute(here.child(it)), ResumeRule.key(it.name, it.size, it.mtimeMs), dateMs = it.mtimeMs) }
                    nav.push(Screen.TvViewer(list, 0, slideshow = true))
                }
            }
            else -> {}
        }
    }

    BackHandler {
        val l = loc
        if (l == null || l.parts.isEmpty()) {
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
            Text(conn.name, style = MaterialTheme.typography.headlineMedium)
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
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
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
                        message = null
                        TvExplorer.loc.value = FsLoc(root.id)
                    }
                }
            }
            // B395 (Ph34): the hint line has its own place under the grid (it was drawn over the last row's names).
            Column(Modifier.weight(1f).fillMaxHeight()) {
                val note = when {
                    rootsFailed || listFailed -> stringResource(R.string.tv_explorer_failed)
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
                            itemsIndexed(entries, key = { _, e -> "item:" + e.name }) { _, e ->
                                val key = "item:" + e.name
                                Tile(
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
                maxLines = 1,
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
    root.id == "pictures" -> R.drawable.ic_photo
    root.id == "videos" -> R.drawable.ic_movie
    root.id == "documents" -> R.drawable.ic_description
    else -> R.drawable.ic_folder
}

/** A folder / file tile: the photo's thumbnail (EXIF, `fs/thumb`) or the kind's icon, the name over a scrim. */
@Composable
private fun Tile(api: FerryApi, here: FsLoc, e: FsEntry, modifier: Modifier, onFocus: (Boolean) -> Unit, onClick: () -> Unit) {
    val shape = FerryTokens.shapeM
    var thumbFailed by remember(e.name) { mutableStateOf(false) }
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
                e.name,
                style = MaterialTheme.typography.titleSmall, // B343: 22 sp on two lines (TV floor 20 sp), not 26 sp on one
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 4.dp, vertical = 10.dp), // B395: "Documents" on one line
            )
        }
    }
}
