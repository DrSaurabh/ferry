package app.ferry.ui.tv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.device.DeviceName
import app.ferry.ui.common.FerryTonalButton
import app.ferry.ui.common.logDialog
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.overlay.FerryOverlay
import app.ferry.ui.overlay.OverlayButton
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

/** 2.3 Ph53 (B2, design §1.1): TV Menu › This TV's name. It changes only the name Ferry uses, at once, never the system's. */
object TvName {
    enum class Shown { No, Names, Typing }

    val shown = MutableStateFlow(Shown.No)

    /** The four names on offer. */
    val OFFERED = listOf(R.string.tv_name_living, R.string.tv_name_bedroom, R.string.tv_name_kitchen, R.string.tv_name_kids)

    /** Null or empty = the default. */
    fun set(name: String?) {
        AppGraph.prefs.deviceNameOverride = DeviceName.clean(name).ifEmpty { null }
        AppGraph.names.refresh()
        changes.value++
        shown.value = Shown.No
    }

    /** A new name is on the screen at once. */
    val changes = MutableStateFlow(0)
}

@Composable
fun TvNameOverlay() {
    when (TvName.shown.collectAsState().value) {
        TvName.Shown.No -> {}
        TvName.Shown.Names -> Names()
        TvName.Shown.Typing -> Typing()
    }
}

@Composable
private fun Names() {
    fun close() { TvName.shown.value = TvName.Shown.No }
    FerryOverlay(
        name = "tv_name",
        title = stringResource(R.string.tv_name_title),
        body = stringResource(R.string.tv_name_now, AppGraph.deviceName),
        buttons = listOf(
            OverlayButton("tv_name.type", stringResource(R.string.tv_name_type), choice = "type") { TvName.shown.value = TvName.Shown.Typing },
            OverlayButton("tv_name.default", stringResource(R.string.tv_name_default), choice = "default") { TvName.set(null) },
        ),
        dismiss = ::close,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (two in TvName.OFFERED.chunked(2)) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (id in two) {
                    val n = stringResource(id)
                    FerryTonalButton(onClick = onClickLogged("tv_name.pick") { logDialog("tv_name", "pick"); TvName.set(n) }, modifier = Modifier.weight(1f)) { Text(n) }
                }
            }
        }
    }
}

@Composable
private fun Typing() {
    var field by remember { mutableStateOf(AppGraph.deviceName.let { TextFieldValue(it, TextRange(it.length)) }) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    fun save() {
        keyboard?.hide()
        TvName.set(field.text)
    }
    fun close() {
        keyboard?.hide()
        TvName.shown.value = TvName.Shown.No
    }
    DisposableEffect(Unit) { onDispose { keyboard?.hide() } }
    val label = stringResource(R.string.tv_name_title)
    TvTextTargets.Register(label, value = { field.text }, set = { field = TextFieldValue(it, TextRange(it.length)) }, submit = ::save) // the phone's controller types, too
    LaunchedEffect(Unit) {
        delay(400) // after the overlay has given the focus to its first button
        runCatching { focus.requestFocus() }
        keyboard?.show()
    }
    FerryOverlay(
        name = "tv_name_type",
        title = label,
        body = null,
        buttons = listOf(
            OverlayButton("tv_name.save", stringResource(R.string.tv_name_save), choice = "save") { save() },
            OverlayButton("tv_name.cancel", stringResource(R.string.cancel), choice = "cancel") { close() },
        ),
        dismiss = ::close,
    ) {
        OutlinedTextField(
            value = field,
            onValueChange = { field = it },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { save() }),
            modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("tv-name-field"),
        )
    }
}
