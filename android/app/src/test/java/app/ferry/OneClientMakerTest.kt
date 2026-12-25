package app.ferry

import app.ferry.core.HostPort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.3 (rule 0, CP322): the app makes its clients for other devices in one place, which gets the id of the device it is for;
 * a client made elsewhere would send files without `X-Ferry-To`. The same for engines (PR3).
 */
class OneClientMakerTest {
    private val files = RepoFiles.kotlinFiles("android/app/src/main/java")
    private fun places(call: String) = files.flatMap { f -> f.readLines().filter { Regex("""\b$call\(""").containsMatchIn(it) && !it.trimStart().startsWith("*") }.map { f.name } }

    @Test fun clientsAreMadeInAppGraphOnly() = assertEquals(listOf("AppGraph.kt"), places("FerryClient"))

    @Test fun enginesAreMadeForATarget() {
        assertEquals(listOf("Transfers.kt"), places("UploadEngine"))
        assertTrue(files.first { it.name == "Transfers.kt" }.readText().contains("target = to)"))
    }

    @Test fun debugPeersAreReadInDebugBuildsOnly() {
        val main = files.first { it.name == "MainActivity.kt" }.readText()
        assertEquals("at the start and while running", 3, Regex("debugPeersFrom\\(").findAll(main).count())
        assertTrue(main.substringAfter("private fun debugPeersFrom").substringBefore("\n    }").contains("if (BuildConfig.DEBUG)"))
        assertEquals(listOf(HostPort("10.0.2.2", 18775), HostPort("10.0.2.2", 18765)), "10.0.2.2:18775,x, 10.0.2.2:18765".split(',').mapNotNull(HostPort::parse))
    }
}
