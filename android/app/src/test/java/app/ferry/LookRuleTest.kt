package app.ferry

import app.ferry.core.device.Device
import app.ferry.core.device.DeviceKey
import app.ferry.core.fs.FsEntry
import app.ferry.core.fs.FsLoc
import app.ferry.core.net.FerryException
import app.ferry.ui.nav.Screen
import app.ferry.ui.phone.pc.LookRule
import app.ferry.ui.phone.pc.PcFolderStates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** 2.3 Ph51 (design §1.6, §3.4, §6): what the Devices tab offers and says. */
class LookRuleTest {
    private fun dev(n: Int, type: String, vararg caps: String) = Device(DeviceKey("%016x".format(n), "D$n"), type, "10.0.0.$n", 8765, "2.3.0", caps.toList())

    @Test fun onlyDevicesThatShowTheirFilesAreOffered() {
        val pc = dev(1, Device.PC, "fs")
        val phone = dev(2, Device.PHONE, "fs", "upload")
        val tv22 = dev(3, Device.TV)
        val pc21 = dev(4, Device.PC, "receive")
        assertEquals(listOf(pc, phone), LookRule.rows(listOf(phone, tv22, pc21, pc), pc))
        assertEquals("no PC there", listOf(phone), LookRule.rows(listOf(phone, tv22), null))
    }

    @Test fun aRefusalIsAnAnswer() {
        assertTrue(LookRule.gone(FerryException.Unreachable(IOException())))
        assertTrue(LookRule.gone(FerryException.Closed()))
        assertTrue(LookRule.gone(FerryException.WrongDevice()))
        assertFalse(LookRule.gone(FerryException.Http(404, null)))
        assertFalse(LookRule.gone(FerryException.Shortcut("missing", null)))
    }

    @Test fun everyNoteAndEveryReasonHasItsOwnSentence() {
        val notes = listOf("no_access", "partial", "own_files_only", "no_location").map { LookRule.note(it, null) }
        assertEquals(4, notes.filterNotNull().toSet().size)
        assertEquals("unknown ones are ignored", null, LookRule.note("something_new", null))
        assertEquals(null, LookRule.note(null, null))
        val own = listOf("program", "network", "missing", "closed", "web").map { LookRule.shortcut(it, null) } + LookRule.shortcut("no_drive", "E")
        assertEquals(6, own.toSet().size)
        val generic = R.string.shortcut_unreadable
        for (r in listOf("chain", "windows_item", "unreadable", "something_new")) assertEquals(r, generic, LookRule.shortcut(r, null))
        assertEquals("no letter, no half sentence", generic, LookRule.shortcut("no_drive", null))
    }

    @Test fun shortcutsAreShownWithoutTheirEnding() {
        assertEquals("Summer", FsEntry("Summer.lnk", "shortcut").title)
        assertEquals("Page", FsEntry("Page.URL", "shortcut").title)
        assertEquals("a file that is only called so", "x.lnk", FsEntry("x.lnk", "other").title)
        assertEquals("i7", FsEntry("IMG.jpg", "photo", key = "i7").id)
    }

    @Test fun undoBringsTheTicksBackToTheirOwnDeviceOnly() {
        val s = PcFolderStates()
        val (mia, pc) = DeviceKey("aaaaaaaaaaaaaaaa", "Mia") to DeviceKey("bbbbbbbbbbbbbbbb", "Den")
        val loc = FsLoc("photos", listOf("all"))
        val stack = listOf(Screen.PcRoot, Screen.PcFolder(loc, mia))
        s.pc(mia)
        s.of(loc, stack).selected = setOf("i1", "i2")
        assertTrue(s.picking)
        s.restore(mia, loc, setOf("i1", "i2"))
        assertFalse(s.picking)
        s.pc(pc)
        assertEquals("not on another device", emptySet<String>(), s.of(loc, stack).selected)
        s.pc(mia)
        assertEquals(setOf("i1", "i2"), s.of(loc, stack).selected)
    }
}
