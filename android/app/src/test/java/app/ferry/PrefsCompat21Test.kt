package app.ferry

import app.ferry.player.ResumeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * CP226(3) [PO203/PS216]: no 2.1 `Prefs`/`ResumeStore` key is renamed or removed in 2.2, and every new key has a
 * default — so a phone updated from 2.1.185 keeps its setup. The 2.1 side is a **frozen fixture** copied from
 * `snapshot/v2.1-final` (file name, key, getter type, default), never read from the working tree.
 * The 2.2 side is read from the sources (JVM tests can't open SharedPreferences).
 */
class PrefsCompat21Test {
    private class Key21(val const: String, val key: String, val getter: String, val default: String)

    /** `snapshot/v2.1-final` `data/Prefs.kt` (prefs file "ferry"). Host keys are read through `host(key)`. */
    private val prefs21 = listOf(
        Key21("K_LAST", "last_pc", "host", ""),
        Key21("K_MANUAL", "manual_pc", "host", ""),
        Key21("K_CHOSEN", "chosen_pc_name", "getString", "null"),
        Key21("K_LAST_TV", "last_tv", "host", ""),
        Key21("K_LAST_TV_NAME", "last_tv_name", "getString", "null"),
        Key21("K_SLIDESHOW", "slideshow_seconds", "getInt", "5"),
        Key21("K_WELCOME", "welcome_done", "getBoolean", "false"),
        Key21("K_SETUP_STEP", "first_setup_step", "getString", "null"),
        Key21("K_INTERRUPTED", "interrupted_count", "getInt", "0"),
        Key21("K_NOTIF", "notifications_asked", "getBoolean", "false"),
        Key21("K_MEDIA_DENIED", "media_denied", "getBoolean", "false"),
        Key21("K_LOG_DETAILED", "log_detailed", "getBoolean", "true"),
        Key21("K_INSTALL_ID", "install_id", "getString", "null"),
        Key21("K_DEVICE_NAME", "device_name_override", "getString", "null"),
        Key21("K_WAITING_SINCE", "waiting_since", "getLong", "0L"),
        Key21("K_CHECKS_STOPPED", "checks_stopped", "getBoolean", "false"),
    )

    /** 2.1 prefs files: `ferry` (Prefs) and `resume` (ResumeStore, values `pos;dur;savedAt`). */
    private val files21 = mapOf("data/Prefs.kt" to "ferry", "data/ResumeStore.kt" to "resume")

    private fun src(rel: String) = File(RepoFiles.root, "android/app/src/main/java/app/ferry/$rel").readText()

    @Test fun prefsFilesKeepTheirNames() {
        for ((file, name) in files21) {
            assertTrue("$file must still open SharedPreferences \"$name\"", src(file).contains("getSharedPreferences(\"$name\""))
        }
    }

    @Test fun every21KeyIsStillReadTheSameWay() {
        val prefs = src("data/Prefs.kt")
        for (k in prefs21) {
            assertTrue("${k.const} = \"${k.key}\" renamed or removed", prefs.contains("const val ${k.const} = \"${k.key}\""))
            if (k.getter == "host") {
                assertTrue("${k.const} must still be read with host(...)", prefs.contains("host(${k.const})"))
            } else {
                assertTrue(
                    "${k.const} must still be read as sp.${k.getter}(${k.const}, ${k.default})",
                    prefs.contains("sp.${k.getter}(${k.const}, ${k.default})"),
                )
            }
        }
    }

    @Test fun newKeysHaveDefaults() {
        val prefs = src("data/Prefs.kt")
        val known = prefs21.map { it.const }.toSet()
        val consts = Regex("""const val (K_[A-Z0-9_]+) = "[^"]+"""").findAll(prefs).map { it.groupValues[1] }.toList()
        for (c in consts - known) {
            val read = Regex("""sp\.get(String|Int|Long|Boolean|Float|StringSet)\(\s*$c\s*,\s*[^)]+\)""").containsMatchIn(prefs) ||
                prefs.contains("host($c)")
            assertTrue("new 2.2 key $c must be read with a default (sp.getX($c, default))", read)
        }
        // a getter call without a default would not compile on SharedPreferences; this guards the key list itself
        val keys = Regex("""const val K_[A-Z0-9_]+ = "([^"]+)"""").findAll(prefs).map { it.groupValues[1] }.toList()
        assertEquals("duplicate key names: $keys", keys.size, keys.toSet().size)
    }

    @Test fun a21ResumeValueStillDecodes() {
        val e = ResumeRule.decode("754000;3600000;1764950400000") // as 2.1.185 wrote it
        assertEquals(754000L, e?.posMs)
        assertEquals(3600000L, e?.durMs)
        assertEquals("754000;3600000;1764950400000", ResumeRule.encode(e!!))
    }
}
