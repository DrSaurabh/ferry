package app.ferry.ui.phone.controller

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.model.CastItem
import app.ferry.core.model.CastRequest
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.OutFile
import app.ferry.media.PickerMode
import app.ferry.net.ConnectionState
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.nav.Navigator
import app.ferry.ui.nav.Screen
import app.ferry.ui.phone.CastViewModel
import app.ferry.ui.phone.TvChoice
import app.ferry.ui.tv.TvThumbnails
import coil.compose.AsyncImage
import app.ferry.ui.common.FerryButton

/**
 * Browse (design §2, M21, R7, CP140): "From this phone" — Videos / Photo slideshow (the Play-on-TV picker, then the
 * cast as before) or "A document (PDF or text)" (`ACTION_OPEN_DOCUMENT`, cast `kind:document`); "From PC" — the
 * PC's outbox by kind, photo thumbnails (Coil, 128 px); a tap sends `open` (photos: all outbox photos, `start` = the
 * tapped one [PO16e]), which is not a cast: the TV shows the PC's file and the phone may leave.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowseSheet(
    nav: Navigator, castVm: CastViewModel, tv: TvChoice, onOpen: (app.ferry.core.cast.TvOpen.Plan) -> Unit, onDismiss: () -> Unit,
    st: app.ferry.core.model.TvStateV2? = null,
) {
    val ctx = LocalContext.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val doc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        AppGraph.log("cast", "document chosen: ${uri != null}")
        if (uri != null) {
            onDismiss()
            castVm.choose(tv)
            castVm.startDocument(ctx, uri) { }
        }
    }
    // Ph32 (M2): "A file for the TV" — any file from the system chooser, copied into the TV's From phones row.
    var copyOldTv by remember { mutableStateOf(false) }
    val copy = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        AppGraph.log("cast", "file for the TV chosen: ${uri != null}")
        if (uri != null) {
            onDismiss()
            castVm.choose(tv)
            castVm.startCopy(ctx, uri)
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, modifier = Modifier.testTag("browse")) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = onClickLogged("browse.from_phone") { tab = 0 }, text = { Text(stringResource(R.string.browse_from_phone)) })
                Tab(selected = tab == 1, onClick = onClickLogged("browse.from_pc") { tab = 1 }, text = { Text(stringResource(R.string.browse_from_pc)) })
            }
            if (tab == 0) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    for ((mode, label) in listOf(PickerMode.CastVideo to R.string.cast_videos, PickerMode.CastPhotos to R.string.cast_photos)) {
                        FerryButton(
                            onClick = onClickLogged(if (mode == PickerMode.CastVideo) "browse.videos" else "browse.photos") {
                                castVm.choose(tv)
                                onDismiss()
                                nav.push(Screen.Picker(mode)) // the picker shows the media banner with Fix if needed (U2)
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                        ) { Text(stringResource(label), style = MaterialTheme.typography.titleMedium) }
                    }
                    FerryButton(
                        onClick = onClickLogged("browse.document") { doc.launch(arrayOf("application/pdf", "text/plain", "application/epub+zip")) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    ) { Text(stringResource(R.string.browse_document), style = MaterialTheme.typography.titleMedium) }
                    FerryButton(
                        onClick = onClickLogged("browse.copy") {
                            // An older TV (2.1, or 2.2 before Ph32) can't take it: say so instead of a refusal (PO209).
                            if (app.ferry.core.cast.TvFeatures.copyAnswer(st) == app.ferry.core.cast.TvFeatures.Answer.OldTv) {
                                copyOldTv = true
                            } else {
                                copyOldTv = false
                                copy.launch(arrayOf("*/*"))
                            }
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("browse-copy"),
                    ) { Text(stringResource(R.string.browse_copy), style = MaterialTheme.typography.titleMedium) }
                    if (copyOldTv) app.ferry.ui.common.LogError(stringResource(R.string.copy_old_tv))
                    if (copyOldTv) Text(stringResource(R.string.copy_old_tv), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("browse-copy-old-tv"))
                }
            } else {
                FromPcList(onOpen = {
                    onOpen(it)
                    onDismiss()
                })
            }
        }
    }
}

/** The PC's outbox grouped Videos / Photos / Documents (other kinds can't be shown on the TV). */
@Composable
private fun FromPcList(onOpen: (app.ferry.core.cast.TvOpen.Plan) -> Unit) {
    val ctx = LocalContext.current
    val conn by AppGraph.connection.state.collectAsState()
    val outbox by AppGraph.outbox.collectAsState()
    val c = conn as? ConnectionState.Connected
    LaunchedEffect(c?.api) { if (c != null) AppGraph.refreshOutbox() }
    if (c == null) {
        Text(stringResource(R.string.browse_no_pc), Modifier.padding(16.dp).testTag("browse-no-pc"))
        return
    }
    val files = outbox?.files.orEmpty()
    val videos = files.filter { it.kind == "video_playable" }
    val photos = files.filter { it.kind == "image" }
    val docs = files.filter { it.kind == "pdf" || it.kind == "text" || it.name.endsWith(".epub", ignoreCase = true) } // Ph30: books
    if (videos.isEmpty() && photos.isEmpty() && docs.isEmpty()) {
        Text(stringResource(R.string.browse_pc_empty), Modifier.padding(16.dp).testTag("browse-pc-empty"))
        return
    }
    fun item(f: OutFile) = CastItem(c.api.absoluteUrl(f.url), f.name, "", f.size, mtimeMs = f.mtime) // Ph35: the TV remembers the place (B14)
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp).testTag("browse-pc")) {
        for ((title, list) in listOf(R.string.browse_videos to videos, R.string.browse_photos to photos, R.string.browse_documents to docs)) {
            if (list.isEmpty()) continue
            item { Text(stringResource(title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp)) }
            items(list, key = { "${title}-${it.id}" }) { f ->
                Row(
                    Modifier.fillMaxWidth().clickable(onClick = onClickLogged("browse.pc_item") {
                        val req = when (f.kind) {
                            "image" -> ControlRequest(ControlRequest.OPEN, kind = CastRequest.PHOTOS, items = photos.map(::item), start = photos.indexOf(f), source = "pc")
                            "video_playable" -> ControlRequest(ControlRequest.OPEN, kind = CastRequest.VIDEO, items = listOf(item(f)), start = 0, source = "pc")
                            else -> ControlRequest(ControlRequest.OPEN, kind = CastRequest.DOCUMENT, items = listOf(item(f)), start = 0, source = "pc")
                        }
                        onOpen(app.ferry.core.cast.TvOpen.fit(req)) // B7 (CO201): cut to what the TV takes
                    }).padding(horizontal = 16.dp, vertical = 8.dp).semantics { contentDescription = f.name },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (f.kind == "image") {
                        AsyncImage(
                            model = TvThumbnails.request(ctx, c.api.absoluteUrl(f.url), f),
                            imageLoader = TvThumbnails.loader(ctx),
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                        )
                    } else {
                        Icon(painterResource(if (f.kind == "video_playable") R.drawable.ic_play_arrow else R.drawable.ic_draft), contentDescription = null, modifier = Modifier.size(48.dp))
                    }
                    Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}
