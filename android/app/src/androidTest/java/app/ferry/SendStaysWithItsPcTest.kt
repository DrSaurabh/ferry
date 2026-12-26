package app.ferry

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.HostPort
import app.ferry.core.model.CheckFile
import app.ferry.core.net.FerryClient
import app.ferry.core.net.FerryHttp
import app.ferry.core.upload.ItemStatus
import app.ferry.core.upload.Phase
import app.ferry.media.PreparedItem
import app.ferry.net.ConnectionState
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.send.RunState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 2.3 Ph45 (rule 0, clause 2): the PC is changed in Settings while files are on their way. What was sent to PC-A stays with
 * PC-A, what is sent afterwards stands in line for PC-B (Ph49a: "Next: 1 file to …"), and neither PC gets a file of the other.
 */
@RunWith(AndroidJUnit4::class)
class SendStaysWithItsPcTest {
    private val pcA = HostPort.parse(Probe.pc)!!
    private val pcB = HostPort.parse(SendHelpers.pcB)!!
    private val files = mutableListOf<File>()

    private fun item(name: String, mb: Int): PreparedItem {
        val f = File(Probe.context.cacheDir, name).also { files += it }
        val rnd = java.util.Random(name.hashCode().toLong())
        val block = ByteArray(1 shl 20)
        f.outputStream().use { out -> repeat(mb) { rnd.nextBytes(block); out.write(block) } }
        return PreparedItem(AppGraph.transfers.newId(), Uri.fromFile(f), name, f.length(), f.lastModified(), requireOriginal = false)
    }

    private fun has(pc: HostPort, i: PreparedItem): String? = runBlocking {
        FerryClient(FerryHttp.newClient(null, "CI check"), pc).checkBatch(listOf(CheckFile(i.name, i.size, i.mtimeMs))).results.single().duplicate
    }

    @Test fun theOldSendStaysTheNewOneGoesToTheNewPc() {
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        LaunchHelpers.launch(open = MainActivity.OPEN_TRANSFER).use {
            SendHelpers.waitConnected()
            val t = AppGraph.transfers
            val stamp = System.currentTimeMillis() % 1_000_000
            val first = (1..6).map { n -> item("stays-$stamp-$n.bin", 40) }
            val second = item("next-$stamp.bin", 1)
            try {
                t.add(first, AppGraph.pcTarget())
                SendHelpers.waitTransfer("the first file is on its way") { s -> s?.items?.any { it.status is ItemStatus.Sending || it.status is ItemStatus.Saved } == true }
                AppGraph.prefs.manual = pcB
                runBlocking { AppGraph.connection.relocate() }
                assertEquals(pcB, (AppGraph.connection.state.value as ConnectionState.Connected).api.base)
                Probe.record("pc_changed_during", t.state.value!!.items.map { it.status })
                assertNotEquals("the PC was changed in time", Phase.Finished, t.state.value!!.phase)
                t.add(listOf(second), AppGraph.pcTarget())
                // Ph49a: it stands in line, with its own PC's name and a Cancel of its own
                val line = t.runs.value.single { it.state == RunState.InLine }
                val nameB = (AppGraph.connection.state.value as ConnectionState.Connected).name
                assertEquals(nameB, line.target.key.name)
                SendHelpers.waitText(Probe.context.resources.getQuantityString(R.plurals.next_files, 1, 1, nameB))
                Shots.take("transfer-next-line")
                SendHelpers.waitTransfer("the second send is done", 180_000) { s ->
                    s?.phase == Phase.Finished && s.items.any { it.name == second.name }
                }
                assertEquals("a run of its own", listOf(second.name), t.state.value!!.items.map { it.name })
                assertTrue(t.state.value!!.items.single().status is ItemStatus.Saved)
                assertTrue(!t.busy)
                assertEquals("the first send keeps its card", first.map { it.name }, t.runs.value.minByOrNull { it.ended }!!.engine!!.items.map { it.name })
                assertTrue("no queue is left", AppGraph.sendQueues.read().isEmpty())
                SendHelpers.settle()
                Shots.take("transfer-older-card")
                for (i in first) {
                    assertEquals(i.name, has(pcA, i))
                    assertNull("${i.name} on the other PC", has(pcB, i))
                }
                assertEquals(second.name, has(pcB, second))
                assertNull(has(pcA, second))
            } finally {
                files.forEach { f -> f.delete() }
            }
        }
    }
}
