package app.ferry.core.files

import app.ferry.core.Vectors
import app.ferry.core.files.FileTypes.Open
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3 Ph45 (D3, D4): what a tap opens, against the list both languages share. */
class FileTypesTest {
    private val v = Vectors.read("file-types.json")
    private fun open(s: String) = Open.values().first { it.name.lowercase() == s }

    @Test fun everyListedEnding() {
        var n = 0
        for (o in Open.values()) for (e in v.getValue(o.name.lowercase()).jsonArray.map { it.jsonPrimitive.content }) {
            assertEquals(e, o, FileTypes.of("a.$e"))
            assertEquals(e, o, FileTypes.of("a b.c." + e.uppercase()))
            n++
        }
        assertTrue("$n endings", n > 40)
    }

    @Test fun everyName() {
        val names = v.getValue("names").jsonArray.map { it.jsonObject }
        assertTrue(names.size > 15)
        for (x in names) {
            val name = x.getValue("name").jsonPrimitive.content
            assertEquals(name, open(x.getValue("open").jsonPrimitive.content), FileTypes.of(name))
        }
    }

    @Test fun documentsOfOtherProgramsGetTheSheet() { // D4: no Office, no look into archives
        for (e in listOf("docx", "xlsx", "pptx", "zip", "apk", "exe")) assertEquals(Open.Sheet, FileTypes.of("a.$e"))
    }
}
