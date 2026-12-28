package app.ferry.ui.tv

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.device.Device
import app.ferry.core.device.DeviceKey
import app.ferry.core.device.Devices
import app.ferry.core.net.FerryApi
import app.ferry.net.ConnectionState
import app.ferry.ui.phone.pc.LookRule
import app.ferry.ui.phone.send.SendTargetRule
import app.ferry.ui.phone.send.pcRow
import app.ferry.ui.tv.explorer.TvExplorer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 2.3 Ph54 (design §4.2): which device the TV looks into, the PC in use or any other that shows its files. It only looks: nothing
 * here changes the other device, and the TV's own PC stays what it was, also when another PC is looked into.
 */
object TvLook {
    /** Another device than the PC in use. No [api] yet and not [gone] = it is being looked for. */
    data class Other(val device: Device, val api: FerryApi? = null, val gone: Boolean = false)

    private val _other = MutableStateFlow<Other?>(null)

    /** null = the PC in use. */
    val other: StateFlow<Other?> = _other.asStateFlow()

    private var job: Job? = null

    /** The ways to the other devices looked into since Ferry started: whose file an address is. */
    private val ways = CopyOnWriteArrayList<FerryApi>()

    fun choose(d: Device, inUse: DeviceKey?) {
        AppGraph.event("device", "event" to "chosen", "id" to Devices.short(d.key), "type" to d.type)
        job?.cancel()
        TvExplorer.reset()
        _other.value = if (d.key.key == inUse?.key) null else Other(d)
        look()
    }

    /** Looks for the chosen device, and for no other (rule 0: found by its id). */
    fun look() {
        val o = _other.value ?: return
        _other.value = Other(o.device)
        job?.cancel()
        job = AppGraph.scope.launch {
            val b = AppGraph.devices.find(o.device.key)
            if (_other.value?.device?.key?.key != o.device.key.key) return@launch
            if (b == null) return@launch gone(o.device)
            ways.removeAll { it.base == b.api.base }
            ways += b.api
            _other.value = Other(o.device, b.api)
        }
    }

    /** [api] failed with [e]: if that says the device isn't there, it is gone until someone looks again. */
    fun failed(api: FerryApi, e: Exception) {
        val o = _other.value ?: return
        if (o.api === api && LookRule.gone(e)) gone(o.device)
    }

    private fun gone(d: Device) {
        _other.value = Other(d, gone = true)
        AppGraph.event("device", "event" to "gone", "id" to Devices.short(d.key), "type" to d.type, "in_use" to "yes")
    }

    /** Who can say whether the file from [url] arrived whole: the device it comes from. */
    fun owner(url: String): FerryApi? {
        val pc = AppGraph.connection.api()
        return if (pc?.base?.isHostOf(url) == true) pc else ways.firstOrNull { it.base.isHostOf(url) }
    }

    /** A file of another device than the PC in use: it has no card in **Continue**, which opens the PC's files. */
    fun fromAnother(url: String): Boolean = AppGraph.connection.api()?.base?.isHostOf(url) != true && ways.any { it.base.isHostOf(url) }

    /** CO311 (D§12): what the log may call the file from [url]: nothing if it is on another phone, TV or PC. */
    fun logName(name: String, url: String): String? = name.takeIf { !fromAnother(url) }

    /** The keys of the cards as they stood last (a new one comes last, so nothing moves under the focus). */
    private var order: List<String> = emptyList()

    /** Tests: the row as it is shown. */
    @Volatile var shown: List<TvLookCard> = emptyList()

    fun rows(found: List<Device>, pc: Device?): List<Device> = TvLookRule.rows(found, pc, order).also { l -> order = l.map { it.key.key } }
}

/** Pure (`TvLookRuleTest`). */
object TvLookRule {
    private val RANK = listOf(Device.PC, Device.PHONE, Device.TV)

    /** The PC in use, then other PCs, phones, TVs; what is found later stands at the end, in this order, too. [before] = the keys as shown last. */
    fun rows(found: List<Device>, pc: Device?, before: List<String>): List<Device> =
        placed(LookRule.rows(found, pc), pc, before)

    /** The same for **Send this file to…**: who can take a file. A TV with 2.2 takes files only from a phone's copy. */
    fun targets(found: List<Device>, pc: Device?, before: List<String>): List<Device> =
        placed(SendTargetRule.rows(found, pc).filter { !it.byCopy }, pc, before)

    private fun placed(all: List<Device>, pc: Device?, before: List<String>): List<Device> {
        val rest = all.filter { it.key.key != pc?.key?.key }
        val (old, new) = rest.partition { it.key.key in before }
        return all.filter { it.key.key == pc?.key?.key } + old.sortedBy { before.indexOf(it.key.key) } + new.sortedBy { RANK.indexOf(it.type) }
    }
}

/** Home and the TV's device lists look for devices when they are shown and every 10 s while they are (design §1.2). */
@Composable
fun TvLookForDevices() {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                withContext(Dispatchers.IO) { AppGraph.devices.refresh() }
                delay(10_000)
            }
        }
    }
}

/** A card of the row **Look inside**. */
class TvLookCard(val key: String, val device: Device, val title: String, val sub: String)

@Composable
fun tvLookCards(conn: ConnectionState, res: Resources): List<TvLookCard> {
    TvLookForDevices()
    val found by AppGraph.devices.list.collectAsState()
    return remember(found, conn) {
        val rows = TvLook.rows(found, conn.pcRow())
        val names = SendTargetRule.names(rows)
        rows.mapIndexed { i, d -> TvLookCard("d:" + d.key.key, d, names[i], res.getString(tvDeviceType(d.type))) }.also { TvLook.shown = it }
    }
}

fun tvDeviceType(type: String): Int = when (type) {
    Device.PC -> R.string.tv_look_pc
    Device.TV -> R.string.tv_look_tv
    else -> R.string.tv_look_phone
}
