package app.ferry.ui.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.model.OutFile
import app.ferry.net.ConnectionState
import app.ferry.player.ResumeRule
import app.ferry.ui.common.Format
import app.ferry.ui.common.UpdateBanner
import app.ferry.ui.common.rememberInstallFlow
import app.ferry.ui.common.tvClickable
import app.ferry.ui.nav.Navigator
import app.ferry.ui.nav.Screen
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import app.ferry.ui.theme.FerryTokens

/** What OK on a card does. */
enum class CardKind { Continue, Browse, Video, Slideshow, Photo, Doc, Apk, Other, Received }

/** One card of a TV home row; [key] keeps the list diff stable across the 5 s refresh (outbox id). */
class TvCardData(val key: Any, val kind: CardKind, val title: String, val sub: String, val file: OutFile?)

class TvRowData(val key: String, val title: String, val note: String?, val cards: List<TvCardData>, /** Below the cards. */ val hint: String? = null)

/**
 * TV home (design §5.1, plan §4.9) [T1] [T4]: update banner (focusable), idle line + this TV's name [A10], then the
 * outbox rows Videos (`video_playable`) / Photos (Slideshow card + thumbnails) / Apps / Other files (incl. `video`)
 * [A12], or the empty state; refreshed every 5 s while visible. Every card is a [tvClickable] (one focus stop, one
 * click per OK [PA14]). **Focus memory** [A13]: the focused card is kept in [TvViewModel.focus]; when Home is shown
 * again (back from the Player) the card is scrolled into view and gets focus back; on the first visit the first
 * card of the first non-empty row has it; if the outbox changed under it, the position is clamped ([TvFocusLogic]).
 */
@Composable
fun TvHomeScreen(vm: TvViewModel, conn: ConnectionState.Connected, nav: Navigator) {
    val ctx = LocalContext.current
    val outbox by vm.outbox.collectAsState()
    val update by vm.update.collectAsState()
    val installing by vm.installing.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(conn) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                vm.refreshOutbox(conn)
                delay(5_000)
            }
        }
    }
    // 2.3 Ph54 (design §4.2): the PC row of 2.2 is **Look inside**: a card for every device that shows its files, the PC in use first.
    val look = tvLookCards(conn, ctx.resources)
    val outboxRows = remember(outbox) { buildRows(outbox?.files.orEmpty(), ctx) }
    // Ph28b (B319, design §5.1): the Continue row first — videos with a saved position, newest first; hidden when
    // empty. Read each time Home is shown (back from the player); the PC row stays as in Ph28a.
    val resumes = remember { AppGraph.resume.continueList() }
    // Ph30 (design §5.5): books with a reading position join the row (keys "book:<sha256>"), merged by save time.
    val books = remember { AppGraph.books.continueList() }
    val continueRow = remember(resumes, books) {
        val cards = resumes.map { (key, item, e) ->
            val at = if (e.durMs > 0) ctx.getString(R.string.tv_continue_at, ResumeRule.clock(e.posMs), ResumeRule.clock(e.durMs)) else ResumeRule.clock(e.posMs)
            e.savedAtMs to TvCardData(key, CardKind.Continue, item.name, at, null)
        } + books.map { (key, item, p) ->
            p.savedAtMs to TvCardData(BOOK_KEY + key, CardKind.Continue, item.name, ctx.getString(R.string.tv_continue_book, p.percent), null)
        }
        if (cards.isEmpty()) emptyList()
        else listOf(TvRowData("continue", ctx.getString(R.string.tv_row_continue), null,
            cards.sortedByDescending { it.first }.take(ResumeRule.CONTINUE_MAX).map { it.second }))
    }
    // Ph32 (M2, design §5.1), 2.3 Ph53: From other devices — files that came to this TV, newest first; read again after each one.
    val kept by TvCopy.kept.collectAsState()
    val received = remember(kept) { TvReceived.entries(ctx) }
    val phonesRow = remember(received) {
        if (received.isEmpty()) emptyList()
        else listOf(TvRowData("phones", ctx.getString(R.string.tv_row_from_phones), null,
            received.map { TvCardData("r:" + it.file.name, CardKind.Received, it.file.name, Format.size(it.size), null) }, ctx.getString(R.string.tv_send_hint)))
    }
    val rows = remember(outboxRows, look, continueRow, phonesRow) {
        // Continue · Look inside · From other devices · Apps … (design §5.1): From other devices goes before the outbox's Apps row.
        val pcRows = if (look.isEmpty()) outboxRows
        else listOf(TvRowData("pc", ctx.getString(R.string.look_inside_title), null, look.map { TvCardData(it.key, CardKind.Browse, it.title, it.sub, null) })) + outboxRows
        val at = pcRows.indexOfFirst { it.key == "apps" }.let { if (it < 0) pcRows.size else it }
        continueRow + pcRows.take(at) + phonesRow + pcRows.drop(at)
    }
    // The Photos row's files in row order, for the viewer and the slideshow (T3).
    val photos = remember(outbox, conn) {
        outbox?.files.orEmpty().filter { it.kind == "image" }
            .map { TvPhoto(it.name, conn.api.absoluteUrl(it.url), ResumeRule.key(it.name, it.size, it.mtime), dateMs = it.mtime) }
    }
    val counts = rows.map { it.key to it.cards.size }
    val rowsNow = androidx.compose.runtime.rememberUpdatedState(rows)

    /** The remembered card, wherever it stands in its row by now; else its old place. */
    fun target(): RowFocus? = TvFocusLogic.target(vm.focus, rowsNow.value.map { it.key to it.cards.size })?.let { t ->
        val i = rowsNow.value.first { it.key == t.row }.cards.indexOfFirst { it.key == vm.focusKey }
        if (i >= 0) RowFocus(t.row, i) else t
    }
    val empty = outbox != null && outboxRows.isEmpty() && phonesRow.isEmpty()

    // LazyColumn items: [empty state], then one item per row.
    val firstRowItem = if (empty) 1 else 0
    val column = rememberLazyListState()
    val rowStates = remember { mutableMapOf<String, LazyListState>() }
    val requesters = remember { mutableMapOf<RowFocus, FocusRequester>() }
    var placed by remember { mutableStateOf(false) }

    LaunchedEffect(counts) {
        if (placed && TvFocusLogic.exists(vm.focus, counts)) return@LaunchedEffect
        val t = target() ?: return@LaunchedEffect
        val rowIndex = rows.indexOfFirst { it.key == t.row }
        column.scrollToItem(firstRowItem + rowIndex)
        withFrameNanos {}
        rowStates[t.row]?.scrollToItem(t.index)
        withFrameNanos {}
        // A card that was just scrolled in may need one more frame before its requester is attached (plan §6 Ph8b risks).
        for (attempt in 1..5) {
            val ok = runCatching { requesters.getValue(t).requestFocus() }.isSuccess
            if (ok) break
            withFrameNanos {}
        }
        placed = true
        app.ferry.ui.overlay.OverlayHost.releaseFocusMemory() // B252: Home placed its own focus
        AppGraph.log("tv", "focus placed on ${t.row}/${t.index}")
    }

    // 2.2 (M215 (2)): an overlay over Home (download, "allow installs") closed: the focus goes back to the
    // remembered card, as after the player.
    val firstRowItemNow = androidx.compose.runtime.rememberUpdatedState(firstRowItem)
    LaunchedEffect(vm) {
        val startTick = app.ferry.ui.overlay.OverlayHost.closedTick
        androidx.compose.runtime.snapshotFlow { app.ferry.ui.overlay.OverlayHost.closedTick }
            .collect { tick ->
                // The first value is the old count (Home just came back, e.g. after the player's Resume?): the
                // placement above handles that; the memory follows the user again.
                if (tick == startTick) { app.ferry.ui.overlay.OverlayHost.releaseFocusMemory(); return@collect }
                val t = target()
                if (!placed || t == null) {
                    AppGraph.log("tv", "overlay closed: focus not placed (placed=$placed target=$t)")
                    app.ferry.ui.overlay.OverlayHost.releaseFocusMemory()
                    return@collect
                }
                var ok = false
                var err: String? = null
                for (attempt in 1..10) {
                    withFrameNanos {}
                    // The next overlay opened meanwhile (download → "allow installs"): it keeps the focus; the
                    // memory stays held and this runs again when that one closes (B252).
                    if (app.ferry.ui.overlay.OverlayHost.anyOpen) break
                    if (attempt == 2) {
                        // B252: while the overlays swapped, Compose's default focus visited the first card and the
                        // list scrolled to it, so the remembered card may be scrolled out (requester detached):
                        // scroll it back in, as the placement above does after the player.
                        val ri = rowsNow.value.indexOfFirst { it.key == t.row }
                        if (ri >= 0) runCatching { column.scrollToItem(firstRowItemNow.value + ri) }
                        withFrameNanos {}
                        runCatching { rowStates[t.row]?.scrollToItem(t.index) }
                        withFrameNanos {}
                    }
                    val r = runCatching { requesters.getValue(t).requestFocus() }
                    ok = r.isSuccess
                    err = r.exceptionOrNull()?.javaClass?.simpleName
                    if (ok) break
                }
                app.ferry.ui.overlay.OverlayHost.releaseFocusMemory()
                AppGraph.log("tv", "focus back on ${t.row}/${t.index} after an overlay (ok=$ok${if (ok) "" else " last=$err"})")
            }
    }

    // The installer has returned (the activity resumes after a pause during which it was open): empty files/apk.
    val installer = rememberInstallFlow()
    var openedAtPause by remember { mutableIntStateOf(0) }
    var cleaned by remember { mutableIntStateOf(installer.installerOpened) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { openedAtPause = installer.installerOpened }
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (openedAtPause > cleaned) {
                cleaned = openedAtPause
                withContext(Dispatchers.IO) { emptyApkFolder() }
            }
        }
    }

    val scope = androidx.compose.runtime.rememberCoroutineScope()
    fun onCard(row: String, i: Int, c: TvCardData) {
        vm.clicks.incrementAndGet()
        AppGraph.log("tv", "OK on $row/$i ${c.title}")
        if (c.kind == CardKind.Received) { // Ph32 (M2): logs its own card.ok (what it opened)
            received.firstOrNull { "r:" + it.file.name == c.key }?.let { TvReceived.open(ctx, scope, it, nav, installer) }
            return
        }
        val f = c.file
        AppGraph.event("card.ok", *cardOk(c.kind, f, c.title.takeIf { (c.key as? String)?.startsWith(BOOK_KEY) == true })) // B20 (Ph28a): what this OK shows
        when (c.kind) {
            CardKind.Continue -> if ((c.key as? String)?.startsWith(BOOK_KEY) == true) {
                books.firstOrNull { BOOK_KEY + it.first == c.key }?.let { (key, item, _) -> // the cached copy, else the PC's file (same hash)
                    val url = conn.api.absoluteUrl(item.path)
                    // 2.3 Ph56: PDF and text continue, too; their place belongs to the file's hash, so another file starts at the front.
                    nav.push(if (Screen.TvDoc.isBook(item.name)) Screen.TvBook(item.name, url, key = key) else Screen.TvDoc.of(item.name, url))
                }
            } else resumes.firstOrNull { it.first == c.key }?.let { (key, item, _) ->
                // The address of today's PC + the video's path on it; the player asks "Resume from …" (B14).
                nav.push(Screen.TvPlayer(item.name, conn.api.absoluteUrl(item.path), key))
            }
            CardKind.Browse -> {
                val d = look.firstOrNull { it.key == c.key }?.device ?: return
                TvLook.choose(d, inUse = conn.key)
                nav.push(Screen.TvExplorer)
            }
            CardKind.Video -> if (f != null) { // B17 (Ph28a): the Videos row is the playlist (⏮/⏭)
                val list = rows.firstOrNull { it.key == row }?.cards.orEmpty().mapNotNull { it.file }
                    .map { PlayItem(it.name, conn.api.absoluteUrl(it.url), ResumeRule.key(it.name, it.size, it.mtime)) }
                nav.push(Screen.TvPlayer(f.name, conn.api.absoluteUrl(f.url), ResumeRule.key(f.name, f.size, f.mtime), list, i))
            }
            CardKind.Apk -> if (f != null) vm.installing.value = f
            CardKind.Slideshow -> if (photos.isNotEmpty()) nav.push(Screen.TvViewer(photos, 0, slideshow = true))
            CardKind.Photo -> {
                val start = photos.indexOfFirst { it.key == f?.let { x -> ResumeRule.key(x.name, x.size, x.mtime) } }
                if (start >= 0) nav.push(Screen.TvViewer(photos, start, slideshow = false))
            }
            CardKind.Doc -> if (f != null) {
                if (Screen.TvDoc.isBook(f.name)) { // Ph30: checked with the outbox hash (S2)
                    nav.push(Screen.TvBook(f.name, conn.api.absoluteUrl(f.url), outboxId = f.id, size = f.size, mtimeMs = f.mtime))
                } else {
                    nav.push(Screen.TvDoc(f.name, conn.api.absoluteUrl(f.url), Screen.TvDoc.kindOf(f.name)))
                }
            }
            CardKind.Received -> Unit // handled above
            CardKind.Other -> { // H96 [PO16c]: a line, not a dialog (one OK = one click)
                val msg = ctx.getString(R.string.tv_doc_kinds)
                vm.otherMessage = msg
                android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    TvStates.Publish("home", HOME_STATE) // state v2 (design §1.3)
    TvMenu.Items("tv_home", TvMenuKind.HOME, first = { TvMenuItem.SEND.takeIf { TvSend.focused != null } }) // M22: Feedback
    // The banner sits above the list, so it is on screen whenever it exists (it may arrive after focus was placed).
    UpdateBanner(update, Modifier.onFocusChanged { vm.bannerFocused = it.isFocused })
    // The idle line stays on screen too [A10]: a focused lower row scrolling the list must not hide it (Ph8a run 2).
    Column {
        Text(stringResource(R.string.tv_ready), style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("tv-idle"))
        TvIdentityLine() // this TV's name and address (audit O2)
    }
    LazyColumn(state = column, verticalArrangement = Arrangement.spacedBy(20.dp), modifier = Modifier.testTag("tv-home")) {
        if (empty) item(key = "empty") { Text(stringResource(R.string.tv_empty), style = MaterialTheme.typography.titleMedium) }
        for (r in rows) {
            item(key = "row-${r.key}") {
                val state = rowStates.getOrPut(r.key) { LazyListState() }
                TvRow(r, state, conn, received, { i -> requesters.getOrPut(RowFocus(r.key, i)) { FocusRequester() } },
                    onFocus = { i, c, has -> vm.onCardFocus(RowFocus(r.key, i), c.key, c.title, has) }, onClick = { i, c -> onCard(r.key, i, c) }) // tap-id: tv_home.<kind> (TvCard)
            }
        }
    }
    installing?.let { f -> TvInstallDialog(f, installer) { vm.installing.value = null } }
    installer.Overlay()
}

/** `card.ok` fields of a TV home card (B20): the screen it opens, or `shown=message` (Other files, H96). */
private fun cardOk(kind: CardKind, f: OutFile?, read: String? = null): Array<Pair<String, Any?>> {
    // [read] = the name of a book, PDF or text in the Continue row.
    val book = read != null && Screen.TvDoc.isBook(read)
    val k = "kind" to (if (book) "book" else if (read != null) Screen.TvDoc.kindOf(read) else f?.kind ?: kind.name.lowercase())
    return when (kind) {
        CardKind.Continue -> arrayOf(k, "opened" to if (book) "tv_book" else if (read != null) "tv_doc" else "tv_player")
        CardKind.Browse -> arrayOf(k, "opened" to "tv_explorer")
        CardKind.Video -> arrayOf(k, "opened" to "tv_player")
        CardKind.Slideshow -> arrayOf(k, "opened" to "tv_slideshow")
        CardKind.Photo -> arrayOf(k, "opened" to "tv_viewer")
        CardKind.Doc -> arrayOf(k, "opened" to if (f != null && Screen.TvDoc.isBook(f.name)) "tv_book" else "tv_doc")
        CardKind.Apk -> arrayOf(k, "opened" to "tv_install")
        CardKind.Other -> arrayOf(k, "shown" to "message")
        CardKind.Received -> arrayOf(k, "shown" to "message") // not reached: TvReceived.open logs it
    }
}

private val HOME_STATE = app.ferry.core.model.TvStateV2(screen = app.ferry.core.model.TvStateV2.SCREEN_HOME)

/** The PC's `file_kind`s the Documents row shows (Ph17b, design §4): PDF and text only [H96]. */
private val DOC_KINDS = setOf("pdf", "text")

/** Ph30: an outbox `.epub` (the PC's `file_kind` says "other") is shown in Documents and opens in the book reader. */
private fun isDoc(f: OutFile) = f.kind in DOC_KINDS || Screen.TvDoc.isBook(f.name)

/** Continue-row keys of books (the rest are video resume keys). */
private const val BOOK_KEY = "book:"

/** Splits the outbox into the TV rows [A12] (Documents from Ph17b, between Apps and Other, B176); Photos starts with the Slideshow card. */
private fun buildRows(files: List<OutFile>, ctx: android.content.Context): List<TvRowData> {
    val res = ctx.resources
    fun card(kind: CardKind, f: OutFile) = TvCardData(f.id, kind, f.name, Format.size(f.size), f)
    val videos = files.filter { it.kind == "video_playable" }.map { card(CardKind.Video, it) }
    val photos = files.filter { it.kind == "image" }
    val docs = files.filter { isDoc(it) }.map { card(CardKind.Doc, it) }
    val apps = files.filter { it.kind == "apk" }.map { card(CardKind.Apk, it) }
    val other = files.filter { it.kind != "video_playable" && it.kind != "image" && it.kind != "apk" && !isDoc(it) }
        .map { card(CardKind.Other, it) }
    val rows = mutableListOf<TvRowData>()
    if (videos.isNotEmpty()) rows += TvRowData("videos", res.getString(R.string.tv_row_videos), null, videos)
    if (photos.isNotEmpty()) {
        val cards = listOf(TvCardData("slideshow", CardKind.Slideshow, res.getString(R.string.tv_slideshow_card, photos.size), "", null)) +
            photos.map { card(CardKind.Photo, it) }
        rows += TvRowData("photos", res.getString(R.string.tv_row_photos), null, cards)
    }
    if (apps.isNotEmpty()) rows += TvRowData("apps", res.getString(R.string.tv_row_apps), null, apps)
    if (docs.isNotEmpty()) rows += TvRowData("documents", res.getString(R.string.tv_row_documents), null, docs) // B176: Apps → Documents → Other
    if (other.isNotEmpty()) rows += TvRowData("other", res.getString(R.string.tv_row_other), res.getString(R.string.tv_other_files), other)
    return rows
}

@Composable
private fun TvRow(
    r: TvRowData,
    state: LazyListState,
    conn: ConnectionState.Connected,
    received: List<app.ferry.core.cast.ReceivedFiles.Entry>,
    requester: (Int) -> FocusRequester,
    onFocus: (Int, TvCardData, Boolean) -> Unit,
    onClick: (Int, TvCardData) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(r.title, style = MaterialTheme.typography.titleMedium)
        if (r.note != null) Text(r.note, style = MaterialTheme.typography.bodySmall)
        LazyRow(
            state = state,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), // room for the ring and the 1.05 scale
            modifier = Modifier.testTag("row-${r.key}"),
        ) {
            itemsIndexed(r.cards, key = { _, c -> c.key }) { i, c ->
                val m = Modifier
                    .testTag("card-${r.key}-$i")
                    .focusRequester(requester(i))
                val mine = if (c.kind == CardKind.Received) received.firstOrNull { "r:" + it.file.name == c.key } else null
                if (mine != null) {
                    TvReceivedCard(m, mine, { onFocus(i, c, it) }) { onClick(i, c) }
                } else if (c.kind == CardKind.Photo && c.file != null) {
                    TvPhotoCard("tv_home.photo", m, c.file, conn, { onFocus(i, c, it) }) { onClick(i, c) }
                } else {
                    TvCard("tv_home." + c.kind.name.lowercase(), m, c.title, c.sub, { onFocus(i, c, it) }) { onClick(i, c) }
                }
            }
        }
        if (r.hint != null) Text(r.hint, style = MaterialTheme.typography.bodySmall)
    }
}

/** A text card (video, slideshow, APK, other file) with the TV focus ring (plan §4.9). */
@Composable
fun TvCard(id: String, modifier: Modifier, title: String, sub: String, onFocus: (Boolean) -> Unit, onClick: () -> Unit) {
    val shape = FerryTokens.shapeM
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = shape,
        modifier = modifier.size(300.dp, 130.dp).tvClickable(id = id, shape, onFocus, onClick),
    ) {
        Column(Modifier.padding(14.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * A photo card: the thumbnail (loaded only while the card is composed, [TvThumbnails]) under the file name; a photo
 * that can't be decoded shows a warning sign instead [A11].
 */
@Composable
private fun TvPhotoCard(id: String, modifier: Modifier, f: OutFile, conn: ConnectionState.Connected, onFocus: (Boolean) -> Unit, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val shape = FerryTokens.shapeM
    var failed by remember(f.id) { mutableStateOf(false) }
    val request = remember(f.id, f.size, f.mtime) { TvThumbnails.request(ctx, conn.api.absoluteUrl(f.url), f) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = shape,
        modifier = modifier.size(220.dp, 130.dp).tvClickable(id = id, shape, onFocus, onClick),
    ) {
        Box(Modifier.fillMaxSize()) {
            if (failed) {
                Text("⚠", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.align(Alignment.Center).testTag("thumb-error"))
            } else {
                AsyncImage(
                    model = request,
                    contentDescription = f.name,
                    imageLoader = TvThumbnails.loader(ctx),
                    contentScale = ContentScale.Crop,
                    onError = {
                        failed = true
                        AppGraph.log("tv", "thumbnail failed: ${f.name}: ${it.result.throwable}")
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            // M235 scrimTile: black 0 → 70 % over the bottom 45 % of the tile, behind the name.
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().fillMaxHeight(0.45f).background(FerryTokens.scrimTile))
            Text(
                f.name,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(8.dp),
            )
        }
    }
}
