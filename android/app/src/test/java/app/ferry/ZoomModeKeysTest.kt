package app.ferry

import android.view.KeyEvent
import app.ferry.ui.tv.ZoomAction
import app.ferry.ui.tv.ZoomModeKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Ph17a (design §3 [H68], T7): zoom mode's key → action table, pan direction, badge level text. */
class ZoomModeKeysTest {
    @Test fun keyTable() {
        assertEquals(ZoomAction.PAN_UP, ZoomModeKeys.action(KeyEvent.KEYCODE_DPAD_UP))
        assertEquals(ZoomAction.PAN_DOWN, ZoomModeKeys.action(KeyEvent.KEYCODE_DPAD_DOWN))
        assertEquals(ZoomAction.PAN_LEFT, ZoomModeKeys.action(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(ZoomAction.PAN_RIGHT, ZoomModeKeys.action(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(ZoomAction.ZOOM_IN, ZoomModeKeys.action(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD))
        assertEquals(ZoomAction.ZOOM_OUT, ZoomModeKeys.action(KeyEvent.KEYCODE_MEDIA_REWIND))
        assertEquals(ZoomAction.FIT, ZoomModeKeys.action(KeyEvent.KEYCODE_DPAD_CENTER))
        assertEquals(ZoomAction.FIT, ZoomModeKeys.action(KeyEvent.KEYCODE_ENTER))
    }

    @Test fun otherKeysAreNotZoomModes() {
        assertNull(ZoomModeKeys.action(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        assertNull(ZoomModeKeys.action(KeyEvent.KEYCODE_MENU))
        assertNull(ZoomModeKeys.action(KeyEvent.KEYCODE_BACK))
    }

    @Test fun panMovesTheViewFifteenPercent() {
        assertEquals(-0.15f to 0f, ZoomModeKeys.panFraction(ZoomAction.PAN_RIGHT))
        assertEquals(0.15f to 0f, ZoomModeKeys.panFraction(ZoomAction.PAN_LEFT))
        assertEquals(0f to -0.15f, ZoomModeKeys.panFraction(ZoomAction.PAN_DOWN))
        assertEquals(0f to 0.15f, ZoomModeKeys.panFraction(ZoomAction.PAN_UP))
    }

    @Test fun levelText() {
        assertEquals("2×", ZoomModeKeys.levelText(2f))
        assertEquals("1.5×", ZoomModeKeys.levelText(1.5f))
        assertEquals("1×", ZoomModeKeys.levelText(1f))
    }
}
