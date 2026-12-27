package me.capcom.smsgateway.modules.receiver

/**
 * Moves the position in an inbox only past rows that are done.
 *
 * A row that fails is tried again later, and the rows after it wait. After [MAX_ATTEMPTS] it is
 * skipped, because one broken row must not stop every later message.
 *
 * Not thread-safe: an observer only uses it on its own thread.
 */
internal class RowCursor(
    private val move: (Long) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var failedId = NONE
    private var attempts = 0
    private var retryAt = 0L

    /** Provider changes come in bursts and must not use up the attempts of a failed row. */
    val isWaiting: Boolean
        get() = failedId != NONE && clock() < retryAt

    fun done(id: Long) {
        failedId = NONE
        attempts = 0
        move(id)
    }

    /** @return when to try the row again, in milliseconds from now, or null when it was skipped */
    fun failed(id: Long): Long? {
        attempts = if (id == failedId) attempts + 1 else 1
        failedId = id
        if (attempts >= MAX_ATTEMPTS) {
            done(id)
            return null
        }

        val delay = FIRST_RETRY_MS shl (2 * (attempts - 1))
        retryAt = clock() + delay
        return delay
    }

    companion object {
        const val MAX_ATTEMPTS = 5
        private const val FIRST_RETRY_MS = 2_000L
        private const val NONE = -1L
    }
}
