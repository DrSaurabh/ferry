package app.ferry

import app.ferry.ui.tv.DecoderInfo
import app.ferry.ui.tv.TvCapsLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ph16 (M7): decoder caps over a fake codec list — software decoders ignored, best hardware size per codec. */
class TvCapsLogicTest {
    private fun dec(name: String, maxW: Int, maxH: Int, vararg mimes: String, encoder: Boolean = false, sw: Boolean = false, main10: Boolean = false) =
        DecoderInfo(name, encoder, sw, mimes.toList(), { _, w, h -> w <= maxW && h <= maxH }, { main10 })

    @Test fun softwareDecodersAreIgnored() {
        val emulator = listOf(
            dec("c2.goldfish.h264.decoder", 4096, 4096, TvCapsLogic.AVC),
            dec("c2.android.hevc.decoder", 4096, 4096, TvCapsLogic.HEVC, main10 = true),
            dec("OMX.google.vp9.decoder", 4096, 4096, TvCapsLogic.VP9),
            dec("OMX.android.goldfish.h264.decoder", 4096, 4096, TvCapsLogic.AVC),
            dec("c2.vendor.avc.decoder", 4096, 4096, TvCapsLogic.AVC, sw = true), // platform says software only
        )
        val caps = TvCapsLogic.compute(emulator)
        assertNull(caps.avcMax)
        assertNull(caps.hevcMax)
        assertNull(caps.vp9Max)
        assertFalse(caps.hevc10)
        assertTrue(TvCapsLogic.hardware(emulator).isEmpty())
    }

    @Test fun fireTvStickLike() {
        val stick = listOf(
            dec("OMX.MTK.VIDEO.DECODER.AVC", 1920, 1088, TvCapsLogic.AVC),
            dec("OMX.MTK.VIDEO.DECODER.HEVC", 4096, 2176, TvCapsLogic.HEVC, main10 = true),
            dec("OMX.MTK.VIDEO.ENCODER.AVC", 4096, 2176, TvCapsLogic.AVC, encoder = true), // encoders don't count
            dec("c2.android.avc.decoder", 4096, 4096, TvCapsLogic.AVC),
            dec("OMX.MTK.VIDEO.DECODER.VPX", 1280, 720, TvCapsLogic.VP9),
        )
        val caps = TvCapsLogic.compute(stick)
        assertEquals("1920x1080", caps.avcMax)
        assertEquals("3840x2160", caps.hevcMax)
        assertTrue(caps.hevc10)
        assertEquals("1280x720", caps.vp9Max)
    }

    @Test fun bestHardwareDecoderWins() {
        val two = listOf(
            dec("OMX.qcom.video.decoder.avc", 1920, 1080, TvCapsLogic.AVC),
            dec("OMX.qcom.video.decoder.avc.secure", 2560, 1440, "VIDEO/AVC"),
        )
        assertEquals("2560x1440", TvCapsLogic.maxFor(two, TvCapsLogic.AVC))
        assertNull(TvCapsLogic.maxFor(listOf(dec("OMX.x.avc", 640, 480, TvCapsLogic.AVC)), TvCapsLogic.AVC))
    }

    @Test fun aDecoderThatThrowsCountsAsNotSupporting() {
        val bad = DecoderInfo("OMX.broken.avc", false, false, listOf(TvCapsLogic.AVC), { _, _, _ -> error("boom") }, { error("boom") })
        assertNull(TvCapsLogic.maxFor(listOf(bad), TvCapsLogic.AVC))
        assertFalse(TvCapsLogic.compute(listOf(bad)).hevc10)
    }
}
