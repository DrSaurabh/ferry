package app.ferry.ui.phone

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.share.ReceiveNotices
import app.ferry.ui.common.FerryIconButton
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.theme.FerryTokens

/** The words of one sender's files, the same in the bar and in the notification (design §3.2). */
object ReceiveText {
    fun from(res: Resources, name: String): String = name.ifEmpty { res.getString(R.string.received_unknown) }

    fun of(res: Resources, n: ReceiveNotices.Notice): String {
        val who = from(res, n.from)
        return when {
            !n.receiving -> res.getQuantityString(R.plurals.received_files, n.arrived, n.arrived, who)
            n.total > 0 -> res.getString(R.string.receiving_n, who, n.current, n.total)
            else -> res.getString(R.string.receiving, who)
        }
    }
}

/**
 * 2.3 (design §3.2): the bar at the bottom of Ferry while another device sends, and what arrived until he has looked
 * (**Show** → the list Received) or closed the line. [atBottom]: nothing is below it, so it keeps clear of Android's own bar.
 */
@Composable
fun ReceiveBar(notices: List<ReceiveNotices.Notice>, atBottom: Boolean, onShow: () -> Unit) {
    val res = LocalContext.current.resources
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth().testTag("receive-bar")) {
        Column(if (atBottom) Modifier.windowInsetsPadding(NavigationBarDefaults.windowInsets) else Modifier) {
            for (n in notices.takeLast(3)) Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = FerryTokens.space16, end = FerryTokens.space4),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(FerryTokens.space8),
            ) {
                Icon(painterResource(R.drawable.ic_download), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(ReceiveText.of(res, n), Modifier.weight(1f).padding(vertical = FerryTokens.space8), style = MaterialTheme.typography.titleSmall)
                if (!n.receiving) {
                    TextButton(onClick = onClickLogged("receive.show", onShow), Modifier.testTag("receive-show")) {
                        Text(stringResource(R.string.received_show))
                    }
                    FerryIconButton(onClickLogged("receive.close") { AppGraph.share.seen(n.from) }, R.drawable.ic_close,
                        stringResource(R.string.dest_close), modifier = Modifier.testTag("receive-close"))
                }
            }
        }
    }
}
