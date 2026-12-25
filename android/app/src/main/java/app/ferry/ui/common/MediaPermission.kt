package app.ferry.ui.common

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.ui.theme.FerryTokens

/** The media access Ferry has now (Full / Partial "Select photos" / None), from the granted permissions (plan §4.6). */
fun mediaAccess(ctx: Context): MediaAccess {
    val sdk = Build.VERSION.SDK_INT
    val granted = PermissionPlanner.mediaPermissions(sdk)
        .filter { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }.toSet()
    return PermissionPlanner.access(granted, sdk)
}

/** Ferry's page in system Settings (permissions live there) — the fallback after two refusals and for "Allow all". */
fun openAppSettings(ctx: Context) {
    try {
        ctx.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    } catch (e: Exception) {
        AppGraph.log("perm", "can't open app settings: $e")
    }
}

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/**
 * 2.3 (design §3.2): [save] now, or after Android's question for the storage permission (7.1 to 9 only; a phone that lets
 * Ferry read photos already gives it without asking). Refused: the download runs anyway and its row says why it failed.
 */
fun withSavePermission(ctx: Context, save: () -> Unit) {
    val activity = ctx.findActivity() as? androidx.activity.ComponentActivity
    if (app.ferry.media.DownloadSinks.mayWrite(ctx) || activity == null) return save()
    var question: androidx.activity.result.ActivityResultLauncher<String>? = null
    val q = activity.activityResultRegistry.register("save_permission", ActivityResultContracts.RequestPermission()) { ok ->
        question?.unregister()
        AppGraph.event("perm", "name" to "storage", "result" to if (ok) "granted" else "denied")
        save()
    }
    question = q
    AppGraph.event("perm", "name" to "storage", "ask" to 1)
    q.launch(PermissionPlanner.WRITE_EXTERNAL_STORAGE)
}

/**
 * "Send photos & videos" permission flow (design §4.2, plan §4.6) [A15] [H23]: with Full or Partial access [open]
 * goes straight on; otherwise the rationale "Choose Allow all…" → one request for photos, videos and photo location
 * → Full/Partial: on; None the second time (Android no longer shows its dialog) → a button to Ferry's Settings page.
 */
class MediaGate internal constructor() {
    internal enum class Ask { Rationale, Settings }

    internal var ask by mutableStateOf<Ask?>(null)
    internal lateinit var opener: () -> Unit
    internal lateinit var overlay: @Composable () -> Unit

    fun open() = opener()

    @Composable
    fun Overlay() = overlay()
}

@Composable
fun rememberMediaGate(onReady: () -> Unit): MediaGate {
    val ctx = LocalContext.current
    val ready by rememberUpdatedState(onReady)
    val gate = remember { MediaGate() }
    val perms = remember { PermissionPlanner.mediaPermissions(Build.VERSION.SDK_INT) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val a = mediaAccess(ctx)
        AppGraph.log("perm", "media permissions ${result.filterValues { it }.keys.map { it.substringAfterLast('.') }} → $a")
        AppGraph.event("perm", "name" to "media", "result" to if (a == MediaAccess.None) "denied" else a.name.lowercase())
        if (a != MediaAccess.None) {
            gate.ask = null
            ready()
        } else {
            val activity = ctx.findActivity()
            val systemWillAsk = activity != null && activity.shouldShowRequestPermissionRationale(perms[0])
            // Denied twice: Android stops showing its dialog, so only Settings can change it.
            gate.ask = if (AppGraph.prefs.mediaDenied && !systemWillAsk) MediaGate.Ask.Settings else MediaGate.Ask.Rationale
            AppGraph.prefs.mediaDenied = true
        }
    }
    gate.opener = {
        if (mediaAccess(ctx) != MediaAccess.None) ready() else gate.ask = MediaGate.Ask.Rationale
    }
    gate.overlay = {
        when (gate.ask) {
            MediaGate.Ask.Rationale -> app.ferry.ui.overlay.FerryOverlay(
                name = "media_rationale",
                title = null,
                body = stringResource(R.string.media_rationale),
                buttons = listOf(
                    app.ferry.ui.overlay.OverlayButton("media_rationale.continue", stringResource(R.string.continue_), choice = "continue") {
                        AppGraph.event("perm", "name" to "media", "ask" to 1)
                        request.launch(perms.toTypedArray())
                    },
                    app.ferry.ui.overlay.OverlayButton("media_rationale.cancel", stringResource(R.string.cancel), choice = "cancel") { gate.ask = null },
                ),
                dismiss = { gate.ask = null },
                tag = "media-rationale",
            )
            MediaGate.Ask.Settings -> app.ferry.ui.overlay.FerryOverlay(
                name = "media_denied",
                title = null,
                body = stringResource(R.string.media_denied),
                buttons = listOf(
                    app.ferry.ui.overlay.OverlayButton("media_denied.open_settings", stringResource(R.string.open_settings), choice = "open_settings") { gate.ask = null; openAppSettings(ctx) },
                    app.ferry.ui.overlay.OverlayButton("media_denied.cancel", stringResource(R.string.cancel), choice = "cancel") { gate.ask = null },
                ),
                dismiss = { gate.ask = null },
                tag = "media-denied",
            )
            null -> {}
        }
    }
    return gate
}

/** "Ferry can only see some photos → Allow all" [A15]: opens Ferry's permission settings. */
@Composable
fun PartialAccessBanner(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    Surface(
        color = FerryTokens.warning,
        contentColor = FerryTokens.onWarning,
        shape = RoundedCornerShape(8.dp),
        modifier = modifier.fillMaxWidth().testTag("partial-access").clickable(onClick = onClickLogged("partial_access.fix") { openAppSettings(ctx) }),
    ) {
        Text(stringResource(R.string.partial_access), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(12.dp))
    }
}
