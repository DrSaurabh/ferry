package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.HostPort
import app.ferry.core.cast.CastClient
import app.ferry.core.model.ControlRequest
import app.ferry.core.model.TvStateV2
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.nav.Screen
import app.ferry.ui.tv.CastReceiverHost
import app.ferry.ui.tv.RowFocus
import app.ferry.ui.tv.TvPlayerState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ph28a (B17, design §5.6): a video started from the TV home's Videos row plays in that row's playlist. The phone's
 * `next` plays the next video (state index/count/title); at the last one `next` changes nothing and the badge says
 * "Last video"; `prev` near the start goes back one; Back leaves the whole list (one level, Home).
 */
@RunWith(AndroidJUnit4::class)
class TvPlaylistTest {
    private var id = 5_000L
    private val client by lazy { CastClient(AppGraph.httpClient(), HostPort("127.0.0.1", CastReceiverHost.PORT)) }

    private fun ctl(c: ControlRequest): CastClient.Answer {
        val a = runBlocking { client.controlV2(c.copy(id = ++id)) }
        Probe.record("ctl", "${c.action} → $a")
        return a
    }

    private fun state(): TvStateV2 = runBlocking { client.stateV2() }

    private fun waitState(what: String, timeoutMs: Long = 20_000, cond: (TvStateV2) -> Boolean) {
        var last: TvStateV2? = null
        try {
            SendHelpers.waitUntil(what, timeoutMs) { state().also { last = it }.let(cond) }
        } finally {
            Probe.record("state", "$what: $last")
        }
    }

    @Test
    fun nextAndPrevMoveInTheVideosRow() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        TvHelpers.leaveTouchMode()
        LaunchHelpers.launch().use { sc ->
            SendHelpers.waitConnected()
            val t = TvHelpers(sc)
            t.waitOutbox("big.mp4")
            SendHelpers.waitUntil("cast receiver listening", 15_000) { CastReceiverHost.listening }
            t.focusCard("videos", t.vm.outbox.value!!.files.first { it.kind == "video_playable" }.name)
            t.waitFocus("first Videos card focused") { t.current == RowFocus("videos", 0) }
            val videos = t.vm.outbox.value!!.files.filter { it.kind == "video_playable" }.map { it.name }
            Probe.record("playlist", videos.joinToString())
            check(videos.size >= 2) { "the outbox needs two videos: $videos" }
            val first = t.title
            assertEquals(videos[0], first)

            t.ok("player shown") { it is Screen.TvPlayer }
            waitState("first video in the player") { it.screen == "player" && it.title == videos[0] && it.index == 0 && it.count == videos.size }

            assertEquals(CastClient.Answer.Applied, ctl(ControlRequest(ControlRequest.NEXT)))
            waitState("next → second video") { it.title == videos[1] && it.index == 1 && it.count == videos.size }
            SendHelpers.settle()
            Shots.take("tv-playlist-next")

            // To the last one, then once more: nothing changes, "Last video".
            for (i in 2 until videos.size) {
                assertEquals(CastClient.Answer.Applied, ctl(ControlRequest(ControlRequest.NEXT)))
                waitState("next → video ${i + 1}") { it.index == i && it.title == videos[i] }
            }
            val last = videos.size - 1
            assertEquals(CastClient.Answer.Applied, ctl(ControlRequest(ControlRequest.NEXT)))
            val lastText = Probe.context.getString(R.string.tv_last_video)
            SendHelpers.waitUntil("badge Last video", 5_000) { TvPlayerState.playlistBadge == lastText }
            assertEquals(last, state().index)
            SendHelpers.waitText(lastText, 3_000)

            // Previous from the start of a video goes back one (more than 3 s in it would start it again).
            ctl(ControlRequest(ControlRequest.PAUSE))
            ctl(ControlRequest(ControlRequest.SEEK_TO, positionMs = 0))
            waitState("at 0:00") { it.positionMs < 2_000 && !it.playing }
            assertEquals(CastClient.Answer.Applied, ctl(ControlRequest(ControlRequest.PREV)))
            waitState("prev → video ${last}") { it.index == last - 1 && it.title == videos[last - 1] }

            // Back leaves the whole list.
            SendHelpers.device.pressBack()
            SendHelpers.waitUntil("home again", 10_000) { t.screen() is Screen.TvHome }
            assertEquals(1, t.stackSize())
            SendHelpers.waitUntil("logged", 5_000) { SendHelpers.logged("next (phone): 2 of ${videos.size}") }
        }
    }
}
