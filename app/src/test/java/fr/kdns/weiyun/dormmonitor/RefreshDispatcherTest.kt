package fr.kdns.weiyun.dormmonitor

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class RefreshDispatcherTest {
    @Test fun widgetTapAndJobShareOneRequestAndOnePublication() = runBlocking {
        val dispatcher = RefreshDispatcher<Int>(this)
        val gate = CompletableDeferred<Int>()
        var calls = 0
        val results = List(5) {
            async(start = CoroutineStart.UNDISPATCHED) {
                dispatcher.await { calls++; gate.await() }
            }
        }
        gate.complete(27)
        assertEquals(List(5) { 27 }, results.map { it.await() })
        assertEquals(1, calls)
        assertEquals(28, dispatcher.await { 28 })
    }

    @Test fun receiverExpiryDoesNotCancelTheRemainingJobOwner() = runBlocking {
        val dispatcher = RefreshDispatcher<Int>(this)
        val gate = CompletableDeferred<Int>()
        val receiver = async(start = CoroutineStart.UNDISPATCHED) { dispatcher.await { gate.await() } }
        val job = async(start = CoroutineStart.UNDISPATCHED) { dispatcher.await { error("duplicate request") } }
        receiver.cancelAndJoin()
        gate.complete(7)
        assertEquals(7, job.await())
    }

    @Test fun lastOwnerCancelsStalledWorkAndNextWakeupCanStart() = runBlocking {
        val dispatcher = RefreshDispatcher<Int>(this)
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val owner = async {
            dispatcher.await {
                started.complete(Unit)
                try { awaitCancellation() } finally { stopped.complete(Unit) }
            }
        }
        withTimeout(2_000) {
            started.await()
            owner.cancelAndJoin()
            stopped.await()
        }
        assertEquals(12, dispatcher.await { 12 })
    }

    @Test fun logoutSupersedesInFlightWorkAndNewAccountDoesNotJoinIt() = runBlocking {
        val dispatcher = RefreshDispatcher<Int>(this)
        val old = async(start = CoroutineStart.UNDISPATCHED) { dispatcher.await { awaitCancellation() } }
        dispatcher.cancel()
        val next = async(start = CoroutineStart.UNDISPATCHED) { dispatcher.await { 5 } }
        old.join()
        assertTrue(old.isCancelled)
        assertEquals(5, next.await())
    }
}
