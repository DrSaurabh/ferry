package app.ferry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 2.3 Ph52 (rule 0, clauses 6 and 7): **only `DeleteOriginals.kt` may name `createTrashRequest`**, nothing names Android's other ways
 * to delete or change photos, and the permission that would leave out Android's question is nowhere. Only the button starts it.
 */
class DeleteOnlyHereTest {
    private val files = RepoFiles.kotlinFiles("android/app/src/main/java") + RepoFiles.kotlinFiles("android/core/src/main/kotlin")
    private fun code(f: File) = f.readText().replace(Regex("(?s)/\\*.*?\\*/"), "").replace(Regex("(?m)(^|\\s)//.*$"), "")
    private fun naming(word: String) = files.filter { it.readText().contains(word) }.map { it.name }

    @Test fun oneFileAsksAndroid() {
        assertEquals(listOf("DeleteOriginals.kt"), naming("createTrashRequest"))
        assertEquals("called once", 1, Regex("createTrashRequest\\(").findAll(code(files.first { it.name == "DeleteOriginals.kt" })).count())
        for (w in listOf("createDeleteRequest", "createWriteRequest", "MANAGE_MEDIA")) assertEquals(w, emptyList<String>(), naming(w))
        assertFalse(File(RepoFiles.root, "android/app/src/main/AndroidManifest.xml").readText().contains("MANAGE_MEDIA"))
    }

    /** `IS_TRASHED` is only read; the folder `delete/` has no call that deletes, writes or changes anything itself. */
    @Test fun nothingIsDeletedByFerryItself() {
        assertEquals(listOf("DeleteOriginals.kt"), files.filter { code(it).contains("IS_TRASHED") }.map { it.name })
        val dir = RepoFiles.kotlinFiles("android/app/src/main/java/app/ferry/delete")
        assertEquals(setOf("DeleteFlow.kt", "DeleteOriginals.kt", "DeleteRule.kt", "PcCopies.kt"), dir.map { it.name }.toSet())
        for (f in dir) for (w in listOf("delete", "update", "insert", "applyBatch", "openOutputStream", "ContentValues", "renameTo", "upload", "download", "fsMkdir"))
            assertFalse("${f.name}: $w(", Regex("""(?<!fun )(?<!\bmd\.)\b$w\s*\(""").containsMatchIn(code(f)))
        assertTrue(Regex("""openFileDescriptor\([^\n]*"r"\)""").containsMatchIn(code(dir.first { it.name == "DeleteOriginals.kt" })))
    }

    /** The check starts at the button, the move at the overlay's button, Undo at Undo: nowhere else. */
    @Test fun onlyTheUserStartsIt() {
        fun calls(what: String) = files.flatMap { f -> code(f).lines().filter { it.contains("deletes.$what(") || (f.name == "DeleteOverlay.kt" && it.contains("flow.$what(")) }.map { f.name to it.trim() } }
        for ((what, id) in listOf("check" to null, "move" to "\"delete.move\"", "undo" to "\"\$id.undo\"")) {
            val c = calls(what)
            assertEquals("$what: $c", 1, c.size)
            assertEquals("DeleteOverlay.kt", c[0].first)
            if (id != null) assertTrue(c[0].second, c[0].second.contains(id))
        }
    }

    /** Whose copies are looked at: the device of the send by its id, never the PC that is chosen at the moment. */
    @Test fun thePcOfTheSendIsAsked() {
        val graph = files.first { it.name == "AppGraph.kt" }.readText().substringAfter("deletes = DeleteFlow(").substringBefore("\n        )")
        assertTrue(graph, graph.contains("PcCopies(key) { atHand(it) ?: devices.find(it) }"))
        val atHand = files.first { it.name == "AppGraph.kt" }.readText().substringAfter("fun atHand(k: DeviceKey)").substringBefore("\n\n")
        assertTrue("the PC in use has to prove its id, too: $atHand", atHand.contains("devices.bind(k, "))
        for (f in RepoFiles.kotlinFiles("android/app/src/main/java/app/ferry/delete"))
            assertFalse(f.name, Regex("""\bconnection\b|chosenId|chosenName|pcTarget|prefs\b""").containsMatchIn(code(f)))
    }
}
