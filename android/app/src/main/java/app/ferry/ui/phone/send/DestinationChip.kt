package app.ferry.ui.phone.send

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.ferry.core.device.DeviceKey
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.fs.FsEntry
import app.ferry.core.fs.FsKind
import app.ferry.core.fs.FsLoc
import app.ferry.core.fs.FsRoot
import app.ferry.core.fs.SendDest
import app.ferry.core.fs.child
import app.ferry.core.model.PcCaps
import app.ferry.core.net.FerryApi
import app.ferry.core.net.FerryException
import app.ferry.net.ConnectionState
import app.ferry.ui.common.FerryButton
import app.ferry.ui.common.FerryChip
import app.ferry.ui.common.FerryIconButton
import app.ferry.ui.common.FerryListRow
import app.ferry.ui.common.FerryTonalButton
import app.ferry.ui.common.LogDialog
import app.ferry.ui.common.logDialog
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.phone.pc.PcExplorer
import app.ferry.ui.phone.pc.LookRule
import app.ferry.ui.theme.FerryTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Test hooks (Ph27b): what the chooser shows and what the chip points at. */
object DestProbe {
    @Volatile var chooserAt: FsLoc? = null
    @Volatile var chooserOpen = false
    @Volatile var chosen: FsLoc? = null
}

/**
 * 2.2 Ph27b (X3, M3; design §3.4, §8.3): the Send tab's destination. Remembered per PC ([SendDest], 2.3: by its id); a 2.1 PC
 * (no `dest` capability, M223) has no chip and every send goes to the inbox. Logged fields never hold names or paths
 * (root id and depth only, B20).
 */
object SendTarget {
    /** The connected PC when it takes a destination (capability `dest`). */
    fun api(conn: ConnectionState): FerryApi? =
        (conn as? ConnectionState.Connected)?.takeIf { PcCaps.dest(it.info) && PcCaps.fs(it.info) }?.api

    fun chosen(pc: DeviceKey?): FsLoc = SendDest.remembered(AppGraph.prefs.sendDest, pc)

    fun choose(pc: DeviceKey, loc: FsLoc) {
        AppGraph.prefs.sendDest = SendDest.remember(AppGraph.prefs.sendDest, pc, loc)
        DestProbe.chosen = loc
    }

    /**
     * Where this send goes (null = Ferry inbox, the 2.1 request). The remembered folder is checked first: gone or
     * refused → the inbox with `dest fallback=inbox` (design §3.4). M3: the per-phone folder is made with `fs/mkdir`.
     */
    suspend fun resolve(conn: ConnectionState): FsLoc? {
        val api = api(conn) ?: return null
        val chosen = checked(conn) ?: return null
        val target = SendDest.target(chosen, true, AppGraph.prefs.perPhoneFolder, AppGraph.deviceName)
        if (target != null && SendDest.isInbox(chosen)) {
            // M3: inbox › <phone name>, made before the first file (an existing folder is simply used).
            try {
                api.fsMkdir(SendDest.INBOX, target.parts.single())
                AppGraph.event("fs.mkdir", "result" to "ok")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppGraph.log("send", "per-phone folder: $e")
                AppGraph.event("fs.mkdir", "result" to "failed")
                AppGraph.event("dest", "root" to "inbox", "depth" to 1, "result" to "fallback", "fallback" to "inbox",
                    "reason" to "mkdir")
                return null
            }
        }
        return target
    }

    /**
     * The remembered folder if it is still there, else the inbox (design §3.4: `dest result=fallback fallback=inbox`,
     * the memory is reset); null without a PC that takes destinations. [onFallback] runs once when it fell back.
     */
    suspend fun checked(conn: ConnectionState, onFallback: () -> Unit = {}): FsLoc? {
        val c = conn as? ConnectionState.Connected ?: return null
        val api = api(conn) ?: return null
        val chosen = chosen(c.key)
        if (SendDest.isInbox(chosen)) return chosen
        return try {
            api.fsList(chosen, limit = 1)
            chosen
        } catch (e: CancellationException) {
            throw e
        } catch (e: FerryException.Http) {
            if (e.code != 404 && e.code != 403 && e.code != 409) return chosen // the PC had a problem: keep the choice
            fallBack(c.key, chosen, e, onFallback)
        } catch (e: FerryException.BadDestination) {
            fallBack(c.key, chosen, e, onFallback)
        } catch (e: Exception) {
            chosen // no answer now: the send itself reports it (no silent redirect)
        }
    }

    private fun fallBack(pc: DeviceKey, chosen: FsLoc, e: Exception, onFallback: () -> Unit): FsLoc {
        AppGraph.log("send", "destination not usable: $e")
        AppGraph.event("dest", "root" to chosen.root, "depth" to chosen.parts.size, "result" to "fallback",
            "fallback" to "inbox", "reason" to "gone")
        choose(pc, SendDest.INBOX)
        onFallback()
        return SendDest.INBOX
    }

    fun label(loc: FsLoc, inbox: String, outbox: String): String = when {
        loc.root == "inbox" && loc.parts.isEmpty() -> inbox
        loc.root == "outbox" && loc.parts.isEmpty() -> outbox
        loc.parts.isEmpty() && loc.root.length == 1 -> loc.root + ":"
        else -> loc.name ?: loc.root
    }
}

/**
 * "To: Home-PC › Ferry inbox ▾" (design §3 top row). 2.3 Ph50 (design §1.5): always there, it opens **Send to**. [away] = the
 * name of the phone or TV that is chosen, or of a PC that is being connected to; else the PC in use with its folder (a 2.1 PC
 * takes none), or the one that is being looked for.
 */
@Composable
fun DestinationChip(conn: ConnectionState, chosen: FsLoc, away: String?, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    val pc = conn as? ConnectionState.Connected
    val label = SendTarget.label(chosen, stringResource(R.string.dest_inbox), stringResource(R.string.dest_outbox))
    val to = when {
        away != null -> away
        pc == null -> (AppGraph.prefs.chosenName ?: AppGraph.prefs.lastPcName)?.ifBlank { null } ?: stringResource(R.string.your_pc)
        SendTarget.api(conn) == null -> pc.name
        else -> SendDest.chipText(pc.name, chosen, label)
    }
    FerryChip(
        selected = away != null || (pc != null && !SendDest.isInbox(chosen)),
        onClick = onClickLogged("send.dest") { onOpen() },
        label = stringResource(R.string.dest_chip, to) + " ▾",
        modifier = modifier.testTag("dest-chip"),
    )
}

/**
 * The folder chooser (design §3.4, mockup `phone-folder-chooser`): the PC explorer in "choose folder" mode — roots,
 * then folders only. **Send here** chooses the open folder; **New folder** asks one name, prefilled with the date of
 * the first pick (M234). Back = up one folder; at the roots = close (M233); ✕ = close.
 */
@Composable
fun FolderChooser(api: FerryApi, pc: DeviceKey, pcName: String, start: FsLoc, prefill: String, onChosen: (FsLoc) -> Unit, onClose: () -> Unit) {
    LogDialog("folder_chooser")
    val scope = rememberCoroutineScope()
    var at by remember { mutableStateOf<FsLoc?>(start.takeUnless { SendDest.isInbox(it) }) }
    var roots by remember { mutableStateOf<List<FsRoot>?>(null) }
    var folders by remember { mutableStateOf<List<FsEntry>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    var nameError by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    // 2.3 (design §6): folders reached by a shortcut (where it leads, where it was): Back goes to the shortcut's folder
    var via by remember { mutableStateOf<List<Pair<FsLoc, FsLoc>>>(emptyList()) }
    var says by remember { mutableStateOf<String?>(null) }
    DestProbe.chooserOpen = true
    DestProbe.chooserAt = at
    LaunchedEffect(at, reload) {
        failed = false
        folders = null
        says = null
        try {
            val loc = at
            if (loc == null) {
                if (roots == null) roots = api.fsRoots().roots
            } else {
                folders = PcExplorer.list(api, loc, PcExplorer.sort, 0).entries.filter { it.isFolder || it.isShortcut }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppGraph.log("send", "chooser list failed: $e")
            failed = true
        }
    }
    /** A shortcut to a folder opens it; anything else says why not (the PC judges, `check_dest` again when sending). */
    fun follow(from: FsLoc, e: FsEntry) {
        scope.launch {
            says = try {
                val t = PcExplorer.follow(api, from.child(e))
                if (t.kind == FsKind.FOLDER) {
                    via = via + (t.loc to from)
                    at = t.loc
                    null
                } else AppGraph.app.getString(R.string.shortcut_no_folder)
            } catch (x: CancellationException) {
                throw x
            } catch (x: FerryException.Shortcut) {
                AppGraph.app.getString(LookRule.shortcut(x.reason, x.drive), x.drive.orEmpty())
            } catch (x: Exception) {
                AppGraph.app.getString(R.string.dest_list_failed)
            }
        }
    }
    fun close(choice: String) {
        DestProbe.chooserOpen = false
        logDialog("folder_chooser", choice)
        onClose()
    }
    BackHandler {
        when {
            naming -> naming = false
            at == null -> close("back")
            via.lastOrNull()?.first == at -> { at = via.last().second; via = via.dropLast(1) }
            else -> at = at?.let { cur -> if (cur.parts.isEmpty()) null else cur.parent() }
        }
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).windowInsetsPadding(WindowInsets.safeDrawing)
        .testTag("folder-chooser")) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                FerryIconButton(onClickLogged("chooser.close") { close("closed") }, R.drawable.ic_close,
                    stringResource(R.string.dest_close), modifier = Modifier.testTag("chooser-close"))
                Text(at?.let { SendTarget.label(it, stringResource(R.string.dest_inbox), stringResource(R.string.dest_outbox)) }
                    ?: stringResource(R.string.dest_choose_title, pcName),
                    style = MaterialTheme.typography.headlineSmall, maxLines = 1, modifier = Modifier.weight(1f).padding(start = 8.dp)
                        .testTag("chooser-title"))
            }
            if (folders == null && roots == null && !failed) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (failed) {
                Text(stringResource(R.string.dest_list_failed), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge)
            }
            says?.let { Text(it, Modifier.padding(16.dp).testTag("chooser-says"), style = MaterialTheme.typography.bodyLarge) }
            LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val loc = at
                if (loc == null) {
                    items(roots.orEmpty(), key = { "r" + it.id }) { r ->
                        FerryListRow(r.label, icon = R.drawable.ic_folder, onClick = onClickLogged("chooser.root") { at = FsLoc(r.id) },
                            modifier = Modifier.testTag("chooser-root"))
                    }
                } else {
                    items(folders.orEmpty(), key = { "f" + it.name }) { f ->
                        FerryListRow(f.title, icon = PcExplorer.icon(f.kind), onClick = onClickLogged("chooser.folder") { if (f.isShortcut) follow(loc, f) else at = loc.child(f) },
                            modifier = Modifier.testTag("chooser-folder"))
                    }
                    if (folders?.isEmpty() == true) item(key = "empty") {
                        Text(stringResource(R.string.dest_no_folders), Modifier.padding(vertical = 16.dp), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
            val loc = at
            if (loc != null) {
                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FerryTonalButton(onClick = onClickLogged("new_folder") { nameError = null; naming = true },
                        modifier = Modifier.weight(1f).height(56.dp).testTag("new-folder")) {
                        Text(stringResource(R.string.dest_new_folder))
                    }
                    FerryButton(onClick = onClickLogged("send_here") {
                        AppGraph.event("dest", "root" to loc.root, "depth" to loc.parts.size, "result" to "chosen")
                        SendTarget.choose(pc, loc)
                        DestProbe.chooserOpen = false
                        logDialog("folder_chooser", "send_here")
                        onChosen(loc)
                    }, modifier = Modifier.weight(1f).height(56.dp).testTag("send-here")) {
                        Text(stringResource(R.string.dest_send_here))
                    }
                }
            }
        }
        if (naming && at != null) {
            NewFolderField(prefill, nameError, onCreate = { name ->
                val parent = at ?: return@NewFolderField
                scope.launch {
                    try {
                        val made = api.fsMkdir(parent, name)
                        AppGraph.event("fs.mkdir", "result" to if (made.existed) "existed" else "ok")
                        naming = false
                        at = FsLoc(parent.root, made.parts)
                        reload++
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppGraph.log("send", "mkdir: $e")
                        AppGraph.event("fs.mkdir", "result" to "failed")
                        nameError = (e as? FerryException.Http)?.serverMessage
                            ?: AppGraph.app.getString(R.string.dest_mkdir_failed)
                    }
                }
            }, onCancel = { naming = false })
        }
    }
}

/** New folder (M234): one field, prefilled and selected, so **Create** is one tap; typing stays possible. */
@Composable
private fun NewFolderField(prefill: String, error: String?, onCreate: (String) -> Unit, onCancel: () -> Unit) {
    LogDialog("new_folder")
    var value by remember { mutableStateOf(TextFieldValue(prefill, TextRange(0, prefill.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Box(Modifier.fillMaxSize().background(FerryTokens.scrim), contentAlignment = Alignment.Center) {
        Column(
            Modifier.padding(24.dp).fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh, FerryTokens.shapeL)
                .padding(20.dp).testTag("new-folder-field"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.dest_new_folder), style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(value, { value = it }, singleLine = true, isError = error != null,
                modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("new-folder-name"))
            if (error != null) Text(error, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("new-folder-error"))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onClickLogged("new_folder.cancel") { logDialog("new_folder", "cancel"); onCancel() }) {
                    Text(stringResource(R.string.cancel))
                }
                FerryButton(onClick = onClickLogged("new_folder.create") {
                    logDialog("new_folder", "create")
                    onCreate(value.text.trim())
                }, enabled = value.text.isNotBlank(), modifier = Modifier.testTag("new-folder-create")) {
                    Text(stringResource(R.string.dest_create))
                }
            }
        }
    }
}
