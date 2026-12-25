package app.ferry.core.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3 Ph44: names other devices send are made plain once, for every receiver. */
class FileNamesTest {
    @Test fun clean() {
        for ((raw, want) in listOf(
            "IMG_1.jpg" to "IMG_1.jpg", "a & b+c%.txt" to "a & b+c%.txt", "फ़ोटो क्‍ष.jpg" to "फ़ोटो क्‍ष.jpg", "📱 (1).png" to "📱 (1).png",
            "../../outside.txt" to "outside.txt", "C:\\Windows\\win.ini" to "win.ini", "/etc/passwd" to "passwd", "a/.." to "file",
            ".." to "file", "" to "file", " . " to "file", "dir/" to "file", "a:b*c?.txt" to "a_b_c_.txt", "x\u0000y\n.txt" to "x_y_.txt",
            "\u202egnp.exe" to "_gnp.exe", ".nomedia" to "_.nomedia", "end. ." to "end", "a\ud83d.jpg" to "a_.jpg", "noending" to "noending",
        )) assertEquals(raw, want, FileNames.clean(raw))
    }

    @Test fun longNamesKeepTheirEndingAndWholeLetters() {
        for (letter in listOf("a", "न", "📱")) {
            val c = FileNames.clean(letter.repeat(300) + ".jpeg")
            assertTrue(c, c.endsWith("$letter.jpeg"))
            assertTrue(c.toByteArray().size in 190..200)
            assertEquals("the same again", c, FileNames.clean(c))
        }
        assertEquals(200, FileNames.clean("a." + "b".repeat(300)).length)
    }

    @Test fun mime() {
        assertEquals("image/jpeg", FileNames.mime("A.JPG"))
        for (n in listOf("page.html", "pic.svg", "app.apk", "x.exe", "noending")) assertEquals("application/octet-stream", FileNames.mime(n))
    }
}
