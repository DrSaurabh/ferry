package app.ferry.ui.tv

import android.content.res.Resources
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.ferry.AppGraph
import app.ferry.R
import app.ferry.core.SystemClock
import app.ferry.core.device.Device
import app.ferry.core.device.Devices
import app.ferry.core.net.FerryApi
import app.ferry.core.net.FerryException
import app.ferry.core.upload.EngineState
import app.ferry.core.upload.FailReason
import app.ferry.core.upload.ItemMeta
import app.ferry.core.upload.ItemStatus
import app.ferry.core.upload.OpenedSource
import app.ferry.core.upload.SourceMeta
import app.ferry.core.upload.StopReason
import app.ferry.core.upload.Summary
import app.ferry.core.upload.UploadEngine
import app.ferry.core.upload.UploadItem
import app.ferry.core.upload.UploadSource
import app.ferry.core.upload.UploadTarget
import app.ferry.ui.common.FerryTonalButton
import app.ferry.ui.common.LogError
import app.ferry.ui.common.TransferMath
import app.ferry.ui.common.logDialog
import app.ferry.ui.common.onClickLogged
import app.ferry.ui.common.requestFocusSoon
import app.ferry.ui.overlay.FerryOverlay
import app.ferry.ui.overlay.OverlayButton
import app.ferry.ui.overlay.OverlayHost
import app.ferry.ui.phone.send.SendTargetRule
import app.ferry.ui.phone.send.pcRow
import app.ferry.ui.theme.FerryTokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.InputStream
import java.util.UUID

/**
 * 2.3 Ph54 (design §4.3): **Send this file to…** on a card of From other devices: one file at a time, to exactly the device that was
 * picked (rule 0: [UploadEngine] with its id, the checksum at the end). The TV's own copy stays.
 */
object TvSend {
    /** The file of the card that has the focus: the Menu's first item is for it. */
    @Volatile var focused: File? = null

    /** The file a device is being chosen for. */
    val choosing = MutableStateFlow<File?>(null)

    /** [percent] while it runs, then [result]: "Saved on <device>" or why not ([failed]). */
    class Bar(val name: String, val to: String, val percent: Int = 0, val result: String? = null, val failed: Boolean = false)

    val bar = MutableStateFlow<Bar?>(null)

    private var job: Job? = null
    val running: Boolean get() = job?.isActive == true

    /** Menu › Send this file to…. */
    fun choose() {
        val f = focused ?: return
        if (running) return Toast.makeText(AppGraph.app, AppGraph.app.getString(R.string.tv_send_busy), Toast.LENGTH_LONG).show()
        choosing.value = f
    }

    /** Main thread. */
    fun send(f: File, to: Device, name: String) {
        if (running) return
        AppGraph.event("device", "event" to "chosen", "id" to Devices.short(to.key), "type" to to.type)
        bar.value = Bar(f.name, name)
        job = AppGraph.scope.launch(Dispatchers.IO) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val at: FerryApi? = AppGraph.devices.bind(to.key, to.address)?.api
                val e = UploadEngine(
                    scope, { at }, { AppGraph.devices.find(to.key)?.api }, SystemClock,
                    log = { AppGraph.log("tv", "send: $it") }, event = { n, kv -> AppGraph.event(n, *kv) },
                    // nobody waits before a TV for ten minutes, and nothing is kept for later
                    target = UploadTarget(to.key, to.type, waitMs, handsOver = false),
                )
                val batch = UUID.randomUUID().toString().take(8) + ";1;1"
                e.add(listOf(UploadItem(1, Own(f), f.name, f.length(), f.lastModified().takeIf { it > 0 }, meta = ItemMeta(batch = batch, media = false))))
                val watch = scope.launch { e.state.collect { s -> percent(s)?.let { bar.value = Bar(f.name, name, it) } } }
                val sum = e.awaitFinished()
                watch.cancelAndJoin() // or a late "40 %" would stand over the result
                val end = TvSendWords.end(AppGraph.app.resources, e.state.value.items.firstOrNull()?.status, sum, name, to.type)
                AppGraph.log("tv", "send to a ${to.type} ended: saved=${sum.saved} already=${sum.alreadyOnPc} failed=${sum.failed} not_sent=${sum.notSent}")
                bar.value = Bar(f.name, name, 100, end.text, end.failed)
            } finally {
                scope.cancel()
            }
        }
    }

    private fun percent(s: EngineState): Int? = (s.items.firstOrNull()?.status as? ItemStatus.Sending)?.let { TransferMath.percent(it) }

    /** How long it waits for a device that doesn't answer (tests: shorter). */
    @Volatile var waitMs = 60_000L

    /** The TV's own copy, read as it is. */
    private class Own(private val f: File) : UploadSource {
        override val displayName: String get() = f.name
        override fun refresh() = SourceMeta(f.length(), f.lastModified().takeIf { it > 0 })
        override fun open(): OpenedSource {
            val input = try {
                f.inputStream()
            } catch (e: java.io.IOException) {
                throw FerryException.SourceUnreadable(e)
            }
            return object : OpenedSource {
                override val length = input.channel.size()
                override val stream: InputStream = input
                override fun close() = input.close()
            }
        }
    }
}

/** How a send ended, in words. */
object TvSendWords {
    class End(val text: String, val failed: Boolean)

    fun end(r: Resources, st: ItemStatus?, sum: Summary, device: String, type: String): End = when (st) {
        is ItemStatus.Saved -> End(
            (if (st.renamed) r.getString(R.string.tv_send_saved_as, device, st.savedAs) else r.getString(R.string.row_saved_on, device)) +
                // rule 0, clause 3: not silently
                (if (sum.savedWithoutDate > 0) ". " + r.getQuantityString(R.plurals.arrived_without_date, 1, 1) else ""),
            false,
        )
        is ItemStatus.AlreadyOnPc -> End(r.getString(R.string.row_already_on, device), false)
        is ItemStatus.NotSent -> End(
            when (st.reason) {
                is StopReason.DiskFull -> r.getString(if (type == Device.TV) R.string.device_full_tv else R.string.tv_send_full, device)
                StopReason.PcNotFound, StopReason.Closed -> r.getString(R.string.look_gone, device)
                else -> r.getString(R.string.tv_send_failed, device)
            }, true,
        )
        is ItemStatus.Failed -> End(
            when (st.reason) {
                FailReason.NoAccess -> r.getString(R.string.row_failed_no_access)
                FailReason.TooBig -> r.getString(R.string.row_failed_too_big)
                else -> r.getString(R.string.tv_send_failed, device)
            }, true,
        )
        else -> End(r.getString(R.string.tv_send_failed, device), true)
    }
}

/** What the instrumented tests read. */
object TvSendProbe {
    @Volatile var rows: List<Device> = emptyList()
    @Volatile var names: List<String> = emptyList()
    /** The key of the device that has the focus. */
    @Volatile var focused: String? = null
}

/** The device list. The focus starts on the first device; OK sends; Back leaves. New devices come last and none goes away under the focus. */
@Composable
fun TvSendOverlay() {
    val file = TvSend.choosing.collectAsState().value ?: return
    val conn by AppGraph.connection.state.collectAsState()
    val found by AppGraph.devices.list.collectAsState()
    TvLookForDevices()
    val held = remember(file) { arrayOf(emptyList<Device>()) }
    val now = remember(file, found, conn) {
        val old = held[0]
        val there = TvLookRule.targets(found, conn.pcRow().takeIf { old.isEmpty() }, old.map { it.key.key })
        // once shown a row stays, at its place: OK must never mean another device than the one that is read there
        (old.map { o -> there.firstOrNull { it.key.key == o.key.key } ?: o } + there.filter { d -> old.none { it.key.key == d.key.key } }).also { held[0] = it }
    }
    val names = SendTargetRule.names(now)
    TvSendProbe.rows = now
    TvSendProbe.names = names
    fun close() { TvSend.choosing.value = null }
    val first = remember(file) { FocusRequester() }
    LaunchedEffect(file) {
        if (now.isEmpty()) return@LaunchedEffect // then Cancel has it, and a device that is found later doesn't take it away
        delay(300) // after the overlay has given the focus to its button
        requestFocusSoon(first) { TvSendProbe.focused == now.first().key.key }
    }
    FerryOverlay(
        name = "tv_send",
        title = stringResource(R.string.tv_send_title),
        body = file.name,
        buttons = listOf(OverlayButton("tv_send.cancel", stringResource(R.string.cancel), choice = "cancel") { close() }),
        dismiss = ::close,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                now.forEachIndexed { i, d ->
                    key(d.key.key) {
                        FerryTonalButton(
                            onClick = onClickLogged("tv_send.device") {
                                logDialog("tv_send", d.type)
                                close()
                                TvSend.send(file, d, names[i])
                            },
                            modifier = (if (i == 0) Modifier.focusRequester(first) else Modifier).fillMaxWidth().testTag("tv-send-$i").onFocusChanged {
                                if (it.hasFocus) {
                                    TvSendProbe.focused = d.key.key
                                    OverlayHost.focusedButton = "tv_send.device"
                                } else if (TvSendProbe.focused == d.key.key) TvSendProbe.focused = null
                            },
                        ) { Text(names[i], maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
            Text(stringResource(R.string.send_to_phones_note), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** "Sending <name> to <device>… 40 %", then how it ended, for a few seconds; it takes no key. */
@Composable
fun TvSendBar() {
    val b = TvSend.bar.collectAsState().value ?: return
    KeepScreenOn.Pinned(b.result == null) // a big file takes minutes; asleep the TV would break it off
    LaunchedEffect(b.result) {
        if (b.result == null) return@LaunchedEffect
        delay(if (b.failed) 10_000 else 6_000)
        TvSend.bar.compareAndSet(b, null)
    }
    val text = b.result ?: stringResource(R.string.tv_send_running, b.name, b.to, b.percent)
    if (b.failed) LogError(text)
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.align(Alignment.BottomCenter).padding(horizontal = 48.dp).padding(bottom = 96.dp).widthIn(max = 760.dp)
                .background(FerryTokens.scrimStrong, FerryTokens.shapeS).padding(16.dp).testTag("tv-send-bar"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (b.result == null) LinearProgressIndicator(progress = { b.percent / 100f }, modifier = Modifier.fillMaxWidth())
        }
    }
}
