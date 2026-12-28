package app.ferry.ui.phone.pc

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.device.Device
import app.ferry.core.device.DeviceKey
import app.ferry.core.device.Devices
import app.ferry.core.fs.FsLoc
import app.ferry.core.net.FerryApi
import app.ferry.core.net.FerryException
import app.ferry.net.ConnectionState
import app.ferry.ui.common.FerryButton
import app.ferry.ui.common.FerryChip
import app.ferry.ui.common.FerryTonalButton
import app.ferry.ui.common.LogError
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.nav.Navigator
import app.ferry.ui.nav.Screen
import app.ferry.ui.phone.PcChoice
import app.ferry.ui.phone.send.DeviceSheet
import app.ferry.ui.phone.send.LookProbe
import app.ferry.ui.phone.send.SendTargetRule
import app.ferry.ui.phone.send.pcRow
import app.ferry.ui.theme.FerryTokens
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 2.3 Ph51 (design §1.6): which device the Devices tab looks into. A PC that is picked becomes the default PC, as in 2.2. **A
 * phone or TV only for this use of Ferry** (30 minutes, [SendTargetRule.back]); it has nothing to do with where the Send tab
 * sends. Only looking: nothing here changes anything on the other device.
 */
class LookViewModel : ViewModel() {
    /** A phone or TV that is looked into. No [api] yet and not [gone] = it is being looked for. */
    data class Other(val device: Device, val api: FerryApi? = null, val gone: Boolean = false)

    private val _other = MutableStateFlow<Other?>(null)

    /** null = the PC in use. */
    val other: StateFlow<Other?> = _other.asStateFlow()

    private val _switching = MutableStateFlow<DeviceKey?>(null)

    /** A PC that was just picked and is being connected to: nothing of the PC before is shown under its name. */
    val switching: StateFlow<DeviceKey?> = _switching.asStateFlow()

    /** "3 picks cleared · Undo": where they were. */
    class Picks(val device: Device, val stack: List<Screen.PcFolder>, val names: Set<String>)
    val undo = MutableStateFlow<Picks?>(null)

    private var job: Job? = null
    private var leftAt: Long? = null

    fun choose(d: Device) {
        AppGraph.event("device", "event" to "chosen", "id" to Devices.short(d.key), "type" to d.type)
        job?.cancel()
        _switching.value = null
        if (d.type != Device.PC) {
            _other.value = Other(d)
            look()
            return
        }
        _other.value = null
        PcChoice.remember(d.key, d.address)
        if ((AppGraph.connection.state.value as? ConnectionState.Connected)?.key?.key == d.key.key) return
        _switching.value = d.key
        job = viewModelScope.launch {
            try {
                AppGraph.connection.resetRetry()
                AppGraph.connection.relocate()
            } finally {
                if (_switching.value === d.key) _switching.value = null
            }
        }
    }

    /** Looks for the chosen phone or TV, and for no other: at its address, then by a broadcast (rule 0: found by its id). */
    fun look() {
        val o = _other.value ?: return
        _other.value = Other(o.device)
        job?.cancel()
        job = viewModelScope.launch {
            val b = AppGraph.devices.find(o.device.key)
            if (_other.value?.device?.key?.key != o.device.key.key) return@launch
            if (b == null) gone(o.device) else _other.value = Other(o.device, b.api)
        }
    }

    /** [api] failed with [e]: if that says the device isn't there, it is gone until someone looks again. */
    fun failed(api: FerryApi, e: Exception) {
        val o = _other.value ?: return
        if (o.api === api && LookRule.gone(e)) gone(o.device)
    }

    private fun gone(d: Device) {
        _other.value = Other(d, gone = true)
        AppGraph.event("device", "event" to "gone", "id" to Devices.short(d.key), "type" to d.type, "in_use" to "yes")
    }

    fun left(nowMs: Long) { leftAt = nowMs }

    /** Never while files are ticked, as on the Send tab. */
    fun back(nowMs: Long, picking: Boolean) {
        val away = nowMs - (leftAt ?: return)
        leftAt = null
        if (_other.value == null || SendTargetRule.back(away, picking) != SendTargetRule.Back.ThePc) return
        job?.cancel()
        _other.value = null
        AppGraph.log("pc", "the PC is looked into again")
    }
}

/** Pure (`LookRuleTest`). */
object LookRule {
    /** Did the device stop answering? A refusal (403, 404) is an answer. */
    fun gone(e: Exception): Boolean = e is FerryException.Unreachable || e is FerryException.ConnectionLost ||
        e is FerryException.Timeout || e is FerryException.Closed || e is FerryException.WrongDevice

    /** The rows of the sheet: the PC in use first, then every device that shows its files, in the order they were found. */
    fun rows(found: List<Device>, pc: Device?): List<Device> =
        listOfNotNull(pc?.takeIf { it.canBrowse }) + found.filter { it.canBrowse && it.key.key != pc?.key?.key }

    /** Design §3.4: what the looking device says about a place; null = nothing to say. [root] = null for the list of places. */
    fun note(code: String?, root: String?): Int? = when (code) {
        "own_files_only" -> R.string.look_note_own_files
        "partial" -> R.string.look_note_partial
        "no_access" -> if (root == "downloads") R.string.look_note_no_files else R.string.look_note_no_photos
        "no_location" -> R.string.look_note_no_location
        else -> null
    }

    /** Design §6: why a shortcut isn't followed. */
    fun shortcut(reason: String, drive: String?): Int = when (reason) {
        "program" -> R.string.shortcut_program
        "network" -> R.string.shortcut_network
        "no_drive" -> if (drive.isNullOrBlank()) R.string.shortcut_unreadable else R.string.shortcut_no_drive
        "missing" -> R.string.shortcut_missing
        "closed" -> R.string.shortcut_closed
        "web" -> R.string.shortcut_web
        else -> R.string.shortcut_unreadable
    }
}

/** What one screen of the Devices tab shows: the device and the way to it ([api] null = not (yet) there). */
class Looked(val key: DeviceKey?, val api: FerryApi?, val device: Device?, val isPc: Boolean, val gone: Boolean = false) {
    val name: String get() = key?.name.orEmpty()
}

/** [device] = whose folder the screen is (null = the PC in use), or [any]: the one that is looked into now. */
@Composable
fun looked(look: LookViewModel, conn: ConnectionState, device: DeviceKey?, any: Boolean = false): Looked {
    val other by look.other.collectAsState()
    val switching by look.switching.collectAsState()
    val o = other
    if (o != null && (any || device != null && o.device.key.key == device.key)) return Looked(o.device.key, o.api, o.device, false, o.gone)
    if (device != null && !any) return Looked(device, null, null, false) // left behind: the screen closes itself
    val pc = switching
    if (pc != null) return Looked(pc, null, null, true)
    return Looked(PcExplorer.device(conn), PcExplorer.api(conn), conn.pcRow(), true)
}

/**
 * "Mia's phone ▾" (design §1.6): on the places and in every folder; it opens **Look inside**. Another device starts at its
 * places; ticks don't come along, but **Undo** brings them back.
 */
@Composable
fun DeviceChip(nav: Navigator, look: LookViewModel, now: Looked, conn: ConnectionState, picks: Set<String> = emptySet()) {
    var open by remember { mutableStateOf(false) }
    FerryChip(
        selected = !now.isPc,
        onClick = onClickLogged("pc.device") { open = true },
        label = now.name.ifBlank { stringResource(R.string.look_choose) } + " ▾",
        modifier = Modifier.testTag("device-chip"),
    )
    if (open) LookInsideSheet(now, conn, onClose = { open = false }) { d ->
        if (d.key.key == now.key?.key && !now.gone) return@LookInsideSheet
        val before = now.device
        look.undo.value = if (picks.isEmpty() || before == null) null
            else LookViewModel.Picks(before, nav.stack.filterIsInstance<Screen.PcFolder>(), picks)
        look.choose(d)
        while (nav.stack.size > 1 && nav.pop("device")) Unit
    }
}

/** **Look inside**: one row per device that shows its files; the rest as **Send to**. */
@Composable
private fun LookInsideSheet(now: Looked, conn: ConnectionState, onClose: () -> Unit, onPick: (Device) -> Unit) {
    val found by AppGraph.devices.list.collectAsState()
    DeviceSheet(
        name = "look_inside", title = stringResource(R.string.look_inside_title), tag = "look-inside", probe = LookProbe,
        rows = LookRule.rows(found, conn.pcRow()), target = now.key, onPick = onPick, onClose = onClose,
    )
}

/** "Mia's phone doesn't answer. …" with **Look again** and **Choose another device**. */
@Composable
fun DeviceGone(nav: Navigator, look: LookViewModel, now: Looked, conn: ConnectionState, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    val words = stringResource(R.string.look_gone, now.name)
    LogError(words)
    Column(modifier.fillMaxWidth().padding(vertical = 16.dp).testTag("device-gone"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(words, style = MaterialTheme.typography.bodyLarge)
        FerryButton(onClick = onClickLogged("pc.look_again") { look.look() }) { Text(stringResource(R.string.try_again)) }
        FerryTonalButton(onClick = onClickLogged("pc.other_device") { open = true }) { Text(stringResource(R.string.look_other)) }
    }
    if (open) LookInsideSheet(now, conn, onClose = { open = false }) { d ->
        look.choose(d)
        while (nav.stack.size > 1 && nav.pop("device")) Unit
    }
}

/** A place that couldn't be listed, with **Try again** (CO309): the device answers, but was busy or has moved the folder. */
@Composable
fun CantOpen(text: Int, modifier: Modifier = Modifier, again: () -> Unit) {
    val words = stringResource(text)
    LogError(words)
    Column(modifier.fillMaxWidth().testTag("pc-cant-open"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(words, style = MaterialTheme.typography.bodyLarge)
        FerryTonalButton(onClick = onClickLogged("pc.open_again", again), modifier = Modifier.testTag("pc-open-again")) { Text(stringResource(R.string.try_again)) }
    }
}

/** What the other device can't show, and why (design §3.4). */
@Composable
fun LookNote(code: String?, root: String?, modifier: Modifier = Modifier) {
    val text = LookRule.note(code, root) ?: return
    Row(modifier.fillMaxWidth().padding(vertical = 4.dp)
        .background(MaterialTheme.colorScheme.surfaceContainer, FerryTokens.shapeM).padding(12.dp).testTag("look-note"),
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(painterResource(R.drawable.ic_info), contentDescription = null, tint = FerryTokens.warning)
        Text(stringResource(text), style = MaterialTheme.typography.bodyMedium)
    }
}
