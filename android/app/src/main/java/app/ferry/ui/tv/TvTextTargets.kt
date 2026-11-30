package app.ferry.ui.tv

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import app.ferry.core.model.ControlResult
import app.ferry.core.model.TextFieldInfo
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Text fields on the TV that the phone can type into (design §1.4, `text` action): today the PC address on "PC not
 * found" (the T9 home card in Ph17b). A field registers `{label, value(), set(v), submit()}` while it is shown; the
 * last registered one is the target. [set]/[submit] run on the main thread.
 */
object TvTextTargets {
    class Target(val label: String, val value: () -> String, val set: (String) -> Unit, val submit: () -> Unit)

    private val targets = CopyOnWriteArrayList<Target>()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    fun current(): Target? = targets.lastOrNull()

    /** Tests only (Ph18 `ControllerTest`): a text field "shown" without a TV screen (the phone's debug loopback). */
    @androidx.annotation.VisibleForTesting
    fun addForTest(t: Target) { targets += t }

    @androidx.annotation.VisibleForTesting
    fun removeForTest(t: Target) { targets -= t }

    /** For the state (`text_field`), or null. */
    fun info(): TextFieldInfo? = current()?.let { TextFieldInfo(it.label, runCatching { it.value() }.getOrDefault("")) }

    /** The `text` action: [text] replaces the field's value; [submit] then presses its IME action. */
    fun apply(text: String, submit: Boolean): ControlResult {
        val t = current() ?: return ControlResult.ignored(ControlResult.NO_TEXT_FIELD)
        main.post {
            t.set(text)
            if (submit) t.submit()
        }
        return ControlResult.APPLIED
    }

    @Composable
    fun Register(label: String, value: () -> String, set: (String) -> Unit, submit: () -> Unit) {
        val v = rememberUpdatedState(value)
        val s = rememberUpdatedState(set)
        val sub = rememberUpdatedState(submit)
        DisposableEffect(label) {
            val t = Target(label, { v.value() }, { s.value(it) }, { sub.value() })
            targets += t
            onDispose { targets -= t }
        }
    }
}
