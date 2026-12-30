package fr.kdns.weiyun.dormmonitor

/** Elapsed time only. Changing the device clock must not postpone a refresh. */
internal class RefreshSchedule(private val changed: () -> Unit = {}) {
    enum class Trigger { ENTER, TIMER, ONLINE }

    private var completedAt: Long? = null
    private var failures = 0
    private var interval = NORMAL_MS

    fun reset(lastSuccess: Long? = null, starting: Boolean = false) {
        completedAt = lastSuccess
        failures = 0
        interval = if (starting) STARTING_MS else NORMAL_MS
        changed()
    }

    fun success(now: Long, starting: Boolean) = reset(now, starting)

    fun failure(now: Long) {
        completedAt = now
        interval = (INITIAL_RETRY_MS shl failures).coerceAtMost(MAX_RETRY_MS)
        failures = (failures + 1).coerceAtMost(5)
        changed()
    }

    fun delayMs(now: Long, trigger: Trigger): Long {
        val age = now - (completedAt ?: return 0)
        if (age < 0 || trigger == Trigger.ONLINE && failures > 0) return 0
        val wait = if (trigger == Trigger.TIMER) interval else minOf(interval, REENTRY_MS)
        return (wait - age).coerceAtLeast(0)
    }

    private companion object {
        const val NORMAL_MS = 60_000L
        const val REENTRY_MS = 15_000L
        const val STARTING_MS = 15_000L
        const val INITIAL_RETRY_MS = 15_000L
        const val MAX_RETRY_MS = 300_000L
    }
}
