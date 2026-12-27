package app.ferry

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ferry.core.HostPort
import app.ferry.core.device.DeviceKey
import app.ferry.core.download.DownloadStatus
import app.ferry.core.fs.FsLoc
import app.ferry.media.DownloadSinks.Place
import app.ferry.net.ConnectionState
import app.ferry.probe.Probe
import app.ferry.probe.Shots
import app.ferry.service.Downloads
import app.ferry.ui.nav.Tab
import app.ferry.ui.phone.pc.PcExplorer
import app.ferry.ui.phone.pc.PcProbe
import okhttp3.Request
import okhttp3.RequestBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * 2.3 Ph49b (rule 0, clause 2; design §1.7): **Save to phone** stays with its PC. PC-A and PC-B have a file of the same place,
 * name and size with other bytes (and, as all PCs of the CI, the same computer name). The line to PC-A breaks in the middle
 * of the file, and from then on PC-B answers at that address: nothing of it may arrive. PC-A is found again at its own
 * address, by its id, though the app shows PC-B by then.
 */
@RunWith(AndroidJUnit4::class)
class SaveStaysWithItsPcTest {
    private val pcA = HostPort.parse(Probe.pc)!!
    private val pcB = HostPort.parse(SendHelpers.pcB)!!
    private val name = "stays-" + System.currentTimeMillis() % 10_000_000 + ".bin"
    private val at = FsLoc("inbox", listOf(name))

    /** 127.0.0.1 → [to]; cut once, [CUT] bytes into the first file that comes through, then it leads to [then]. */
    private class Line(@Volatile var to: HostPort, private val then: HostPort) : Closeable {
        private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val open = java.util.Collections.synchronizedList(mutableListOf<Socket>())
        val base get() = HostPort("127.0.0.1", server.localPort)
        @Volatile var cut = false
        val filesAskedOfTheOther = AtomicInteger()

        init {
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val a = try { server.accept() } catch (e: IOException) { break }
                    val other = to == then
                    val b = try { Socket(to.host, to.port) } catch (e: IOException) { a.close(); continue }
                    open += listOf(a, b)
                    val file = java.util.concurrent.atomic.AtomicBoolean()
                    thread(isDaemon = true) {
                        pipe(a, b) { head ->
                            file.set(head.startsWith("GET /api/v1/fs/file"))
                            if (file.get() && other) filesAskedOfTheOther.incrementAndGet()
                            true
                        }
                    }
                    var sent = 0L
                    thread(isDaemon = true) {
                        pipe(b, a) { part ->
                            sent = if (file.get()) sent + part.length else 0
                            if (!cut && sent > CUT) {
                                cut = true
                                to = then
                                synchronized(open) { open.toList() }.forEach { runCatching { it.close() } }
                            }
                            !cut || other
                        }
                    }
                }
            }
        }

        private fun pipe(from: Socket, into: Socket, each: (String) -> Boolean) {
            try {
                val buf = ByteArray(32 * 1024)
                while (true) {
                    val n = from.getInputStream().read(buf)
                    if (n < 0 || !each(String(buf, 0, n, Charsets.ISO_8859_1))) break
                    into.getOutputStream().write(buf, 0, n)
                }
            } catch (e: IOException) {
                // cut
            }
            runCatching { into.close() }
            runCatching { from.close() }
        }

        override fun close() = server.close()

        private companion object {
            const val CUT = 2L shl 20
        }
    }

    private fun put(pc: HostPort, seed: Long): ByteArray {
        val body = ByteArray(8 shl 20).also { java.util.Random(seed).nextBytes(it) }
        val r = Request.Builder().url("http://$pc/api/v1/upload?name=$name&size=${body.size}&mtime=1700000000000").post(RequestBody.create(null, body)).build()
        Probe.http.newCall(r).execute().use { check(it.code == 200) { "upload → ${it.code}" } }
        return body
    }

    private fun connected() = AppGraph.connection.state.value as ConnectionState.Connected
    private fun status(pc: DeviceKey) = AppGraph.downloads.state.value[Downloads.fsId(pc, at)]
    private fun bytes(pc: DeviceKey): ByteArray = Probe.context.contentResolver
        .openInputStream(android.net.Uri.parse((status(pc) as DownloadStatus.Done).openUri))!!.use { it.readBytes() }

    @After fun tidy() {
        AppGraph.debugPeers = emptyList()
        PublicFolders.list(Place.Downloads).filter { it.name.startsWith(name.removeSuffix(".bin")) }.forEach { it.delete() }
    }

    @Test fun aBrokenOffSaveGoesOnFromItsOwnPcOnly() {
        val mine = put(pcA, 1)
        val theirs = put(pcB, 2)
        LaunchHelpers.cleanPrefs(welcomeDone = true)
        Line(pcA, pcB).use { line ->
            AppGraph.prefs.manual = line.base
            LaunchHelpers.launch().use { sc ->
                SendHelpers.waitConnected()
                PhoneNav.waitSend(sc)
                val a = connected().key
                assertEquals("the choice is kept by id", a.id, AppGraph.prefs.chosenId)
                AppGraph.debugPeers = listOf(pcA)
                val inbox = FsLoc("inbox")
                PhoneNav.select(sc, Tab.Pc)
                sc.onActivity { PcExplorer.openDeep(it.nav!!, inbox) }
                SendHelpers.waitUntil("inbox listed", 15_000) { PcProbe.loc == inbox }
                val entry = PcProbe.listing!!.entries.first { it.name == name }
                sc.onActivity { PcExplorer.save(it, connected().api, a, listOf(at to entry)) }

                SendHelpers.waitUntil("the line is cut and the save waits", 30_000) { line.cut && AppGraph.downloads.waitingForPc.value }
                val until = System.currentTimeMillis() + 10_000
                while (System.currentTimeMillis() < until) {
                    assertEquals("nothing goes on from the other PC", DownloadStatus.Queued, status(a))
                    Thread.sleep(250)
                }
                Shots.take("save-waits-for-its-pc")
                assertTrue(PublicFolders.list(Place.Downloads).none { it.name.startsWith(name.removeSuffix(".bin")) && !it.pending })
                assertEquals(0, line.filesAskedOfTheOther.get())

                SendHelpers.waitUntil("found by its id at its own address, saved", 90_000) { status(a) is DownloadStatus.Done }
                assertArrayEquals("PC-A's bytes, all of them", mine, bytes(a))
                assertEquals("PC-B was never asked for the file", 0, line.filesAskedOfTheOther.get())

                // Now the app is with PC-B (the only one at the address it knows): the same place there is another file.
                SendHelpers.waitUntil("the other PC is shown", 60_000) { (AppGraph.connection.state.value as? ConnectionState.Connected)?.key?.id != a.id }
                val b = connected().key
                Probe.record("save_stays", "names '${a.name}' '${b.name}', ids differ ${a.id != b.id}")
                assertNotEquals(Downloads.fsId(a, at), Downloads.fsId(b, at))
                assertEquals("its row says nothing of the other's save", null, status(b))
                sc.onActivity { PcExplorer.save(it, connected().api, b, listOf(at to entry)) }
                SendHelpers.waitUntil("PC-B's file", 60_000) { status(b) is DownloadStatus.Done }
                assertArrayEquals(theirs, bytes(b))
                assertArrayEquals("the first one is untouched", mine, bytes(a))
            }
        }
    }
}
