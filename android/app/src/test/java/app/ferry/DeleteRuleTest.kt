package app.ferry

import app.ferry.core.HostPort
import app.ferry.core.device.BoundApi
import app.ferry.core.device.Device
import app.ferry.core.device.DeviceKey
import app.ferry.core.download.DownloadSink
import app.ferry.core.download.HashAnswer
import app.ferry.core.fs.FsLoc
import app.ferry.core.model.AppInfo
import app.ferry.core.model.CheckBatchReply
import app.ferry.core.model.CheckFile
import app.ferry.core.model.OutboxList
import app.ferry.core.model.PcInfo
import app.ferry.core.model.UploadReply
import app.ferry.core.net.FerryApi
import app.ferry.core.net.FerryException
import app.ferry.core.upload.FailReason
import app.ferry.core.upload.Gps
import app.ferry.core.upload.ItemMeta
import app.ferry.core.upload.ItemRow
import app.ferry.core.upload.ItemStatus
import app.ferry.core.upload.OpenedSource
import app.ferry.core.upload.StopReason
import app.ferry.core.upload.UploadItem
import app.ferry.core.upload.UploadTarget
import app.ferry.delete.Candidate
import app.ferry.delete.DeleteFlow
import app.ferry.delete.DeleteFlow.Answer
import app.ferry.delete.DeleteFlow.Step
import app.ferry.delete.DeleteFlow.Why
import app.ferry.delete.DeleteRule
import app.ferry.delete.Keep
import app.ferry.delete.PcCopies
import app.ferry.delete.PcSays
import app.ferry.delete.PhonePhotos
import app.ferry.delete.Stamp
import app.ferry.delete.Sum
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 2.3 Ph52 (rule 0, clause 7; design §7): what may be deleted from the phone. First the rule itself, every reason once; then the whole
 * flow with a made-up gallery and made-up PCs, which look at every question Ferry puts to Android: **each photo in it was compared
 * equal in the last look of the same group, on the PC of the send, after everything that changed it.**
 */
class DeleteRuleTest {
    private val pcKey = DeviceKey("aaaaaaaaaaaaaaaa", "Home PC")
    private val target = UploadTarget.of(pcKey, Device.PC)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After fun stop() = scope.cancel()

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun loc(n: Int) = FsLoc("inbox", listOf("p$n.jpg"))
    private fun ref(n: Int) = "media:content://media/external/images/media/$n"
    private fun uri(n: Int) = ref(n).removePrefix("media:")
    private fun row(n: Int, status: ItemStatus = ItemStatus.Saved("p$n.jpg", false, loc(n), true), original: Boolean = true, meta: ItemMeta? = ItemMeta(gps = Gps.Yes, original = true), size: Long = 10) =
        ItemRow(n.toLong(), "p$n.jpg", size, original, status, meta)

    // ------------------------------------------------------------------ the rule

    @Test fun candidates() {
        val r = row(1)
        assertTrue(DeleteRule.candidate(r, ref(1), target, 30))
        assertTrue("a video, on an SD card", DeleteRule.candidate(r, "media:content://media/1234-abcd/video/media/7", target, 36))
        assertTrue("already on the PC", DeleteRule.candidate(row(1, ItemStatus.AlreadyOnPc("p1.jpg", false, loc(1))), ref(1), target, 34))
        // Android 10 and older: no button (H230)
        for (sdk in listOf(25, 28, 29)) assertFalse("sdk $sdk", DeleteRule.candidate(r, ref(1), target, sdk))
        // a phone, a TV, a PC without an id
        assertFalse(DeleteRule.candidate(r, ref(1), UploadTarget.of(pcKey, Device.PHONE), 34))
        assertFalse(DeleteRule.candidate(r, ref(1), UploadTarget.of(pcKey, Device.TV), 34))
        assertFalse(DeleteRule.candidate(r, ref(1), UploadTarget.of(DeviceKey(null, "Home PC"), Device.PC), 34))
        // files that are no photo or video, whatever their address
        assertFalse(DeleteRule.candidate(row(1, meta = null), ref(1), target, 34))
        assertFalse(DeleteRule.candidate(row(1, meta = ItemMeta(original = true, media = false)), ref(1), target, 34))
    }

    @Test fun onlyTheGallerysOwnAddresses() {
        assertEquals(12L, DeleteRule.mediaId("media:content://media/external_primary/images/media/12"))
        for (bad in listOf(
            null, "", "copy:pending/1-a.jpg", "uri:content://media/external/images/media/12", "uri:content://com.app.files/images/media/12",
            "media:content://media/picker/0/com.android.providers.media.photopicker/media/12", "media:content://media/picker_get_content/0/x/media/12",
            "media:content://media/external/file/12", "media:content://media/internal/images/media/12", "media:content://media/external/images/media/12?x=1",
            "media:content://media/external/images/media/", "media:content://media/external/images/media/12/thumb", "media:content://other/external/images/media/12",
            "media:content://media/external/audio/media/12", "media:content://media/external/images/media/9999999999999999999",
        )) assertNull("$bad", DeleteRule.mediaId(bad))
    }

    @Test fun everyReasonOfTheSend() {
        fun why(r: ItemRow, ref: String? = ref(1)) = DeleteRule.reason(r, ref)
        assertNull(why(row(1)))
        assertEquals(Keep.NotInGallery, why(row(1), "uri:content://media/external/images/media/1"))
        assertEquals(Keep.NotInGallery, why(row(1), "copy:pending/a.jpg"))
        assertEquals("sent without location by choice", Keep.NoLocation, why(row(1, original = false, meta = ItemMeta(gps = Gps.Removed))))
        assertEquals("location gone in what was sent", Keep.NoLocation, why(row(1, meta = ItemMeta(gps = Gps.Removed, original = true))))
        assertEquals("not read as the original", Keep.NoLocation, why(row(1, meta = ItemMeta(gps = Gps.Yes, original = false))))
        assertEquals("not verified", Keep.NotConfirmed, why(row(1, ItemStatus.Saved("p", false, loc(1), false))))
        assertEquals("no loc (a 2.2 PC)", Keep.NotConfirmed, why(row(1, ItemStatus.Saved("p", false, null, true))))
        assertEquals(Keep.NotConfirmed, why(row(1, ItemStatus.AlreadyOnPc("p"))))
        for (s in listOf(ItemStatus.Failed(FailReason.PcError), ItemStatus.NotSent(StopReason.PcNotFound), ItemStatus.Cancelled, ItemStatus.Waiting, ItemStatus.Sending(1, 2), ItemStatus.Unreadable))
            assertEquals("$s", Keep.NotConfirmed, why(row(1, s)))
    }

    @Test fun doublePicksCountOnce() {
        val rows = listOf(row(1), row(2), row(3, ItemStatus.AlreadyOnPc("p1.jpg", false, loc(1))), row(4, ItemStatus.Failed(FailReason.PcError)),
            row(5, ItemStatus.Failed(FailReason.PcError)), row(6, ItemStatus.Failed(FailReason.PcError)), row(7, meta = ItemMeta(media = false)))
        // 1 and 3 are one photo (under two addresses of the same card), 4 is another row of photo 2; 5 and 6 are one photo that failed
        val refs = mapOf(1L to ref(1), 2L to ref(2), 3L to "media:content://media/external_primary/images/media/1", 4L to ref(2), 5L to ref(9), 6L to ref(9), 7L to ref(8))
        val p = DeleteRule.plan(rows, refs, target, 34)
        assertEquals(listOf(1L, 2L), p.candidates.map { it.id })
        assertEquals(mapOf(Keep.NotConfirmed to 1), p.left)
        assertEquals("no address known", 0, DeleteRule.plan(rows, emptyMap(), target, 34).candidates.size)
    }

    /** CS302: a photo that another PC's queue still has to send is not offered; when it is through, it is. */
    @Test fun whatAnotherPcStillWaitsForStays() {
        val rows = listOf(row(1), row(2))
        val refs = mapOf(1L to ref(1), 2L to ref(2))
        val p = DeleteRule.plan(rows, refs, target, 34, waiting = setOf(2L))
        assertEquals(listOf(1L), p.candidates.map { it.id })
        assertEquals(mapOf(Keep.Waiting to 1), p.left)
        var waits = listOf(ref(1), ref(2), "copy:pending/1-a.jpg")
        val asked = mutableListOf<DeviceKey>()
        phone = Gallery(2)
        pc = Pc(pcKey.id!!, 2)
        val f = DeleteFlow(scope, phone, { k -> PcCopies(k) { find(it) } }, 34, { _, _ -> }, waiting = { asked += it; waits })
        assertEquals(0, f.candidates(1, rows, refs, target).size)
        waits = emptyList()
        assertEquals(2, f.candidates(1, rows, refs, target).size)
        assertTrue(asked.all { it == pcKey })
    }

    @Test fun everyVerdict() {
        val a = "a".repeat(64)
        val s = Stamp(10, 5, 7, 10, 5_000)
        val sum = Sum(a, 10)
        val has = PcSays.Has(Sum(a, 10))
        fun v(before: Stamp? = s, phone: Sum? = sum, pc: PcSays = has, after: Stamp? = s) = DeleteRule.verdict(before, phone, pc, after)
        assertNull(v())
        assertNull("capital letters say the same", v(pc = PcSays.Has(Sum(a.uppercase(), 10))))
        assertEquals(Keep.NotInGallery, v(before = null))
        assertEquals(Keep.NotInGallery, v(after = null))
        for (x in listOf(s.copy(size = 11), s.copy(modifiedS = 6), s.copy(generation = 8), s.copy(fileSize = 11), s.copy(fileModifiedNs = 5_001))) assertEquals("$x", Keep.Changed, v(after = x))
        assertEquals("other content on one side", Keep.Changed, v(pc = PcSays.Has(Sum("b".repeat(64), 10))))
        assertEquals(Keep.Changed, v(pc = PcSays.Has(Sum(a, 11))))
        assertEquals("read less than the file has", Keep.Changed, v(phone = Sum(a, 9), pc = PcSays.Has(Sum(a, 9))))
        assertEquals("the original can't be read", Keep.NotConfirmed, v(phone = null))
        assertEquals("nor opened", Keep.NotConfirmed, v(before = s.copy(fileSize = -1), after = s.copy(fileSize = -1)))
        assertEquals("the PC has no such file", Keep.NotConfirmed, v(pc = PcSays.No))
        assertEquals("no answer is no proof", Keep.NotConfirmed, v(pc = PcSays.Gone))
        assertEquals("nor are two empty answers", Keep.NotConfirmed, v(phone = Sum("", 10), pc = PcSays.Has(Sum("", 10))))
        assertEquals(Keep.TooSlow, v(pc = PcSays.Slow))
    }

    @Test fun groups() {
        assertEquals(listOf(0, 1, 1, 2, 2), listOf(0, 1, 1000, 1001, 1500).map(DeleteRule::questions))
        assertEquals(listOf<Int?>(500, 250, 125, 62, 50, null), generateSequence(1000) { DeleteRule.smaller(it) }.drop(1).toList<Int?>() + listOf(DeleteRule.smaller(50)))
        assertNull(DeleteRule.smaller(1))
        assertEquals("no_location:1,changed:2", DeleteRule.inLog(linkedMapOf(Keep.NoLocation to 1, Keep.Changed to 2, Keep.TooSlow to 0)))
    }

    // ------------------------------------------------------------------ the flow

    /** Everything that happens, in order. */
    private val tape = Collections.synchronizedList(mutableListOf<String>())

    private inner class Gallery(n: Int) : PhonePhotos {
        val bytes = ConcurrentHashMap((1..n).associate { uri(it) to "photo $it".toByteArray() })
        val trash: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val gen = ConcurrentHashMap<String, Long>()
        val asked = Collections.synchronizedList(mutableListOf<List<String>>())
        var onSum: suspend (String) -> Unit = {}
        var limit = Int.MAX_VALUE
        override var countable = true
        fun edit(u: String, to: String) { bytes[u] = to.toByteArray(); gen.merge(u, 1, Long::plus); tape += "edit $u" }
        override fun stamp(uri: String): Stamp? {
            val b = bytes[uri]?.takeIf { uri !in trash } ?: return null
            tape += "stamp $uri"
            return Stamp(b.size.toLong(), 1, gen[uri] ?: 0, b.size.toLong(), gen[uri] ?: 0)
        }
        override suspend fun sum(uri: String): Sum? { onSum(uri); return bytes[uri]?.let { Sum(sha(it), it.size.toLong()) } }
        override fun question(uris: List<String>, trash: Boolean): Any? {
            if (uris.size > limit) throw IllegalArgumentException("too many")
            asked += uris
            tape += "question ${uris.size}"
            if (trash) proveLastLook(uris)
            return uris to trash
        }
        var onCount: () -> Unit = {}
        override fun trashed(uris: List<String>) = uris.filter { it in trash }.toSet().also { onCount() }
    }

    /** A PC: what `fs/hash` really does (fresh or from memory by content), who it says it is, whether it is on. */
    private inner class Pc(val id: String, n: Int) : FerryApi {
        override val base = HostPort("192.168.1.5", 8765)
        val files = ConcurrentHashMap((1..n).associate { "p$it.jpg" to "photo $it".toByteArray() })
        @Volatile var on = true
        @Volatile var says = id
        var onHash: suspend (String, Boolean) -> Unit = { _, _ -> }
        val infos = AtomicInteger()
        override suspend fun info(timeoutMs: Long): PcInfo {
            infos.incrementAndGet()
            if (!on) throw FerryException.Unreachable(IOException("off"))
            tape += "info $says"
            return info(says)
        }
        override suspend fun fsHash(loc: FsLoc, timeoutMs: Long, fresh: Boolean): HashAnswer? {
            onHash(loc.parts.last(), fresh)
            if (!on) throw FerryException.Unreachable(IOException("off"))
            val b = files[loc.parts.last()] ?: throw FerryException.Http(404, "gone")
            tape += "hash $id ${loc.parts.last()} fresh=$fresh"
            return HashAnswer(sha(b), b.size.toLong(), 1)
        }
        override suspend fun checkBatch(files: List<CheckFile>): CheckBatchReply = error("no")
        override suspend fun upload(item: UploadItem, opened: OpenedSource, onProgress: (Long) -> Unit): UploadReply = error("no")
        override suspend fun outbox(): OutboxList = error("no")
        override suspend fun appInfo(): AppInfo? = error("no")
        override suspend fun download(urlPath: String, expectedSize: Long, sink: DownloadSink, onProgress: (Long) -> Unit): String = error("no")
        override fun absoluteUrl(urlPath: String) = urlPath
    }

    private fun info(id: String) = PcInfo(app = "ferry", protocol = 2, version = "2.3.1", name = "Home PC", id = id, deviceType = "pc")

    /** The invariant: since the last question, or since the start of the look, each photo of this one was asked for at the PC of the send and looked at, equal, and not changed after. */
    private fun proveLastLook(uris: List<String>) {
        val t = synchronized(tape) { tape.toList() }.dropLast(1)
        val since = t.subList(t.indexOfLast { it.startsWith("question ") } + 1, t.size)
        for (u in uris) {
            val n = u.substringAfterLast('/')
            val h = since.lastIndexOf("hash ${pcKey.id} p$n.jpg fresh=false")
            val s = since.lastIndexOf("stamp $u")
            assertTrue("$u was asked for without a last look: h=$h s=$s", h >= 0 && s > h)
            assertTrue("$u was changed after it", since.lastIndexOf("edit $u") < s || since.lastIndexOf("edit $u") == -1)
            assertTrue("the PC said who it is, before and after", since.subList(0, h).contains("info ${pcKey.id}") && since.subList(h, since.size).contains("info ${pcKey.id}"))
            assertEquals("equal at this moment", sha(phone.bytes[u]!!), sha(pc.files["p$n.jpg"]!!))
        }
    }

    private lateinit var phone: Gallery
    private lateinit var pc: Pc
    private val events = Collections.synchronizedList(mutableListOf<String>())
    private var find: suspend (DeviceKey) -> BoundApi? = { k -> if (pc.on && pc.says == k.id) BoundApi(k, info(pc.says).also { tape += "info ${pc.says}" }, pc) else null }

    private fun flow(n: Int): DeleteFlow {
        phone = Gallery(n)
        pc = Pc(pcKey.id!!, n)
        return DeleteFlow(scope, phone, { k -> PcCopies(k) { find(it) } }, 34, { e, kv -> events += e + kv.filter { it.second != null }.joinToString("") { " ${it.first}=${it.second}" } })
    }

    private fun rows(n: Int) = (1..n).map { row(it) }
    private fun refs(n: Int) = (1..n).associate { it.toLong() to ref(it) }
    private fun DeleteFlow.start(n: Int, extra: List<ItemRow> = emptyList()) = check(1, rows(n) + extra, refs(n), target)

    private fun until(what: String, ms: Long = 20_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) { assertTrue("waiting for $what; ${events.takeLast(5)}", System.currentTimeMillis() < end); Thread.sleep(2) }
    }
    private fun DeleteFlow.ready(): Step.Ready { until("the numbers") { active.value?.step is Step.Ready }; return active.value!!.step as Step.Ready }
    private fun DeleteFlow.question(not: DeleteFlow.Question? = null): DeleteFlow.Question {
        until("a question") { (active.value?.step as? Step.Asking)?.question.let { it != null && it !== not } }
        return (active.value!!.step as Step.Asking).question
    }
    private fun DeleteFlow.over(): DeleteFlow.Outcome { until("the end") { active.value == null }; return outcomes.value[1]!! }

    /** What Android does after Allow. */
    @Suppress("UNCHECKED_CAST")
    private fun DeleteFlow.Question.allow() {
        assertTrue(launch())
        val (uris, trash) = request as Pair<List<String>, Boolean>
        if (trash) phone.trash += uris else phone.trash -= uris.toSet()
        answered(Answer.Allowed)
    }
    private fun DeleteFlow.Question.deny() { assertTrue(launch()); answered(Answer.Denied) }

    @Test fun oneMovedAndBack() {
        val f = flow(1)
        assertEquals(1, f.candidates(1, rows(1), refs(1), target).size)
        f.start(1)
        assertEquals(Step.Ready(1, emptyMap(), 1), f.ready())
        assertTrue("the check read the PC's file, not its memory", "hash ${pcKey.id} p1.jpg fresh=true" in tape)
        assertTrue("nothing is asked before the tap", phone.asked.isEmpty())
        f.move()
        f.question().allow()
        val o = f.over()
        assertEquals(listOf(1, 0), listOf(o.moved, o.stays))
        assertEquals("nothing is left for the button", 0, f.candidates(1, rows(1), refs(1), target).size)
        f.undo(1, "Home PC")
        f.question().allow()
        val u = f.over()
        assertEquals(listOf(1, 0), listOf(u.back, u.moved))
        assertTrue(phone.trash.isEmpty())
        assertEquals("the button is back", 1, f.candidates(1, rows(1), refs(1), target).size)
        assertEquals(listOf("check", "last_look", "ask", "result", "undo", "result"), events.map { it.substringAfter("event=").substringBefore(' ') })
        f.forget(1)
        assertTrue(f.outcomes.value.isEmpty())
    }

    @Test fun twoQuestionsOneAfterTheOther() {
        val f = flow(1500)
        f.start(1500)
        assertEquals(Step.Ready(1500, emptyMap(), 2), f.ready())
        f.move()
        val q = f.question()
        Thread.sleep(100)
        assertEquals("never two at once", listOf(1000), phone.asked.map { it.size })
        q.allow()
        val q2 = f.question(q)
        assertEquals(listOf(1000, 500), phone.asked.map { it.size })
        q2.deny()
        val o = f.over()
        assertEquals(listOf(1000, 500), listOf(o.moved, o.stays))
        assertEquals(Why.Denied, o.why)
        // once more for the rest, then everything back, again in two questions
        assertEquals(500, f.candidates(1, rows(1500), refs(1500), target).size)
        f.start(1500)
        assertEquals(500, f.ready().ready)
        f.move()
        f.question().allow()
        assertEquals(1500, f.over().moved)
        f.undo(1, "Home PC")
        val u = f.question().also { it.allow() }
        f.question(u).allow()
        assertEquals(1500, f.over().back)
        assertEquals(listOf(1000, 500, 500, 1000, 500), phone.asked.map { it.size })
    }

    @Test fun refusedMovesNothing() {
        val f = flow(3)
        f.start(3)
        f.ready()
        f.move()
        f.question().deny()
        val o = f.over()
        assertEquals(listOf(0, 3), listOf(o.moved, o.stays))
        assertEquals("the button stays", 3, f.candidates(1, rows(3), refs(3), target).size)
    }

    /** OK also comes for photos that are gone: only the gallery's own answer counts. */
    @Test fun okAloneProvesNothing() {
        val f = flow(3)
        f.start(3)
        f.ready()
        f.move()
        f.question().let { it.launch(); phone.trash += uri(1); it.answered(Answer.Allowed) }
        assertEquals(1 to 2, f.over().let { it.moved to it.stays })
    }

    @Test fun changedWhileItIsChecked() {
        val f = flow(4)
        phone.onSum = { u -> if (u == uri(1)) phone.edit(u, "photo 1") } // the same content, but the photo was written to
        pc.files["p2.jpg"] = "photo 2 edited there".toByteArray()
        pc.files.remove("p3.jpg")
        f.start(4)
        assertEquals(Step.Ready(1, mapOf(Keep.Changed to 2, Keep.NotConfirmed to 1), 1), f.ready())
        f.move()
        f.question()
        assertEquals(listOf(listOf(uri(4))), phone.asked)
    }

    @Test fun changedWhileTheOverlayIsOpen() {
        val f = flow(6)
        f.start(6)
        assertEquals(6, f.ready().ready)
        phone.edit(uri(1), "cropped")
        phone.trash += uri(2)
        pc.files["p3.jpg"] = "photo x".toByteArray() // as long as before
        pc.files.remove("p4.jpg")
        f.move()
        val q = f.question()
        assertEquals(listOf(listOf(uri(5), uri(6))), phone.asked)
        assertTrue(events.any { it.contains("event=last_look n=6 dropped=4") })
        phone.trash -= uri(2)
        q.allow()
        assertEquals(2 to 4, f.over().let { it.moved to it.stays })
    }

    /** Between two questions time goes by, too: the second group is looked at after the first answer. */
    @Test fun theSecondGroupIsLookedAtAfterTheFirstAnswer() {
        val f = flow(1200)
        f.start(1200)
        f.ready()
        f.move()
        val q = f.question()
        phone.edit(uri(1100), "edited while Android asked")
        pc.files.remove("p1101.jpg")
        q.allow()
        f.question(q).allow()
        assertEquals(198, phone.asked[1].size)
        assertFalse(uri(1100) in phone.trash || uri(1101) in phone.trash)
        assertEquals(1198 to 2, f.over().let { it.moved to it.stays })
    }

    @Test fun halvedDownToFiftyAndThenGivenUp() {
        val f = flow(1000)
        phone.limit = 300
        f.start(1000)
        f.ready()
        f.move()
        var q: DeleteFlow.Question? = null
        repeat(4) { q = f.question(q).also { it.allow() } }
        assertEquals(1000, f.over().moved)
        assertEquals(listOf(250, 250, 250, 250), phone.asked.map { it.size })

        val g = flow(120)
        phone.limit = 10
        g.start(120)
        g.ready()
        g.move()
        assertEquals(Why.CantShow, g.over().why)
        assertTrue(phone.asked.isEmpty() && phone.trash.isEmpty())
        // built, but not shown: the same
        val h = flow(100)
        h.start(100)
        h.ready()
        h.move()
        val first = h.question().also { it.launch(); it.answered(Answer.CantShow) }
        h.question(first).let { it.launch(); it.answered(Answer.CantShow) }
        assertEquals(Why.CantShow, h.over().why)
        assertEquals(listOf(100, 50), phone.asked.map { it.size })
    }

    /** Another PC may answer at the address of the PC of the send: its files prove nothing, even if they are the same. */
    @Test fun anotherPcProvesNothing() {
        val f = flow(2)
        pc.says = "bbbbbbbbbbbbbbbb"
        f.start(2)
        assertEquals(Why.PcOff, f.over().why)
        assertFalse("it isn't even asked", tape.any { it.startsWith("hash") })
        // it changes in the middle of the check
        val g = flow(2)
        pc.onHash = { n, _ -> if (n == "p2.jpg") pc.says = "bbbbbbbbbbbbbbbb" }
        g.start(2)
        assertEquals(Why.PcOff, g.over().why)
        // or in the last look
        val h = flow(2)
        h.start(2)
        h.ready()
        pc.onHash = { n, fresh -> if (n == "p2.jpg" && !fresh) pc.says = "bbbbbbbbbbbbbbbb" }
        h.move()
        assertEquals(Why.PcOff, h.over().why)
        assertTrue(phone.asked.isEmpty())
    }

    /** The app looks for the PC by the key of the send. What is chosen now has no way in here ([DeleteOnlyHereTest]). */
    @Test fun theRunsOwnPcIsLookedFor() {
        val f = flow(1)
        val looked = Collections.synchronizedList(mutableListOf<DeviceKey>())
        val before = find
        find = { k -> looked += k; before(k) }
        f.start(1)
        f.ready()
        f.move()
        f.question()
        assertEquals("before the check and again before the question", listOf(pcKey, pcKey), looked)
    }

    @Test fun pcOffAtAnyMoment() {
        val a = flow(5)
        pc.on = false
        a.start(5)
        assertEquals(Why.PcOff, a.over().why)
        val b = flow(5)
        pc.onHash = { n, _ -> if (n == "p3.jpg") pc.on = false }
        b.start(5)
        assertEquals(Why.PcOff, b.over().why)
        val c = flow(5)
        c.start(5)
        c.ready()
        pc.on = false
        c.move()
        assertEquals(Why.PcOff, c.over().why)
        assertTrue(phone.asked.isEmpty())
        // after the first group: that one is told, the rest stays
        val d = flow(1100)
        d.start(1100)
        d.ready()
        d.move()
        val q = d.question()
        pc.on = false
        q.allow()
        val o = d.over()
        assertEquals(listOf(Why.PcOff, 1000, 100), listOf(o.why, o.moved, o.stays))
        assertEquals(1, phone.asked.size)
    }

    @Test fun aSlowPcKeepsThePhoto() {
        val f = flow(3)
        val tries = AtomicInteger()
        pc.onHash = { n, _ -> if (n == "p2.jpg") { tries.incrementAndGet(); throw FerryException.Timeout("response", IOException("slow")) } }
        f.start(3)
        assertEquals(Step.Ready(2, mapOf(Keep.TooSlow to 1), 1), f.ready())
        assertEquals("asked once more", 2, tries.get())
        assertTrue(events.any { it.contains("timeout=1") && it.contains("left_out=too_slow:1") })
        // one that drops the line once is asked again
        val g = flow(1)
        val drops = AtomicInteger()
        pc.onHash = { _, _ -> if (drops.getAndIncrement() == 0) throw FerryException.ConnectionLost(false, 0, IOException("cut")) }
        g.start(1)
        assertEquals(1, g.ready().ready)
    }

    @Test fun nothingEqualHasNoMove() {
        val f = flow(1)
        pc.files.clear()
        f.start(1)
        assertEquals(Step.Ready(0, mapOf(Keep.NotConfirmed to 1), 0), f.ready())
        f.move()
        Thread.sleep(50)
        assertTrue(f.active.value!!.step is Step.Ready)
        assertTrue(phone.asked.isEmpty())
        f.cancel()
        assertNull(f.active.value)
    }

    @Test fun cancelAndLeaving() {
        // Cancel in the check
        val a = flow(50)
        val gate = CompletableDeferred<Unit>()
        phone.onSum = { gate.await() }
        a.start(50)
        until("checking") { a.active.value?.step is Step.Checking }
        a.cancel()
        assertNull(a.active.value)
        assertNull("no sentence", a.outcomes.value[1])
        gate.complete(Unit)
        Thread.sleep(100)
        assertNull("what was on its way changes nothing", a.active.value)
        assertTrue(events.none { it.contains("event=check") })
        // leaving Ferry in the check, and in the last look
        val b = flow(50)
        phone.onSum = { delay(60_000) }
        b.start(50)
        b.left()
        assertEquals(Why.Left, b.over().why)
        val c = flow(5)
        c.start(5)
        c.ready()
        c.left()
        assertNotNull("the numbers stay; the last look comes after them", c.active.value)
        pc.onHash = { _, fresh -> if (!fresh) delay(60_000) }
        c.move()
        until("looking") { c.active.value?.step === Step.Looking }
        c.left()
        assertEquals(Why.Left, c.over().why)
        // before the question is on the screen
        val d = flow(5)
        d.start(5)
        d.ready()
        d.move()
        val q = d.question()
        d.left()
        assertFalse("it is never shown any more", q.launch())
        assertEquals(Why.Left, d.over().why)
        // on the screen: only Android's answer counts
        val e = flow(5)
        e.start(5)
        e.ready()
        e.move()
        val shown = e.question()
        assertTrue(shown.launch())
        e.cancel()
        e.left()
        assertTrue(e.active.value?.step is Step.Asking)
        phone.trash += (1..5).map(::uri)
        shown.answered(Answer.Allowed)
        assertEquals(5, e.over().moved)
    }

    /** Left while an answer is counted: no further question comes up over another app. */
    @Test fun leftBetweenTwoGroups() {
        val f = flow(1100)
        f.start(1100)
        f.ready()
        f.move()
        phone.onCount = { f.left() }
        f.question().allow()
        val o = f.over()
        assertEquals(listOf(Why.Left, 1000, 100), listOf(o.why, o.moved, o.stays))
        assertEquals(1, phone.asked.size)
    }

    /** With "selected photos only" Ferry can't see what is in the trash: Android's yes is told, no number. */
    @Test fun limitedAccessSaysNoNumber() {
        val f = flow(3)
        phone.countable = false
        f.start(3)
        f.ready()
        f.move()
        f.question().allow()
        val o = f.over()
        assertFalse(o.counted)
        assertTrue(o.moved > 0)
        val g = flow(3)
        phone.countable = false
        g.start(3)
        g.ready()
        g.move()
        g.question().deny()
        assertEquals(0, g.over().moved)
    }

    @Test fun oneAtATimeAndBigOnesAlone() {
        val f = flow(8)
        val now = AtomicInteger()
        val most = AtomicInteger()
        val bigAlone = AtomicInteger()
        phone.onSum = { u ->
            val k = now.incrementAndGet()
            most.accumulateAndGet(k, ::maxOf)
            if (u == uri(3) || u == uri(5)) bigAlone.accumulateAndGet(k, ::maxOf)
            delay(30)
            now.decrementAndGet()
        }
        val big = rows(8).map { if (it.id == 3L || it.id == 5L) it.copy(size = DeleteRule.BIG_BYTES + 1) else it }
        f.check(1, big, refs(8), target)
        f.check(1, big, refs(8), target) // a second tap does nothing
        assertEquals(8, f.ready().ready)
        assertEquals(2, most.get())
        assertEquals(1, bigAlone.get())
        assertEquals(1, events.count { it.contains("event=check") })
    }

    /** Random edits on both sides at any moment, many times: whatever is asked for has been proven ([proveLastLook] in every question). */
    @Test fun whateverHappensOnlyProvenPhotosAreAskedFor() {
        repeat(60) { seed ->
            val rnd = java.util.Random(seed.toLong())
            tape.clear()
            val f = flow(40)
            phone.limit = 5 + rnd.nextInt(60)
            pc.onHash = { n, _ -> synchronized(rnd) { if (rnd.nextInt(60) == 0) pc.files[n] = "other ${rnd.nextInt()}".toByteArray() } }
            phone.onSum = { u -> synchronized(rnd) { if (rnd.nextInt(60) == 0) phone.edit(u, "edited ${rnd.nextInt()}") } }
            f.start(40)
            val ready = f.ready()
            repeat(5) { phone.edit(uri(1 + rnd.nextInt(40)), "late $it") }
            if (ready.ready == 0) return@repeat f.cancel()
            f.move()
            until("a question or the end") { f.active.value.let { it == null || it.step is Step.Asking } }
            (f.active.value?.step as? Step.Asking)?.question?.allow()
            val o = f.over()
            assertEquals(phone.trash.size, o.moved)
            assertTrue("nothing that differs is in the trash", phone.trash.all { u -> phone.bytes[u]!!.contentEquals("photo ${u.substringAfterLast('/')}".toByteArray()) })
        }
    }
}
