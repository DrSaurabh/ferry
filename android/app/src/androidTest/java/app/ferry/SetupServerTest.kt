package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiSelector
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.setup.SetupHost
import app.ferry.ui.nav.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Phone suite, 2.2 Ph32 (M1, M225, design §6.5, plan §1 row M1): More › Set up another device starts the setup server
 * (8767 or the next free port) only while the screen shows (rule 8). `/Ferry.apk` from 127.0.0.1 hashes to the
 * installed APK, `/tv` → 302 `/Ferry.apk`, anything else 404; "A Fire TV" shows `<ip>:<port>/tv` big; Back closes the
 * server (`setup.server event=stop`, the port no longer answers).
 */
@RunWith(AndroidJUnit4::class)
class SetupServerTest {
    private val ctx get() = Probe.context
    private val d get() = SendHelpers.device

    @Test
    fun setupScreenServesTheInstalledApk() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        LaunchHelpers.launch().use { sc ->
            PhoneNav.waitSend(sc)
            PhoneNav.select(sc, app.ferry.ui.nav.Tab.More)
            PhoneNav.waitScreen(sc, Screen.More)
            val row = ctx.getString(R.string.setup_title)
            SendHelpers.tapUntil("More › Set up another device", By.text(row), UiSelector().text(row)) { PhoneNav.screen(sc) == Screen.SetupDevice }
            PhoneNav.waitScreen(sc, Screen.SetupDevice)
            SendHelpers.waitUntil("setup server listening", 15_000) { SetupHost.port > 0 }
            val port = SetupHost.port
            Probe.record("setup_port", port)

            // /Ferry.apk = the installed APK, byte for byte (M1)
            val apk = File(ctx.applicationInfo.sourceDir)
            val (code, sha) = get(port, "/Ferry.apk") { c -> sha256(c.inputStream.use { it.readBytes() }) }
            assertEquals(200, code)
            assertEquals("served APK = installed APK", sha256(apk.readBytes()), sha)
            Probe.record("setup_apk", "size=${apk.length()} sha256=$sha")

            // /tv → 302 /Ferry.apk; anything else 404 (nothing else is served)
            val (tv, loc) = get(port, "/tv") { c -> c.getHeaderField("Location") }
            assertEquals(302, tv)
            assertTrue("redirect to /Ferry.apk: $loc", loc?.endsWith("/Ferry.apk") == true)
            assertEquals(404, get(port, "/api/v1/state") { }.first)
            val (root, page) = get(port, "/") { c -> c.inputStream.use { String(it.readBytes()) } }
            assertEquals(200, root)
            assertTrue("the page links the APK: $page", page.contains("/Ferry.apk"))

            // "A Fire TV" → the address big, with /tv
            val tvRow = ctx.getString(R.string.setup_tv)
            SendHelpers.tap(tvRow)
            // B399: the address appears in place; UiAutomation's node cache missed it twice (run 51122892764, B289 family)
            // while the screenshot showed it, so it is read afresh.
            SendHelpers.waitUntil("TV address shown", 10_000) { SendHelpers.hasFresh(By.textEndsWith(":$port/tv")) }
            SendHelpers.settle()
            Shots.take("setup-device")
            assertTrue(SendHelpers.logged("screen name=setup_device"))
            assertTrue(SendHelpers.logged("tap id=more.setup"))
            assertTrue(SendHelpers.logged("setup.server event=start"))
            assertTrue(SendHelpers.logged("setup.server event=get served=/Ferry.apk"))

            // Back: the server closes with the screen (rule 8)
            d.pressBack()
            PhoneNav.waitScreen(sc, Screen.More, "Back from setup_device → More")
            SendHelpers.waitUntil("setup server stopped", 10_000) { SetupHost.port == 0 && SendHelpers.logged("setup.server event=stop") }
            val closed = try {
                get(port, "/") { }.first
                false
            } catch (e: IOException) {
                true
            }
            assertTrue("the port no longer answers after Back", closed)
        }
    }

    private fun <T> get(port: Int, path: String, read: (HttpURLConnection) -> T): Pair<Int, T> {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false
        c.connectTimeout = 5_000
        c.readTimeout = 30_000
        try {
            val code = c.responseCode
            return code to read(c)
        } finally {
            c.disconnect()
        }
    }

    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
}
