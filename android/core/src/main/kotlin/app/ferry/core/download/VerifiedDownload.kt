package app.ferry.core.download

import app.ferry.core.model.OutFile
import app.ferry.core.net.HashWait
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.OutputStream
import java.security.MessageDigest

/** `GET /api/v1/outbox/<id>/hash` (2.2 plan §2.4, M209(2)): the file as it is on the PC now. */
@Serializable
data class HashAnswer(
    val sha256: String,
    val size: Long,
    @SerialName("mtime_ns") val mtimeNs: Long,
)

/** What the hash check says about a downloaded file (design §7.2, M209). */
sealed interface Verdict {
    /** The bytes are the PC's file: keep them. */
    object Ok : Verdict

    /** Other bytes than the PC's file: delete, download once more. */
    object Mismatch : Verdict

    /** The PC's file is no longer the one that was downloaded (size/date differ): "changed on the PC". */
    object Changed : Verdict

    /** No hash answer in time (or none the PC will ever give): not verified = not kept (S2), "Couldn't check". */
    object Timeout : Verdict

    /** The PC has no hash check at all (a 2.1 PC, M223): kept unverified, as in 2.1. */
    object Unverified : Verdict
}

/** Thrown by an `expected` call when the PC answered but will never give this file's hash (gone, B224 `hash`). */
class NoHashAnswer(message: String) : Exception(message)

/**
 * PC → phone integrity (S2, design §7.2, M209): the phone hashes the bytes while writing its `.part` file
 * ([HashingStream]); then it asks the PC for the file's SHA-256 and keeps the file only on a match.
 *
 * Ph21c (B229): the plan's `verify(part: File, …)` takes the digest instead of the file — the hash is taken while
 * the bytes are written (no second read of the part file, which on the phone is a MediaStore entry, not a File).
 */
object VerifiedDownload {
    /** 2.3 (design §2.3): room for one time-out of [HashWait.ms] and one repeat, at least 120 s (2.2, M209(3): max(120 s, size / 50 MB/s)). */
    fun waitLimitMs(size: Long): Long = maxOf(120_000L, 2 * HashWait.ms(size) + 5_000)

    /**
     * Asks [expected] (the PC's hash endpoint) until it answers or [limitMs] is over (a failed ask is tried again
     * after [retryEveryMs]; [NoHashAnswer] ends at once with [Verdict.Timeout]); `null` from [expected] means "this
     * PC has no hash check" → [Verdict.Unverified].
     * The verdict: same hash → Ok; other hash and other size/date than [file] → Changed; otherwise Mismatch.
     */
    suspend fun verify(
        gotSha256: String,
        file: OutFile,
        expected: suspend () -> HashAnswer?,
        limitMs: Long = waitLimitMs(file.size),
        retryEveryMs: Long = 3_000,
        log: (String) -> Unit = {},
    ): Verdict {
        var unsupported = false
        var gaveUp = false
        val answer: HashAnswer? = withTimeoutOrNull(limitMs) {
            var got: HashAnswer? = null
            var asking = true
            while (asking) {
                try {
                    got = expected()
                    unsupported = got == null
                    asking = false
                } catch (e: CancellationException) {
                    throw e
                } catch (e: NoHashAnswer) {
                    log("hash ${file.name}: ${e.message}")
                    gaveUp = true
                    asking = false
                } catch (e: Exception) {
                    log("hash ${file.name}: $e")
                    delay(retryEveryMs)
                }
            }
            got
        }
        if (unsupported) return Verdict.Unverified
        if (answer == null) {
            if (!gaveUp) log("hash ${file.name}: no answer in ${limitMs / 1000} s")
            return Verdict.Timeout
        }
        if (answer.sha256.equals(gotSha256, ignoreCase = true)) return Verdict.Ok
        val changed = answer.size != file.size || (file.mtime != null && answer.mtimeNs / 1_000_000 != file.mtime)
        return if (changed) Verdict.Changed else Verdict.Mismatch
    }
}

/** Hashes (SHA-256) everything written through it; [hex] after the last write. */
class HashingStream(private val out: OutputStream) : OutputStream() {
    private val md = MessageDigest.getInstance("SHA-256")
    override fun write(b: Int) {
        out.write(b)
        md.update(b.toByte())
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        out.write(b, off, len)
        md.update(b, off, len)
    }

    override fun flush() = out.flush()
    override fun close() = out.close()

    /** Lower-case hex of the bytes written so far (call once, after the last write). */
    fun hex(): String = md.digest().joinToString("") { "%02x".format(it) }
}
