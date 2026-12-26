package app.ferry.core.fs

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/** 2.3 Ph44: requests written by hand, so that a test can send what no client would. */
object FsHttp {
    class Reply(val code: Int, val headers: Map<String, String>, val body: ByteArray) {
        val text get() = String(body, Charsets.UTF_8)
        override fun toString() = "$code $text"
    }

    /** null = closed without an answer. [raw] is sent as it is; then our half is closed when [end] is set. */
    fun raw(port: Int, raw: ByteArray, end: Boolean = false): Reply? = Socket().use { s ->
        val t0 = System.nanoTime()
        try { s.connect(InetSocketAddress("127.0.0.1", port), 5_000) } catch (e: IOException) {
            println("FERRY_NOTE DIAG connect to $port failed after ${(System.nanoTime() - t0) / 1_000_000} ms: $e")
            app.ferry.core.Diag.dump("connect"); throw e
        }
        s.soTimeout = 20_000
        try {
            s.getOutputStream().apply { write(raw); flush() }
            if (end) s.shutdownOutput()
        } catch (e: IOException) {
            // refused early: the answer is there already
        }
        val all = ByteArrayOutputStream()
        val b = ByteArray(16 * 1024)
        while (true) {
            val n = try { s.getInputStream().read(b) } catch (e: java.net.SocketTimeoutException) { throw e } catch (e: IOException) { -1 }
            if (n < 0) break
            all.write(b, 0, n)
        }
        parse(all.toByteArray())
    }

    private fun parse(all: ByteArray): Reply? {
        if (all.isEmpty()) return null
        val t = String(all, Charsets.ISO_8859_1)
        val end = t.indexOf("\r\n\r\n")
        check(end > 0) { "no head: ${t.take(100)}" }
        val lines = t.substring(0, end).split("\r\n")
        return Reply(lines[0].split(' ')[1].toInt(), lines.drop(1).associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() },
            all.copyOfRange(end + 4, all.size))
    }

    fun request(method: String, target: String, headers: List<Pair<String, String>> = emptyList(), body: ByteArray = ByteArray(0)): ByteArray =
        ("$method $target HTTP/1.1\r\n" + (if (headers.none { it.first == "Host" }) "Host: 127.0.0.1\r\n" else "") +
            headers.joinToString("") { "${it.first}: ${it.second}\r\n" } + "\r\n").toByteArray(Charsets.UTF_8) + body

    fun get(port: Int, target: String, vararg headers: Pair<String, String>): Reply =
        raw(port, request("GET", target, headers.toList())) ?: error("no answer to $target")
}
