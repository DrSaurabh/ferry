package app.ferry.ui.tv

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.cast.ReceivedFiles
import app.ferry.core.util.Hex
import app.ferry.install.ApkCheck
import app.ferry.install.ApkInstaller
import app.ferry.install.ApkVerdict
import app.ferry.ui.common.Format
import app.ferry.ui.common.InstallFlow
import app.ferry.ui.common.rememberInstallFlow
import app.ferry.ui.nav.Navigator
import app.ferry.ui.nav.Screen
import app.ferry.ui.tv.book.BookLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Ph32 (M2, design §5.1/§6.6/§7.4): the TV home's **From phones** row — the files phones copied to `files/received/`,
 * newest first. OK on an APK = the install flow, but only for Ferry's own update ([ApkCheck]; any other APK is
 * shown, never installed: "This isn't a Ferry update — not installed"); a PDF opens in the document screen, an EPUB
 * in the book reader (both from the TV's own copy, already checked when it arrived); anything else says what the TV
 * can open. Nothing opens by itself (S4). Logged `card.ok kind= opened=|shown=` as the other home cards.
 */
object TvReceived {
    fun entries(ctx: Context): List<ReceivedFiles.Entry> = ReceivedFiles.list(ReceivedFiles.dir(ctx.filesDir))

    /** OK on a From phones card. */
    fun open(ctx: Context, scope: CoroutineScope, e: ReceivedFiles.Entry, nav: Navigator, installer: InstallFlow) {
        val name = e.file.name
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
 * The From phones row on the TV home without a PC (the home with a PC has it among its rows, `TvHomeScreen`).
 * Hidden when nothing was copied.
 */
@Composable
fun TvFromPhonesRow(nav: Navigator) {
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
                TvCard("tv_home.received", Modifier.testTag("card-phones-$i"), e.file.name, Format.size(e.size), {}) {
                    TvReceived.open(ctx, scope, e, nav, installer)
                }
            }
        }
    }
    installer.Overlay()
}
