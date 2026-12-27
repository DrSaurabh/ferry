package app.ferry.ui.tv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.net.ConnectionState
import app.ferry.ui.common.requestFocusSoon
import app.ferry.ui.nav.Navigator
import app.ferry.ui.nav.Screen

/**
 * The TV home without a PC (Ph17b, Ph32): "Can't find your PC", and what needs none: 2.3 Ph54 **Look inside** with the phones and TVs
 * that show their files, and From other devices. After a file, a folder or the device list the focus is on the same card again.
 */
@Composable
fun TvNoPcHome(vm: TvViewModel, conn: ConnectionState, nav: Navigator) {
    val ctx = LocalContext.current
    val look = tvLookCards(conn, ctx.resources)
    val requesters = remember { mutableMapOf<String, FocusRequester>() }
    var focused by remember { mutableStateOf<String?>(null) }
    val back = remember { vm.noPcCard.also { vm.noPcCard = null } }
    val choosing by TvSend.choosing.collectAsState()
    var sent by remember { mutableStateOf<String?>(null) }
    suspend fun focus(key: String) = requestFocusSoon(requesters.getOrPut(key) { FocusRequester() }) { focused == key }
    LaunchedEffect(Unit) { back?.let { focus(it) } }
    LaunchedEffect(choosing) {
        val f = choosing
        if (f != null) sent = "r:" + f.name else sent?.let { focus(it) }
    }
    fun card(key: String) = Modifier.focusRequester(requesters.getOrPut(key) { FocusRequester() })
        .onFocusChanged { if (it.hasFocus) focused = key else if (focused == key) focused = null }

    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        TvPcNotFound(vm, conn, takeFocus = back == null)
        if (look.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.look_inside_title), style = MaterialTheme.typography.titleMedium)
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier.testTag("row-pc"),
            ) {
                itemsIndexed(look, key = { _, c -> c.key }) { i, c ->
                    TvCard("tv_home.browse", card(c.key).testTag("card-pc-$i"), c.title, c.sub, {}) {
                        AppGraph.event("card.ok", "kind" to "browse", "opened" to "tv_explorer")
                        vm.noPcCard = c.key
                        TvLook.choose(c.device, inUse = null)
                        nav.push(Screen.TvExplorer)
                    }
                }
            }
        }
        TvFromPhonesRow(nav, ::card) { vm.noPcCard = it }
    }
}
