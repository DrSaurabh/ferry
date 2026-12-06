package app.ferry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * `docs/v2.2-log-events.md` against the code (2.2 plan §2.1, CP213; 2.1 CP136 [PO1, PO15], E4):
 * (a) every event name written by code (`event("…"` / `detailed("…"`) is in part 1;
 * (b) every part-1 phone/TV event is written somewhere in `:core` or `:app` `src/main`, unless it is in [PENDING]
 *     (events of later phases; each phase removes what it now emits, empty by Ph34) or [NOT_VIA_EVENT]; rows of
 *     layout `pc` are PC event rows (`ferry.py`), never written by Kotlin, and are skipped;
 * (c) all three parts parse.
 */
class EventCatalogueTest {
    private val doc = File(RepoFiles.root, "docs/v2.2-log-events.md").readText()

    private fun table(part: String): List<List<String>> {
        val body = doc.substringAfter("<!-- $part:start -->").substringBefore("<!-- $part:end -->")
        return body.lines().map { it.trim() }.filter { it.startsWith("|") }.drop(2) // header + separator
            .map { row -> row.trim('|').split(Regex("""(?<!\\)\|""")).map { it.trim() } }
    }

    private val catalogue: Set<String> by lazy { table("events").map { it[0] }.toSet() }

    /** Events Kotlin may write: every row except layout `pc` (Ph21a carry-note). */
    private val kotlinCatalogue: Set<String> by lazy { table("events").filter { it[1] != "pc" }.map { it[0] }.toSet() }

    private val used: Map<String, String> by lazy {
        val call = Regex("""\b(?:event|detailed)\(\s*"([^"]+)"""")
        val out = LinkedHashMap<String, String>()
        val files = RepoFiles.kotlinFiles("android/core/src/main/kotlin") + RepoFiles.kotlinFiles("android/app/src/main/java")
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
        assertTrue("events used in code but not in docs/v2.2-log-events.md part 1 (non-pc rows): $missing", missing.isEmpty())
    }

    @Test fun everyCataloguedEventIsEmittedOrPending() {
        val silent = kotlinCatalogue - used.keys - PENDING - NOT_VIA_EVENT
        assertTrue("catalogued events nobody writes (emit them or add to PENDING with their phase): $silent", silent.isEmpty())
    }

    @Test fun pendingHoldsOnlyUnwrittenCataloguedEvents() {
        assertTrue("PENDING has unknown events: ${PENDING - kotlinCatalogue}", kotlinCatalogue.containsAll(PENDING))
        val done = PENDING.intersect(used.keys)
        assertTrue("now emitted, remove from PENDING: $done", done.isEmpty())
    }

    companion object {
        /**
         * Catalogued 2.2 events of later phases (2.2 plan §3, CP213); emptied phase by phase, empty by Ph34.
         * (2.1's set was empty since Ph18.) Ph21b emits `refused` and `net.ifaces`.
         * Ph21c emits `verify` (UploadEngine).
         */
        val PENDING = setOf(
            "update.apk", // Ph21c (ApkCheck step)
            "tab", "not_found", // Ph23
            "select.mode", "preview", // Ph24a
            "fs.list", "fs.open", "fs.search", "fs.save", "fs.mkdir", "dest", // Ph27a/b
            "card.ok", // Ph28a
            "slider", "speed", "loop", "frame", // Ph29a/b
            "front", "standby", "remote_needed", // Ph29c
            "book", // Ph30
            "setup.server", // Ph32
        )

        /** Written outside `EventLog.event` (LogReader's `gap`, M8). */
        val NOT_VIA_EVENT = setOf("gap")
    }
}
