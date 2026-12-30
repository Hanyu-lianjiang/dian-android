package fr.kdns.weiyun.dormmonitor

import fr.kdns.weiyun.dormmonitor.RefreshSchedule.Trigger.*
import org.junit.Assert.assertEquals
import org.junit.Test

class RefreshScheduleTest {
    private val plan = RefreshSchedule()

    @Test fun firstEntryAndStaleResumeFetchWithoutWaitingForTheNextTick() {
        assertEquals(0L, plan.delayMs(90_000L, ENTER))
        plan.success(90_000L, starting = false)
        assertEquals(0L, plan.delayMs(110_000L, ENTER))
        assertEquals(40_000L, plan.delayMs(110_000L, TIMER))
        assertEquals(0L, plan.delayMs(150_000L, TIMER))
    }

    @Test fun rapidReentryAndValidatedNetworkDoNotDuplicateFreshLoads() {
        plan.reset(100L)
        assertEquals(14_000L, plan.delayMs(1_100L, ENTER))
        assertEquals(14_000L, plan.delayMs(1_100L, ONLINE))
        assertEquals(59_000L, plan.delayMs(1_100L, TIMER))
    }

    @Test fun firstReadingIsRecheckedSoonerThanAnEstablishedRoom() {
        plan.success(1_000L, starting = true)
        assertEquals(15_000L, plan.delayMs(1_000L, TIMER))
        plan.success(16_000L, starting = false)
        assertEquals(60_000L, plan.delayMs(16_000L, TIMER))
    }

    @Test fun offlineBackoffIsBoundedAndConnectivityAndSuccessResetTheWait() {
        for (seconds in listOf(15, 30, 60, 120, 240, 300, 300, 300)) {
            plan.failure(1_000L)
            assertEquals(seconds * 1_000L, plan.delayMs(1_000L, TIMER))
            assertEquals(0L, plan.delayMs(1_000L, ONLINE))
        }
        plan.success(5_000L, starting = false)
        plan.failure(6_000L)
        assertEquals(15_000L, plan.delayMs(6_000L, TIMER))
    }

    @Test fun completingAManualReadWakesTheTimerAndCachedStartingRoomsStayFast() {
        var signals = 0
        val schedule = RefreshSchedule { signals++ }
        schedule.reset(5_000L, starting = true)
        assertEquals(15_000L, schedule.delayMs(5_000L, TIMER))
        schedule.success(6_000L, false)
        assertEquals(60_000L, schedule.delayMs(6_000L, TIMER))
        schedule.failure(7_000L)
        assertEquals(15_000L, schedule.delayMs(7_000L, TIMER))
        assertEquals(3, signals)
    }

    @Test fun resetAndClockDiscontinuitiesNeverHideStaleData() {
        plan.success(10_000L, starting = false)
        assertEquals(0L, plan.delayMs(0L, TIMER))
        plan.reset()
        assertEquals(0L, plan.delayMs(10_000L, ENTER))
    }
}
