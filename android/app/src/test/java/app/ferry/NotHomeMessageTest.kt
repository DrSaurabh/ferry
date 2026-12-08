package app.ferry

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * M232 (plan Ph23): the phone's words when the PC refuses its network (`403 not_home_network`, mapped by
 * `core` `NotHomeLocateTest`), with the PC's name; and B19's "Looking for <PC>…" while the 10-s window runs.
 */
class NotHomeMessageTest {
    private val strings = File(RepoFiles.root, "android/app/src/main/res/values/strings.xml").readText()
    private val status = File(RepoFiles.root, "android/app/src/main/java/app/ferry/ui/common/Status.kt").readText()

    @Test fun wordingAsM232() {
        assertTrue(strings.contains("<string name=\"status_not_home\">%1\$s answered, but this phone is on a different network (guest Wi-Fi?). Connect the phone to the same Wi-Fi as the PC.</string>"))
        assertTrue(strings.contains("<string name=\"status_looking_name\">Looking for %1\$s…</string>"))
    }

    @Test fun statusShowsItWithTheName() {
        assertTrue(status.contains("is ConnectionState.NotHome -> stringResource(if (AppGraph.isTv) R.string.status_not_home_tv else R.string.status_not_home, s.name)"))
    }
}
