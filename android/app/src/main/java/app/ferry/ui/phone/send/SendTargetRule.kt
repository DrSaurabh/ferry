package app.ferry.ui.phone.send

import app.ferry.core.device.Device
import app.ferry.core.device.DeviceKey
import app.ferry.core.discovery.ChooserDefault

/** 2.3 Ph50 (design §1.5, H223): where the Send tab sends to. Pure (`SendTargetRuleTest`). */
object SendTargetRule {
    /** Longer than this away from Ferry, and a phone or TV isn't the target any more: photos must not go to the last one unnoticed. */
    const val AWAY_MS = 30 * 60_000L

    /** What becomes of a chosen phone or TV when Ferry is back on the screen. */
    enum class Back { Keep, ThePc, ThePcAfterThePicks }

    fun back(awayMs: Long, picking: Boolean): Back = when {
        awayMs <= AWAY_MS -> Back.Keep
        picking -> Back.ThePcAfterThePicks // never while photos are picked
        else -> Back.ThePc
    }

    /**
     * The rows of the sheet: the PC in use first (known without a search), then every device that can receive, in the order
     * they were found: rows never change places under the finger.
     */
    fun rows(found: List<Device>, pc: Device?): List<Device> =
        listOfNotNull(pc) + found.filter { it.canReceive && it.key.key != pc?.key?.key }

    /** Exactly one row has the tick (B7), or none if the target isn't there now. */
    fun ticked(rows: List<Device>, target: DeviceKey?): Int = rows.indexOfFirst { it.key.key == target?.key }

    /** Equal names are allowed (design §1.1); then the end of the address tells them apart. */
    fun names(rows: List<Device>): List<String> = ChooserDefault.labels(rows, { it.key.name.ifBlank { it.host } }, { it.host })
}
