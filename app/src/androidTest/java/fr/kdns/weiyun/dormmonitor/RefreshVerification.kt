package fr.kdns.weiyun.dormmonitor

import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.Instant

/** Run on an isolated emulator. No production credentials or meter APIs. */
internal fun Instrumentation.verifyRefresh() {
    val original = SessionStore.get(targetContext)
    var checks = 0
    var failure: Throwable? = null
    var activity: MainActivity? = null
    try {
        val left = JSONObject().put("id", "room-1").put("title", "room-2").put("roomLabel", "101")
        val right = JSONObject().put("id", "room-2").put("title", "A-101").put("roomLabel", "101")
        val rooms = JSONArray().put(left).put(right).put(left).uniqueRowsById()
        check(rooms.size == 2 && rooms.widgetRoom("room-2") === right)
        check(rooms.widgetRoom("101") == null && rooms.widgetRoom("A-101") === right)
        check(runCatching { JSONArray().put(left).put(JSONObject()).uniqueRowsById() }.isFailure)
        check(rooms.widgetRoom("A-101", allowLegacyLabel = false) == null)
        check(listOf(left).widgetRoom("room-2", allowLegacyLabel = false) == null)
        checks += 5
        val oldRevision = SessionStore.revision()
        SessionStore.clear(targetContext)
        SessionStore.saveIfCurrent(targetContext, oldRevision, "", "fixture=obsolete", true)
        check(!SessionStore.hasSession(targetContext))
        checks++
        val screen = startActivitySync(Intent(targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        activity = screen
        var elapsed = 100_000L
        var reading = 52.0
        var updateChecks = 0
        var loginCalls = 0
        var reserved = false
        val loginGate = CompletableDeferred<Unit>()
        var overviewCalls = 0
        var detailCalls = 0
        var lastPath = ""
        var gate: CompletableDeferred<Unit>? = null
        var error: Exception? = null
        var drawn: String? = null
        val api = object : DormApi {
            override suspend fun call(path: String, method: String, body: JSONObject?): JSONObject {
                if (path == "/api/login") {
                    loginCalls++
                    loginGate.await()
                    return JSONObject().put("role", "user").put("username", "refresh_fixture")
                }
                if (path == "/api/logout") return JSONObject()
                lastPath = path
                val list = path.startsWith("/api/dorms?")
                if (list) overviewCalls++ else {
                    check(path.startsWith("/api/dorms/fixture?"))
                    detailCalls++
                }
                gate?.await()
                error?.let { throw it }
                val now = Instant.ofEpochMilli(1_800_000_000_000L + elapsed)
                val history = JSONArray().put(JSONObject().put("ts", now.toEpochMilli()).put("remaining", reading))
                val room = JSONObject().put("id", "fixture").put("title", "T-101").put("status", "ok")
                    .put("remaining", reading).put("fetchedAt", now.toString()).put("history", history)
                return if (list) JSONObject().put("dorms", JSONArray().put(room)) else JSONObject().put("dorm", room)
            }
        }
        lateinit var vm: MonitorModel
        fun await(message: String, condition: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 60_000L
            do {
                var done = false
                runOnMainSync { done = condition() }
                if (done) { checks++; return }
                Thread.sleep(50)
            } while (SystemClock.elapsedRealtime() < deadline)
            error(message)
        }
        runOnMainSync {
            vm = MonitorModel(screen.application, api, UpdateSource { updateChecks++; null }) { elapsed }
            screen.setContent {
                ForegroundRefresh(vm)
                val target = vm.refreshTarget
                SideEffect { drawn = target }
            }
            // A timer or tap can launch another Main.immediate coroutine. It
            // must reserve the operation before that nested launch dispatches.
            CoroutineScope(Dispatchers.Main.immediate).launch {
                vm.auth("refresh_fixture", "unused", false)
                reserved = vm.busy
                vm.auth("refresh_fixture", "unused", false)
                loginGate.complete(Unit)
            }
        }
        await("Nested login was not reserved synchronously") { reserved && loginCalls == 1 }
        await("Initial load duplicated or missing") { drawn == "home" && !vm.busy && overviewCalls == 1 && vm.dorms.size == 1 }
        runOnMainSync {
            vm.settings()
            vm.checkForUpdatesOnResume()
            check(updateChecks == 1)
        }
        await("Settings kept the data timer") { drawn == null }
        runOnMainSync {
            elapsed += 6 * 60 * 60_000L
            vm.checkForUpdatesOnResume()
            check(updateChecks == 2 && overviewCalls == 1)
            checks++
            elapsed += 61_000
            reading = 42.0
            gate = CompletableDeferred()
            vm.openOverview()
        }
        await("Re-entering stale overview did not refresh") { vm.homeRefreshing && overviewCalls == 2 && !vm.busy }
        runOnMainSync {
            vm.refresh(); vm.refresh()
            check(overviewCalls == 2 && vm.dorms.single().getDouble("remaining") == 52.0)
            gate!!.complete(Unit); gate = null
        }
        await("Refreshed reading did not reach chart") {
            !vm.homeRefreshing && vm.overviewPoints["fixture"]?.single()?.remaining == 42.0
        }
        runOnMainSync {
            vm.detail(vm.dorms.single())
            check(detailCalls == 0)
            vm.detail(vm.selected!!, TrendRange.WEEK)
        }
        await("Wrong detail range") { !vm.detailRefreshing && detailCalls == 1 && "minutes=10080" in lastPath }
        runOnMainSync { reading = 31.0; vm.refresh() }
        await("Manual refresh reused a fresh cache or reset the range") {
            !vm.detailRefreshing && detailCalls == 2 && vm.detailRange == TrendRange.WEEK &&
                vm.detailPoints.single().remaining == 31.0 && vm.dorms.single().getDouble("remaining") == 31.0
        }
        runOnMainSync { error = IOException("offline"); vm.refresh() }
        await("Transient failure erased a reading or session") {
            vm.detailError.isNotEmpty() && vm.detailPoints.single().remaining == 31.0 && vm.role == "user"
        }
        runOnMainSync {
            error = null
            vm.openOverview()
        }
        await("Overview did not reconcile the newer detail") {
            !vm.homeRefreshing && vm.overviewPoints["fixture"]?.single()?.remaining == 31.0
        }
        runOnMainSync {
            reading = 29.0
            vm.openDorm("fixture")
        }
        await("Widget opening used the old activity cache") {
            !vm.detailRefreshing && vm.page == "detail" && vm.selected?.getDouble("remaining") == 29.0
        }
        runOnMainSync { error = DormApiException(404, "proxy failure"); vm.refresh() }
        await("Generic HTTP 404 lost a valid room") {
            vm.detailError.isNotEmpty() && vm.dorms.size == 1 && vm.selected != null
        }
        runOnMainSync {
            error = DormApiException(404, "已移除", "dorm_not_found")
            vm.refresh()
        }
        await("Confirmed removal did not clear the room") {
            vm.selected == null && vm.dorms.isEmpty() && vm.page == "home" && vm.overviewPoints.isEmpty()
        }
        runOnMainSync {
            error = null
            gate = CompletableDeferred()
            vm.refresh()
            check(vm.homeRefreshing)
            vm.logout()
            gate!!.complete(Unit); gate = null
        }
        await("Logout retained old results") { !vm.busy && !vm.homeRefreshing && vm.role.isEmpty() && vm.dorms.isEmpty() && drawn == null }
        runOnMainSync { vm.auth("refresh_fixture", "unused", false) }
        await("Second session did not start") { !vm.busy && vm.dorms.size == 1 }
        runOnMainSync { error = DormApiException(401, "登录已失效"); vm.refresh() }
        await("Unauthorized refresh did not clear account") {
            vm.role.isEmpty() && vm.dorms.isEmpty() && vm.error == "登录已失效" && vm.selected == null
        }
    } catch (e: Throwable) {
        failure = e
    } finally {
        runOnMainSync { activity?.finish() }
        SessionStore.clear(targetContext)
        if (original.isNotEmpty()) SessionStore.save(targetContext, original)
    }
    if (failure == null) finish(0, Bundle().apply { putString("result", "$checks refresh checks passed") })
    else finish(1, Bundle().apply { putString("error", failure.stackTraceToString()) })
}
