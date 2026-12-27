package app.ferry.ui.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.ferry.core.device.DeviceKey
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.discovery.ChooserDefault
import app.ferry.core.HostPort
import app.ferry.core.model.Peer
import app.ferry.net.ConnectionState
import app.ferry.ui.common.FerryChip
import app.ferry.ui.common.FerryListRow
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.overlay.FerryOverlay
import app.ferry.ui.overlay.OverlayButton
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Ph32 (M3, design §6.6, B389): several PCs at home. A quiet broadcast when the PC tab shows (at most every
 * [SCAN_MS]) keeps [found]; with more than one PC ([ChooserDefault.showsChooser]) a "PC: <name> ▾" chip opens the
 * chooser (the Send tab has the sheet **Send to** since Ph50). The choice is the default from then on — remembered globally by id, name and address, not per network
 * (rule 12; the locator tries it first, `PcLocator`), as Settings' list of found PCs does.
 */
object PcChoice {
    const val SCAN_MS = 60_000L
    val found = MutableStateFlow<List<Peer>>(emptyList())
    @Volatile private var lastScan = 0L

    suspend fun scanIfStale() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastScan != 0L && now - lastScan < SCAN_MS) return
        lastScan = now
        found.value = AppGraph.connection.discoverPcs().distinctBy { it.id ?: it.name } // two PCs may have one name (2.3)
    }

    /** The person picked [p]: remembered (id, name, address; a typed address is dropped) and connected to. */
    fun choose(p: Peer) {
        remember(DeviceKey.of(p.id, p.name), HostPort(p.host, p.port))
        AppGraph.connection.refresh()
    }

    /** The default PC from now on; the caller connects to it. */
    fun remember(pc: DeviceKey, at: HostPort) {
        AppGraph.prefs.choosePc(pc, at)
        AppGraph.log("choose", "PC ${pc.name} at $at is the default now")
    }
}

/** "PC: Home-PC ▾" (PC tab): only when more than one PC answered. [where] = `pc`. */
@Composable
fun PcChooserChip(where: String) {
    LaunchedEffect(Unit) { PcChoice.scanIfStale() }
    val found by PcChoice.found.collectAsState()
    val conn by AppGraph.connection.state.collectAsState()
    if (!ChooserDefault.showsChooser(found)) return
    var open by remember { mutableStateOf(false) }
    val name = (conn as? ConnectionState.Connected)?.name ?: stringResource(R.string.choose_pc_none)
    FerryChip(
        selected = false,
        onClick = onClickLogged("$where.choose_pc") { open = true },
        label = stringResource(R.string.choose_pc_chip, name) + " ▾",
        modifier = Modifier.testTag("pc-chooser-chip"),
    )
    if (open) {
        val labels = ChooserDefault.labels(found, { it.name }, { it.host })
        val now = (conn as? ConnectionState.Connected)?.key
        ChooserOverlay(
            "pc_chooser", stringResource(R.string.choose_pc_title), labels,
            current = labels.getOrNull(found.indexOfFirst { now != null && now.fits(it.id, it.name) }),
            onPick = { i -> PcChoice.choose(found[i]) }, onClose = { open = false },
        )
    }
}

/**
 * M3: the chooser sheet (an in-window overlay, B13): one row per device by name (the current one marked), Cancel.
 * Back / Cancel change nothing (M233).
 */
@Composable
fun ChooserOverlay(name: String, title: String, names: List<String>, current: String?, onPick: (Int) -> Unit, onClose: () -> Unit) {
    val here = stringResource(R.string.choose_current)
    FerryOverlay(
        name = name,
        title = title,
        body = null,
        buttons = listOf(OverlayButton("$name.cancel", stringResource(R.string.cancel), choice = "cancel") { onClose() }),
        dismiss = onClose,
        tag = name.replace('_', '-'),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            names.forEachIndexed { i, n ->
                FerryListRow(
                    n,
                    Modifier.testTag("$name-$i"),
                    subtitle = if (n == current) here else null,
                    onClick = onClickLogged("$name.pick") {
                        app.ferry.ui.common.logDialog(name, "pick")
                        onPick(i)
                        onClose()
                    },
                )
            }
        }
    }
}
