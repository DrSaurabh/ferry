package app.ferry.delete

import app.ferry.core.Limits23
import app.ferry.core.device.DeviceKey
import app.ferry.core.upload.ItemRow
import app.ferry.core.upload.UploadTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** This phone's photos as the delete flow needs them (`DeleteOriginals`; a made-up gallery in the tests). */
interface PhonePhotos {
    /** Null = not in the gallery (any more): gone, in the trash, out of reach. */
    fun stamp(uri: String): Stamp?
    /** Reads the whole **original**, with its location; null = it can't be read as that. */
    suspend fun sum(uri: String): Sum?
    /** Android's question for [uris]: into the trash, or out of it again. Throws or gives null if it can't be made. It moves nothing by itself. */
    fun question(uris: List<String>, trash: Boolean): Any?
    /** Which of [uris] are in the trash now. */
    fun trashed(uris: List<String>): Set<String>
    /** False with access to selected photos only: then [trashed] can't be trusted, and no number is said. */
    val countable: Boolean
}

/**
 * 2.3 Ph52 (rule 0, clause 7; design §7): **Delete from this phone** for a finished send. Check → overlay → last look → Android's
 * question → count, for one send at a time and one question at a time. This class deletes nothing: it only decides for which
 * photos Android is asked, and those are always photos that were compared equal in the last look of the same group ([look]).
 *
 * All state lives in memory. Whatever goes wrong ends in "nothing (more) was deleted".
 */
class DeleteFlow(
    private val scope: CoroutineScope,
    private val phone: PhonePhotos,
    /** The copies on the PC with this key and on no other. */
    private val copies: (DeviceKey) -> PcCopies,
    private val sdk: Int,
    private val event: (String, Array<out Pair<String, Any?>>) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    /** What still waits to be sent to another PC than this one (`QueueItem.ref`). */
    private val waiting: (DeviceKey) -> List<String> = { emptyList() },
) {
    sealed interface Step {
        data class Checking(val done: Int, val total: Int) : Step
        /** The overlay: [ready] can go, [left] stay. With [ready] 0 there is only a Close. */
        data class Ready(val ready: Int, val left: Map<Keep, Int>, val questions: Int) : Step
        object Looking : Step
        /** Android's question is to be shown, or is on the screen. */
        class Asking(val question: Question) : Step
        object Counting : Step
    }

    class Active(val run: Long, val pc: String, val step: Step, val undo: Boolean = false)

    enum class Answer { Allowed, Denied, CantShow, Left }

    /** One question of Android. It is shown once ([launch]) and answered once. */
    class Question(val request: Any) {
        private var state = 0
        internal val answer = CompletableDeferred<Answer>()

        /** It is, or was, on the screen. */
        val shown: Boolean @Synchronized get() = state == 1

        /** True for the one who may show it now. */
        @Synchronized fun launch(): Boolean = (state == 0).also { if (it) state = 1 }

        /** Ferry was left before it was shown: then it never is. */
        @Synchronized internal fun withdraw(): Boolean = (state == 0).also { if (it) { state = 2; answer.complete(Answer.Left) } }

        fun answered(a: Answer) { answer.complete(a) }
    }

    enum class Why { Done, Denied, PcOff, CantShow, Left, Cancelled, Restored }

    /**
     * How it ended. [undo] = what this send has in the trash now, and what Undo is for; [stays] = of those that could go, still on the
     * phone; [counted] false = Android allowed it, but Ferry can't see how many. [back] = brought back by Undo just now.
     */
    class Outcome(val why: Why, val stays: Int, val counted: Boolean, val back: Int, internal val undo: List<Candidate>) {
        val moved: Int get() = undo.size
    }

    private val _active = MutableStateFlow<Active?>(null)
    val active: StateFlow<Active?> = _active
    private val _outcomes = MutableStateFlow<Map<Long, Outcome>>(emptyMap())

    /** Per send (run id), until its Done. */
    val outcomes: StateFlow<Map<Long, Outcome>> = _outcomes

    private var job: Job? = null
    /** Compared equal in the check, waiting for the answer to the overlay. */
    private var ready: List<Checked> = emptyList()
    private var from: PcCopies? = null

    /** The photos a button would be for; empty = no button. */
    fun candidates(run: Long, rows: List<ItemRow>, refs: Map<Long, String>, target: UploadTarget): List<Candidate> = plan(run, rows, refs, target).candidates

    private fun plan(run: Long, rows: List<ItemRow>, refs: Map<Long, String>, target: UploadTarget): DeleteRule.Plan {
        val p = DeleteRule.plan(rows, refs, target, sdk, waiting(target.key).mapNotNullTo(HashSet(), DeleteRule::mediaId))
        val gone = _outcomes.value[run]?.undo?.mapTo(HashSet()) { it.id } ?: return p
        return DeleteRule.Plan(p.candidates.filter { it.id !in gone }, p.left)
    }

    // ------------------------------------------------------------------ what the screen calls

    /** The button. Nothing else ever starts this. */
    @Synchronized fun check(run: Long, rows: List<ItemRow>, refs: Map<Long, String>, target: UploadTarget) {
        if (_active.value != null) return
        val plan = plan(run, rows, refs, target)
        if (plan.candidates.isEmpty()) return
        val pc = copies(target.key)
        from = pc
        ready = emptyList()
        begin(run, target.key.name, Step.Checking(0, plan.candidates.size)) { me -> doCheck(me, run, plan, pc) }
    }

    /** "Move … to trash" in the overlay. */
    @Synchronized fun move() {
        val a = _active.value ?: return
        val pc = from ?: return
        if ((a.step as? Step.Ready)?.ready?.let { it > 0 } != true) return
        val items = ready
        ready = emptyList()
        begin(a.run, a.pc, Step.Looking) { me -> doMove(me, a.run, items, pc) }
    }

    /** Cancel and Back. Once Android's question is on the screen only that decides. */
    @Synchronized fun cancel() = stop(Why.Cancelled)

    /** Ferry has left the screen: a check or a look ends. The overlay with its numbers may stay; the last look comes after it. */
    @Synchronized fun left() {
        leaving = true
        if (_active.value?.step !is Step.Ready) stop(Why.Left)
    }

    /** Ferry was left while an answer was being counted: no further question. */
    private var leaving = false

    @Synchronized private fun hasLeft() = leaving

    /** Takes what this send has moved out of the trash again; Android asks for that, too. */
    @Synchronized fun undo(run: Long, pcName: String) {
        val o = _outcomes.value[run] ?: return
        if (_active.value != null || o.undo.isEmpty()) return
        begin(run, pcName, Step.Counting, undo = true) { me -> doUndo(me, run, o) }
    }

    /** Done was tapped: nothing of this send is kept. */
    @Synchronized fun forget(run: Long) {
        if (_active.value?.run != run) _outcomes.value = _outcomes.value - run
    }

    // ------------------------------------------------------------------ state

    private fun begin(run: Long, pc: String, step: Step, undo: Boolean = false, work: suspend (Job) -> Unit) {
        _active.value = Active(run, pc, step, undo)
        sofar = null
        leaving = false
        val j = scope.launch(start = CoroutineStart.LAZY) {
            val me = coroutineContext.job
            try {
                work(me)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { // nothing is asked for after an error
                event("delete", arrayOf("event" to "result", "n" to 0, "result" to "error_${e.javaClass.simpleName}"))
                end(me, run, synchronized(this@DeleteFlow) { sofar }?.invoke(Why.CantShow) ?: nothing(run, Why.CantShow))
            }
        }
        job = j
        j.start()
    }

    /** Nothing was moved by this attempt; what an earlier one moved is still there for Undo. */
    private fun nothing(run: Long, why: Why): Outcome = _outcomes.value[run].let { Outcome(why, it?.stays ?: 0, it?.counted ?: true, 0, it?.undo.orEmpty()) }

    /** A step of [me]; a job that was stopped changes nothing any more. */
    @Synchronized private fun step(me: Job, s: Step) {
        if (job !== me || !me.isActive) throw CancellationException("stopped")
        _active.value = _active.value?.let { Active(it.run, it.pc, s, it.undo) }
    }

    @Synchronized private fun end(me: Job, run: Long, o: Outcome?) {
        if (job !== me || !me.isActive) return
        close(run, o)
    }

    private fun close(run: Long, o: Outcome?) {
        if (o != null) _outcomes.value = _outcomes.value + (run to o)
        ready = emptyList()
        from = null
        job = null
        sofar = null
        _active.value = null
    }

    /** What the groups before have moved, for an end in the middle. */
    private var sofar: ((Why) -> Outcome)? = null

    private fun stop(why: Why) {
        val a = _active.value ?: return
        when (val s = a.step) {
            is Step.Asking -> { s.question.withdraw(); return } // on the screen already: Android's answer decides
            Step.Counting -> return
            else -> {}
        }
        job?.cancel()
        val o = sofar?.invoke(why)
        event("delete", arrayOf("event" to "cancel", "n" to 0, "result" to if (why == Why.Left) "left" else "cancelled"))
        // a Cancel before anything was moved needs no sentence: the button is there as before
        close(a.run, o ?: if (why == Why.Left) nothing(a.run, why) else null)
    }

    // ------------------------------------------------------------------ 1. check

    private suspend fun doCheck(me: Job, run: Long, plan: DeleteRule.Plan, pc: PcCopies) = coroutineScope {
        val t0 = now()
        val items = plan.candidates
        val found = arrayOfNulls<Checked>(items.size)
        val left = HashMap(plan.left)
        val done = AtomicInteger()
        val off = AtomicBoolean(!pc.open())
        suspend fun one(i: Int) {
            val c = items[i]
            val r = compare(c, pc)
            if (r == null) { off.set(true); return }
            synchronized(left) {
                if (r.keep == null) found[i] = Checked(c, r.stamp!!, r.sum!!) else left.merge(r.keep, 1, Int::plus)
            }
            step(me, Step.Checking(done.incrementAndGet(), items.size))
        }
        // two at a time, the big ones alone after them
        val (big, small) = items.indices.partition { items[it].size > DeleteRule.BIG_BYTES }
        val next = AtomicInteger()
        if (!off.get()) List(2) { async { while (!off.get()) one(small.getOrNull(next.getAndIncrement()) ?: break) } }.forEach { it.await() }
        for (i in big) if (!off.get()) one(i)
        if (!off.get() && !pc.still()) off.set(true)
        val equal = if (off.get()) emptyList() else found.filterNotNull()
        step(me, Step.Checking(done.get(), items.size)) // stopped in the meantime: no line and no overlay
        event("delete", arrayOf("event" to "check", "n" to items.size, "equal" to equal.size, "left_out" to DeleteRule.inLog(left), "ms" to now() - t0, "timeout" to (left[Keep.TooSlow] ?: 0)))
        if (off.get()) {
            event("delete", arrayOf("event" to "result", "n" to 0, "result" to "pc_off"))
            return@coroutineScope end(me, run, nothing(run, Why.PcOff))
        }
        if (equal.isEmpty()) event("delete", arrayOf("event" to "result", "n" to 0, "result" to "none_equal"))
        synchronized(this@DeleteFlow) {
            step(me, Step.Ready(equal.size, left, DeleteRule.questions(equal.size)))
            ready = equal
        }
    }

    private class Compared(val keep: Keep?, val stamp: Stamp?, val sum: Sum?)

    /** Reads both files whole. Null = the PC is gone. */
    private suspend fun compare(c: Candidate, pc: PcCopies): Compared? = coroutineScope {
        val before = phone.stamp(c.uri)
        if (before == null || before.fileSize < 0) return@coroutineScope Compared(DeleteRule.verdict(before, null, PcSays.No, before), null, null)
        val there = async { pc.sum(c, fresh = true) }
        val here = phone.sum(c.uri)
        val says = there.await()
        if (says is PcSays.Gone) return@coroutineScope null
        Compared(DeleteRule.verdict(before, here, says, phone.stamp(c.uri)), before, here)
    }

    // ------------------------------------------------------------------ 3. last look, 4. Android's question

    private class Looked(val good: List<Checked>, val dropped: Map<Keep, Int>)

    /** Right before a question, for its photos: the PC's files, four at a time, then the photos themselves. Null = the PC is gone. */
    private suspend fun look(group: List<Checked>, pc: PcCopies): Looked? = coroutineScope {
        if (!pc.open()) return@coroutineScope null
        val says = arrayOfNulls<PcSays>(group.size)
        val next = AtomicInteger()
        List(4) {
            async {
                while (true) {
                    val i = next.getAndIncrement()
                    if (i >= group.size) break
                    says[i] = pc.sum(group[i].item, fresh = false)
                    if (says[i] is PcSays.Gone) break
                }
            }
        }.forEach { it.await() }
        if (says.any { it == null || it is PcSays.Gone } || !pc.still()) return@coroutineScope null
        val good = ArrayList<Checked>()
        val dropped = HashMap<Keep, Int>()
        for ((i, c) in group.withIndex()) {
            val keep = DeleteRule.lastLook(c, says[i]!!, phone.stamp(c.item.uri))
            if (keep == null) good += c else dropped.merge(keep, 1, Int::plus)
        }
        Looked(good, dropped)
    }

    /** Shows Android's question and waits for the answer. */
    private suspend fun ask(me: Job, items: List<Candidate>, trash: Boolean): Answer {
        val request = try {
            phone.question(items.map { it.uri }, trash)
        } catch (e: Exception) {
            null
        } ?: return Answer.CantShow
        val q = Question(request)
        step(me, Step.Asking(q))
        event("delete", arrayOf("event" to if (trash) "ask" else "undo", "n" to items.size))
        return q.answer.await()
    }

    private suspend fun doMove(me: Job, run: Long, equal: List<Checked>, pc: PcCopies) {
        val old = _outcomes.value[run]?.undo.orEmpty()
        val rest = ArrayDeque(equal)
        val moved = ArrayList<Candidate>()
        var dropped = 0
        var counted = _outcomes.value[run]?.counted ?: true
        var size = Limits23.TRASH_GROUP
        fun outcome(why: Why) = Outcome(why, equal.size - moved.size, counted, 0, old + moved)
        synchronized(this) { sofar = ::outcome }
        var why = Why.Done
        while (rest.isNotEmpty()) {
            if (hasLeft()) { why = Why.Left; break }
            val group = List(minOf(size, rest.size)) { rest.removeFirst() }
            step(me, Step.Looking)
            val seen = look(group, pc)
            step(me, Step.Looking)
            event("delete", arrayOf("event" to "last_look", "n" to group.size, "dropped" to seen?.dropped?.values?.sum(), "left_out" to seen?.let { DeleteRule.inLog(it.dropped) }))
            if (seen == null) { why = Why.PcOff; break }
            dropped += seen.dropped.values.sum()
            if (seen.good.isEmpty()) continue
            val items = seen.good.map { it.item }
            val a = ask(me, items, trash = true)
            if (a == Answer.CantShow) {
                size = DeleteRule.smaller(items.size) ?: run { why = Why.CantShow; 0 }
                if (size == 0) break
                rest.addAll(0, seen.good) // they are looked at again with their smaller group
                continue
            }
            if (a == Answer.Left) { why = Why.Left; break }
            step(me, Step.Counting)
            // never assumed from the answer: OK also comes for photos that are gone, and a No is looked at, too
            val gone = withContext(NonCancellable) { phone.trashed(items.map { it.uri }) }
            if (phone.countable) moved += items.filter { it.uri in gone } else if (a == Answer.Allowed) { counted = false; moved += items }
            if (a == Answer.Denied) { why = Why.Denied; break }
        }
        event("delete", arrayOf("event" to "result", "n" to moved.size, "dropped" to dropped, "result" to why.name.lowercase()))
        end(me, run, outcome(why))
    }

    // ------------------------------------------------------------------ Undo

    private suspend fun doUndo(me: Job, run: Long, before: Outcome) {
        val rest = ArrayDeque(before.undo)
        val still = ArrayList<Candidate>()
        var back = 0
        var size = Limits23.TRASH_GROUP
        var why = Why.Restored
        while (rest.isNotEmpty()) {
            if (hasLeft()) { why = Why.Left; break }
            val group = List(minOf(size, rest.size)) { rest.removeFirst() }
            val a = ask(me, group, trash = false)
            if (a == Answer.CantShow) {
                rest.addAll(0, group)
                size = DeleteRule.smaller(group.size) ?: run { why = Why.CantShow; 0 }
                if (size == 0) break
                continue
            }
            if (a == Answer.Left) { rest.addAll(0, group); why = Why.Left; break }
            step(me, Step.Counting)
            if (phone.countable) {
                val trashed = phone.trashed(group.map { it.uri })
                val here = group.filter { it.uri !in trashed && phone.stamp(it.uri) != null }
                back += here.size
                still += group - here.toSet()
            } else if (a == Answer.Allowed) back += group.size else still += group
            if (a == Answer.Denied) { why = Why.Denied; break }
        }
        still += rest
        event("delete", arrayOf("event" to "result", "n" to back, "result" to "undo_" + why.name.lowercase()))
        end(me, run, if (back == 0) before else Outcome(Why.Restored, before.stays + back, before.counted, back, still))
    }
}
