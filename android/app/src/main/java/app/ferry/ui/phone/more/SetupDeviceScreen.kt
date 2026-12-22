package app.ferry.ui.phone.more

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.setup.PcZipFetch
import app.ferry.net.ConnectionState
import app.ferry.setup.SetupHost
import app.ferry.ui.common.FerryButton
import app.ferry.ui.common.FerryListRow
import app.ferry.ui.common.LogError
import app.ferry.ui.common.PhoneTopBar
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.nav.Navigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Ph32 (M1, M225, design §6.5): More › Set up another device (`Screen.SetupDevice`, log `setup_device`; More row tap
 * `more.setup`). I-P `SetupServerTest`, `BackEverywhereTest` row.
 * The setup server runs only while this screen is shown (rule 8): started on entry, closed on leave.
 */
@Composable
fun SetupDeviceScreen(nav: Navigator) {
    BackHandler(enabled = nav.stack.size > 1) { nav.pop() }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val conn by AppGraph.connection.state.collectAsState()
    var port by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var ip by remember { mutableStateOf<String?>(null) }
    var choice by remember { mutableStateOf<String?>(null) } // pc | tv | phone
    var hasZip by remember { mutableStateOf(false) }
    var hasApk by remember { mutableStateOf(true) }
    var fetching by remember { mutableStateOf(false) }
    var fetchFailed by remember { mutableStateOf(false) }

    suspend fun restart() {
        val (p, zip, apk, addr) = withContext(Dispatchers.IO) {
            val p = SetupHost.start(ctx.applicationContext)
            Quad(p, SetupHost.store(ctx).servable() != null, SetupHost.ownApk(ctx) != null, AppGraph.homeNetworks.homeAddress())
        }
        port = p ?: 0
        failed = p == null
        hasZip = zip
        hasApk = apk
        ip = addr
    }

    DisposableEffect(Unit) {
        SetupHost.wanted = true
        scope.launch { restart() }
        onDispose {
            SetupHost.wanted = false
            SetupHost.stop()
        }
    }

    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState())
            .padding(16.dp).testTag("setup-device"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PhoneTopBar(stringResource(R.string.setup_title), showBack = nav.stack.size > 1)
        FerryListRow(stringResource(R.string.setup_pc), Modifier.testTag("setup-pc"), onClick = onClickLogged("setup.pc") { choice = "pc" })
        FerryListRow(stringResource(R.string.setup_tv), Modifier.testTag("setup-tv"), onClick = onClickLogged("setup.tv") { choice = "tv" })
        FerryListRow(stringResource(R.string.setup_phone), Modifier.testTag("setup-phone"), onClick = onClickLogged("setup.phone") { choice = "phone" })
        val addr = ip?.let { if (port > 0) "$it:$port" else null }
        when {
            failed -> Err(stringResource(R.string.setup_cant_start))
            choice == null -> Unit
            addr == null -> Err(stringResource(R.string.setup_no_wifi))
            choice != "pc" && !hasApk -> Err(stringResource(R.string.setup_split_apk))
            choice == "tv" -> Big(stringResource(R.string.setup_tv_hint), "$addr/tv", "setup-address")
            choice == "phone" -> Big(stringResource(R.string.setup_phone_hint), addr, "setup-address")
            hasZip -> Big(stringResource(R.string.setup_pc_hint), addr, "setup-address")
            else -> {
                FerryButton(
                    onClick = onClickLogged("setup.get_pc_zip") {
                        fetching = true
                        fetchFailed = false
                        val pc = (conn as? ConnectionState.Connected)?.api?.base
                        scope.launch {
                            val r = withContext(Dispatchers.IO) {
                                if (pc != null) {
                                    val fromPc = SetupHost.getPcZipFromPc(ctx, "http://${pc.host}:${pc.port}")
                                    if (fromPc is PcZipFetch.Result.Ok) fromPc else SetupHost.getPcZipFromGitHub(ctx)
                                } else {
                                    SetupHost.getPcZipFromGitHub(ctx)
                                }
                            }
                            fetching = false
                            fetchFailed = r !is PcZipFetch.Result.Ok
                            restart() // the server serves the zip it was started with (M225 check at start)
                        }
                    },
                    Modifier.testTag("setup-get-pc-zip"),
                    enabled = !fetching,
                ) { Text(stringResource(if (fetching) R.string.setup_getting_pc_zip else R.string.setup_get_pc_zip)) }
                if (fetchFailed) Err(stringResource(R.string.setup_pc_zip_offline))
            }
        }
    }
}

/** A message on screen that is also logged (`err.shown`). */
@Composable
private fun Err(text: String) {
    LogError(text)
    Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("setup-message"))
}

private data class Quad(val port: Int?, val zip: Boolean, val apk: Boolean, val ip: String?)

@Composable
private fun Big(hint: String, address: String, tag: String) {
    Text(hint, style = MaterialTheme.typography.titleMedium)
    Text(address, fontSize = 34.sp, fontWeight = FontWeight.Bold, modifier = Modifier.testTag(tag))
}
