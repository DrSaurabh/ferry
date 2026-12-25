package app.ferry

import java.io.File

/** The repository root, found from the test's working directory (Gradle runs app tests in `android/app`). */
object RepoFiles {
    val root: File by lazy {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        while (d != null && !File(d, "docs/v2.3-log-events.md").isFile) d = d.parentFile
        d ?: error("repo root (with docs/v2.3-log-events.md) not found from ${System.getProperty("user.dir")}")
    }

    /** Every text of the app: `strings.xml` and the 2.3 files `strings_*.xml` (CP306), one after the other. */
    val strings: String by lazy {
        val files = File(root, "android/app/src/main/res/values").listFiles().orEmpty()
            .filter { it.name.startsWith("strings") && it.name.endsWith(".xml") }.sortedBy { it.name }
        check(files.size >= 5) { "strings.xml and the four of 2.3 expected, found $files" }
        files.joinToString("\n") { it.readText() }
    }

    fun kotlinFiles(dir: String): List<File> =
        File(root, dir).walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.sortedBy { it.path }.toList()
}
