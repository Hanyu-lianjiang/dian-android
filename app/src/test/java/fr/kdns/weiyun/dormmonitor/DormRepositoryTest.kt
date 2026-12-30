package fr.kdns.weiyun.dormmonitor

import org.junit.Assert.*
import org.junit.Test

class DormRepositoryTest {
    @Test fun overviewWidgetAndDetailReadsCanBypassCachedResponses() {
        val path = "/api/dorms?minutes=5&points=12"
        assertEquals("$path&_ts=20", requestPath(path, "GET", 20L))
        assertNotEquals(requestPath(path, "GET", 20L), requestPath(path, "GET", 21L))
        assertEquals("/api/dorms/A%2FB?_ts=1", requestPath("/api/dorms/A%2FB", "GET", 1L))
        assertEquals("/api/dorms?_ts=2", requestPath("/api/dorms", "GET", 2L))
    }

    @Test fun otherEndpointsAndWritesRetainTheirContract() {
        for (path in listOf("/api/session", "/api/dorms-old", "/api/preferences", "/api/upstream/options?level=1")) {
            assertEquals(path, requestPath(path, "GET", 1L))
        }
        assertEquals("/api/dorms/A", requestPath("/api/dorms/A", "DELETE", 1L))
    }

    @Test fun onlyAccountErrorsInvalidateTheAppSession() {
        assertTrue(DormApiException(401, "expired").sessionInvalid)
        assertTrue(DormApiException(403, "disabled", "account_disabled").sessionInvalid)
        assertFalse(DormApiException(403, "forbidden", "import_forbidden").sessionInvalid)
        assertFalse(DormApiException(404, "missing", "dorm_not_found").sessionInvalid)
        assertFalse(DormApiException(503, "unavailable").sessionInvalid)
    }
}
