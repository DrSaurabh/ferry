package app.ferry.core.discovery

/**
 * Ph32 (M3, design §6.6): which PC / TV a chip uses when several are found. One found → that one; the remembered
 * default (global, not per network — rule 12) while it is found → that one; otherwise none: the chip opens the
 * chooser sheet and the choice becomes the new default ([choose]). [key] = the device's stable key (the PC/TV
 * name as shown, M3 "device names everywhere"). Pure; used by the TV chooser (`CastViewModel`) and the PC/TV chips.
 */
object ChooserDefault {
    fun <T> pick(found: List<T>, remembered: String?, key: (T) -> String): T? {
        if (found.size == 1) return found[0]
        if (remembered == null) return null
        return found.firstOrNull { key(it) == remembered }
    }

    /** 2.3 (design §1.1): equal names are allowed; only then the end of the address tells the rows apart. */
    fun <T> labels(found: List<T>, name: (T) -> String, host: (T) -> String): List<String> = found.map { t ->
        if (found.count { name(it) == name(t) } < 2) name(t) else "${name(t)} · .${host(t).substringAfterLast('.')}"
    }

    /** The chip shows "▾" and opens the chooser on tap only when there is something to choose. */
    fun <T> showsChooser(found: List<T>): Boolean = found.size > 1

    /** The value to remember after the person picked [chosen]. */
    fun <T> choose(chosen: T, key: (T) -> String): String = key(chosen)
}
