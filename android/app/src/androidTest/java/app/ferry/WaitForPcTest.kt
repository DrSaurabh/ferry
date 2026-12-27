package app.ferry

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.ferry.core.queue.QueueFiles
import app.ferry.core.queue.QueueItem
import app.ferry.core.upload.Phase
import app.ferry.media.SendCoordinator
import app.ferry.media.SendRequest
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.queue.ResumeScheduler
import app.ferry.queue.SendQueueStore
import app.ferry.service.Notifications
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Ph15 staged job (M15, CP112, CP113, CP132 host-driven; plan §3 Ph15, §4.4). Part A runs while PC-A is stopped:
 * the helper's 3 files are shared + 1 MediaStore photo is sent, the engine waits, the shared files are copied into
 * `files/pending/`, the debug `WAIT_LIMIT_MS=5000` hands over early → `Phase.Queued`, service stopped, periodic work
 * enqueued. The host then kills the app, starts PC-A again and runs the check (debug broadcast); Part B (a new
 * process) only asserts the final app state and that the resume came from the check (`work.run found=yes` →
 * `send.resume`) or from the tap-to-send notification (`notif name=tap_to_send` → `send.resume`).
 */
object WaitForPc {
    private const val HELPER = "app.ferry.sharehelper"
    val names = listOf("ferry-share-big.bin", "ferry-share-notes.txt", "ferry-share-small.bin")
    private val files: File get() = Probe.context.filesDir
    /** 2.3: one file per PC; this send has exactly one. */
    val queueFile: File get() = queueFiles()
        .also { assertTrue("one queue at most: $it", it.size <= 1) }.firstOrNull() ?: File(files, QueueFiles.OLD)
    /** Two for a moment while a queue moves to the PC's id: the new file is written and read back before the old one goes. */
    fun queueFiles(): List<File> = files.listFiles()!!.filter { QueueFiles.keyOfFile(it.name) != null || it.name == QueueFiles.OLD }
    private fun queue() = AppGraph.sendQueues.read().values.singleOrNull()
    private val pending: File get() = File(files, SendQueueStore.PENDING)

    fun partA(shotPrefix: String) {
        LaunchHelpers.cleanPrefs(welcomeDone = true) // manual = PC-A (stopped by the host)
        AppGraph.sendQueues.deleteAll("test start")
        val launch = Intent(Probe.context, MainActivity::class.java).putExtra(MainActivity.EXTRA_WAIT_LIMIT_MS, 5_000L)
        ActivityScenario.launch<MainActivity>(launch).use {
            // 1 MediaStore photo (the `media:` ref) …
            val photo = SendHelpers.findImage(SendHelpers.gpsName)
            runBlocking {
                val p = SendCoordinator.prepare(Probe.context, SendRequest.Uris(listOf(photo.uri), "test"))
                SendCoordinator.start(Probe.context, if (p.needsLocationChoice.isEmpty()) p else SendCoordinator.withoutLocation(p))
            }
            // … and 3 files shared by another app (`uri:` refs, copied while waiting, M1).
            Probe.record("helper_share", SendHelpers.shell("am start -n $HELPER/.ShareActivity").trim())
            SendHelpers.waitUntil("4 items in the queue file", 60_000) {
                AppGraph.sendQueues.queues.value.values.singleOrNull()?.items?.size == 4 || AppGraph.transfers.state.value?.items?.size == 4
            }
            SendHelpers.waitTransfer("waiting for the PC", 30_000) { it?.phase == Phase.WaitingForPc || it?.phase == Phase.Queued }
            Thread.sleep(1_000)
            Shots.take("$shotPrefix-waiting") // Home's transfer card: "Waiting for <PC>…"
            // Hand-over after 5 s of waiting (debug extra; product 10 min).
            SendHelpers.waitTransfer("queued (hand-over)", 90_000) { it?.phase == Phase.Queued && it.items.size == 4 }
            SendHelpers.waitUntil("service stopped", 30_000) { SendHelpers.logged("service stopped:") }
            SendHelpers.waitUntil("copies written", 60_000) {
                queue()?.items?.count { it.isCopy } == 3
            }
            val q = queue()!!
            Probe.record("queue_items", q.items.joinToString(" ; ") { "${it.name} ${it.state} ${it.ref.take(40)}" })
            assertEquals(4, q.sendable.size)
            assertEquals(3, q.items.count { it.isCopy })
            assertEquals(1, q.items.count { it.ref.startsWith(QueueItem.MEDIA) })
            val copies = pending.list()?.toList() ?: emptyList()
            Probe.record("pending_files", copies.joinToString(","))
            assertEquals("copies in files/pending: $copies", 3, copies.size)
            for (n in names) assertTrue("copy of $n", copies.any { it.endsWith(n) })
            assertTrue(queueFile.exists())
            val work = WorkManager.getInstance(Probe.context).getWorkInfosForUniqueWork(ResumeScheduler.WORK).get()
            Probe.record("work_infos", work.joinToString { "${it.state}" })
            // Enqueued; on the emulator its first period runs at once (UNMETERED Wi-Fi), so RUNNING counts too.
            assertTrue("periodic work enqueued: $work", work.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING })
        }
        // Home shows the waiting banner (M5) — Back on Home leaves the app with the banner kept (PO9).
        LaunchHelpers.launch().use {
            SendHelpers.waitText("send waiting for", 15_000)
            Shots.take("$shotPrefix-home-waiting-banner")
            SendHelpers.device.pressBack()
            Thread.sleep(1_500)
            assertFalse("Back on Home left the app", SendHelpers.device.currentPackageName == Probe.context.packageName)
            assertTrue("the queue stays after Back", queueFile.exists())
        }
    }

    /** Final app state after the host-driven resume (`check_waiting_sent` already saw the files on PC-A). */
    fun partB(first: String) {
        assertFalse("queue file gone", queueFile.exists())
        assertTrue("pending copies gone: ${pending.list()?.toList()}", pending.list().isNullOrEmpty())
        val work = WorkManager.getInstance(Probe.context).getWorkInfosForUniqueWork(ResumeScheduler.WORK).get()
        Probe.record("work_infos_after", work.joinToString { "${it.state}" })
        assertTrue("periodic work cancelled or absent: $work", work.none { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING })
        val lines = File(AppGraph.logDir, "ferry-app-log.txt").readLines()
        val i = lines.indexOfFirst { first.split(' ').all { w -> it.contains(w) } }
        Probe.record("first_line", lines.getOrNull(i))
        assertTrue("app log has '$first'", i >= 0)
        val j = lines.drop(i + 1).indexOfFirst { it.contains("send.resume") }
        Probe.record("resume_line", lines.getOrNull(i + 1 + j))
        assertTrue("'send.resume' after '$first'", j >= 0)
    }
}

@RunWith(AndroidJUnit4::class)
class WaitForPcPartA {
    @Test fun sendWaitsCopiesAndHandsOver() = WaitForPc.partA("waiting")
}

@RunWith(AndroidJUnit4::class)
class WaitForPcPartB {
    @Test fun resumedByTheBackgroundCheck() = WaitForPc.partB("work.run found=yes")
}

@RunWith(AndroidJUnit4::class)
class WaitForPcNoExemptA {
    @Test fun sendWaitsWithoutExemption() = WaitForPc.partA("noexempt")
}

@RunWith(AndroidJUnit4::class)
class WaitForPcNoExemptB {
    /** Starts exactly the intent the "<PC> is back — tap to send" notification carries (no UiAutomator tap, PS2). */
    @Test fun resumedByTapToSend() {
        val i = Notifications.tapToSendIntent(Probe.context)
        ActivityScenario.launch<MainActivity>(i).use {
            SendHelpers.waitUntil("queue file gone", 60_000) { WaitForPc.queueFiles().isEmpty() }
            Thread.sleep(2_000) // the host check reads PC-A after this class
        }
        WaitForPc.partB("notif name=tap_to_send tapped=1")
    }
}
