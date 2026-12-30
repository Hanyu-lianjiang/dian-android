package fr.kdns.weiyun.dormmonitor

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/**
 * Called on a single dispatcher (the main thread on Android). A receiver and
 * a JobService may own the same request but have different lifetime limits.
 * Cancelling either stops the work only when there are no other owners.
 */
internal class RefreshDispatcher<T>(private val scope: CoroutineScope) {
    private class Flight<T>(val task: Deferred<T>, var owners: Int = 0)
    private var current: Flight<T>? = null
    val active: Boolean get() = current?.task?.isActive == true

    suspend fun await(request: suspend () -> T): T {
        val flight = current?.takeIf { !it.task.isCompleted }
            ?: Flight(scope.async(start = CoroutineStart.LAZY) { request() }).also { current = it }
        flight.owners++
        try {
            return flight.task.await()
        } finally {
            if (--flight.owners == 0) {
                if (current === flight) current = null
                flight.task.cancel()
            }
        }
    }

    fun cancel() {
        val previous = current
        current = null
        previous?.task?.cancel()
    }
}
