package app.ferry.ui.tv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.ferry.R
import app.ferry.net.ConnectionState
import app.ferry.ui.common.LogScreen
import app.ferry.ui.common.StatusDot
import app.ferry.ui.common.statusText
import app.ferry.ui.nav.Navigator
import app.ferry.ui.nav.Screen
import app.ferry.ui.theme.FerryTokens
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background

/**
 * TV layout root (design §5.1, plan §4.9): the top screen of the back stack. Home (or "PC not found") has the
 * overscan padding [A25] and the header; the Player is full screen. Back on Home finishes the activity. A cast from the
 * phone (Ph9) is drawn instead of all of it while it lasts.
 */
@Composable
fun TvRoot(nav: Navigator, vm: TvViewModel = viewModel()) {
    val conn by vm.connection.collectAsState()
    val cast by CastSinkImpl.show.collectAsState()
    Surface(Modifier.fillMaxSize().background(FerryTokens.tvBackground).testTag("tv-root"), color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurface) {
        val showing = cast
        // A cast from the phone shows on top of whatever is showing (design §5.5); Back ends it (B78).
        if (showing != null) {
            LogScreen("tv_cast")
            key(showing.id) { TvCastScreen(showing) }
        } else when (val s = nav.current) {
            is Screen.TvPlayer -> TvPlaylistPlayer(s) { nav.pop() }
            is Screen.TvViewer -> TvViewerScreen(s, onBack = { nav.pop() })
            is Screen.TvDoc -> app.ferry.ui.reader.tv.TvDocScreen(s) { nav.pop() }
            is Screen.TvBook -> app.ferry.ui.reader.tv.TvBookScreen(s) { nav.pop() }
            Screen.TvExplorer -> {
                val c = conn
                val o = TvLook.other.collectAsState().value
                if (o != null) { // 2.3 Ph54: another device; it needs no PC
                    app.ferry.ui.tv.explorer.TvExplorerScreen(app.ferry.ui.tv.explorer.TvLooked(o.device.key.name, o.api, false, o.gone), nav)
                } else if (c is ConnectionState.Connected) {
                    app.ferry.ui.tv.explorer.TvExplorerScreen(app.ferry.ui.tv.explorer.TvLooked(c.name, app.ferry.ui.phone.pc.PcExplorer.api(c), true), nav)
                } else { // the PC went away: back to the home, which says so (B19 rules there)
                    androidx.compose.runtime.LaunchedEffect(Unit) { nav.pop() }
                }
            }
            else -> Column(
                Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 27.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                val noPc = conn !is ConnectionState.Connected && conn != ConnectionState.Looking
                if (noPc) TvNoPcHeader() else TvHeader(conn)
                when (val c = conn) {
                    is ConnectionState.Connected -> TvHomeScreen(vm, c, nav)
                    ConnectionState.Looking -> Text(statusText(c), style = MaterialTheme.typography.titleLarge)
                    else -> TvNoPcHome(vm, c, nav)
                }
            }
        }
        TvCopyOverlay() // Ph32 (M2): a copy / Ferry update from a phone, over whatever is showing
        TvNameOverlay() // 2.3 Ph53
        TvSendOverlay() // 2.3 Ph54
        TvSendBar()
        TvArrivedBar()
        TvMenu.Overlay() // Ph17a (M22): the Menu over whatever is showing; composed last, so its Back comes first
    }
}

/** Ph17b (T9, H73): the TV without a PC is ready for the phone; the PC part is one card below. */
@Composable
private fun TvNoPcHeader() {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            stringResource(R.string.tv_ready_title),
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.testTag("tv-no-pc-header"),
        )
        TvIdentityLine()
    }
}

/**
 * 2.2 header (CO19, M236(e), mockup `tv-home`): the "Ferry" wordmark, the status chip (green dot "Connected to
 * <PC>", amber while looking) and the clock (updated every 20 s).
 */
@Composable
private fun TvHeader(conn: ConnectionState) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.app_name),
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.testTag("tv-header"),
        )
        Spacer(Modifier.width(20.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.background(MaterialTheme.colorScheme.surfaceVariant, FerryTokens.shapeXl)
                .padding(horizontal = 18.dp, vertical = 8.dp).testTag("tv-status-chip"),
        ) {
            StatusDot(conn, 14.dp)
            Spacer(Modifier.width(10.dp))
            Text(statusText(conn), style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.weight(1f))
        TvClock()
    }
}

@Composable
private fun TvClock() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var now by androidx.compose.runtime.remember { androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis()) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(20_000)
            now = System.currentTimeMillis()
        }
    }
    Text(
        android.text.format.DateFormat.getTimeFormat(ctx).format(java.util.Date(now)),
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("tv-clock"),
    )
}
