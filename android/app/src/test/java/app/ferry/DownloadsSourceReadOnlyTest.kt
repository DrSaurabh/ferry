package app.ferry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 2.3 Ph48 (rule 0, clause 6; design §3.3), as `test_fs_readonly_grep.py` on the PC: "All files access" would let Ferry change
 * every file of the phone. So the classes that read Downloads (and photos) for other devices may make **only the calls listed
 * here**. A new one fails this test until somebody has looked at it: it must not write, rename, create or delete anything.
 */
class DownloadsSourceReadOnlyTest {
    private fun code(name: String) = File(RepoFiles.root, "android/app/src/main/java/app/ferry/share/$name.kt").readText()
        .replace(Regex("(?s)/\\*.*?\\*/"), "").replace(Regex("//.*"), "").replace(Regex("\"[^\"\\n]*\""), "\"\"")

    /** What is called: `x.name(…)`, `name(…)`, `x.name { … }`, and every property read from something. */
    private fun calls(code: String) = Regex("""(?:\.|\b)(\w+)(?:<[^<>()]*>)?\s*(?=[({])""").findAll(code.lines().filterNot { it.startsWith("import ") || it.startsWith("package ") }.joinToString("\n"))
        .map { it.groupValues[1] }.toSet() - KEYWORDS

    private fun writers(code: String) = WRITING.filter { Regex("""\b$it\b""").containsMatchIn(code) }

    @Test fun downloadsAreOnlyListedMeasuredAndOpenedForReading() {
        val c = code("DownloadsSource")
        assertEquals(emptySet<String>(), calls(c) - setOf(
            // java.io.File: list, measure; the stream opens for reading only
            "File", "list", "FileInputStream", "lastModified", "length", "size", "position",
            // its own
            "DownloadsSource", "ReadOnly", "Row", "find", "names", "isLink", "note", "notFound", "order", "open", "openAt", "folder", "name", "ms",
            // Ferry's models
            "FsEntry", "FsListing", "FsFile", "FsRefused", "FsRoot", "kind", "FsSource", "RangeSource",
            // collections and text
            "listOf", "emptyList", "map", "filter", "sortedWith", "drop", "take", "startsWith", "lowercase", "compareBy", "Comparator", "thenByDescending", "then", "use", "also",
        ))
        assertEquals(emptyList<String>(), writers(c))
    }

    @Test fun theOthersWriteNothingEither() {
        for (name in listOf("DownloadsMediaSource", "PhotosSource", "DownloadsAccess")) {
            assertEquals(name, emptyList<String>(), writers(code(name)))
            // files are opened for reading
            Regex("""openFileDescriptor\([^)]*\)""").findAll(File(RepoFiles.root, "android/app/src/main/java/app/ferry/share/$name.kt").readText())
                .forEach { assertTrue("$name: ${it.value}", it.value.endsWith("\"r\")")) }
        }
    }

    /** The permission has one use: nothing else in Ferry reaches for the folder itself; what is saved goes through MediaStore. */
    @Test fun nobodyElseTouchesTheDownloadFolder() {
        val users = RepoFiles.kotlinFiles("android/app/src/main/java").filter { f ->
            f.readLines().any { !it.trimStart().startsWith("*") && (it.contains("getExternalStoragePublicDirectory") || it.contains("isExternalStorageManager")) }
        }.map { it.name }.sorted()
        // DownloadSinks: only to measure the free space, and by path up to Android 9
        assertEquals(listOf("DownloadSinks.kt", "DownloadsAccess.kt"), users)
        val sinks = File(RepoFiles.root, "android/app/src/main/java/app/ferry/media/DownloadSinks.kt").readText()
        assertTrue("leftovers are deleted only if they are Ferry's own", sinks.substringAfter("fun pendingIds(").substringBefore("cr.query").contains("OWNER_PACKAGE_NAME} = ?"))
    }

    @Test fun theRuleBites() {
        assertEquals(listOf("delete"), writers("f.delete()"))
        assertTrue("setLastModified" in calls("f.setLastModified(1)"))
        assertTrue("deleteRecursively" in calls("dir.walk().forEach { it.deleteRecursively() }"))
    }

    private companion object {
        val KEYWORDS = setOf("if", "for", "while", "when", "fun", "class", "object", "return", "throw", "try", "catch", "finally", "else", "constructor", "in", "companion", "T", "it", "val", "get", "run")
        val WRITING = listOf(
            "delete", "deleteRecursively", "deleteOnExit", "deleteIfExists", "renameTo", "createNewFile", "createTempFile", "createTempDir", "mkdir", "mkdirs", "setLastModified",
            "setReadOnly", "setWritable", "setReadable", "setExecutable", "writeText", "writeBytes", "appendText", "appendBytes", "outputStream", "bufferedWriter", "printWriter",
            "FileOutputStream", "FileWriter", "RandomAccessFile", "PrintWriter", "copyTo", "copyRecursively", "moveTo", "nio", "FileChannel", "truncate", "transferTo", "write",
            "insert", "bulkInsert", "update", "applyBatch", "openOutputStream", "createWriteRequest", "createDeleteRequest", "createTrashRequest", "ContentValues", "exists", "exec", "ProcessBuilder", "Runtime",
        )
    }
}
