package app.ferry.ui.phone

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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.ferry.R
import app.ferry.ui.common.About
import app.ferry.ui.common.PhoneTopBar
import app.ferry.ui.nav.Navigator

/** Settings › About (Ph19, A2, CP145): the About line with the running version and the third-party notices. */
@Composable
fun AboutScreen(nav: Navigator) {
    BackHandler(enabled = nav.stack.size > 1) { nav.pop() }
    val ctx = LocalContext.current
    val notices = remember { About.notices(ctx) }
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState())
            .padding(16.dp).testTag("about"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PhoneTopBar(stringResource(R.string.about_title), showBack = nav.stack.size > 1)
        Text(About.text(ctx), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("about-text"))
        HorizontalDivider()
        Text(stringResource(R.string.about_notices), style = MaterialTheme.typography.titleMedium)
        Text(notices, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("about-notices"))
    }
}
