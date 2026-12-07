package app.ferry.ui.phone

import app.ferry.ui.common.LogDialog
import app.ferry.ui.common.logDialog
import app.ferry.ui.common.onClickLogged
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import app.ferry.R

/**
 * "Ferry isn't allowed to read photo locations. Allow / Send without location" (design §4.3, plan §4.3) [H19]. Shown
 * by the screen that called `SendCoordinator.prepare()` (picker, "Send other files", share activity) before anything
 * is queued [PB5]: Allow → request ACCESS_MEDIA_LOCATION and prepare again; Send without location →
 * `SendCoordinator.withoutLocation()`.
 */
@Composable
fun LocationChoiceDialog(
    onAllow: () -> Unit,
    onWithoutLocation: () -> Unit,
    onDismiss: () -> Unit,
    /** Allow was already tried without success (audit O1): explain the Settings path and offer **Open Settings**. */
    settings: Boolean = false,
    onOpenSettings: () -> Unit = {},
) {
    val name = if (settings) "location_settings" else "location"
    app.ferry.ui.overlay.FerryOverlay(
        name = name,
        title = null,
        body = stringResource(if (settings) R.string.location_settings else R.string.location_dialog),
        buttons = listOf(
            if (settings) app.ferry.ui.overlay.OverlayButton("location.open_settings", stringResource(R.string.open_settings), choice = "open_settings", tag = "location-open-settings") { onOpenSettings() }
            else app.ferry.ui.overlay.OverlayButton("location.allow", stringResource(R.string.location_allow), choice = "allow", tag = "location-allow") { onAllow() },
            app.ferry.ui.overlay.OverlayButton("location.without", stringResource(R.string.location_without), choice = "without", tag = "location-without") { onWithoutLocation() },
        ),
        dismiss = onDismiss,
        tag = if (settings) "location-dialog-settings" else "location-dialog",
    )
}
