package app.ferry.ui.phone.send

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.device.Device
import app.ferry.core.device.DeviceKey
import app.ferry.net.ConnectionState
import app.ferry.ui.common.FerryListRow
import app.ferry.ui.common.logDialog
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.overlay.FerryOverlay
import app.ferry.ui.overlay.OverlayButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Test hooks (Ph50): the sheet's rows as they are shown. */
object SendToProbe {
    @Volatile var rows: List<Device> = emptyList()
    @Volatile var names: List<String> = emptyList()
    @Volatile var ticked = -1
    @Volatile var open = false
}

/** The PC in use as a row, also before the first search. */
fun ConnectionState.pcRow(): Device? = (this as? ConnectionState.Connected)?.let {
    Device(it.key, Device.PC, it.api.base.host, it.api.base.port, it.info.version, it.info.capabilities)
}

fun deviceIcon(type: String): Int = when (type) {
    Device.PC -> R.drawable.ic_desktop_windows
    Device.TV -> R.drawable.ic_tv
    else -> R.drawable.ic_smartphone
}

/**
 * **Send to** (design §1.5, mockup `phone-send-to`): one row per device that can receive, the current one with the tick; under
 * the PC in use **Choose a folder on this PC…** ([onFolder], null = that PC takes no folders). While it is open it looks for
 * devices every 10 s; **Look again** looks at once. Back, Cancel and a tap beside it change nothing.
 */
@Composable
fun SendToSheet(to: SendToViewModel, conn: ConnectionState, onFolder: (() -> Unit)?, onClose: () -> Unit) {
    val found by AppGraph.devices.list.collectAsState()
    val chosen by to.device.collectAsState()
    val switching by to.switching.collectAsState()
    var round by remember { mutableIntStateOf(0) }
    var looking by remember { mutableStateOf(true) }
    LaunchedEffect(round) {
        while (true) {
            looking = true
            withContext(Dispatchers.IO) { AppGraph.devices.refresh() }
            looking = false
            delay(LOOK_EVERY_MS)
        }
    }
    val pc = conn.pcRow()
    val rows = SendTargetRule.rows(found, pc)
    val names = SendTargetRule.names(rows)
    val target: DeviceKey? = chosen?.key ?: switching ?: pc?.key
    val at = SendTargetRule.ticked(rows, target)
    SendToProbe.rows = rows
    SendToProbe.names = names
    SendToProbe.ticked = at
    androidx.compose.runtime.DisposableEffect(Unit) {
        SendToProbe.open = true
        onDispose { SendToProbe.open = false }
    }
    FerryOverlay(
        name = "send_to",
        title = stringResource(R.string.send_to_title),
        body = null,
        buttons = listOf(
            OverlayButton("send_to.cancel", stringResource(R.string.cancel), choice = "cancel", tag = "send-to-cancel") { onClose() },
            OverlayButton("send_to.look_again", stringResource(R.string.look_again), tag = "send-to-look-again") { round++ },
        ),
        dismiss = onClose,
        tag = "send-to",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(
                Modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp / 2).dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rows.forEachIndexed { i, d ->
                    FerryListRow(
                        names[i],
                        Modifier.testTag("send-to-row-$i"),
                        subtitle = where(d),
                        icon = deviceIcon(d.type),
                        selected = i == at,
                        onClick = onClickLogged("send_to.device") {
                            logDialog("send_to", d.type)
                            to.choose(d)
                            onClose()
                        },
                    )
                    if (i == at && d.key.key == pc?.key?.key && onFolder != null) {
                        TextButton(onClick = onClickLogged("send_to.folder") {
                            logDialog("send_to", "folder")
                            onClose()
                            onFolder()
                        }, Modifier.padding(start = 40.dp).testTag("send-to-folder")) {
                            Text(stringResource(R.string.send_to_folder), style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
            }
            // always there, so that nothing moves when the search ends
            if (looking) LinearProgressIndicator(Modifier.fillMaxWidth().heightIn(max = 4.dp)) else androidx.compose.foundation.layout.Spacer(Modifier.heightIn(min = 4.dp))
            Text(stringResource(R.string.send_to_phones_note), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private const val LOOK_EVERY_MS = 10_000L

/** The second line of a row: where the files will be found there. */
@Composable
private fun where(d: Device): String = when (d.type) {
    Device.PC -> stringResource(R.string.send_to_pc, SendTarget.label(SendTarget.chosen(d.key), stringResource(R.string.dest_inbox), stringResource(R.string.dest_outbox)))
    Device.TV -> stringResource(R.string.send_to_tv)
    else -> stringResource(R.string.send_to_phone)
}
