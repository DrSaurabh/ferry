package app.ferry.ui.phone

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.ferry.ui.nav.Screen
import app.ferry.core.reader.DocRef
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.files.FileTypes
import app.ferry.core.model.ReceivedItem
import app.ferry.media.MediaItem
import app.ferry.ui.common.FerryListRow
import app.ferry.ui.common.Format
import app.ferry.ui.common.PhoneTopBar
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.nav.Navigator
import app.ferry.ui.phone.send.PreviewOverlay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 2.3 (design §3.2): **Received**: the newest 100 files other devices sent: name, size, sender, folder. Photos and videos open
 * in the preview, books, PDF and text in the reader (Ph57), music in its player (Ph59). Everything else is only listed: an arrived APK or program has
 * nothing here that opens or installs it (rule 0). Back closes it.
 */
@Composable
fun ReceivedScreen(nav: Navigator, onLayer: (Boolean) -> Unit) {
    BackHandler(enabled = nav.stack.size > 1) { nav.pop() }
    val ctx = LocalContext.current
    val items by AppGraph.received.items.collectAsState()
    val notices by AppGraph.share.notices.collectAsState()
    LaunchedEffect(notices) { if (notices.any { !it.receiving }) AppGraph.share.seen() } // he is looking at it
    // Files he has deleted or moved since are still listed, but say so.
    var gone by remember { mutableStateOf<Set<String>>(emptySet()) }
    var look by remember { mutableStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { look++ }
    LaunchedEffect(items, look) { gone = withContext(Dispatchers.IO) { items.filter { it.uri.isNotEmpty() && !isThere(ctx, it) }.map { it.uri }.toSet() } }
    var preview by remember { mutableStateOf<ReceivedItem?>(null) }
    val open = preview
    DisposableEffect(open != null) {
        onLayer(open != null)
        onDispose { onLayer(false) }
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp).testTag("received"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PhoneTopBar(stringResource(R.string.received_title), showBack = nav.stack.size > 1, modifier = Modifier.padding(top = 4.dp))
            if (items.isEmpty()) Text(stringResource(R.string.received_empty), style = MaterialTheme.typography.bodyLarge)
            LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(items) { i, f ->
                    val missing = f.uri in gone
                    val opens = !missing && f.uri.isNotEmpty() && isMedia(f)
                    val reads = !missing && f.uri.isNotEmpty() && isDoc(f)
                    val plays = !missing && f.uri.isNotEmpty() && FileTypes.of(f.name) == FileTypes.Open.Music
                    val about = stringResource(R.string.received_row, Format.size(f.size), ReceiveText.from(ctx.resources, f.from), f.place)
                    FerryListRow(
                        f.name, Modifier.testTag("received-$i"),
                        subtitle = if (missing) stringResource(R.string.received_gone) else about,
                        icon = when (FileTypes.of(f.name)) {
                            FileTypes.Open.Photo -> R.drawable.ic_photo
                            FileTypes.Open.Video -> R.drawable.ic_movie
                            FileTypes.Open.Pdf -> R.drawable.ic_picture_as_pdf
                            FileTypes.Open.Text, FileTypes.Open.Web -> R.drawable.ic_description
                            FileTypes.Open.Book -> R.drawable.ic_menu_book
                            FileTypes.Open.Music -> R.drawable.ic_music_note
                            FileTypes.Open.Sheet -> R.drawable.ic_draft
                        },
                        onClick = when { // tap-id: received.open, received.read, received.play
                            opens -> onClickLogged("received.open") { preview = f }
                            reads -> onClickLogged("received.read") { nav.push(Screen.Reader(DocRef(f.name, f.size, f.atMs, uri = f.uri))) }
                            plays -> onClickLogged("received.play") { nav.push(Screen.Music(DocRef(f.name, f.size, f.atMs, uri = f.uri))) }
                            else -> null
                        },
                    )
                }
            }
        }
        if (open != null) {
            val media = remember(open) { items.filter { it.uri.isNotEmpty() && it.uri !in gone && isMedia(it) } }
            PreviewOverlay(
                items = media.mapIndexed { i, f -> MediaItem(i.toLong(), FileTypes.of(f.name) == FileTypes.Open.Video, f.name, f.size, f.atMs / 1000, null, null) },
                startIndex = media.indexOfFirst { it.uri == open.uri }.coerceAtLeast(0),
                sel = emptySet(),
                dayLabel = { sec -> SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(sec * 1000)) },
                onToggle = {},
                actionLabel = { "" },
                actionTap = "", // nothing to do with it here but look
                onAction = {},
                onClose = { preview = null },
                remote = { m -> media[m.id.toInt()].uri },
                resumeKey = { m -> media[m.id.toInt()].let { app.ferry.player.ResumeRule.key(it.name, it.size, it.atMs) } }, // A2 (CO305)
            )
        }
    }
}

private fun isMedia(f: ReceivedItem) = FileTypes.of(f.name).let { it == FileTypes.Open.Photo || it == FileTypes.Open.Video }

private fun isDoc(f: ReceivedItem) = FileTypes.of(f.name).let { it == FileTypes.Open.Pdf || it == FileTypes.Open.Text || it == FileTypes.Open.Book || it == FileTypes.Open.Web }

private fun isThere(ctx: Context, f: ReceivedItem): Boolean = try {
    ctx.contentResolver.openFileDescriptor(Uri.parse(f.uri), "r")?.use { true } ?: false
} catch (e: Exception) {
    false
}
