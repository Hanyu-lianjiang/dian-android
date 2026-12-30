package fr.kdns.weiyun.dormmonitor

/** Session-only chart data. It is never written to device storage. */
class HistoryMemoryCache(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val ttlMs: Long = 60_000L,
    private val capacity: Int = 64
) {
    private data class Entry(val points: List<TrendPoint>, var fetchedAt: Long?)
    private val entries = LinkedHashMap<Pair<String, TrendRange>, Entry>(16, .75f, true)
    fun get(dormId: String, range: TrendRange): List<TrendPoint>? = entries[dormId to range]?.points
    internal fun fetchedAt(dormId: String, range: TrendRange): Long? = entries[dormId to range]?.fetchedAt
    fun isFresh(dormId: String, range: TrendRange): Boolean = fetchedAt(dormId, range)?.let { clock() - it in 0L until ttlMs } ?: false
    fun put(dormId: String, range: TrendRange, points: List<TrendPoint>) {
        entries[dormId to range] = Entry(points, clock())
        while (entries.size > capacity) entries.remove(entries.keys.first())
    }
    /** Retain the graph while fetching a new range after the meter changed. */
    internal fun invalidate(dormId: String) {
        entries.forEach { (key, entry) -> if (key.first == dormId) entry.fetchedAt = null }
    }
    fun remove(dormId: String) { entries.keys.removeAll { it.first == dormId } }
    fun clear() = entries.clear()
}
