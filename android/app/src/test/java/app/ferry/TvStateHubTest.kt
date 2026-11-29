package app.ferry

import app.ferry.core.model.TvStateV2
import app.ferry.ui.tv.TvStateHub
import org.junit.Assert.assertEquals
import org.junit.Test

/** Ph16 (CP119): the TV state hub — the most recently shown screen answers, a cast covers all, globals added. */
class TvStateHubTest {
    private val hub = TvStateHub { it.copy(api = TvStateV2.API, device = "Fire TV 1a2b", timeMs = 42) }

    @Test fun nothingShownIsOtherAndIdle() {
        val s = hub.snapshot()
        assertEquals(TvStateV2.SCREEN_OTHER, s.screen)
        assertEquals("idle", s.kind)
        assertEquals(2, s.api)
        assertEquals("Fire TV 1a2b", s.device)
        assertEquals(42L, s.timeMs)
    }

    @Test fun lastShownWinsAndClearingRevealsTheOneBelow() {
        hub.publish("home", TvStateV2(screen = TvStateV2.SCREEN_HOME))
        assertEquals("home", hub.snapshot().screen)
        hub.publish("player", TvStateV2(screen = TvStateV2.SCREEN_PLAYER, kind = "video", source = "pc", positionMs = 1_000))
        assertEquals("player", hub.snapshot().screen)
        // an update keeps its place (the player is still on top)
        hub.publish("player", TvStateV2(screen = TvStateV2.SCREEN_PLAYER, kind = "video", source = "pc", positionMs = 2_000))
        assertEquals(2_000L, hub.snapshot().positionMs)
        hub.publish("home", TvStateV2(screen = TvStateV2.SCREEN_HOME)) // re-published below: still below
        assertEquals("player", hub.snapshot().screen)
        hub.clear("player")
        assertEquals("home", hub.snapshot().screen)
        hub.clear("home")
        assertEquals(TvStateV2.SCREEN_OTHER, hub.snapshot().screen)
        hub.clear("nothing") // clearing an unknown owner is harmless
    }

    @Test fun aCastCoversEveryScreen() {
        hub.publish("home", TvStateV2(screen = TvStateV2.SCREEN_HOME))
        val cast = TvStateV2(screen = TvStateV2.SCREEN_CAST_VIDEO, kind = "video", source = "phone", playing = true)
        val s = hub.snapshot(cast)
        assertEquals("cast_video", s.screen)
        assertEquals("phone", s.source)
        assertEquals(2, s.api)
    }
}
