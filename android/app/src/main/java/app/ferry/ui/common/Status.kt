package app.ferry.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.net.ConnectionState
import app.ferry.ui.theme.FerryPalette
import app.ferry.ui.theme.FerryTokens

/** The status line for Home and the TV header (plan §4.12). */
@Composable
fun statusText(s: ConnectionState): String = when (s) {
    // B19: "Looking for <PC>…" (the PC found last) until the PC was unreachable for 10 s.
    ConnectionState.Looking -> AppGraph.prefs.lastPcName?.let { stringResource(R.string.status_looking_name, it) } ?: stringResource(R.string.status_looking)
    is ConnectionState.Connected -> stringResource(R.string.status_connected, s.name)
    // The TV says "this TV", the phone "this phone" (Ph10 carry note).
    is ConnectionState.NotFound -> stringResource(if (AppGraph.isTv) R.string.status_not_found_tv else R.string.status_not_found)
    ConnectionState.NoWifi -> stringResource(if (AppGraph.isTv) R.string.status_no_wifi_tv else R.string.status_no_wifi)
    is ConnectionState.OldPc -> stringResource(R.string.status_old_pc)
    is ConnectionState.NotHome -> stringResource(if (AppGraph.isTv) R.string.status_not_home_tv else R.string.status_not_home, s.name)
}

fun statusColor(s: ConnectionState): Color = when (s) {
    is ConnectionState.Connected -> FerryTokens.success
    ConnectionState.Looking -> Color(FerryPalette.onSurfaceVariant)
    else -> Color(FerryPalette.error)
}

@Composable
fun StatusDot(s: ConnectionState, size: Dp = 12.dp) {
    Box(Modifier.size(size).background(statusColor(s), CircleShape))
}
