package app.ferry.ui.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.ferry.core.device.DeviceKey
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.HostPort
import app.ferry.ui.common.FerryListRow
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.overlay.FerryOverlay
import app.ferry.ui.overlay.OverlayButton

/**
 * The default PC (Ph32, M3): remembered globally by id, name and address, not per network (rule 12; the locator tries it first,
 * `PcLocator`), as Settings' list of found PCs does. Picked in **Send to** (Ph50) and **Look inside** (Ph51).
 */
object PcChoice {
    /** The default PC from now on; the caller connects to it. */
    fun remember(pc: DeviceKey, at: HostPort) {
        AppGraph.prefs.choosePc(pc, at)
        AppGraph.log("choose", "PC ${pc.name} at $at is the default now")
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
