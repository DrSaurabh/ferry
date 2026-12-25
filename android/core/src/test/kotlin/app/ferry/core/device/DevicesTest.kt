package app.ferry.core.device

import app.ferry.core.HostPort
import app.ferry.core.download.DownloadSink
import app.ferry.core.fs.FsMemory
import app.ferry.core.http.MiniHttpServer
import app.ferry.core.itemOf
import app.ferry.core.model.AppInfo
import app.ferry.core.model.CheckBatchReply
import app.ferry.core.model.CheckFile
import app.ferry.core.model.OutboxList
import app.ferry.core.model.PcInfo
import app.ferry.core.model.Peer
import app.ferry.core.model.UploadReply
import app.ferry.core.net.FerryApi
import app.ferry.core.net.FerryClient
import app.ferry.core.net.FerryException
import app.ferry.core.net.FerryHttp
import app.ferry.core.upload.OpenedSource
import app.ferry.core.upload.UploadItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.util.Collections

/** 2.3 Ph45 (design §1.2, §1.3, rule 0): the list of devices, and the way to exactly one of them. */
class DevicesTest {
    private val own = "0000000000000000"
    private val a = "aaaaaaaaaaaaaaaa"
    private val b = "bbbbbbbbbbbbbbbb"

    /** The network: what lives at an address (null = `info` answers 404, as a 2.2 TV), and who is heard. */
    private val at = LinkedHashMap<HostPort, PcInfo?>()
    private var heard = listOf<Peer>()
    private val opened: MutableList<Pair<HostPort, String?>> = Collections.synchronizedList(mutableListOf())
    private val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private var broadcasts = 0

    private val devices = Devices({ broadcasts++; heard }, { hp, to -> opened += hp to to; Api(hp) }, { own }) { n, kv ->
        events += n + kv.joinToString("") { " ${it.first}=${it.second}" }
    }

    private inner class Api(override val base: HostPort) : FerryApi {
        override suspend fun info(timeoutMs: Long): PcInfo {
            if (base !in at) throw FerryException.Unreachable(ConnectException("nobody"))
            return at[base] ?: throw FerryException.Http(404, null)
        }
        override suspend fun checkBatch(files: List<CheckFile>): CheckBatchReply = throw UnsupportedOperationException()
        override suspend fun upload(item: UploadItem, opened: OpenedSource, onProgress: (Long) -> Unit): UploadReply = throw UnsupportedOperationException()
        override suspend fun outbox(): OutboxList = throw UnsupportedOperationException()
        override suspend fun appInfo(): AppInfo? = throw UnsupportedOperationException()
        override suspend fun download(urlPath: String, expectedSize: Long, sink: DownloadSink, onProgress: (Long) -> Unit): String = throw UnsupportedOperationException()
        override fun absoluteUrl(urlPath: String) = "http://$base$urlPath"
    }

    private fun lives(host: String, id: String?, name: String, type: String = "pc", caps: List<String> = listOf("fs", "upload"), port: Int = 8765): Peer {
        at[HostPort(host, port)] = PcInfo("ferry", 2, "2.3.1", name, type, capabilities = caps, id = id)
        return Peer(name, type, host, port, "2.3.1", 2, id)
    }

    private fun refresh(vararg p: Peer): List<Device> = runBlocking { heard = p.toList(); devices.refresh(); devices.list.value }
    private fun find(k: DeviceKey) = runBlocking { devices.find(k) }

    // ------------------------------------------------------------------ the list

    @Test fun oneRowPerDeviceAndNotThisOne() {
        val pc = lives("192.168.1.5", a, "Home PC")
        val twice = lives("192.168.1.6", a, "Home PC") // the same PC by cable and by Wi-Fi
        val phone = lives("192.168.1.7", b, "Mia's phone", "phone", listOf("fs", "upload", "sha256_trailer"), 8766)
        val me = lives("192.168.1.8", own, "This phone", "phone", port = 8766)
        val list = refresh(me, pc, twice, phone)
        assertEquals(listOf(a, b), list.map { it.key.id })
        assertEquals(HostPort("192.168.1.5"), list[0].address)
        assertTrue(list.all { it.canBrowse && it.canReceive && !it.byCopy })
        assertFalse("not even asked", opened.any { it.first.host == "192.168.1.8" })
        assertTrue("asked as nobody", opened.all { it.second == null })
        assertEquals(listOf("device event=list n=2"), events.toList())
    }

    @Test fun ownDeviceUnderAnAddressWithoutAnId() { // a known address is only an address (CP320)
        lives("127.0.0.1", own, "This phone", "phone")
        assertEquals(0, refresh(Peer("", "", "127.0.0.1", 8765, "", 2)).size)
    }

    @Test fun rowsStayAndNewOnesComeLast() {
        val x = lives("192.168.1.5", a, "Home PC")
        val y = lives("192.168.1.7", b, "Mia's phone", "phone")
        refresh(y)
        assertEquals(listOf(b, a), refresh(x, y).map { it.key.id })
        val asked = opened.size
        assertEquals("a new name counts at once", "Study", refresh(x.copy(name = "Study"), y).first { it.key.id == a }.key.name)
        assertEquals("one info per new address only", asked, opened.size)
    }

    @Test fun aMissedAnswerIsNotAGoneDevice() {
        val x = lives("192.168.1.5", a, "Home PC")
        val y = lives("192.168.1.7", b, "Mia's phone", "phone")
        refresh(x, y)
        assertEquals("y was not heard, but answers when asked", 2, refresh(x).size)
        at.remove(HostPort("192.168.1.7"))
        assertEquals(listOf(a), refresh(x).map { it.key.id })
        assertTrue(events.toString(), "device event=gone id=bbbb type=phone in_use=no" in events)
        assertFalse("logs never name an id in full", events.any { b in it })
    }

    @Test fun anotherDeviceAtTheAddressOfAGoneOne() {
        val x = lives("192.168.1.5", a, "Home PC")
        refresh(x)
        lives("192.168.1.5", b, "Home PC")
        assertEquals(0, refresh().size) // not heard, and who answers there now isn't it
        assertEquals(listOf(b), refresh(Peer("Home PC", "pc", "192.168.1.5", 8765, "2.3.1", 2, b)).map { it.key.id })
    }

    @Test fun aTvOf22IsListedByCopy() {
        at[HostPort("192.168.1.9", 8766)] = null
        val d = refresh(Peer("Living room TV", "tv", "192.168.1.9", 8766, "2.2.371", 2)).single()
        assertEquals(DeviceKey(null, "Living room TV"), d.key)
        assertTrue(d.byCopy && d.canReceive && !d.canBrowse)
        assertNull("no run goes there", find(d.key))
    }

    @Test fun whatIsOfferedComesFromTheCapabilities() {
        val pc22 = lives("192.168.1.5", null, "OFFICE", caps = listOf("fs", "dest"))
        val quiet = lives("192.168.1.7", b, "Mia's phone", "phone", emptyList())
        val odd = lives("192.168.1.8", "cccccccccccccccc", "Fridge", "fridge")
        val list = refresh(pc22, quiet, odd)
        assertEquals("an unknown kind of device is none", 2, list.size)
        assertTrue("every PC takes files, 2.2 didn't say so", list[0].canReceive && list[0].canBrowse)
        assertTrue(!list[1].canReceive && !list[1].canBrowse && !list[1].byCopy)
    }

    @Test fun someoneElseAt404IsNothing() {
        at[HostPort("192.168.1.9", 8766)] = null
        assertEquals(0, refresh(Peer("X", "phone", "192.168.1.9", 8766, "1", 2), Peer("", "", "192.168.1.9", 8766, "", 2)).size)
    }

    // ------------------------------------------------------------------ one of them

    @Test fun foundByIdWhereverItIsAndNoOther() {
        val x = lives("192.168.1.5", a, "Home PC")
        val y = lives("192.168.1.6", b, "Home PC")
        refresh(x, y)
        val found = find(DeviceKey(a, "An old name"))!!
        assertEquals(DeviceKey(a, "Home PC"), found.key)
        assertEquals(HostPort("192.168.1.5"), found.api.base)
        assertEquals("the client says who it is for", HostPort("192.168.1.5") to a, opened.last())
        assertEquals("its address was known: no broadcast", 1, broadcasts)
        // it moves, and the other one takes its address
        lives("192.168.1.5", b, "Home PC")
        heard = listOf(Peer("Home PC", "pc", "192.168.1.5", 8765, "2.3.1", 2, b), lives("192.168.1.44", a, "Home PC"))
        assertEquals(HostPort("192.168.1.44"), find(DeviceKey(a, "Home PC"))!!.api.base)
        at.remove(HostPort("192.168.1.44"))
        assertNull("never the other one", find(DeviceKey(a, "Home PC")))
    }

    @Test fun whatDiscoverySaysIsNotEnough() {
        lives("192.168.1.5", b, "Home PC")
        heard = listOf(Peer("Home PC", "pc", "192.168.1.5", 8765, "2.3.1", 2, a)) // an old answer; `info` is asked
        assertNull(find(DeviceKey(a, "Home PC")))
    }

    @Test fun byNameForADeviceOf22AlsoWhenItHasAnIdByNow() {
        heard = listOf(lives("192.168.1.5", null, "OFFICE"))
        val old = find(DeviceKey(null, "OFFICE"))!!
        assertNull(old.key.id)
        assertTrue("no id, no header", opened.all { it.second == null })
        heard = listOf(lives("192.168.1.5", a, "OFFICE"))
        assertEquals("the key moves to the id", DeviceKey(a, "OFFICE"), find(DeviceKey(null, "OFFICE"))!!.key)
        assertEquals(a, opened.last().second)
        assertNull(find(DeviceKey(null, "HOME")))
    }

    @Test fun aNameThatTwoHaveIsNobody() {
        heard = listOf(lives("192.168.1.5", a, "OFFICE"), lives("192.168.1.6", b, "OFFICE"))
        assertNull(find(DeviceKey(null, "OFFICE")))
        heard = listOf(lives("192.168.1.5", a, "OFFICE"), lives("192.168.1.6", a, "OFFICE"))
        assertNotNull("one PC with two addresses is one", find(DeviceKey(null, "OFFICE")))
        heard = listOf(lives("192.168.1.7", b, "OFFICE", "phone"))
        assertNull("a phone never had only a name", find(DeviceKey(null, "OFFICE")))
    }

    @Test fun aKnownAddressIsAskedToo() { // a network without broadcasts, and CP320
        lives("192.168.1.5", a, "Home PC")
        heard = listOf(Peer("", "", "192.168.1.5", 8765, "", 2))
        assertEquals(a, find(DeviceKey(a, "Home PC"))!!.key.id)
        assertEquals(a, find(DeviceKey(null, "Home PC"))!!.key.id)
        assertNull(find(DeviceKey(b, "Home PC")))
    }

    // ------------------------------------------------------------------ on the wire

    /** Real client, real server: which `X-Ferry-To` an upload carries. */
    private fun headerOfAnUpload(id: String?, key: DeviceKey): String? {
        val m = FsMemory(id)
        val seen = Collections.synchronizedList(mutableListOf<String?>())
        MiniHttpServer(0).use { s ->
            s.route("GET", "/api/v1/info") { _, res -> res.json(200, app.ferry.core.FerryJson.encodeToString(PcInfo.serializer(), m.info)) }
            s.stream("POST", "/api/v1/upload") { req, length, body, res ->
                seen += req.headers["x-ferry-to"]
                var left = length
                val buf = ByteArray(8192)
                while (left > 0) left -= body.read(buf).also { check(it > 0) }
                res.json(200, """{"result":"saved","saved_as":"a.bin","bytes":3}""")
            }
            val port = s.start()
            val d = Devices({ listOf(Peer(m.info.name, m.info.deviceType, "127.0.0.1", port, "2.3", 2, id)) },
                { hp, to -> FerryClient(FerryHttp.newClient(null, "JVM test"), hp, to = to) }, { own })
            runBlocking {
                val found = d.find(key)!!
                val item = itemOf(byteArrayOf(1, 2, 3), "a.bin")
                found.api.upload(item, item.source.open()) { }
            }
        }
        return seen.single()
    }

    @Test fun anUploadThroughFindNamesTheDevice() = assertEquals(a, headerOfAnUpload(a, DeviceKey(a, "Mia's phone")))

    @Test fun aDeviceOf22GetsNoHeader() = assertNull(
        MiniHttpServer(0).use { s ->
            // a phone always has an id: a PC of 2.2 is what has none
            val seen = arrayOfNulls<String>(1)
            s.route("GET", "/api/v1/info") { _, res -> res.json(200, """{"app":"ferry","protocol":2,"name":"OFFICE","device_type":"pc","capabilities":[]}""") }
            s.stream("POST", "/api/v1/upload") { req, _, body, res ->
                seen[0] = req.headers["x-ferry-to"]
                while (body.read() >= 0) Unit
                res.json(200, """{"result":"saved","saved_as":"a.bin","bytes":3}""")
            }
            val port = s.start()
            val d = Devices({ listOf(Peer("OFFICE", "pc", "127.0.0.1", port, "2.2.371", 2)) },
                { hp, to -> FerryClient(FerryHttp.newClient(null, "JVM test"), hp, to = to) }, { own })
            runBlocking {
                val item = itemOf(byteArrayOf(1, 2, 3), "a.bin")
                assertEquals("saved", d.find(DeviceKey(null, "OFFICE"))!!.api.upload(item, item.source.open()) { }.result)
            }
            seen[0]
        },
    )
}
