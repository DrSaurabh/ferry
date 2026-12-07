package app.ferry

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B13, M215 (1), plan CP214: no dialog window is left in the app — every dialog is a `FerryOverlay` in the activity's
 * own Compose tree. Fails on `Dialog(` / `AlertDialog(` anywhere in `ui/`, and on `Popup(`, `DropdownMenu(`,
 * `ExposedDropdownMenuBox(`, `ModalBottomSheet(` under `ui/tv/` (phone screens may keep menus and sheets: touch only).
 */
class NoDialogGrepTest {
    private val dialog = Regex("""(?<![\w.])(androidx\.compose\.\w+\.)*(Basic)?(Alert)?Dialog\(""")
    private val tvOnly = Regex("""(?<![\w])(Popup|DropdownMenu|ExposedDropdownMenuBox|ModalBottomSheet)\(""")

    private fun code(line: String) = line.substringBefore("//").trim().let { if (it.startsWith("*") || it.startsWith("/*") || it.startsWith("import ")) "" else it }

    @Test fun noDialogWindowInUi() {
        val files = RepoFiles.kotlinFiles("android/app/src/main/java/app/ferry/ui")
        assertTrue("no ui files found", files.size > 20)
        val bad = files.flatMap { f ->
            val tv = f.path.replace('\\', '/').contains("/ui/tv/")
            f.readLines().mapIndexedNotNull { i, line ->
                val c = code(line)
                if (dialog.containsMatchIn(c) || (tv && tvOnly.containsMatchIn(c))) "${f.name}:${i + 1}: ${line.trim()}" else null
            }
        }
        assertTrue("dialog windows in ui/ (use FerryOverlay):\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun theRuleCatchesDialogsButNotOurOwnNames() {
        assertTrue(dialog.containsMatchIn("AlertDialog(onDismissRequest = {})"))
        assertTrue(dialog.containsMatchIn("Dialog(onDismissRequest = {}) { }"))
        assertTrue(dialog.containsMatchIn("androidx.compose.material3.AlertDialog("))
        assertTrue(dialog.containsMatchIn("BasicAlertDialog("))
        assertTrue(!dialog.containsMatchIn("WrongDialog(TapLog.screen) { }"))
        assertTrue(!dialog.containsMatchIn("LogDialog(\"x\")"))
        assertTrue(!dialog.containsMatchIn("logDialog(\"x\", \"y\")"))
        assertTrue(tvOnly.containsMatchIn("Popup(alignment = Alignment.Center) { }"))
        assertTrue(tvOnly.containsMatchIn("DropdownMenu(expanded = open, onDismissRequest = {})"))
        assertTrue(!tvOnly.containsMatchIn("DropdownMenuItem(text = {})"))
    }
}
