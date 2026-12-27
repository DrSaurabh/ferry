package app.ferry

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.cast.CastPhase
import app.ferry.cast.CastPlan
import app.ferry.core.cast.CastClient
import app.ferry.core.cast.CastFile
import app.ferry.core.cast.CastFileServer
import app.ferry.core.cast.ReceivedFiles
import app.ferry.core.cast.TvFeatures
import app.ferry.core.http.BytesRangeSource
import app.ferry.core.model.CastItem
import app.ferry.core.model.CastRequest
import app.ferry.core.model.CopyInfo
import app.ferry.core.setup.FileRangeSource
import app.ferry.core.util.Hex
import app.ferry.install.ApkCheck
import app.ferry.install.ApkVerdict
import app.ferry.probe.Probe
import app.ferry.service.CastService
import app.ferry.ui.tv.CastReceiverHost
import app.ferry.ui.tv.TvCopy
import app.ferry.ui.tv.TvReceived
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import kotlin.random.Random

/**
 * Phone and TV suites, 2.2 Ph32 (M2, S2 phone → TV, S4; design §6.6, §7.4; plan §1 row M2): copy a PDF and an APK to
 * the TV (this app's receiver on 8766 — the TV itself in TV mode, the debug loopback on the phone), hash verified,
 * never overwritten ("a (2).pdf"), listed in the From phones data newest first with their kinds; Ferry's own APK
 * passes the install check, an APK of another signer is kept as a file but never offered for install.
 * On the phone also the whole phone path: `CastService` serves the file, sends `kind:"copy"` and follows the TV's
 * `copy` report until it is done (session ends without a problem, `copy … to=tv` and `svc.stop reason=copied`).
 */
@RunWith(AndroidJUnit4::class)
class CopyToTvTest {
    private val ctx get() = Probe.context
    private val dir get() = ReceivedFiles.dir(ctx.filesDir)

    /** Later classes in the same process must not find a copy overlay or received files. */
    @After fun forget() {
        TvCopy.resetForTest()
        dir.deleteRecursively()
    }

    private fun sha(b: ByteArray) = Hex.encode(MessageDigest.getInstance("SHA-256").digest(b))
    private fun sha(f: File) = sha(f.readBytes())

    private fun launch(): ActivityScenario<MainActivity> {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        val i = Intent(ctx, MainActivity::class.java).putExtra(DeviceMode.EXTRA_CAST_RECEIVER, true)
        val sc = ActivityScenario.launch<MainActivity>(i)
        SendHelpers.waitUntil("cast receiver listening", 15_000) { CastReceiverHost.listening }
        return sc
    }

    /** Offers [files] from a phone-like file server and copies each to the TV, one after the other. */
    private fun copyAll(files: List<CastFile>): List<CopyInfo> {
        val srv = CastFileServer(files, port = 0, portFallback = 0)
        srv.start()
        try {
            val client = CastClient(AppGraph.httpClient(), CastHelpers.loopback)
            return files.indices.map { i ->
                val before = TvCopy.info.value?.id ?: 0
                val f = files[i]
                runBlocking {
                    client.cast(CastRequest(CastRequest.COPY, "Test phone", 5_000, 0, listOf(CastItem(srv.urlFor(i, "127.0.0.1"), f.name, f.mime, f.source.length))))
                }
                SendHelpers.waitUntil("copy of ${f.name} done", 60_000) { TvCopy.info.value.let { it != null && it.id > before && it.done } }
                TvCopy.info.value!!
            }
        } finally {
            srv.close()
        }
    }

    @Test
    fun copiesArriveVerifiedAndAreListed() {
        launch().use {
            dir.deleteRecursively()
            TvCopy.resetForTest()
            val st = runBlocking { CastClient(AppGraph.httpClient(), CastHelpers.loopback).stateV2() }
            assertTrue("the TV says it takes copies: ${st.accepts}", TvFeatures.canCopy(st) && TvFeatures.canInstall(st))

            val pdf = Random(32).nextBytes(150_000)
            val own = File(ctx.applicationInfo.sourceDir)
            val other = systemApk()
            val files = listOfNotNull(
                CastFile("a.pdf", "application/pdf", BytesRangeSource(pdf, "p1"), sha256 = sha(pdf)),
                CastFile("a.pdf", "application/pdf", BytesRangeSource(pdf, "p2"), sha256 = sha(pdf)),
                CastFile("Ferry-from-phone.apk", "application/vnd.android.package-archive", FileRangeSource(own), sha256 = sha(own)),
                other?.let { CastFile("other.apk", "application/vnd.android.package-archive", FileRangeSource(it), sha256 = sha(it)) },
            )
            val results = copyAll(files)
            Probe.record("copy_results", results.map { "${it.name}:${it.state}" })
            assertTrue("all kept: $results", results.all { it.state == CopyInfo.OK })

            val first = File(dir, "a.pdf")
            val second = File(dir, "a (2).pdf")
            assertArrayEquals(pdf, first.readBytes())
            assertArrayEquals("the second copy got a free name, nothing overwritten", pdf, second.readBytes())
            assertEquals(sha(own), sha(File(dir, "Ferry-from-phone.apk")))
            assertTrue(SendHelpers.logged("verify dir=copy result=ok"))
            assertTrue(SendHelpers.logged("copy kind=copy result=ok"))

            // From phones data: newest first, with kinds; nothing half-written listed.
            val entries = TvReceived.entries(ctx)
            Probe.record("copy_entries", entries.map { "${it.file.name}:${it.kind}" })
            assertEquals(files.size, entries.size)
            assertEquals("pdf", entries.first { it.file.name == "a.pdf" }.kind)
            assertEquals("apk", entries.first { it.file.name == "Ferry-from-phone.apk" }.kind)
            assertFalse(entries.any { it.file.name.endsWith(".part") })

            // S4: Ferry's own APK may be installed; another signer's is a file without Install.
            assertTrue(ApkCheck.check(ctx, File(dir, "Ferry-from-phone.apk")) is ApkVerdict.Ok)
            if (other != null) {
                val v = ApkCheck.check(ctx, File(dir, "other.apk"))
                Probe.record("copy_other_apk", v)
                assertTrue("another signer's APK is not offered: $v", v !is ApkVerdict.Ok)
            } else {
                println("FERRY_NOTE CopyToTvTest: no readable system APK on this image (other-signer row skipped)")
            }
        }
    }

    /** I-P: the phone's own path — CastService serves the file, `kind:"copy"`, follows the TV's report to the end. */
    @Test
    fun phoneCopyThroughCastService() {
        if (AppGraph.isTv) return // the phone half (the TV half is the test above)
        launch().use { sc ->
            dir.deleteRecursively()
            TvCopy.resetForTest()
            val bytes = Random(7).nextBytes(400_000)
            val f = CastFile("book.epub", "application/epub+zip", BytesRangeSource(bytes, "b1"), sha256 = sha(bytes))
            sc.onActivity {
                val id = AppGraph.casting.handOver(CastPlan(CastHelpers.loopback, "Loopback TV", CastRequest.COPY, listOf(f), 5_000))
                CastService.start(it, id)
            }
            SendHelpers.waitUntil("phone copy session ended", 60_000) { AppGraph.casting.session.value?.phase == CastPhase.Ended }
            val s = AppGraph.casting.session.value!!
            Probe.record("copy_phone_session", "problem=${s.problem} copy=${s.copy}")
            assertEquals(null, s.problem)
            assertEquals(CopyInfo.OK, s.copy?.state)
            assertArrayEquals(bytes, File(dir, "book.epub").readBytes())
            assertEquals("book", TvReceived.entries(ctx).first().kind)
            SendHelpers.waitUntil("phone copy logged", 5_000) {
                SendHelpers.logged("copy kind=copy result=ok") && SendHelpers.logged("to=tv") && SendHelpers.logged("reason=copied")
            }
        }
    }

    /**
     * 2.3 Ph50 (design §1.5, §2.4): a TV that still has 2.2 (it answers no `info`) behind the same button: "Send 2 to Loopback
     * TV" copies both photos, one after the other, as they are. The Send tab's target, not the controller's TV, says where.
     */
    @Test
    fun theSendButtonCopiesToATvWith22() {
        if (AppGraph.isTv) return
        launch().use { sc ->
            dir.deleteRecursively()
            TvCopy.resetForTest()
            PhoneNav.waitSend(sc)
            val names = listOf("CAST_1.jpg", "CAST_2.jpg")
            val picks = names.map { CastHelpers.pick(it, false) }
            val tv = app.ferry.core.device.Device(app.ferry.core.device.DeviceKey(null, "Loopback TV"), "tv", CastHelpers.loopback.host, CastHelpers.loopback.port, "2.2.371", emptyList())
            assertTrue(tv.byCopy)
            val vm = PhoneNav.picker(sc)
            SendHelpers.waitUntil("the photos are in the grid", 30_000) { picks.all { it.id in vm.library.value.byId } }
            sc.onActivity { a ->
                androidx.lifecycle.ViewModelProvider(a)[app.ferry.ui.phone.send.SendToViewModel::class.java].choose(tv)
                vm.selectAll(picks.map { it.id }, true, "test")
            }
            PhoneNav.waitSelection(sc, *names.toTypedArray())
            val send = ctx.getString(app.ferry.R.string.picker_send_n_to, 2, "Loopback TV")
            SendHelpers.waitText(send, 10_000)
            SendHelpers.tapUntil(send, androidx.test.uiautomator.By.text(send), androidx.test.uiautomator.UiSelector().text(send)) { AppGraph.casting.session.value?.count == 2 }
            SendHelpers.waitUntil("both copied", 60_000) { AppGraph.casting.session.value?.phase == CastPhase.Ended }
            val s = AppGraph.casting.session.value!!
            Probe.record("copy_send_button", "problem=${s.problem} copied=${s.copied} of ${s.count}")
            assertEquals(null, s.problem)
            assertEquals(2, s.copied)
            for ((n, p) in names.zip(picks)) {
                val uri = android.content.ContentUris.withAppendedId(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, p.id)
                assertArrayEquals(n, ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }, File(dir, n).readBytes())
            }
            assertEquals("the TV tab shows how it went", app.ferry.ui.nav.Tab.Tv, PhoneNav.tab(sc))
            SendHelpers.waitText(ctx.resources.getQuantityString(app.ferry.R.plurals.copy_done_n, 2, 2), 10_000)
            assertEquals("no run", 0, AppGraph.transfers.runs.value.size)
        }
    }

    /** B7 (CS209, CO204): while a copy runs, a cast asks first; "Keep copying" keeps it, "Stop the copy" starts the cast. */
    @Test
    fun aRunningCopyIsNotEndedWithoutAsking() {
        if (AppGraph.isTv) return
        launch().use { sc ->
            dir.deleteRecursively()
            TvCopy.resetForTest()
            PhoneNav.waitSend(sc)
            lateinit var vm: app.ferry.ui.phone.CastViewModel
            sc.onActivity { vm = androidx.lifecycle.ViewModelProvider(it)[app.ferry.ui.phone.CastViewModel::class.java] }
            val tv = app.ferry.ui.phone.TvChoice(CastHelpers.loopback, "Loopback TV")
            vm.chosen.value = tv
            // A copy that runs as long as the session says so (no bytes needed: only the question is tested).
            val copying = app.ferry.cast.CastSession(990, tv.hp, tv.name, CastRequest.COPY, 1, CastPhase.Playing)
            AppGraph.casting.showForTest(copying)
            val photo = CastHelpers.pick("CAST_1.jpg", false)
            fun play() = sc.onActivity { vm.start(it, app.ferry.media.PickerMode.CastPhotos, listOf(photo)) {} }
            play()
            SendHelpers.waitText(ctx.getString(app.ferry.R.string.replace_copy_title), 10_000)
            SendHelpers.settle()
            app.ferry.probe.Shots.take("cast-replace-copy")
            SendHelpers.tap(ctx.getString(app.ferry.R.string.replace_copy_keep))
            SendHelpers.waitUntil("question answered", 5_000) { vm.replace.value == null }
            assertEquals("the copy goes on", copying, AppGraph.casting.session.value)
            play()
            SendHelpers.waitUntil("asked again", 10_000) { vm.replace.value != null }
            SendHelpers.tap(ctx.getString(app.ferry.R.string.replace_copy_go))
            SendHelpers.waitUntil("the photo is on the TV", 20_000) { CastHelpers.tv.kind == CastRequest.PHOTOS }
            sc.onActivity { CastService.stop(it) }
            SendHelpers.waitUntil("cast over", 15_000) { AppGraph.casting.session.value?.phase == CastPhase.Ended }
        }
    }

    /** A system APK the app can read (another signer), as `ApkSignatureTest`. */
    private fun systemApk(): File? {
        val candidates = sequenceOf(File("/system/framework/framework-res.apk")) +
            sequenceOf("/system/app", "/system/priv-app").flatMap { root ->
                (File(root).listFiles() ?: emptyArray()).asSequence().flatMap { d -> (d.listFiles() ?: emptyArray()).asSequence() }
            }.filter { it.name.endsWith(".apk") }
        return candidates.firstOrNull { it.canRead() && it.length() in 1..60_000_000 && ApkCheck.read(ctx, it) != null }
    }
}
