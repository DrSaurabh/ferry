package app.ferry

import app.ferry.core.Limits23
import app.ferry.core.fs.Work
import app.ferry.share.ShareLifecycle
import app.ferry.share.ShareLifecycle.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3 Ph47 (B5, H242, design §3.1): when the phone answers, what may finish after Ferry has left, when its screen stays on. */
class ShareLifecycleRuleTest {
    private var t = 1_000_000L
    private val r = ShareLifecycle { t }
    private val a = "192.168.1.5"
    private val b = "192.168.1.6"

    private fun ask(ip: String, what: Work, batch: String? = null) = r.allow(ip, what, batch)
    private fun once(ip: String, what: Work, batch: String? = null): Boolean = ask(ip, what, batch).also { if (it) r.ended(ip, what) }

    /** Ferry leaves the screen and the ten seconds are over. */
    private fun leave() {
        r.stopped()
        t += Limits23.CLOSING_MS
        r.step()
    }

    @Test fun offUntilFerryOpens() {
        for (w in Work.values()) assertFalse("$w", ask(a, w, "b1;1;2"))
        r.started()
        for (w in Work.values()) assertTrue("$w", once(a, w, "b1;1;2"))
        assertEquals(Phase.Open, r.step())
    }

    @Test fun androidsOwnPagesDontCloseIt() {
        r.started()
        r.stopped()
        t += Limits23.CLOSING_MS - 1
        assertTrue("new work still within the ten seconds", once(b, Work.List))
        r.started()
        t += 60 * 60_000
        assertEquals(Phase.Open, r.step())
    }

    @Test fun nothingGoingOnClosesAtOnce() {
        r.started()
        once(a, Work.List)
        leave()
        assertEquals(Phase.Off, r.step())
        assertFalse(r.inUse)
        assertFalse(ask(a, Work.Info))
        r.started()
        assertTrue("open again", once(a, Work.Upload, "x;1;1"))
    }

    @Test fun aBatchThatHasBegunMayFinish() {
        r.started()
        assertTrue(ask(a, Work.Upload, "b1;1;3"))
        leave()
        assertEquals(Phase.Closing, r.step())
        assertTrue(r.inUse)
        assertFalse("another batch", ask(a, Work.Upload, "b2;1;1"))
        assertFalse("no batch", ask(a, Work.Upload, null))
        assertFalse("looking", ask(a, Work.List))
        assertFalse("loading", ask(a, Work.Read))
        assertTrue("they look who answers before the next file", ask(a, Work.Info))
        assertFalse("nobody else", ask(b, Work.Info))
        r.ended(a, Work.Upload)
        t += Limits23.CLOSING_LAST_MS - 1
        assertTrue(ask(a, Work.Upload, "b1;2;3"))
        t += 10 * 60_000 // a big file
        assertEquals("while it runs nothing ends", Phase.Closing, r.step())
        r.ended(a, Work.Upload)
        assertEquals(2, r.finished)
        t += Limits23.CLOSING_LAST_MS - 1
        assertEquals(Phase.Closing, r.step())
        t += 1
        assertEquals(Phase.Off, r.step())
        assertFalse("too late", ask(a, Work.Upload, "b1;3;3"))
    }

    @Test fun whoIsLoadingMayGoOnLoading() {
        r.started()
        assertTrue(ask(a, Work.Read))
        once(b, Work.Read)
        t += 60_000 // b has stopped long ago
        leave()
        assertTrue(ask(a, Work.Read))
        assertFalse(ask(b, Work.Read))
        r.ended(a, Work.Read)
        r.ended(a, Work.Read)
        t += 30_000
        assertTrue("the next file", once(a, Work.Read))
        t += Limits23.CLOSING_LAST_MS
        assertFalse(ask(a, Work.Read))
        assertEquals(Phase.Off, r.step())
    }

    @Test fun openAgainWhileClosing() {
        r.started()
        ask(a, Work.Upload, "b1;1;2")
        leave()
        assertFalse(ask(b, Work.List))
        r.started()
        assertTrue(ask(b, Work.List))
        r.ended(b, Work.List)
        r.ended(a, Work.Upload)
        t += 10 * 60_000
        assertEquals(Phase.Open, r.step())
    }

    @Test fun theScreenStaysOnForTwoMinutes() {
        r.started()
        assertFalse(r.screenOn)
        once(a, Work.Info)
        assertFalse("info doesn't count", r.screenOn)
        once(a, Work.List)
        t += Limits23.SCREEN_ON_MS - 1
        assertTrue(r.screenOn)
        t += 1
        assertFalse(r.screenOn)
        ask(a, Work.Read)
        t += 60 * 60_000
        assertTrue("a request that still runs counts as now", r.screenOn)
        r.ended(a, Work.Read)
        t += Limits23.SCREEN_ON_MS - 1
        assertTrue(r.screenOn)
        r.stopped()
        assertFalse("only while Ferry is on the screen", r.screenOn)
    }

    @Test fun onlyBiggerFilesNeedTheService() {
        r.started()
        ask(a, Work.Read)
        r.sends(Limits23.SERVICE_FROM_BYTES)
        assertFalse(r.serving)
        r.sends(Limits23.SERVICE_FROM_BYTES + 1)
        t += 60 * 60_000
        assertTrue(r.serving)
        r.ended(a, Work.Read)
        assertTrue("short pauses", r.serving)
        t += ShareLifecycle.PAUSE_MS
        assertFalse(r.serving)
    }
}
