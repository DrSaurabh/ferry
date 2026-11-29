package app.ferry.queue

/**
 * The hand-over of a waiting send to the background check (M5 10-min wait, M14 `onTimeout`), extracted from
 * `TransferService` so it is JVM-tested (`TransferServiceTimeoutTest`): stop the engine as `HandedOver`, save the
 * queue, enqueue the periodic check. The engine ends in `Phase.Queued`; the service then stops.
 */
class HandOver(
    private val stopEngine: () -> Unit,
    private val saveQueue: () -> Boolean,
    private val schedule: () -> Unit,
    private val log: (String) -> Unit = {},
) {
    /** True when the queue was saved and the check enqueued. */
    fun run(why: String): Boolean {
        log("hand-over: $why")
        stopEngine()
        val saved = saveQueue()
        if (saved) schedule() else log("hand-over: nothing saved")
        return saved
    }
}
