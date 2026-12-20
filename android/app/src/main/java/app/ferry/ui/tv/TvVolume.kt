package app.ferry.ui.tv

import android.content.Context
import android.media.AudioManager
import app.ferry.AppGraph
import app.ferry.core.model.ControlResult
import app.ferry.core.model.VolumeInfo

/**
 * The phone's volume buttons on the TV (design §1.1, M13) [H54]: STREAM_MUSIC up / down / mute / unmute with
 * `adjustStreamVolume(…, 0)` (no system UI flag); a TV with fixed volume (`isVolumeFixed`, e.g. HDMI-CEC only)
 * reports `volume:null` and ignores the action (`volume_fixed`).
 */
object TvVolume {
    private val am: AudioManager? get() = AppGraph.app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    fun state(): VolumeInfo? {
        val a = am ?: return null
        return try {
            if (a.isVolumeFixed) null
            else VolumeInfo(a.getStreamVolume(STREAM), a.getStreamMaxVolume(STREAM), a.isStreamMute(STREAM))
        } catch (e: Exception) {
            null
        }
    }

    fun adjust(action: String): ControlResult {
        val a = am
        if (a == null || a.isVolumeFixed) {
            AppGraph.event("volume", "action" to action, "result" to "fixed")
            return ControlResult.ignored(ControlResult.VOLUME_FIXED)
        }
        val direction = when (action) {
            "up" -> AudioManager.ADJUST_RAISE
            "down" -> AudioManager.ADJUST_LOWER
            "mute" -> AudioManager.ADJUST_MUTE
            else -> AudioManager.ADJUST_UNMUTE
        }
        return try {
            a.adjustStreamVolume(STREAM, direction, 0)
            AppGraph.event("volume", "action" to action, "level" to a.getStreamVolume(STREAM), "result" to "applied")
            ControlResult.APPLIED
        } catch (e: SecurityException) { // Do Not Disturb refuses mute changes
            AppGraph.event("volume", "action" to action, "result" to "refused")
            ControlResult.ignored(ControlResult.VOLUME_FIXED)
        }
    }

    /**
     * v3 (design §5.3, R21): absolute step [level] (clamped to 0..max) with `setStreamVolume(…, 0)`; logged as
     * `volume action=level level=<n>` (slider start/end values come from the phone's `slider` lines).
     */
    fun set(level: Int): ControlResult {
        val a = am
        if (a == null || a.isVolumeFixed) {
            AppGraph.event("volume", "action" to "level", "result" to "fixed")
            return ControlResult.ignored(ControlResult.VOLUME_FIXED)
        }
        return try {
            a.setStreamVolume(STREAM, level.coerceIn(0, a.getStreamMaxVolume(STREAM)), 0)
            AppGraph.event("volume", "action" to "level", "level" to a.getStreamVolume(STREAM), "result" to "applied")
            ControlResult.APPLIED
        } catch (e: SecurityException) { // Do Not Disturb
            AppGraph.event("volume", "action" to "level", "result" to "refused")
            ControlResult.ignored(ControlResult.VOLUME_FIXED)
        }
    }

    private const val STREAM = AudioManager.STREAM_MUSIC
}
