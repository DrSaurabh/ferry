package app.ferry.core

/**
 * 2.3 (plan §2.7): the numbers that more than one part of Ferry must agree on. `tools/tests/test_shared_numbers.py`
 * compares every name that a module of `pc/` has, too; a new shared number therefore gets the same name and unit there.
 */
object Limits23 {
    /** The phone's own server; the TV always uses the first. */
    const val PHONE_PORT = 8766
    const val PHONE_PORT_LAST = 8775

    const val UPLOADS_PER_ADDRESS = 2
    const val UPLOADS_TOTAL = 4
    const val UPLOAD_STALL_MS = 60_000
    /** 64 hex of the SHA-256 after the bytes of an upload. */
    const val TRAILER_LEN = 64

    /** The phone's server after Ferry has left the screen: so long it still answers, then so long after the last request. */
    const val CLOSING_MS = 10_000L
    const val CLOSING_LAST_MS = 60_000L
    /** So long after another device's last request the phone's screen stays on (H242). */
    const val SCREEN_ON_MS = 120_000L
    /** From this size on a file that goes out runs in the service. */
    const val SERVICE_FROM_BYTES = 1_048_576L

    /** A chosen phone or TV is forgotten when Ferry was away for longer (H223). */
    const val CHOSEN_AWAY_MS = 30 * 60_000L
    /** A send to a phone or TV that is silent for so long goes to the end of the line, if there is one. */
    const val PARK_AFTER_MS = 60_000L
    const val DISCOVER_EVERY_MS = 10_000L

    /** Hashes a phone or TV remembers; the PC keeps more. */
    const val HASH_MEMORY_DEVICE = 200

    const val LIST_LIMIT = 500
    const val MAX_PARTS = 64
    const val MAX_PART_UNITS = 255
    const val MAX_PATH_CHARS = 1024
    const val MAX_NAME_BYTES = 200

    const val TRASH_GROUP = 1000
    const val TEXT_PART_BYTES = 32 * 1024
}
