package app.ferry.core.files

import app.ferry.core.util.Hex
import java.io.InputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 2.3 (design §3.2): the names a file gets when its own is taken. Nothing is ever replaced. */
object FreeNames {
    /** 0 = the name itself, then "name (1).ext", "name (2).ext" … */
    fun numbered(name: String, n: Int): String = if (n == 0) name else with(name, " ($n)")

    /** "name 2026-12-25 14.32.07.ext", from the second try on with a number: for where numbers alone run out. */
    fun dated(name: String, nowMs: Long, n: Int): String =
        with(name, " " + SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date(nowMs)) + if (n > 0) " ($n)" else "")

    /** Could [other] have been made from [name] by one of these rules? Only then their content is compared. */
    fun madeFrom(name: String, other: String): Boolean {
        val (stem, ending) = split(name)
        if (other == name) return true
        if (!other.startsWith(stem) || !other.endsWith(ending) || other.length <= name.length) return false
        return MADE.matches(other.substring(stem.length, other.length - ending.length))
    }

    fun sha256(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) return Hex.encode(md.digest())
            md.update(buf, 0, n)
        }
    }

    private val MADE = Regex("""( \d{4}-\d{2}-\d{2} \d{2}\.\d{2}\.\d{2})?( \(\d+\))?""")

    private fun with(name: String, more: String): String = split(name).let { (stem, ending) -> stem + more + ending }

    private fun split(name: String): Pair<String, String> {
        val dot = name.lastIndexOf('.')
        return if (dot <= 0) name to "" else name.substring(0, dot) to name.substring(dot)
    }
}
