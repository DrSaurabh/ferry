package app.ferry.ui.tv

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import app.ferry.AppGraph
import app.ferry.core.model.CapsInfo

/**
 * One decoder as [TvCapsLogic] sees it: [supports] = `VideoCapabilities.areSizeAndRateSupported(w, h, 30)` for a
 * mime, [main10] = HEVC Main10 profile listed. Fakes in `TvCapsLogicTest`.
 */
class DecoderInfo(
    val name: String,
    val encoder: Boolean,
    val softwareOnly: Boolean,
    val mimes: List<String>,
    val supports: (mime: String, w: Int, h: Int) -> Boolean,
    val main10: (mime: String) -> Boolean,
)

/**
 * Decoder caps (design §1.4, M7): the largest size each codec's best **hardware** decoder takes, from 3840×2160,
 * 2560×1440, 1920×1080, 1280×720; software decoders (by name, M7, and the platform's own flag) are ignored. Pure.
 */
object TvCapsLogic {
    const val AVC = "video/avc"
    const val HEVC = "video/hevc"
    const val VP9 = "video/x-vnd.on2.vp9"
    val SIZES = listOf(3840 to 2160, 2560 to 1440, 1920 to 1080, 1280 to 720)
    /** M7's names, plus the API 25 emulator's `OMX.android.goldfish.` (B166). */
    private val SOFTWARE = listOf("OMX.google.", "c2.android.", "c2.goldfish.", "OMX.android.goldfish.")

    fun isSoftware(d: DecoderInfo) = d.softwareOnly || SOFTWARE.any { d.name.startsWith(it, ignoreCase = true) }

    fun hardware(all: List<DecoderInfo>) = all.filter { !it.encoder && !isSoftware(it) }

    /** "3840x2160" … or null when no hardware decoder takes even 1280×720 of [mime]. */
    fun maxFor(all: List<DecoderInfo>, mime: String): String? {
        val ds = hardware(all).filter { d -> d.mimes.any { it.equals(mime, ignoreCase = true) } }
        for ((w, h) in SIZES) if (ds.any { runCatching { it.supports(mime, w, h) }.getOrDefault(false) }) return "${w}x$h"
        return null
    }

    fun compute(all: List<DecoderInfo>) = CapsInfo(
        avcMax = maxFor(all, AVC),
        hevcMax = maxFor(all, HEVC),
        hevc10 = hardware(all).any { d -> d.mimes.any { it.equals(HEVC, true) } && runCatching { d.main10(HEVC) }.getOrDefault(false) },
        vp9Max = maxFor(all, VP9),
    )
}

/** This TV's caps (M7): computed once from `MediaCodecList(REGULAR_CODECS)`, logged (`caps codec= max=`). */
object TvCaps {
    @Volatile private var cached: CapsInfo? = null
    /** Hardware decoder names (log, tests). */
    @Volatile var hardwareNames: List<String> = emptyList()
        private set

    fun info(): CapsInfo = cached ?: synchronized(this) { cached ?: compute().also { cached = it } }

    private fun compute(): CapsInfo {
        val all = try {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.map { wrap(it) }
        } catch (e: Exception) {
            AppGraph.log("caps", "codec list not read: $e")
            emptyList()
        }
        val caps = TvCapsLogic.compute(all)
        hardwareNames = TvCapsLogic.hardware(all).map { it.name }
        AppGraph.event("caps", "codec" to "avc", "max" to (caps.avcMax ?: "none"))
        AppGraph.event("caps", "codec" to "hevc", "max" to (caps.hevcMax ?: "none"), "main10" to caps.hevc10)
        AppGraph.event("caps", "codec" to "vp9", "max" to (caps.vp9Max ?: "none"))
        if (hardwareNames.isEmpty()) {
            AppGraph.log("caps", "software decoders only (${all.count { !it.encoder }} decoders: ${all.filter { !it.encoder }.joinToString { it.name }.take(400)})")
        } else {
            AppGraph.log("caps", "hardware decoders: ${hardwareNames.joinToString()}")
        }
        return caps
    }

    private fun wrap(c: MediaCodecInfo): DecoderInfo {
        val soft = Build.VERSION.SDK_INT >= 29 && c.isSoftwareOnly
        return DecoderInfo(
            name = c.name,
            encoder = c.isEncoder,
            softwareOnly = soft,
            mimes = c.supportedTypes.toList(),
            supports = { mime, w, h ->
                c.getCapabilitiesForType(mime).videoCapabilities?.areSizeAndRateSupported(w, h, 30.0) == true
            },
            main10 = { mime ->
                c.getCapabilitiesForType(mime).profileLevels.any { it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 }
            },
        )
    }
}
