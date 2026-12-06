package app.ferry.core.http

import app.ferry.core.net.Refusal
import java.io.IOException
import java.net.Socket

/**
 * The refusal answer of the phone/TV servers (M232, M246, M202; same texts as the PC's `guard.py`).
 * [write]: send the fixed answer, `shutdownOutput()`, read and discard ≤ 8 KB / 200 ms, close — so the answer
 * arrives even when the client is still sending its request (a plain close with unread bytes sends RST).
 */
object RefusalAnswer {
    const val HOME_ONLY_TEXT = "Ferry answers only on the home Wi-Fi, by its number address. Open it like 192.168.1.23:8765."
    const val DRAIN_BYTES = 8 * 1024
    const val DRAIN_MS = 200

    fun status(r: Refusal): Int = if (r == Refusal.Busy) 503 else 403

    private fun text(r: Refusal): String = when (r) {
        Refusal.NotHome, Refusal.Host, Refusal.Ipv6 -> HOME_ONLY_TEXT
        Refusal.Origin -> "Ferry doesn't answer web pages."
        Refusal.Busy -> "Ferry is busy. Try again in a moment."
    }

    /** The full HTTP answer; [html] = a browser navigation (`Accept` names text/html) or a `host` refusal. */
    fun bytes(r: Refusal, html: Boolean): ByteArray {
        val page = html || r == Refusal.Host
        val body = if (page) {
            """<!doctype html><html lang="en"><head><meta charset="utf-8"><title>Ferry</title></head><body><p>${text(r)}</p></body></html>"""
        } else if (r == Refusal.Busy) {
            """{"result":"error","message":"busy","reason":"busy"}""" // 2.1 phones read "message"
        } else {
            """{"reason":"${r.reason}"}"""
        }
        val b = body.toByteArray(Charsets.UTF_8)
        val code = status(r)
        val head = "HTTP/1.1 $code ${if (code == 503) "Service Unavailable" else "Forbidden"}\r\n" +
            "Content-Type: ${if (page) "text/html" else "application/json"}; charset=utf-8\r\n" +
            "Content-Length: ${b.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        return head.toByteArray(Charsets.ISO_8859_1) + b
    }

    /** True when bytes already sent by the peer hold an `Accept:` line naming text/html (never parsed further). */
    fun wantsHtml(head: ByteArray, len: Int): Boolean =
        String(head, 0, len, Charsets.ISO_8859_1).split('\n').drop(1).any { line ->
            val c = line.indexOf(':')
            c > 0 && line.substring(0, c).trim().equals("accept", ignoreCase = true) &&
                line.substring(c + 1).contains("text/html", ignoreCase = true)
        }

    /**
     * M246 for a socket nobody has read from yet: peek ≤ 8 KB / 200 ms (browser page or JSON), write, half-close,
     * drain ≤ 8 KB / 200 ms, close. [html] given = don't peek (the headers were already read). Never throws.
     */
    fun write(sock: Socket, r: Refusal, html: Boolean? = null) {
        try {
            val page = html ?: run {
                val buf = ByteArray(DRAIN_BYTES)
                wantsHtml(buf, drain(sock, buf))
            }
            val out = sock.getOutputStream()
            out.write(bytes(r, page))
            out.flush()
            try {
                sock.shutdownOutput()
            } catch (e: IOException) {
            }
            drain(sock, ByteArray(DRAIN_BYTES))
        } catch (e: Exception) {
            // client gone
        } finally {
            try {
                sock.close()
            } catch (e: IOException) {
            }
        }
    }

    /** Reads what arrives within [DRAIN_MS] into [buf] (at most its size); returns the byte count. */
    private fun drain(sock: Socket, buf: ByteArray): Int {
        var got = 0
        val deadline = System.nanoTime() + DRAIN_MS * 1_000_000L
        try {
            val input = sock.getInputStream()
            while (got < buf.size) {
                val left = ((deadline - System.nanoTime()) / 1_000_000L).toInt()
                if (left <= 0) break
                sock.soTimeout = left
                val n = input.read(buf, got, buf.size - got)
                if (n < 0) break
                got += n
            }
        } catch (e: Exception) {
            // timeout or reset: done
        }
        return got
    }
}

/**
 * Rate limit for `refused` lines (design §7.1, same rule as the PC's `RefusedLog`): the first per (peer, reason)
 * per hour, then one with `count=` = the refusals in between. [emit] gets the event fields.
 */
class RefusedLog(
    private val emit: (peer: String, server: String, reason: String, count: Int) -> Unit,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val everyMs: Long = 3_600_000,
) {
    private class Seen(val atMs: Long, var count: Int)

    private val seen = HashMap<Pair<String, String>, Seen>()

    /** True when a line was written. */
    fun note(peer: String, server: String, reason: String): Boolean {
        val now = nowMs()
        val key = peer to reason
        val count: Int
        synchronized(seen) {
            val s = seen[key]
            if (s != null && now - s.atMs < everyMs) {
                s.count++
                return false
            }
            count = s?.count ?: 0
            seen[key] = Seen(now, 0)
            if (seen.size > 4096) seen.entries.removeAll { now - it.value.atMs >= everyMs }
        }
        try {
            emit(peer, server, reason, count)
        } catch (e: Exception) {
        }
        return true
    }
}
