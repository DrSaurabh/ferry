package app.ferry

import android.view.KeyEvent.KEYCODE_BACK
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import android.view.KeyEvent.KEYCODE_DPAD_UP
import android.view.KeyEvent.KEYCODE_ENTER
import android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
import android.view.KeyEvent.KEYCODE_MEDIA_REWIND
import android.view.KeyEvent.KEYCODE_MENU
import app.ferry.ui.reader.tv.BarButton
import app.ferry.ui.reader.tv.ReadKey
import app.ferry.ui.reader.tv.ReaderBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3 Ph56 (D§8.4): the reading bar's keys, without a TV. */
class ReaderBarTest {
    private val pressed = ArrayList<BarButton>()
    private val taps = ArrayList<String>()
    private var went = -1
    private var chapter = -1

    private fun bar(buttons: List<BarButton>, chapters: Int = 3, now: Int = 1, step: Int = 1) = ReaderBar(
        buttons, press = { pressed += it }, chapterCount = { chapters }, chapterNow = { now }, onChapter = { chapter = it },
        goMax = { 100 }, goNow = { 34 }, goStep = { step }, onGoTo = { went = it }, tap = { taps += it },
    )

    private fun ReaderBar.press(vararg codes: Int) = codes.forEach { assertTrue(key(it, true, 0)); assertTrue(!open || key(it, false, 0)) }

    @Test fun readingKeys() {
        for (k in listOf(KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_DOWN, KEYCODE_MEDIA_FAST_FORWARD)) assertEquals(ReadKey.Next, ReaderBar.reading(k))
        for (k in listOf(KEYCODE_DPAD_LEFT, KEYCODE_DPAD_UP, KEYCODE_MEDIA_REWIND)) assertEquals(ReadKey.Prev, ReaderBar.reading(k))
        for (k in listOf(KEYCODE_DPAD_CENTER, KEYCODE_ENTER)) assertEquals(ReadKey.Bar, ReaderBar.reading(k))
        for (k in listOf(KEYCODE_MENU, KEYCODE_BACK)) assertEquals(null, ReaderBar.reading(k))
    }

    @Test fun okThenOkIsLargerText() {
        val b = bar(ReaderBar.BOOK)
        assertFalse("closed: every key is the reader's", b.key(KEYCODE_DPAD_CENTER, true, 0))
        b.open("ok")
        assertEquals("larger", b.focus)
        b.press(KEYCODE_DPAD_CENTER, KEYCODE_DPAD_CENTER)
        assertEquals(listOf(BarButton.Larger, BarButton.Larger), pressed)
        assertTrue("it stays open", b.open)
        assertTrue("a held OK is one OK", b.key(KEYCODE_DPAD_CENTER, true, 5))
        assertEquals(2, pressed.size)
    }

    @Test fun leftAndRightMoveUpAndDownDoNothing() {
        val b = bar(ReaderBar.BOOK).apply { open("ok") }
        b.press(KEYCODE_DPAD_UP, KEYCODE_DPAD_DOWN)
        assertEquals("larger", b.focus)
        b.press(KEYCODE_DPAD_LEFT, KEYCODE_DPAD_LEFT)
        assertEquals("smaller", b.focus)
        val seen = List(4) { b.press(KEYCODE_MEDIA_FAST_FORWARD); b.focus }
        assertEquals(listOf("larger", "chapters", "goto", "goto"), seen)
        assertFalse("the Menu key is not the bar's", b.key(KEYCODE_MENU, true, 0))
    }

    @Test fun chapterList() {
        val b = bar(ReaderBar.BOOK).apply { open("ok") }
        b.press(KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_CENTER)
        assertEquals("the current one first", "chapter:1", b.focus)
        b.press(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_UP, KEYCODE_DPAD_UP, KEYCODE_DPAD_UP)
        assertEquals("chapter:0", b.focus)
        assertTrue(b.back())
        assertEquals("Back: the bar again", "chapters", b.focus)
        b.press(KEYCODE_DPAD_CENTER, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_CENTER)
        assertEquals(2, chapter)
        assertFalse("then it is out of the way", b.open)
    }

    @Test fun goToSlider() {
        val b = bar(ReaderBar.TEXT).apply { open("ok") }
        b.press(KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_CENTER)
        assertEquals("goto:34", b.focus)
        b.press(KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_LEFT)
        assertEquals("goto:35", b.focus)
        for (r in 1..60) b.key(KEYCODE_DPAD_RIGHT, true, r)
        assertEquals("held: faster, never past the end", "goto:100", b.focus)
        assertTrue(b.back())
        assertEquals("Back changes nothing", -1, went)
        b.press(KEYCODE_DPAD_CENTER, KEYCODE_DPAD_LEFT, KEYCODE_DPAD_CENTER)
        assertEquals(33, went)
        assertFalse(b.open)
    }

    @Test fun heldMovesFaster() {
        assertEquals(listOf(1, 1, 2, 4), listOf(0, 7, 8, 30).map { ReaderBar.heldFactor(it) })
    }

    @Test fun pdfStartsOnTheFirstButton() {
        val b = bar(ReaderBar.PDF).apply { open("ok") }
        assertEquals("pagefit", b.focus)
        b.press(KEYCODE_DPAD_CENTER)
        assertEquals(listOf(BarButton.PageFit), pressed)
        b.press(KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_CENTER)
        assertEquals(listOf(BarButton.PageFit, BarButton.Zoom), pressed)
        assertFalse("zoom has the arrows now", b.open)
        assertFalse(b.back())
    }
}
