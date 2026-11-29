package app.ferry

import app.ferry.core.model.CapsInfo
import app.ferry.player.PlayerRules
import app.ferry.player.PlayerRules.Line
import org.junit.Assert.assertEquals
import org.junit.Test

/** Ph17a (M24, U7): which line a video that does not play gets, with fake format and caps. */
class PlayerRulesTest {
    private val stick1080 = CapsInfo(avcMax = "1920x1080", hevcMax = "1920x1080", vp9Max = null)
    private val stick4k = CapsInfo(avcMax = "3840x2160", hevcMax = "3840x2160")
    private val none = CapsInfo()

    @Test fun decoderErrorOnA4kVideoAboveCapsSaysTooLarge() {
        assertEquals(Line.TOO_LARGE, PlayerRules.line(true, false, "video/hevc", 3840, 2160, 0, stick1080))
        assertEquals(Line.TOO_LARGE, PlayerRules.line(true, false, "video/avc", 3840, 2160, 0, stick1080))
        assertEquals(Line.TOO_LARGE, PlayerRules.line(true, false, "video/hevc", 7680, 4320, 0, stick4k)) // 8K
        assertEquals(Line.TOO_LARGE, PlayerRules.line(true, false, "video/hevc", 2160, 3840, 90, stick1080)) // portrait 4K
    }

    @Test fun otherwiseTheOldLines() {
        assertEquals(Line.FORMAT, PlayerRules.line(true, false, "video/hevc", 3840, 2160, 0, stick4k)) // fits
        assertEquals(Line.FORMAT, PlayerRules.line(true, false, "video/hevc", 1920, 1080, 0, stick1080))
        assertEquals(Line.FORMAT, PlayerRules.line(true, false, "video/hevc", 3840, 2160, 0, none)) // caps unknown
        assertEquals(Line.FORMAT, PlayerRules.line(true, false, "video/x-vnd.on2.vp9", 3840, 2160, 0, stick1080)) // no VP9 caps
        assertEquals(Line.FORMAT, PlayerRules.line(false, true, "video/hevc", 3840, 2160, 0, stick1080)) // container
        assertEquals(Line.OTHER, PlayerRules.line(false, false, "video/hevc", 3840, 2160, 0, stick1080)) // e.g. network
    }

    @Test fun onlyRealFourKSaysFourK() {
        // B171: a 1440p video above a 1080p stick's caps keeps the format line (it is not "4K/8K").
        assertEquals(Line.FORMAT, PlayerRules.line(true, false, "video/hevc", 2560, 1440, 0, stick1080))
        assertEquals(false, PlayerRules.tooLarge("video/avc", 0, 0, 0, stick1080))
    }
}
