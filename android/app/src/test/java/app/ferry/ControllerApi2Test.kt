package app.ferry

import app.ferry.core.cast.CastClient
import app.ferry.core.cast.ControlV3
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.TvStateV2
import app.ferry.core.model.VolumeInfo
import app.ferry.core.model.ZoomInfo
import app.ferry.ui.phone.controller.AckNote
import app.ferry.ui.phone.controller.CardKind
import app.ferry.ui.phone.controller.ControllerStateMap
import app.ferry.ui.phone.controller.SliderMode
import app.ferry.core.FerryJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * §0.3 mixed versions [PO209] (Ph29b): a 2.2 phone in front of a 2.1 TV (state `api:2`) keeps the 2.1 controller —
 * no Zoom | Volume control, no More controls (speed / loop / frame), no scrub, 2.1 zoom steps; a 2.2 TV (`api:3`)
 * gets them. Plus the slider choice per screen kind (design §5.2.2, M230/M236(a)) and the new answer notes.
 */
class ControllerApi2Test {
    private val json = FerryJson

    /** A 2.1 TV's state answer while it plays a video (the shape `LegacyCastReceiverV2` writes). */
    private val tv21 = """{"api":2,"app":"2.1.200","screen":"player","kind":"video","source":"pc","title":"a.mp4",
        "playing":true,"position_ms":5000,"duration_ms":60000,"zoom":{"zoomable":false,"level":1.0},
        "volume":{"level":7,"max":15,"muted":false},"caps":{},"time_ms":1}"""

    @Test fun a21TvKeepsThe21Controller() {
        val st = json.decodeFromString(TvStateV2.serializer(), tv21)
        assertFalse(ControllerStateMap.v3(st))
        val view = ControllerStateMap.map(st)
        assertEquals(CardKind.Video, view.card)
        assertTrue(view.volume) // the 2.1 volume row
        assertNull(st.speed)
        assertNull(st.loop)
        // Ph29c (R25): a 2.1 TV has no `foreground` field: never the "Open Ferry on the TV" banner.
        assertNull(st.foreground)
        assertFalse(view.notInFront)
    }

    @Test fun a22TvNotInFrontShowsTheBannerInsteadOfCardAndPad() { // Ph29c, design §5.2.1
        val st = TvStateV2(api = 3, foreground = false)
        val view = ControllerStateMap.map(st)
        assertTrue(view.notInFront)
        assertFalse(view.pad)
        assertEquals(CardKind.None, view.card)
        assertFalse(view.idle) // Browse does not open by itself
        assertFalse(ControllerStateMap.map(st.copy(foreground = true)).notInFront)
    }

    @Test fun a22TvGetsTheV3Controls() {
        val st = json.decodeFromString(TvStateV2.serializer(), tv21.replace("\"api\":2", "\"api\":3"))
        assertTrue(ControllerStateMap.v3(st))
        assertFalse(ControllerStateMap.v3(null))
    }

    @Test fun sliderDefaultsVideoToVolumeOtherwiseZoom() { // M230 / M236(a)
        val video = TvStateV2(api = 3, screen = TvStateV2.SCREEN_PLAYER, zoom = ZoomInfo(zoomable = true), volume = VolumeInfo(7, 15, false))
        assertEquals(SliderMode.Volume, ControllerStateMap.sliderMode(video, CardKind.Video, null))
        assertEquals(SliderMode.Zoom, ControllerStateMap.sliderMode(video, CardKind.Photos, null))
        assertEquals(SliderMode.Zoom, ControllerStateMap.sliderMode(video, CardKind.Video, SliderMode.Zoom)) // remembered
        // not zoomable → Volume; fixed volume → Zoom; neither → no control
        assertEquals(SliderMode.Volume, ControllerStateMap.sliderMode(video.copy(zoom = ZoomInfo(false)), CardKind.Photos, SliderMode.Zoom))
        assertEquals(SliderMode.Zoom, ControllerStateMap.sliderMode(video.copy(volume = null), CardKind.Video, null))
        assertNull(ControllerStateMap.sliderMode(video.copy(volume = null, zoom = ZoomInfo(false)), CardKind.Video, null))
    }

    @Test fun v3AnswerNotes() {
        assertEquals(AckNote.Passthrough, ControllerStateMap.note(CastClient.Answer.Ignored(ControlV3.PASSTHROUGH)))
        assertEquals(AckNote.LoopTooShort, ControllerStateMap.note(CastClient.Answer.Ignored(ControlV3.LOOP_TOO_SHORT)))
        assertEquals(AckNote.None, ControllerStateMap.note(CastClient.Answer.Ignored(ControlV3.NOT_IN_FRONT)))
    }

    @Test fun continuousValuesDoNotTriggerAPoll() {
        assertTrue(ControllerStateMap.continuous(ControlRequest(ControlRequest.ZOOM, level = 2.0)))
        assertTrue(ControllerStateMap.continuous(ControlRequest(ControlV3.SCRUB, phase = ControlV3.PHASE_MOVE, positionMs = 1)))
        assertFalse(ControllerStateMap.continuous(ControlRequest(ControlV3.SCRUB, phase = ControlV3.PHASE_END, positionMs = 1)))
        assertFalse(ControllerStateMap.continuous(ControlRequest(ControlRequest.TOGGLE)))
    }
}
