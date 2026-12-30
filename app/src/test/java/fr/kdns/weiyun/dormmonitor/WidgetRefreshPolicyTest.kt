package fr.kdns.weiyun.dormmonitor

import org.junit.Assert.*
import org.junit.Test

class WidgetRefreshPolicyTest {
    @Test fun savingOneWidgetCannotDelayAnEarlierAlarmForAnotherRoom() {
        assertEquals(8_000L, WidgetRefreshPolicy.afterConfiguration(500, 8_000, false))
        assertEquals(280_000L, WidgetRefreshPolicy.afterConfiguration(20_000, 0, false))
        assertEquals(1_000L, WidgetRefreshPolicy.afterConfiguration(400_000, -30_000, false))
    }

    @Test fun initialSchoolQueryGetsAFasterFollowUp() {
        assertEquals(58_000L, WidgetRefreshPolicy.afterConfiguration(2_000, 240_000, true))
    }

    @Test fun periodicSafetyNetSkipsOnlyRecentSuccessfulUpdates() {
        assertTrue(WidgetRefreshPolicy.skipJob(30_000, false))
        assertFalse(WidgetRefreshPolicy.skipJob(30_000, true))
        assertFalse(WidgetRefreshPolicy.skipJob(60_000, false))
        assertFalse(WidgetRefreshPolicy.skipJob(-1, false))
    }

    @Test fun prolongedOutagesNeverDisableTheNextWakeup() {
        assertEquals(listOf(60_000L, 120_000L, 240_000L, 300_000L, 300_000L),
            listOf(0, 1, 2, 3, Int.MAX_VALUE).map(WidgetRefreshPolicy::retryDelay))
    }
}
