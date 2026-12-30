package fr.kdns.weiyun.dormmonitor

import androidx.core.content.edit
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import android.util.Log
import fr.kdns.weiyun.dormmonitor.WidgetRefreshPolicy.INTERVAL
import fr.kdns.weiyun.dormmonitor.WidgetRefreshPolicy.SOON
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

// Once an ID has been resolved, a room with a matching title must never
// silently take over the widget if its original room is deleted.
internal fun List<JSONObject>.widgetRoom(prefs: SharedPreferences, widgetId: Int): JSONObject? =
    widgetRoom(prefs.getString(DormWidgetProvider.PREF_SELECTOR_PREFIX + widgetId, "")?.trim(),
        allowLegacyLabel = !prefs.getBoolean(DormWidgetProvider.PREF_BOUND_ID_PREFIX + widgetId, false))

internal fun SharedPreferences.Editor.bindWidget(widgetId: Int, roomId: String): SharedPreferences.Editor =
    putString(DormWidgetProvider.PREF_SELECTOR_PREFIX + widgetId, roomId)
        .putBoolean(DormWidgetProvider.PREF_BOUND_ID_PREFIX + widgetId, true)

/** Alarm, widget tap and JobScheduler all share the same short list request.
 * Only the main thread publishes RemoteViews. No meter readings are persisted. */
internal object WidgetSync {
    private const val ALARM_CODE = 27105
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val dispatcher = RefreshDispatcher<Boolean>(scope)
    private val updatedDuringRequest = mutableSetOf<Int>()

    private fun prefs(context: Context) = context.getSharedPreferences(DormWidgetProvider.PREFS_NAME, 0)
    private fun ids(context: Context) = DormWidgetProvider.getWidgetIds(context)
    private fun intent(context: Context) =
        Intent(context, DormWidgetProvider::class.java).setAction(DormWidgetProvider.ACTION_REFRESH)

    @JvmStatic fun request(context: Context) = context.sendBroadcast(intent(context))

    @JvmStatic fun fromBroadcast(context: Context, pending: BroadcastReceiver.PendingResult) {
        // Start the request during the broadcast's execution grant. An expedited
        // job alone may sit behind quota or an older, backed-off job for minutes.
        scope.launch {
            try {
                if (refresh(context, 7_500L, DormRepository(context))) safely { RefreshJobService.enqueueRetry(context) }
            } finally {
                pending.finish()
            }
        }
    }

    suspend fun runJob(context: Context, api: DormApi = DormRepository(context)): Boolean {
        // A pending retry or periodic job can wake immediately after an app sync.
        val age = System.currentTimeMillis() - prefs(context).getLong("last_success", 0L)
        val failed = !prefs(context).getString("last_error", "").isNullOrEmpty()
        if (SessionStore.hasSession(context) && WidgetRefreshPolicy.skipJob(age, failed)) return false
        return refresh(context, 32_000L, api)
    }

    /** True asks the owner to retry when a network is available. */
    private suspend fun refresh(context: Context, timeout: Long, api: DormApi): Boolean {
        try {
            if (ids(context).isEmpty()) { stop(context); return false }
            if (!SessionStore.hasSession(context)) { clearWidgets(context); return false }
            val result = withTimeoutOrNull(timeout) {
                dispatcher.await {
                    updatedDuringRequest.clear()
                    schedule(context, INTERVAL)
                    prefs(context).edit {
                        putLong("last_attempt", System.currentTimeMillis())
                        putString("refresh_state", "正在同步")
                    }
                    patch(context, "正在同步", WidgetAppearance.LOADING)
                    try {
                        val response = api.call("/api/dorms?minutes=5&points=12")
                        currentCoroutineContext().ensureActive()
                        if (!SessionStore.hasSession(context)) clearWidgets(context)
                        else if (renderList(context, response.getJSONArray("dorms").uniqueRowsById(), updatedDuringRequest)) {
                            schedule(context, SOON)
                        }
                        false
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        currentCoroutineContext().ensureActive()
                        if (e is DormApiException && e.sessionInvalid) {
                            clearWidgets(context)
                            false
                        } else {
                            failed(context, e.javaClass.simpleName)
                            true
                        }
                    }
                }
            }
            if (result != null) return result
            // Another owner (typically a JobService) may still finish the
            // shared fetch. Do not overwrite it or count one timeout twice.
            if (dispatcher.active) return false
            failed(context, "Timeout")
            return true
        } catch (e: CancellationException) {
            // A foreground response or logout superseded the whole flight. An
            // owner stopped by JobScheduler, however, must not call jobFinished.
            if (!dispatcher.active && prefs(context).getString("refresh_state", "") == "正在同步") {
                prefs(context).edit { putString("refresh_state", "等待系统重试") }
                safely { patch(context, "等待重试", WidgetAppearance.LOADING) }
            }
            currentCoroutineContext().ensureActive()
            return false
        } catch (e: Exception) {
            Log.w("WidgetSync", "Unable to start sync: ${e.javaClass.simpleName}")
            return true
        }
    }

    private fun failed(context: Context, reason: String) {
        val previous = prefs(context).getInt("consecutive_errors", 0)
        prefs(context).edit {
            putString("last_error", reason)
            putString("refresh_state", "同步失败，等待重试")
            putInt("consecutive_errors", (previous + 1).coerceAtMost(3))
        }
        // Keep the previous value, timestamps, low-balance color and detail link.
        patch(context, "同步失败", WidgetAppearance.ERROR)
        schedule(context, WidgetRefreshPolicy.retryDelay(previous))
    }

    private fun patch(context: Context, label: String, style: String) {
        for (id in ids(context)) if (id !in updatedDuringRequest) {
            safely { DormWidgetProvider.showStatus(context, id, label, style) }
        }
    }

    fun configured(context: Context, widgetId: Int, row: JSONObject, ageMs: Long) {
        val applied = safely { DormWidgetProvider.renderDorm(context, widgetId, row) }
        if (applied) updatedDuringRequest.add(widgetId)
        // Do not defer the next refresh of unrelated widgets when saving one.
        val remaining = prefs(context).getLong("next_alarm", 0L) - System.currentTimeMillis()
        schedule(context, WidgetRefreshPolicy.afterConfiguration(ageMs, remaining, row.optString("status") == "starting"))
        if (!applied || ageMs >= SOON) request(context)
        else if (ids(context).size == 1) success(context, 1, 1)
    }

    fun publishOverview(context: Context, rows: List<JSONObject>) = safely {
        if (ids(context).isEmpty()) return@safely
        dispatcher.cancel()
        val starting = renderList(context, rows, emptySet())
        schedule(context, if (starting) SOON else INTERVAL)
    }

    fun publishDetail(context: Context, dorm: JSONObject) = safely {
        val widgets = ids(context)
        if (widgets.isEmpty()) return@safely
        var count = 0
        for (id in widgets) {
            if (DormWidgetProvider.widgetSelector(context, id) != dorm.getString("id")) continue
            if (safely { DormWidgetProvider.renderDorm(context, id, dorm) }) {
                updatedDuringRequest.add(id)
                count++
            }
        }
        // Never push back the alarms for other rooms just because a detail is open.
        if (count == widgets.size) {
            dispatcher.cancel()
            success(context, count, count)
            schedule(context, if (dorm.optString("status") == "starting") SOON else INTERVAL)
        }
    }

    fun dormRemoved(context: Context, dormId: String) = safely {
        for (id in ids(context)) if (DormWidgetProvider.widgetSelector(context, id) == dormId) {
            updatedDuringRequest.add(id)
            safely { DormWidgetProvider.renderUnavailable(context, id, false) }
        }
    }

    /** Return whether we should check again soon. Each launcher update is
     * independent, so one broken or just-deleted host cannot block the rest. */
    private fun renderList(context: Context, rows: List<JSONObject>, skip: Set<Int>): Boolean {
        val widgets = ids(context)
        var rendered = 0
        var starting = false
        var failed = false
        for (id in widgets) {
            if (id in skip) continue
            val applied = safely {
                val preferences = prefs(context)
                val dorm = rows.widgetRoom(preferences, id)
                if (dorm == null) DormWidgetProvider.renderUnavailable(context, id, false)
                else {
                    // Upgrade a unique legacy label once. Future detail pushes and
                    // removal events identify this widget even if its title changes.
                    val roomId = dorm.getString("id")
                    if (!preferences.getBoolean(DormWidgetProvider.PREF_BOUND_ID_PREFIX + id, false)) {
                        preferences.edit { bindWidget(id, roomId) }
                    }
                    DormWidgetProvider.renderDorm(context, id, dorm)
                    rendered++
                    if (dorm.optString("status") == "starting") starting = true
                }
            }
            if (!applied) failed = true
        }
        val targets = widgets.count { it !in skip }
        if (failed) {
            prefs(context).edit {
                putString("last_error", "WidgetUpdate")
                putString("refresh_state", "部分小组件更新失败，等待重试")
            }
        } else if (targets > 0) {
            success(context, rendered, targets)
        } else if (widgets.isNotEmpty()) {
            prefs(context).edit { putString("refresh_state", "已由应用更新") }
        }
        return starting || failed
    }

    private fun success(context: Context, rendered: Int, total: Int) {
        val state = when (rendered) {
            0 -> "请重新选择宿舍"
            total -> "同步完成"
            else -> "部分宿舍不可用"
        }
        prefs(context).edit {
            remove("consecutive_errors")
            putString("last_error", "")
            putString("refresh_state", state)
            if (rendered > 0) putLong("last_success", System.currentTimeMillis())
        }
    }

    fun clearWidgets(context: Context) {
        stop(context)
        prefs(context).edit {
            remove("consecutive_errors")
            remove("last_success")
            remove("last_attempt")
            remove("last_error")
            putString("refresh_state", "请先登录")
        }
        for (id in ids(context)) safely { DormWidgetProvider.renderUnavailable(context, id, true) }
    }

    private fun alarmIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, ALARM_CODE, intent(context), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun schedule(context: Context, delay: Long) {
        // Register independently. Failure of either OS facility must never block
        // the other one, or prevent an immediate fetch.
        safely { RefreshJobService.ensurePeriodic(context) }
        safely {
            val alarm = context.getSystemService(AlarmManager::class.java) ?: return@safely
            val trigger = SystemClock.elapsedRealtime() + delay
            val operation = alarmIntent(context)
            try {
                if (Build.VERSION.SDK_INT < 31 || alarm.canScheduleExactAlarms()) {
                    alarm.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, operation)
                } else alarm.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, operation)
            } catch (_: SecurityException) {
                alarm.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, operation)
            }
            prefs(context).edit { putLong("next_alarm", System.currentTimeMillis() + delay) }
        }
    }

    @JvmStatic fun stop(context: Context) {
        dispatcher.cancel()
        updatedDuringRequest.clear()
        safely { RefreshJobService.cancel(context) }
        safely { context.getSystemService(AlarmManager::class.java)?.cancel(alarmIntent(context)) }
        prefs(context).edit { remove("next_alarm") }
    }

    private inline fun safely(action: () -> Unit): Boolean = try {
        action()
        true
    } catch (e: Exception) {
        Log.w("WidgetSync", "System operation failed: ${e.javaClass.simpleName}")
        false
    }
}
