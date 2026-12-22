package app.ferry.ui.phone.more

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.ferry.AppGraph
import app.ferry.BuildConfig
import app.ferry.R
import app.ferry.net.ConnectionState
import app.ferry.ui.common.FerryListRow
import app.ferry.ui.common.LogError
import app.ferry.ui.common.UpdateBanner
import app.ferry.ui.common.WrongDialog
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.nav.Navigator
import app.ferry.ui.nav.Screen

/**
 * The More tab (N1, design §2.2, mockup `phone-more`): **Something's wrong** (top) · Update (when available, the
 * 2.1 update banner, with the dot on the tab) · Settings · Guide (CO9: the PC's `/guide` in the browser, or "Connect
 * to your PC to open the guide") · About. Ph32 (M1): "Set up another device" under Something's wrong.
 */
@Composable
fun MoreScreen(nav: Navigator) {
    val ctx = LocalContext.current
    val update by AppGraph.update.collectAsState()
    val conn by AppGraph.connection.state.collectAsState()
    var wrong by remember { mutableStateOf(false) }
    var guideOffline by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState())
            .padding(16.dp).testTag("more"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.tab_more), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(vertical = 8.dp))
        FerryListRow(
            stringResource(R.string.wrong_menu),
            Modifier.testTag("more-wrong"),
            subtitle = stringResource(R.string.more_wrong_sub),
            icon = R.drawable.ic_bug_report,
            onClick = onClickLogged("more.wrong") { wrong = true },
        )
        FerryListRow(
            stringResource(R.string.setup_title),
            Modifier.testTag("more-setup"),
            subtitle = stringResource(R.string.more_setup_sub),
            icon = R.drawable.ic_person,
            onClick = onClickLogged("more.setup") { nav.push(Screen.SetupDevice) },
            trailing = { Chevron() },
        )
        UpdateBanner(update)
        FerryListRow(
            stringResource(R.string.btn_settings),
            Modifier.testTag("more-settings"),
            subtitle = stringResource(R.string.more_settings_sub),
            icon = R.drawable.ic_settings,
            onClick = onClickLogged("more.settings") { nav.push(Screen.Settings) },
            trailing = { Chevron() },
        )
        FerryListRow(
            stringResource(R.string.more_guide),
            Modifier.testTag("more-guide"),
            subtitle = stringResource(if (guideOffline) R.string.more_guide_offline else R.string.more_guide_sub),
            icon = R.drawable.ic_help,
            onClick = onClickLogged("more.guide") {
                val pc = (conn as? ConnectionState.Connected)?.api?.base
                if (pc == null) {
                    guideOffline = true
                    return@onClickLogged
                }
                guideOffline = false
                try {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://${pc.host}:${pc.port}/guide")))
                } catch (e: Exception) { // no browser
                    AppGraph.log("more", "guide not opened: $e")
                    guideOffline = true
                }
            },
            trailing = { Chevron() },
        )
        if (guideOffline) LogError(stringResource(R.string.more_guide_offline))
        FerryListRow(
            stringResource(R.string.about_title),
            Modifier.testTag("more-about"),
            subtitle = stringResource(R.string.more_about_sub, BuildConfig.VERSION_NAME),
            icon = R.drawable.ic_info,
            onClick = onClickLogged("more.about") { nav.push(Screen.About) },
            trailing = { Chevron() },
        )
    }
    if (wrong) WrongDialog("more") { wrong = false }
}

@Composable
private fun Chevron() {
    Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
}
