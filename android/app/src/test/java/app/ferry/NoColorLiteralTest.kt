package app.ferry

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D1 (plan Ph22a): colours come from the "Ferry Night" tokens only — no `Color(0x…)` literal in the app's Kotlin
 * outside `ui/theme` (FerryPalette/FerryTokens). A new colour is a token with its contrast pair in `FerryPalette`.
 */
class NoColorLiteralTest {
    private val literal = Regex("""\bColor\(\s*0[xX]""")

    @Test fun noColorLiteralOutsideTheme() {
        val files = RepoFiles.kotlinFiles("android/app/src/main/java")
        assertTrue("no app files found", files.size > 50)
        val bad = files.filter { !it.path.replace('\\', '/').contains("/ui/theme/") }.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line -> if (literal.containsMatchIn(line)) "${f.name}:${i + 1}: ${line.trim()}" else null }
        }
        assertTrue("colour literals outside ui/theme (use FerryTokens / MaterialTheme.colorScheme):\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun theRuleCatchesALiteral() {
        assertTrue(literal.containsMatchIn("Modifier.background(Color(0x99000000))"))
        assertTrue(literal.containsMatchIn("val c = Color(0XFF112233)"))
        assertTrue(!literal.containsMatchIn("Color(FerryPalette.primary)"))
    }
}
