package app.ferry.ui.overlay

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.ferry.AppGraph
import app.ferry.ui.common.FerryButton
import app.ferry.ui.common.FerryTonalButton
import app.ferry.ui.common.logDialog
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.common.requestFocusSoon
import app.ferry.ui.theme.FerryTokens
import app.ferry.ui.theme.LocalFerryTv

/**
 * An in-window overlay (design §1.8, B13): scrim over the screen, a card (centred on the TV, at the bottom on the
 * phone) with [title], [body], an optional [content] (a text field, a progress bar) and 1–3 [buttons] (stacked on the
 * TV, in a row on the phone; the first is the default and has the focus on the TV). Back and a tap on the scrim are
 * [dismiss] — always the safe answer (M233), logged `dialog name=<name> choice=<dismissChoice>`. Shown = logged
 * `dialog name=<name> shown=1`; a button logs its tap id and `choice=` itself, so callers pass plain actions. The
 * caller shows it by composing it and hides it by not composing it any more (as a dialog).
 */
@Composable
fun FerryOverlay(
    name: String,
    title: String?,
    body: String?,
    buttons: List<OverlayButton>,
    dismiss: () -> Unit,
    dismissChoice: String = "dismiss",
    tag: String? = null,
    onKey: ((android.view.KeyEvent) -> Boolean)? = null,
    content: (@Composable () -> Unit)? = null,
) {
    val host = LocalOverlayHost.current
    val entry = remember(name) {
        OverlayEntry(name).also {
            it.title = title; it.body = body; it.buttons = buttons; it.content = content; it.tag = tag
            it.dismiss = dismiss; it.dismissChoice = dismissChoice; it.onKey = onKey
        }
    }
    SideEffect {
        entry.title = title; entry.body = body; entry.buttons = buttons; entry.content = content; entry.tag = tag
        entry.dismiss = dismiss; entry.dismissChoice = dismissChoice; entry.onKey = onKey
    }
    DisposableEffect(entry, host) {
        host?.stack?.add(entry)
        onDispose { OverlayHost.left(host, entry) } // B252: holds the TV home's focus memory a little longer
    }
    LaunchedEffect(entry) { AppGraph.event("dialog", "name" to name, "shown" to 1) }
    if (host == null) OverlayCard(null, entry) // no host above (should not happen): drawn where it is called
}

/** Back / scrim tap: the overlay's dismiss path, logged once. */
private fun dismissOf(e: OverlayEntry) {
    if (e.closed) return
    logDialog(e.name, e.dismissChoice)
    e.dismiss()
}

@OptIn(ExperimentalComposeUiApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun OverlayCard(h: OverlayHostState?, e: OverlayEntry) {
    val tv = LocalFerryTv.current
    BackHandler { dismissOf(e) }
    val first = remember { FocusRequester() }
    val firstFocused = remember { booleanArrayOf(false) }
    // The default button gets the focus when the overlay opens and when its buttons change (Install: steps → OK).
    if (tv) LaunchedEffect(e, e.buttons.firstOrNull()?.id) {
        firstFocused[0] = false
        requestFocusSoon(first) { firstFocused[0] }
    }
    Box(
        Modifier.fillMaxSize().background(FerryTokens.scrim)
            .pointerInput(e) { detectTapGestures { dismissOf(e) } } // the scrim takes every touch
            .then(if (tv) Modifier else Modifier.navigationBarsPadding()) // phone: the card stays above the gesture bar
            .imePadding()
            .onPreviewKeyEvent { k -> e.onKey?.invoke(k.nativeKeyEvent) ?: false } // B14: e.g. Play on "Resume?"
            .testTag("overlay-scrim"),
        contentAlignment = if (tv) Alignment.Center else Alignment.BottomCenter,
    ) {
        Column(
            Modifier
                .padding(if (tv) 48.dp else 12.dp)
                .then(if (tv) Modifier.widthIn(min = 480.dp, max = 760.dp) else Modifier.fillMaxWidth())
                .background(FerryTokens.surfaceContainerHigh, FerryTokens.shapeL)
                .pointerInput(e) { detectTapGestures { } } // a tap on the card is not a tap on the scrim
                .padding(24.dp)
                .focusProperties { exit = { FocusRequester.Cancel } } // focus stays in the card (M215)
                .focusGroup()
                .testTag(e.tag ?: "overlay-${e.name}"),
            verticalArrangement = Arrangement.spacedBy(if (tv) 16.dp else 12.dp),
        ) {
            val c = MaterialTheme.colorScheme
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides c.onSurface) {
            e.title?.let {
                Text(it, style = if (tv) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge,
                    color = c.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            e.body?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = c.onSurface) }
            e.content?.invoke()
            val buttons = e.buttons
            if (tv) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    buttons.forEachIndexed { i, b -> OverlayButtonView(e, i, b, Modifier.fillMaxWidth(), first, firstFocused) }
                }
            } else {
                // Phone: the default (first) button on the right, as in Material dialogs.
                // FlowRow: two long labels ("Send without location") wrap instead of being cut.
                androidx.compose.foundation.layout.FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    buttons.withIndex().reversed().forEach { (i, b) -> OverlayButtonView(e, i, b, Modifier, first, firstFocused) }
                }
            }
            }
        }
    }
}

/** One overlay button: the first is filled (the default) and takes the focus on the TV; the others are tonal. */
@Composable
private fun OverlayButtonView(e: OverlayEntry, i: Int, b: OverlayButton, m: Modifier, first: FocusRequester, firstFocused: BooleanArray) {
    val fm = (if (i == 0) m.focusRequester(first) else m)
        .onFocusChanged {
            if (i == 0) firstFocused[0] = it.hasFocus
            if (it.hasFocus) OverlayHost.focusedButton = b.id
            b.onFocus(it.hasFocus)
        }
        .then(if (b.tag != null) Modifier.testTag(b.tag) else Modifier)
    val click = onClickLogged(b.id) { if (!e.closed) { b.choice?.let { logDialog(e.name, it) }; b.onClick() } }
    if (i == 0) FerryButton(onClick = click, modifier = fm) { Text(b.label) } // tap-id: b.id
    else FerryTonalButton(onClick = click, modifier = fm) { Text(b.label) } // tap-id: b.id
}

/** "Cancel sending?" (A7, CO18): Yes deletes the waiting copies, so No / Back keeps everything. Transfer and Home. */
@Composable
fun CancelConfirmOverlay(onYes: () -> Unit, onClose: () -> Unit, /** 2.3: the phone or TV it goes to; null = a PC. */ device: String? = null) {
    FerryOverlay(
        name = "cancel_confirm",
        title = androidx.compose.ui.res.stringResource(app.ferry.R.string.cancel_confirm_title),
        body = if (device == null) androidx.compose.ui.res.stringResource(app.ferry.R.string.cancel_confirm_text)
        else androidx.compose.ui.res.stringResource(app.ferry.R.string.cancel_confirm_text_on, device),
        buttons = listOf(
            OverlayButton("cancel_confirm.yes", androidx.compose.ui.res.stringResource(app.ferry.R.string.cancel_confirm_yes), choice = "yes", tag = "cancel-confirm") { onClose(); onYes() },
            OverlayButton("cancel_confirm.no", androidx.compose.ui.res.stringResource(app.ferry.R.string.cancel_confirm_no), choice = "no", tag = "cancel-confirm-no") { onClose() },
        ),
        dismiss = onClose,
    )
}
