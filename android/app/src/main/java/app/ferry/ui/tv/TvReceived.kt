package app.ferry.ui.tv

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.cast.ReceivedFiles
import app.ferry.core.files.FileTypes
import app.ferry.core.util.Hex
import app.ferry.install.ApkCheck
import app.ferry.install.ApkInstaller
import app.ferry.install.ApkVerdict
import app.ferry.player.ResumeRule
import app.ferry.share.TvShare
import app.ferry.ui.common.tvClickable
import app.ferry.ui.theme.FerryTokens
import app.ferry.ui.common.Format
import app.ferry.ui.common.InstallFlow
import app.ferry.ui.common.rememberInstallFlow
import app.ferry.ui.nav.Navigator
import app.ferry.ui.nav.Screen
import app.ferry.ui.reader.BookLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Ph32 (M2, design §5.1/§6.6/§7.4): the TV home's row **From other devices** (2.2: From phones) — the files that came to `files/received/`,
 * newest first. OK on an APK = the install flow, but only for Ferry's own update ([ApkCheck]; any other APK is
 * shown, never installed: "This isn't a Ferry update — not installed"); a PDF opens in the document screen, an EPUB
 * in the book reader (both from the TV's own copy, already checked when it arrived); 2.3 Ph53: photos, videos and text, too; for
 * anything else a line says so. Nothing opens by itself (S4). Logged `card.ok kind= opened=|shown=` as the other home cards.
 */
object TvReceived {
    fun entries(ctx: Context): List<ReceivedFiles.Entry> = ReceivedFiles.list(ReceivedFiles.dir(ctx.filesDir), ::arrivedAt)

    /** When the file got its name here (ms): a photo that was sent keeps its own old date. */
    private fun arrivedAt(f: File): Long = try {
        android.system.Os.stat(f.path).let { if (android.os.Build.VERSION.SDK_INT >= 27) it.st_ctim.tv_sec * 1_000 + it.st_ctim.tv_nsec / 1_000_000 else it.st_ctime * 1_000 }
    } catch (e: Exception) {
        f.lastModified()
    }

    private fun url(e: ReceivedFiles.Entry) = android.net.Uri.fromFile(e.file).toString()
    private fun key(e: ReceivedFiles.Entry) = ResumeRule.key(e.file.name, e.size, e.mtimeMs)

    /** OK on a From phones card. */
    fun open(ctx: Context, scope: CoroutineScope, e: ReceivedFiles.Entry, nav: Navigator, installer: InstallFlow) {
        val name = e.file.name
        // 2.3 Ph53: the TV's own copy, by the one list of file types; ← and → go through what else arrived of that kind.
        fun same(o: FileTypes.Open) = entries(ctx).filter { FileTypes.of(it.file.name) == o }
        when (val open = FileTypes.of(name)) {
            FileTypes.Open.Photo -> {
                AppGraph.event("card.ok", "kind" to "received_photo", "opened" to "tv_viewer")
                val all = same(open)
                return nav.push(Screen.TvViewer(all.map { TvPhoto(it.file.name, url(it), key(it), dateMs = it.mtimeMs) }, maxOf(0, all.indexOfFirst { it.file.name == name }), slideshow = false))
            }
            FileTypes.Open.Video -> {
                AppGraph.event("card.ok", "kind" to "received_video", "opened" to "tv_player")
                val all = same(open)
                return nav.push(Screen.TvPlayer(name, url(e), key(e), all.map { PlayItem(it.file.name, url(it), key(it)) }, maxOf(0, all.indexOfFirst { it.file.name == name })))
            }
            FileTypes.Open.Text -> {
                AppGraph.event("card.ok", "kind" to "received_text", "opened" to "tv_doc")
                return nav.push(Screen.TvDoc(name, url(e), Screen.TvDoc.TEXT))
            }
            else -> {}
        }
        when (e.kind) {
            "pdf" -> {
                AppGraph.event("card.ok", "kind" to "received_pdf", "opened" to "tv_doc")
                nav.push(Screen.TvDoc(name, e.file.toURI().toString(), Screen.TvDoc.PDF))
            }
            "book" -> scope.launch {
                // The reader opens a book from its cache by hash (`books/<sha256>.epub`): this copy was checked when
                // it arrived, so it is hashed and placed there; no Continue row entry (no PC path).
                val key = withContext(Dispatchers.IO) { cacheBook(ctx, e.file) }
                if (key == null) {
                    AppGraph.event("card.ok", "kind" to "received_book", "shown" to "message")
                    toast(ctx, ctx.getString(R.string.tv_book_failed))
                } else {
                    AppGraph.event("card.ok", "kind" to "received_book", "opened" to "tv_book")
                    nav.push(Screen.TvBook(name, e.file.toURI().toString(), key = key, size = e.size, cast = true))
                }
            }
            "apk" -> scope.launch {
                val verdict = withContext(Dispatchers.IO) { ApkCheck.check(ctx, e.file) }
                if (verdict is ApkVerdict.Ok) {
                    AppGraph.event("card.ok", "kind" to "received_apk", "opened" to "tv_install")
                    installer.install(ApkInstaller.uriFor(ctx, e.file))
                } else {
                    AppGraph.event("card.ok", "kind" to "received_apk", "shown" to "not_ferry")
                    toast(ctx, ctx.getString(R.string.apk_not_ferry))
                }
            }
            else -> {
                AppGraph.event("card.ok", "kind" to "received_other", "shown" to "message")
                toast(ctx, ctx.getString(R.string.tv_received_other))
            }
        }
    }

    private fun toast(ctx: Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()

    /** Copies [f] into the book cache under its SHA-256; the hash, or null when it couldn't. */
    private fun cacheBook(ctx: Context, f: File): String? = try {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i ->
            val b = ByteArray(64 * 1024)
            while (true) {
                val n = i.read(b)
                if (n < 0) break
                md.update(b, 0, n)
            }
        }
        val key = Hex.encode(md.digest()).lowercase()
        val dest = BookLoader.cached(ctx.cacheDir, key)
        if (!dest.isFile) { // B7 (CS208): a half copy never gets the book's name
            val part = BookLoader.newPart(ctx.cacheDir)
            try {
                f.copyTo(part, overwrite = true)
                if (!part.renameTo(dest)) throw java.io.IOException("rename")
            } finally {
                part.delete()
            }
        }
        key
    } catch (e: Exception) {
        AppGraph.log("tv", "book from a phone not opened: $e")
        null
    }
}

/**
 * The row From other devices on the TV home without a PC (the home with a PC has it among its rows, `TvHomeScreen`).
 * Hidden when nothing was copied. [card] = the modifier of the card with that key ([TvNoPcHome]'s focus).
 */
@Composable
fun TvFromPhonesRow(nav: Navigator, card: (String) -> Modifier, onOpen: (String) -> Unit) {
    val ctx = LocalContext.current
    val kept by TvCopy.kept.collectAsState()
    val items = remember(kept) { TvReceived.entries(ctx) }
    if (items.isEmpty()) return
    val scope = rememberCoroutineScope()
    val installer = rememberInstallFlow()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.tv_row_from_phones), style = MaterialTheme.typography.titleMedium)
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            modifier = Modifier.testTag("row-phones"),
        ) {
            itemsIndexed(items, key = { _, e -> e.file.name }) { i, e ->
                val key = "r:" + e.file.name
                TvReceivedCard(card(key).testTag("card-phones-$i"), e, {}) {
                    onOpen(key)
                    TvReceived.open(ctx, scope, e, nav, installer)
                }
            }
        }
        Text(stringResource(R.string.tv_send_hint), style = MaterialTheme.typography.bodySmall)
    }
    installer.Overlay()
}

/** A card of that row: a photo or video with its picture, anything else with its size. */
@Composable
fun TvReceivedCard(modifier: Modifier, e: ReceivedFiles.Entry, onFocused: (Boolean) -> Unit, onClick: () -> Unit) {
    val name = e.file.name
    fun left() { if (TvSend.focused == e.file) TvSend.focused = null }
    val onFocus = { has: Boolean -> // 2.3 Ph54: Menu › Send this file to… is for this one
        if (has) TvSend.focused = e.file else left()
        onFocused(has)
    }
    DisposableEffect(e.file) { onDispose { left() } }
    if (!TvPictures.has(name)) return TvCard("tv_home.received", modifier, name, Format.size(e.size), onFocus, onClick)
    val picture by produceState<android.graphics.Bitmap?>(null, name, e.size, e.mtimeMs) { value = withContext(Dispatchers.IO) { TvPictures.of(e.file, TvThumbnails.SIZE_PX) } }
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = FerryTokens.shapeM,
        modifier = modifier.size(220.dp, 130.dp).tvClickable(id = "tv_home.received", FerryTokens.shapeM, onFocus, onClick),
    ) {
        Box(Modifier.fillMaxSize()) {
            picture?.let { Image(it.asImageBitmap(), contentDescription = name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().testTag("received-picture")) }
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().fillMaxHeight(0.45f).background(FerryTokens.scrimTile))
            Text(
                (if (FileTypes.of(name) == FileTypes.Open.Video) "▶ " else "") + name, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(8.dp),
            )
        }
    }
}

/** 2.3 Ph53 (design §4.1): "From Mia's phone: IMG_1.jpg" for a few seconds over whatever is shown; it takes no key. */
@Composable
fun TvArrivedBar() {
    val a by TvShare.arrived.collectAsState()
    LaunchedEffect(a?.id) {
        if (a == null) return@LaunchedEffect
        delay(5_000)
        TvShare.arrived.compareAndSet(a, null)
    }
    val now = a ?: return
    Box(Modifier.fillMaxSize()) {
        Text(
            stringResource(R.string.tv_arrived, now.from.ifEmpty { stringResource(R.string.tv_arrived_unknown) }, now.name),
            style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 48.dp, vertical = 27.dp)
                .background(FerryTokens.scrimStrong, FerryTokens.shapeS).padding(16.dp).testTag("tv-arrived"),
        )
    }
}
