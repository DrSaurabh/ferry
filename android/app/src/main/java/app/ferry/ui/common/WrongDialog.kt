package app.ferry.ui.common

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.ui.overlay.FerryOverlay
import app.ferry.ui.overlay.OverlayButton

/**
 * "Something's wrong" (L4, design §7.1): one marker in the log with the screen it was opened on and an optional
 * short note — `wrong screen=<screen> note="…"`. "Skip" (or Back) writes the marker without a note.
 */
@Composable
fun WrongDialog(screen: String, onDone: () -> Unit) {
    var note by rememberSaveable { mutableStateOf("") }
    fun finish(withNote: Boolean) {
        val n = if (withNote) note.trim().take(500) else ""
        if (withNote) logDialog("wrong", if (n.isNotEmpty()) "note" else "skip")
        AppGraph.event("wrong", "screen" to screen, "note" to n)
        AppGraph.shipper.afterMarker() // A7 (CO11)
        onDone()
    }
    FerryOverlay(
        name = "wrong",
        title = stringResource(R.string.wrong_title),
        body = stringResource(R.string.wrong_text),
        buttons = listOf(
            OverlayButton("wrong.save", stringResource(R.string.wrong_save), tag = "wrong-save") { finish(true) },
            OverlayButton("wrong.skip", stringResource(R.string.wrong_skip), choice = "skip", tag = "wrong-skip") { finish(false) },
        ),
        dismiss = { finish(false) },
        dismissChoice = "skip",
        tag = "wrong-dialog",
    ) {
        OutlinedTextField(
            value = note,
            onValueChange = { note = it.take(500) },
            label = { Text(stringResource(R.string.wrong_note_hint)) },
            modifier = Modifier.fillMaxWidth().testTag("wrong-note"),
        )
    }
}
