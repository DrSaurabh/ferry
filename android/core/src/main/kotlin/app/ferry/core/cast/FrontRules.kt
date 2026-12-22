package app.ferry.core.cast

/**
 * Bring Ferry to the front (R25; design §5.4, M201, M242, M243; plan Ph29c). Pure rules shared by the TV (standby
 * listener, `front` answer) and the phone (which message to show). `BootRuleTest`, `FrontMessagesTest`.
 */
object FrontRules {
    /** `front` results (logged `front result=`); `no_answer` is the phone's own (the TV did not answer). */
    const val OK = "ok"
    const val BLOCKED = "blocked"
    const val NO_ANSWER = "no_answer"

    /** Design §5.4: the TV checks this long after `startActivity` whether Ferry is in front (debug `FRONT_CHECK_MS`). */
    const val CHECK_MS = 1_500L

    /** M201: the phone waits this long after `front=ok` for `state.foreground:true` before a cast / `open`. */
    const val FOREGROUND_WAIT_MS = 5_000L

    /**
     * M201/M243: the standby listener runs on a real TV (not a debug layout override) while the switch "Let my
     * phone open Ferry on this TV" is on.
     */
    fun standby(realTv: Boolean, switchOn: Boolean): Boolean = realTv && switchOn

    /** M243: `BOOT_COMPLETED` starts the listener only on a TV where Ferry was opened once and the switch is on. */
    fun startOnBoot(realTv: Boolean, openedOnce: Boolean, switchOn: Boolean): Boolean =
        standby(realTv, switchOn) && openedOnce

    /** The TV's answer to `front`: Ferry resumed within the check time → ok, else blocked. */
    fun result(resumed: Boolean): String = if (resumed) OK else BLOCKED
}

/** What the phone shows about bringing Ferry to the front (design §5.4, M242). */
enum class FrontNote {
    /** Nothing (Ferry is in front, or came to the front). */
    None,
    /** Ferry isn't in front: banner with the "Open Ferry on the TV" button. */
    Banner,
    /** First `blocked` from this TV: the remote steps, shown once per TV (remembered). */
    BlockedOnce,
    /** This TV blocked before: banner "Ferry isn't open on the TV — open it with the remote", no button. */
    BlockedBanner,
    /** The TV did not answer (standby off or killed): "Open Ferry on the TV once — then the phone can control it". */
    NoAnswer,
}

/** Pure phone rules for the "Open Ferry on the TV" banner (design §5.2.1, §5.4). */
object FrontMessages {
    /**
     * The banner while the TV reports [foreground] (null = an older TV without the field: never a banner).
     * [blockedBefore] = this TV answered `blocked` once (remembered per TV).
     */
    fun banner(foreground: Boolean?, blockedBefore: Boolean): FrontNote = when {
        foreground != false -> FrontNote.None
        blockedBefore -> FrontNote.BlockedBanner
        else -> FrontNote.Banner
    }

    /** After a `front` attempt with [result]: what to show. [blockedBefore] as in [banner]. */
    fun after(result: String, blockedBefore: Boolean): FrontNote = when (result) {
        FrontRules.OK -> FrontNote.None
        FrontRules.BLOCKED -> if (blockedBefore) FrontNote.BlockedBanner else FrontNote.BlockedOnce
        else -> FrontNote.NoAnswer
    }

    /**
     * Whether the phone sends `front` by itself (design §5.4): never to a TV that blocked before, except once per app
     * start ([triedThisStart] = already tried), in case a TV update changed things. A tap on the banner button always
     * sends it (the button is only shown when the TV did not block before).
     */
    fun autoTry(blockedBefore: Boolean, triedThisStart: Boolean): Boolean = blockedBefore && !triedThisStart
}
