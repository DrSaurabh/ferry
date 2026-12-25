package app.ferry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * `docs/v2.3-log-events.md` against the code (2.3 CP307; 2.2 CP213; 2.1 CP136 [PO1, PO15], E4):
 * (a) every event name written by code (`event("…"` / `detailed("…"`) is in part 1;
 * (b) every part-1 phone/TV event is written somewhere in `:core` or `:app` `src/main`, unless it is in [PENDING]
 *     (events of later 2.3 phases, empty by Ph61) or [NOT_VIA_EVENT]; rows of layout `pc` are PC event rows
 *     (`ferry.py`), never written by Kotlin, and are skipped (`test_events_catalogue.py` looks after them);
 * (c) all three parts parse;
 * (d) a phase whose record `docs/build/2.3/ph<nn>.md` says "Status: done" has nothing left in [PENDING].
 */
class EventCatalogueTest {
    private val doc = File(RepoFiles.root, "docs/v2.3-log-events.md").readText()

    private fun table(part: String): List<List<String>> {
        val body = doc.substringAfter("<!-- $part:start -->").substringBefore("<!-- $part:end -->")
        return body.lines().map { it.trim() }.filter { it.startsWith("|") }.drop(2) // header + separator
            .map { row -> row.trim('|').split(Regex("""(?<!\\)\|""")).map { it.trim() } }
    }

    private val catalogue: Set<String> by lazy { table("events").map { it[0] }.toSet() }

    /** Events Kotlin may write: every row except layout `pc` (Ph21a carry-note). */
    private val kotlinCatalogue: Set<String> by lazy { table("events").filter { it[1] != "pc" }.map { it[0] }.toSet() }

    private val files: List<File> by lazy {
        RepoFiles.kotlinFiles("android/core/src/main/kotlin") + RepoFiles.kotlinFiles("android/app/src/main/java")
    }
    private val sources: List<String> by lazy { files.map { it.readText() } }

    private val used: Map<String, String> by lazy {
        val call = Regex("""\b(?:event|detailed)\(\s*"([^"]+)"""")
        val out = LinkedHashMap<String, String>()
        for (f in files) for (m in call.findAll(f.readText())) out.putIfAbsent(m.groupValues[1], f.name)
        out
    }

    @Test fun allThreePartsParse() {
        val events = table("events")
        assertTrue(events.size >= 40)
        events.forEach { assertEquals("events row $it", 4, it.size); assertTrue(it[3] == "N" || it[3] == "D") }
        val outcomes = table("outcomes")
        assertTrue(outcomes.isNotEmpty())
        outcomes.forEach { assertEquals("outcomes row $it", 5, it.size) }
        val signals = table("signals")
        assertEquals(17, signals.size) // A7 (CO1): G12; 2.2: G13–G17
        signals.forEach { assertEquals("signals row $it", 3, it.size) }
    }

    @Test fun everyEventInCodeIsCatalogued() {
        val missing = used.filterKeys { it !in kotlinCatalogue }
        assertTrue("events used in code but not in docs/v2.3-log-events.md part 1 (non-pc rows): $missing", missing.isEmpty())
    }

    @Test fun everyCataloguedEventIsEmittedOrPending() {
        val silent = kotlinCatalogue - used.keys - PENDING.keys - NOT_VIA_EVENT
        assertTrue("catalogued events nobody writes (emit them or add to PENDING with their phases): $silent", silent.isEmpty())
    }

    /** An entry of one phase goes as soon as the event is written; one of several phases stays until the last is done. */
    @Test fun pendingHoldsOnlyUnwrittenCataloguedEvents() {
        val unknown = PENDING.keys.filter { it.substringBefore(' ') !in kotlinCatalogue }
        assertTrue("PENDING has unknown events: $unknown", unknown.isEmpty())
        val done = PENDING.filter { (entry, owner) -> phases(owner).size == 1 && written(entry) }
        assertTrue("now emitted, remove from PENDING: $done", done.isEmpty())
    }

    @Test fun aFinishedPhaseLeavesNothingPending() {
        val left = PENDING.filterValues { phaseDone(phases(it).last()) }
        assertTrue("their phase says Status: done: $left", left.isEmpty())
    }

    private fun phases(owner: String) = owner.split(",").map { it.trim() }

    private fun phaseDone(phase: String): Boolean {
        val f = File(RepoFiles.root, "docs/build/2.3/ph$phase.md")
        return f.isFile && f.useLines { it.firstOrNull().orEmpty().trim().lowercase().startsWith("status: done") }
    }

    /** `event`, or `event field=value` for a part of an event 2.2 has already: that pair in one `event("…", …)` call. */
    private fun written(entry: String): Boolean {
        val event = entry.substringBefore(' ')
        if (' ' !in entry) return event in used
        val (field, value) = entry.substringAfter(' ').split("=")
        val call = Regex("""\b(?:event|detailed)\(\s*"${Regex.escape(event)}"[^\n]*"$field" to "$value"""")
        return sources.any { call.containsMatchIn(it) }
    }

    companion object {
        /**
         * 2.3 events (D§12) that aren't written yet (CP307): event, or `event field=value` for a new part of an old one →
         * the phases that write it. The last of them takes the entry out. `test_events_catalogue.py` reads this map too:
         * keep one entry per line.
         */
        val PENDING: Map<String, String> = mapOf(
            "device" to "45, 51",
            "peer.serve" to "47, 53",
            "recv" to "47, 53",
            "perm name=all_files" to "48",
            "send.line" to "49a",
            "shortcut" to "51, 54",
            "delete" to "52",
            "book event=turn" to "55, 56, 57",
            "book event=size" to "56, 57",
            "book event=goto" to "56, 57",
            "book event=chapter" to "56, 57",
            "preview event=failed" to "57",
            "guide" to "58",
        )

        /** Written outside `EventLog.event` (LogReader's `gap`, M8). */
        val NOT_VIA_EVENT = setOf("gap")
    }
}
