package app.ferry.ui.phone.send

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.ferry.AppGraph
import app.ferry.BuildConfig
import app.ferry.core.device.Device
import app.ferry.core.device.DeviceKey
import app.ferry.core.device.Devices
import app.ferry.core.upload.UploadTarget
import app.ferry.net.ConnectionState
import app.ferry.ui.common.SendTo
import app.ferry.ui.phone.PcChoice
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 2.3 Ph50 (design §1.5): the device the Send tab sends to. A PC that is picked becomes the default PC, as in 2.2. **A phone
 * or TV is the target only for this use of Ferry:** it lives here, with the activity, and goes by [SendTargetRule.back]. The
 * share sheet of other apps never asks here: it sends to the chosen PC.
 */
class SendToViewModel : ViewModel() {
    private val _device = MutableStateFlow<Device?>(null)

    /** The chosen phone or TV; null = the PC. */
    val device: StateFlow<Device?> = _device.asStateFlow()

    private val _switching = MutableStateFlow<DeviceKey?>(null)

    /** A PC that was just picked and is being connected to: it is what the screen shows and what Send uses, not the one before. */
    val switching: StateFlow<DeviceKey?> = _switching.asStateFlow()
    private var switch: Job? = null

    private var leftAt: Long? = null
    private var overdue = false

    /** Photos are picked on the Send tab. */
    var picking = false
        set(on) {
            field = on
            if (!on && overdue) thePcAgain()
        }

    /** What Send means at this moment; null = the PC the phone shows (`AppGraph.pcTarget`). */
    fun target(): SendTo? {
        val d = _device.value
        val pc = _switching.value
        return when {
            d != null -> of(d)
            pc != null -> SendTo(UploadTarget.of(pc, Device.PC))
            else -> null
        }
    }

    /** For [d], a phone or TV. CI only: the wait for one that is gone can be made shorter (`app.ferry.debug.WAIT_LIMIT_MS`). */
    fun of(d: Device): SendTo {
        val t = UploadTarget.of(d.key, d.type)
        val limit = AppGraph.debugWaitLimitMs.takeIf { BuildConfig.DEBUG && it > 0 }
        return SendTo(if (limit == null) t else t.copy(waitLimitMs = limit), d.takeIf { it.byCopy })
    }

    fun choose(d: Device) {
        AppGraph.event("device", "event" to "chosen", "id" to Devices.short(d.key), "type" to d.type)
        overdue = false
        if (d.type != Device.PC) {
            _device.value = d
            return
        }
        _device.value = null
        val now = (AppGraph.connection.state.value as? ConnectionState.Connected)?.key
        PcChoice.remember(d.key, d.address)
        if (now?.key == d.key.key) return
        switch?.cancel()
        _switching.value = d.key
        switch = viewModelScope.launch {
            try {
                AppGraph.connection.resetRetry()
                AppGraph.connection.relocate()
            } finally {
                if (_switching.value === d.key) _switching.value = null
            }
        }
    }

    /** Until a PC that was just picked is connected to (its folder is asked of it). */
    suspend fun settled() {
        switch?.join()
    }

    /** Ferry left the screen / is back on it ([nowMs] runs on while the phone sleeps). */
    fun left(nowMs: Long) { leftAt = nowMs }

    fun back(nowMs: Long) {
        val away = nowMs - (leftAt ?: return)
        leftAt = null
        if (_device.value == null) return
        when (SendTargetRule.back(away, picking)) {
            SendTargetRule.Back.Keep -> {}
            SendTargetRule.Back.ThePc -> thePcAgain()
            SendTargetRule.Back.ThePcAfterThePicks -> overdue = true
        }
    }

    private fun thePcAgain() {
        overdue = false
        if (_device.value == null) return
        _device.value = null
        AppGraph.log("send", "the PC is the target again")
    }
}
