package app.ferry.queue

import app.ferry.core.queue.SendQueue

/** What one run of the periodic check does (design §5.4, M5, M25-C7/C12, PO2); pure (`ResumeDecisionTest`). */
sealed interface ResumeAction {
    /** Nothing now; the next run checks again (no Wi-Fi, PC not found). */
    data class Skip(val why: String) : ResumeAction
    /** PC found and Ferry may start its service from the background (battery exemption). */
    object StartService : ResumeAction
    /** PC found but a background start is not allowed (no exemption, or the start was refused): "<PC> is back — tap to send". */
    object PostTapToSend : ResumeAction
    /** No queue any more [PO2], or waiting for more than 3 days (C12): the periodic work stops; the queue stays. */
    data class StopChecks(val why: String) : ResumeAction
}

object ResumeDecision {
    const val STOP_AFTER_MS = 3L * 24 * 60 * 60 * 1000

    /** Before looking for the PC: is there anything to do at all? null = go on and look. */
    fun beforeLocate(queue: SendQueue?, nowMs: Long, waitingSinceMs: Long, wifi: Boolean): ResumeAction? = when {
        queue == null || queue.sendable.isEmpty() -> ResumeAction.StopChecks("no_queue")
        waitingSinceMs > 0 && nowMs - waitingSinceMs > STOP_AFTER_MS -> ResumeAction.StopChecks("three_days")
        !wifi -> ResumeAction.Skip("no_wifi")
        else -> null
    }

    fun afterLocate(pcFound: Boolean, exempt: Boolean): ResumeAction = when {
        !pcFound -> ResumeAction.Skip("pc_not_found")
        exempt -> ResumeAction.StartService
        else -> ResumeAction.PostTapToSend
    }

    /** C7: the foreground-service start was refused (background rule, Android 15 dataSync budget). */
    fun startRefused(): ResumeAction = ResumeAction.PostTapToSend

    fun decide(queue: SendQueue?, nowMs: Long, waitingSinceMs: Long, wifi: Boolean, pcFound: Boolean, exempt: Boolean): ResumeAction =
        beforeLocate(queue, nowMs, waitingSinceMs, wifi) ?: afterLocate(pcFound, exempt)
}
