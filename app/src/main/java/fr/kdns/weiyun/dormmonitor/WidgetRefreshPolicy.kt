package fr.kdns.weiyun.dormmonitor

internal object WidgetRefreshPolicy {
    const val INTERVAL = 5 * 60_000L
    const val SOON = 60_000L

    // Wait for a network-constrained job too. A prolonged outage should not
    // keep waking a sleeping phone every minute.
    fun retryDelay(previousFailures: Int): Long =
        (SOON shl previousFailures.coerceIn(0, 3)).coerceAtMost(INTERVAL)

    fun afterConfiguration(ageMs: Long, previousAlarmIn: Long, starting: Boolean): Long {
        val interval = if (starting) SOON else INTERVAL
        val remaining = (interval - ageMs.coerceAtLeast(0)).coerceAtLeast(1_000L)
        return minOf(remaining, previousAlarmIn.takeIf { it > 0L } ?: INTERVAL)
    }

    fun skipJob(ageMs: Long, failed: Boolean): Boolean = !failed && ageMs in 0 until SOON
}
