package app.ferry

import org.junit.Assert.assertEquals
import org.junit.Test

/** Rule 0, clause 6: what other devices can ask of a phone or TV is exactly this list. A new route has to be written down here, too. */
class RoutesTest {
    @Test fun exactlyTheKnownRoutes() {
        val call = Regex("""\.(route|stream)\(\s*([^,]+),\s*([^,)]+)""")
        val found = (RepoFiles.kotlinFiles("android/core/src/main/kotlin") + RepoFiles.kotlinFiles("android/app/src/main/java"))
            .flatMap { f -> f.readLines().filterNot { it.trimStart().startsWith("*") || it.trimStart().startsWith("//") }.flatMap { l -> call.findAll(l).map { "${f.name} ${it.groupValues[1]} ${it.groupValues[2]} ${it.groupValues[3]}" } } }
        assertEquals(
            listOf(
                "CastFileServer.kt route \"GET\" \"/c/\"", // the files shown on the TV
                "CastReceiverServer.kt route \"GET\" STATE", "CastReceiverServer.kt route \"POST\" CAST", "CastReceiverServer.kt route \"POST\" CONTROL", // the TV as a screen
                "FsRoutes.kt route \"GET\" FILE", "FsRoutes.kt route \"GET\" HASH", "FsRoutes.kt route \"GET\" INFO", "FsRoutes.kt route \"GET\" LIST",
                "FsRoutes.kt route \"GET\" ROOTS", "FsRoutes.kt route \"GET\" THUMB", "FsRoutes.kt stream \"POST\" UPLOAD", // the only one that writes: a new file
                "SetupServer.kt route \"GET\" \"/\"",
            ), found.sorted())
    }
}
