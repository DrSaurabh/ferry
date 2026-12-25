package app.ferry.core.net

/** Error model of `:core` (plan §3.4). The UI never shows these messages; `:app` maps each case to a string. */
sealed class FerryException(message: String, cause: Throwable? = null) : java.io.IOException(message, cause) {
    /** connect refused / no route / no network. */
    class Unreachable(cause: Throwable) : FerryException("PC not reachable", cause)
    class ConnectionLost(val bodyFullySent: Boolean, val bytesSent: Long, cause: Throwable) :
        FerryException("connection lost", cause)
    /** phase = connect | write | response. */
    class Timeout(val phase: String, cause: Throwable) : FerryException("timed out ($phase)", cause)
    class Http(val code: Int, val serverMessage: String?) : FerryException("HTTP $code") {
        /** A 2.1 TV's 409 `{"result":"ignored","why":…}` reason (CastClient), else null. */
        var why: String? = null
    }
    /** 2.2 (S2): `422 {"reason":"hash_mismatch"}` — the PC got other bytes than the phone sent; nothing was kept. */
    class HashMismatch : FerryException("hash mismatch")
    /** 2.2 (M232): `403 {"reason":"not_home_network"}` — the PC answered but refuses this phone's network (guest Wi-Fi). */
    class NotHome : FerryException("the PC refuses this network (not the home network)")
    /**
     * 2.2 (X3, design §8.3): `409 {"reason":"bad_destination"}` — the chosen PC folder is gone or refused; nothing was
     * written. The phone asks again (no silent redirect).
     */
    class BadDestination(val serverMessage: String?) : FerryException("destination refused")
    /**
     * 2.2 (M206/M244(3)): `409 {"reason":"bad_name"}` on an upload — a program/script outside the Ferry inbox/outbox
     * (or desktop.ini/autorun.inf). [text] = the PC's sentence; the row offers "Send to Ferry inbox instead".
     */
    class ProgramRefused(val text: String?) : FerryException("refused here: program or script")
    /** 507 */
    class DiskFull : FerryException("PC disk is full")
    /** 2.3: `503 busy`: try the same again after a few seconds; not a failure. */
    class Busy : FerryException("busy")
    /** 2.3: `503 closed`: Ferry was closed on the other device; counts as "it went away". */
    class Closed : FerryException("Ferry is closed there")
    /** 2.3 (rule 0): `409 wrong_device`, or `/info` came from another device than the one asked for; counts as "not there". */
    class WrongDevice : FerryException("another device answered")
    /** 2.3: `403 no_access` for an upload: that phone doesn't let Ferry save files. */
    class NoAccess : FerryException("no access to save there")
    /** 2.3 (design §6): why the PC doesn't follow a shortcut; [drive] ("E") only for `no_drive`. */
    class Shortcut(val reason: String, val drive: String?) : FerryException("shortcut: $reason")
    class BadReply(detail: String) : FerryException("unexpected reply: $detail")
    /** [B15] */
    class OldPc(val protocol: Int) : FerryException("older Ferry on the PC")
    class SourceChanged : FerryException("file changed while sending")
    class SourceUnreadable(cause: Throwable?) : FerryException("can't read the file", cause)
    /** [PB5] */
    class OriginalUnreadable(cause: Throwable?) : FerryException("can't read the original (location)", cause)
    class NotEnoughSpace(val needed: Long, val free: Long) : FerryException("not enough space on the phone")
    /** 2.1: a 2.0 PC answers 404 to `POST /api/v1/logs` → stop shipping for this process (M8). */
    class LogsUnsupported : FerryException("the PC does not take logs (older Ferry)")
    /** Writing a download on the phone failed (Ph7, B58): not a network drop, so it is not retried. */
    class SaveFailed(cause: Throwable) : FerryException("can't save on the phone", cause)
}
