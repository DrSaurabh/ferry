package app.ferry.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Ph16: which fields each control action needs (design §1.1, plan §2.4) — `ControlValidation`. */
class ControlV2ValidationTest {
    private fun ok(c: ControlRequest) = assertNull(c.toString(), ControlValidation.problem(c))
    private fun bad(c: ControlRequest) = assertNotNull(c.toString(), ControlValidation.problem(c))
    private val item = CastItem("http://10.0.2.2:18769/api/v1/outbox/1/big.mp4", "big.mp4", "video/mp4", 10)

    @Test fun twoPointOhActionsAsBefore() {
        for (a in listOf("toggle", "play", "pause", "next", "prev", "stop")) ok(ControlRequest(a))
        ok(ControlRequest("seek", deltaMs = -10_000))
        bad(ControlRequest("seek"))
        ok(ControlRequest("interval", intervalMs = 3_000))
        bad(ControlRequest("interval"))
        bad(ControlRequest("interval", intervalMs = 0))
        bad(ControlRequest("rewind"))
        bad(ControlRequest(""))
    }

    @Test fun keys() {
        for (k in ControlRequest.KEYS) ok(ControlRequest("key", key = k))
        bad(ControlRequest("key"))
        bad(ControlRequest("key", key = "power"))
        bad(ControlRequest("key", key = "UP"))
    }

    @Test fun seekToZoomVolume() {
        ok(ControlRequest("seek_to", positionMs = 0))
        ok(ControlRequest("seek_to", positionMs = 90_000))
        bad(ControlRequest("seek_to"))
        bad(ControlRequest("seek_to", positionMs = -1))
        for (z in listOf("in", "out", "fit")) ok(ControlRequest("zoom", zoom = z))
        ok(ControlRequest("zoom", panDx = 0.25, panDy = -1.0))
        ok(ControlRequest("zoom", panDy = 1.0))
        bad(ControlRequest("zoom"))
        bad(ControlRequest("zoom", zoom = "huge"))
        bad(ControlRequest("zoom", panDx = 1.5))
        for (v in listOf("up", "down", "mute", "unmute")) ok(ControlRequest("volume", volume = v))
        bad(ControlRequest("volume"))
        bad(ControlRequest("volume", volume = "max"))
    }

    @Test fun textShuffleDateLine() {
        ok(ControlRequest("text", text = "192.168.1.20"))
        ok(ControlRequest("text", text = "", submit = true))
        bad(ControlRequest("text"))
        ok(ControlRequest("text", text = "x".repeat(1000))) // 2.2 S5: ≤ 1 000 chars (2.1: 200)
        bad(ControlRequest("text", text = "x".repeat(1001)))
        ok(ControlRequest("shuffle", on = true))
        ok(ControlRequest("date_line", on = false))
        bad(ControlRequest("shuffle"))
        bad(ControlRequest("date_line"))
    }

    @Test fun open() {
        ok(ControlRequest("open", kind = "video", items = listOf(item), start = 0, source = "pc"))
        ok(ControlRequest("open", kind = "photos", items = listOf(item, item), start = 1))
        ok(ControlRequest("open", kind = "document", items = listOf(item)))
        bad(ControlRequest("open", kind = "music", items = listOf(item)))
        bad(ControlRequest("open", kind = "video"))
        bad(ControlRequest("open", kind = "video", items = emptyList()))
        bad(ControlRequest("open", kind = "video", items = listOf(item), start = 1))
        bad(ControlRequest("open", kind = "video", items = listOf(item.copy(url = "file:///x.mp4"))))
    }

    @Test fun resultLogText() {
        assertEquals("applied", ControlResult.APPLIED.logText)
        assertEquals("ignored:no_player", ControlResult.ignored(ControlResult.NO_PLAYER).logText)
    }
}
