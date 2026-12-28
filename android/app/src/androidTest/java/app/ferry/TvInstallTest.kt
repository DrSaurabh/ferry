package app.ferry

import android.app.Instrumentation
import android.content.Intent
import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.install.ApkInstaller
import app.ferry.net.ConnectionState
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.ui.common.InstallFlow
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Collections

/**
 * TV suite class 5 (plan §4.14) [T4]: D-pad to the Apps row, OK on `Test.apk` → progress dialog → the APK is
 * downloaded into `files/apk/<id>.apk` → (if Ferry may not install apps yet) "Ferry needs your permission to install
 * apps…" with **Open Settings** focused (Ph10) → one OK press → `MANAGE_UNKNOWN_APP_SOURCES` for `package:app.ferry` (caught); once installs are allowed,
 * Ferry opens the installer: `ACTION_VIEW` of the FileProvider URI with the APK MIME type and a read grant; the
 * bytes behind it equal the PC's file. When the installer returns, `files/apk` is emptied. Both system screens are caught and blocked by an `ActivityMonitor` (as Ph7's `UpdateBannerTest`, B64).
 * Run twice (B72): first not allowed (ends at the settings screen), then [TvInstallAllowedTest] after the host allowed
 * installs (API 30 kills the app when that setting changes, so the test cannot change it from inside).
 */
@RunWith(AndroidJUnit4::class)
open class TvInstallTest {
    private val ctx get() = Probe.context

    /** TvInstallAllowedTest: the host ran `appops set app.ferry REQUEST_INSTALL_PACKAGES allow` before the class. */
    protected open val mustBeAllowed = false

    /** Records (and blocks) the two system screens; reads the installer's URI at once, as the installer would. */
    private class Recorder : Instrumentation.ActivityMonitor() {
        val intents: MutableList<Intent> = Collections.synchronizedList(mutableListOf())
        @Volatile var bytesSha: String? = null
        @Volatile var bytesLen = -1L
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
            val a = intent.action
            if (a != Intent.ACTION_VIEW && a != Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES) return null
            if (a == Intent.ACTION_VIEW && intent.data != null) {
                runCatching {
                    val b = Probe.context.contentResolver.openInputStream(intent.data!!)!!.use { it.readBytes() }
                    bytesLen = b.size.toLong()
                    bytesSha = Probe.sha256(b)
                }.onFailure { Probe.record("installer_uri_read_failed", it) }
            }
            intents += Intent(intent) // after the read: the test thread asserts on the bytes as soon as it sees this
            return Instrumentation.ActivityResult(0, null)
        }
    }

    @Test
    fun apkFromTheOutboxIsDownloadedAndHandedToTheInstaller() {
        LaunchHelpers.cleanPrefs(welcomeDone = false)
        TvHelpers.leaveTouchMode()
        val rec = Recorder()
        Probe.instrumentation.addMonitor(rec)
        try {
            LaunchHelpers.launch().use { sc ->
                SendHelpers.waitConnected()
                val t = TvHelpers(sc)
                SendHelpers.waitUntil("Test.apk listed", 30_000) { t.vm.outbox.value?.files?.any { it.name == "Test.apk" } == true }
                val apk = t.vm.outbox.value!!.files.first { it.name == "Test.apk" }
                val api = (AppGraph.connection.state.value as ConnectionState.Connected).api
                val pcSha = Probe.http.newCall(Request.Builder().url(api.absoluteUrl(apk.url)).build()).execute().use {
                    Probe.sha256(it.body!!.bytes())
                }
                Probe.record("outbox_apk", "id=${apk.id} size=${apk.size} sha=$pcSha")

                t.waitFocus("first card focused", 20_000) { t.current != null }
                var downs = 0
                while (t.current?.row != "apps") {
                    check(downs++ < 4) { "no Apps row below ${t.current}" }
                    val row = t.current?.row
                    t.press("down") { it != null && it.row != row }
                }
                assertEquals("Test.apk", t.title)
                SendHelpers.device.pressDPadCenter()
                SendHelpers.waitUntil("install dialog", 10_000) { t.vm.installing.value != null }
                runCatching {
                    SendHelpers.waitText(apk.name, 5_000)
                    Shots.take("tv-install-dialog")
                }
                val row = app.ferry.service.Downloads.outId(t.vm.outbox.value!!.from!!, apk.id) // CS301: a row of this PC's
                val target = File(File(ctx.filesDir, "apk"), "$row.apk")
                SendHelpers.waitUntil("APK downloaded", 120_000) {
                    t.vm.installing.value == null || rec.intents.isNotEmpty()
                }
                Probe.record("downloaded_file", "${target.path} exists=${target.exists()} len=${target.length()}")

                val allowedAtFirst = ApkInstaller.canInstall(ctx)
                Probe.record("can_install_at_first", allowedAtFirst)
                if (mustBeAllowed) assertTrue("the host allowed installs before this class", allowedAtFirst)
                if (!allowedAtFirst) {
                    // Not allowed yet: the explanation, then Open Settings → Ferry's "Install unknown apps" screen.
                    // The class ends here: on API 30 changing that setting kills the app process (Android 11 remounts
                    // storage for installers), so the host allows it and TvInstallAllowedTest does the rest (B72).
                    // Ph10: Open Settings has the focus first (it used to be Cancel), so one OK press on the remote goes on.
                    SendHelpers.waitUntil("Open Settings focused", 10_000) { InstallFlow.mainFocused }
                    runCatching { SendHelpers.waitText(ctx.getString(R.string.install_allow_tv).take(30), 5_000) }
                    SendHelpers.settle()
                    Shots.take("tv-install-allow")
                    SendHelpers.device.pressDPadCenter()
                    SendHelpers.waitUntil("unknown-sources screen", 10_000) {
                        rec.intents.any { it.action == Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES }
                    }
                    val s = rec.intents.first { it.action == Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES }
                    Probe.record("settings_intent", s.data)
                    assertEquals("package:app.ferry", s.data.toString())
                    return@use
                }
                SendHelpers.waitUntil("installer opened", 20_000) { rec.intents.any { it.action == Intent.ACTION_VIEW } }
                val v = rec.intents.first { it.action == Intent.ACTION_VIEW }
                Probe.record("install_intent", "${v.data} ${v.type} flags=0x${Integer.toHexString(v.flags)}")
                Probe.record("installer_bytes", "len=${rec.bytesLen} sha=${rec.bytesSha}")
                assertEquals(ApkInstaller.APK_MIME, v.type)
                assertEquals("content://${ApkInstaller.AUTHORITY}/apk/$row.apk", v.data.toString())
                assertTrue(v.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
                assertEquals(apk.size, rec.bytesLen)
                assertEquals(pcSha, rec.bytesSha)

                // The installer "returned" (the blocked start pauses and resumes the activity): files/apk is emptied.
                SendHelpers.waitUntil("files/apk emptied", 15_000) { SendHelpers.logged("files/apk emptied") }
                val left = File(ctx.filesDir, "apk").listFiles()?.map { it.name }.orEmpty()
                Probe.record("apk_folder_after_installer", left)
                assertTrue("files/apk empty after the installer: $left", left.isEmpty())
                SendHelpers.settle()
                Shots.take("tv-install-after-installer")
            }
        } finally {
            Probe.instrumentation.removeMonitor(rec)
        }
    }
}

/** Second run of [TvInstallTest] after the host allowed installs (suite line, B72): the installer path. */
class TvInstallAllowedTest : TvInstallTest() {
    override val mustBeAllowed = true
}
