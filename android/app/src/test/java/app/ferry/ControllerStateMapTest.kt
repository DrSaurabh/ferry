package app.ferry

import app.ferry.core.cast.CastClient
import app.ferry.core.model.TextFieldInfo
import app.ferry.core.model.TvStateV2
import app.ferry.core.model.VolumeInfo
import app.ferry.core.model.ZoomInfo
import app.ferry.ui.phone.controller.AckNote
import app.ferry.ui.phone.controller.CardKind
import app.ferry.ui.phone.controller.ControllerStateMap
import app.ferry.ui.phone.controller.StatusKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** R1, R5, R10, M13, M20, M21, M25-C10, §2.4 [PO14, H95]: state v2 → the controller's card, rows, pad and notes. */
class ControllerStateMapTest {
    private fun v2(screen: String, vararg f: (TvStateV2) -> TvStateV2) =
        f.fold(TvStateV2(api = 2, screen = screen, volume = VolumeInfo(7, 15, false))) { s, g -> g(s) }

    @Test fun cardsByScreen() {
        assertEquals(CardKind.Video, ControllerStateMap.map(v2(TvStateV2.SCREEN_CAST_VIDEO)).card)
        assertEquals(CardKind.Video, ControllerStateMap.map(v2(TvStateV2.SCREEN_PLAYER)).card)
        assertEquals(CardKind.Photos, ControllerStateMap.map(v2(TvStateV2.SCREEN_VIEWER)).card)
        assertEquals(CardKind.Photos, ControllerStateMap.map(v2(TvStateV2.SCREEN_CAST_PHOTOS)).card)
        assertEquals(CardKind.Doc, ControllerStateMap.map(v2(TvStateV2.SCREEN_DOC)).card)
        assertEquals(CardKind.Doc, ControllerStateMap.map(v2(TvStateV2.SCREEN_CAST_DOC)).card)
        val home = ControllerStateMap.map(v2(TvStateV2.SCREEN_HOME))
        assertEquals(CardKind.None, home.card)
        assertEquals(StatusKind.Home, home.status)
        assertTrue("idle TV: Browse opens at once (M21)", home.idle)
        assertTrue(ControllerStateMap.map(v2(TvStateV2.SCREEN_PC_NOT_FOUND)).idle)
        assertFalse(ControllerStateMap.map(v2(TvStateV2.SCREEN_PLAYER)).idle)
        assertTrue("a screen reporting nothing (loopback)", ControllerStateMap.map(v2(TvStateV2.SCREEN_OTHER)).idle)
        assertFalse(ControllerStateMap.map(v2(TvStateV2.SCREEN_OTHER, { it.copy(kind = "video") })).idle)
    }

    @Test fun playingCardsGoOnTopAndThePadShrinks() {
        assertTrue(ControllerStateMap.map(v2(TvStateV2.SCREEN_CAST_VIDEO)).cardOnTop)
        assertTrue(ControllerStateMap.map(v2(TvStateV2.SCREEN_VIEWER)).cardOnTop)
        assertFalse(ControllerStateMap.map(v2(TvStateV2.SCREEN_DOC)).cardOnTop)
    }

    @Test fun fixedVolumeHidesTheRow() {
        assertTrue(ControllerStateMap.map(v2(TvStateV2.SCREEN_HOME)).volume)
        assertFalse(ControllerStateMap.map(v2(TvStateV2.SCREEN_HOME, { it.copy(volume = null) })).volume)
    }

    @Test fun textFieldAndZoom() {
        assertNull(ControllerStateMap.map(v2(TvStateV2.SCREEN_PC_NOT_FOUND)).textField)
        val t = ControllerStateMap.map(v2(TvStateV2.SCREEN_PC_NOT_FOUND, { it.copy(textField = TextFieldInfo("PC address", "192.168.1.")) }))
        assertEquals("PC address" to "192.168.1.", t.textField)
        assertFalse(ControllerStateMap.map(v2(TvStateV2.SCREEN_VIEWER)).zoomRow)
        assertTrue(ControllerStateMap.map(v2(TvStateV2.SCREEN_VIEWER, { it.copy(zoom = ZoomInfo(true, 1.0)) })).zoomRow)
    }

    @Test fun oldTvHidesThePadButKeepsBrowse() {
        val old = ControllerStateMap.map(TvStateV2(screen = TvStateV2.SCREEN_HOME)) // api missing = 1 (a 2.0 TV)
        assertEquals(StatusKind.OldTv, old.status)
        assertFalse(old.pad)
        assertTrue(ControllerStateMap.map(v2(TvStateV2.SCREEN_HOME)).pad)
    }

    @Test fun lostAndConnecting() {
        assertEquals(StatusKind.NotFound, ControllerStateMap.map(v2(TvStateV2.SCREEN_HOME), lost = true).status)
        assertEquals(StatusKind.Connecting, ControllerStateMap.map(null).status)
        assertFalse(ControllerStateMap.map(null).pad)
    }

    @Test fun answerNotes() {
        assertEquals(AckNote.NotForeground, ControllerStateMap.note(CastClient.Answer.Ignored("not_foreground")))
        assertEquals("other ignored answers are only logged", AckNote.None, ControllerStateMap.note(CastClient.Answer.Ignored("no_player")))
        assertEquals(AckNote.None, ControllerStateMap.note(CastClient.Answer.Ignored("volume_fixed")))
        assertEquals(AckNote.OldTv, ControllerStateMap.note(CastClient.Answer.OldTv))
        assertEquals(AckNote.None, ControllerStateMap.note(CastClient.Answer.Applied))
    }
}
