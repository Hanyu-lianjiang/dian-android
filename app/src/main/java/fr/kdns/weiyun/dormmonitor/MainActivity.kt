package fr.kdns.weiyun.dormmonitor

import androidx.core.net.toUri
import android.app.Application
import android.content.Intent
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder
import java.io.File

private fun org.json.JSONArray.objects() = (0 until length()).mapNotNull { optJSONObject(it) }
private fun historyRows(dorm: JSONObject) = dorm.optJSONArray("history")?.objects().orEmpty()

enum class SessionStartup { RESTORING, RETRY, READY }

class MonitorModel @JvmOverloads constructor(
    app: Application,
    private val repository: DormApi = DormRepository(app),
    private val updates: UpdateSource = GitHubUpdates(),
    private val elapsed: () -> Long = SystemClock::elapsedRealtime
) : AndroidViewModel(app) {
    var sessionStartup by mutableStateOf(if (SessionStore.hasSession(app)) SessionStartup.RESTORING else SessionStartup.READY); private set
    var role by mutableStateOf(""); private set
    var username by mutableStateOf(""); private set
    var page by mutableStateOf("home")
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf(""); private set
    var notice by mutableStateOf(""); private set
    var dorms by mutableStateOf<List<JSONObject>>(emptyList()); private set
    var overviewPoints by mutableStateOf<Map<String, List<TrendPoint>>>(emptyMap()); private set
    var canImport by mutableStateOf(true); private set
    var importStep by mutableIntStateOf(0); private set
    var importOptions by mutableStateOf<List<JSONObject>>(emptyList()); private set
    var importChoices by mutableStateOf<List<JSONObject>>(emptyList()); private set
    var importLoading by mutableStateOf(false); private set
    var importError by mutableStateOf(""); private set
    var selected by mutableStateOf<JSONObject?>(null); private set
    var detailPoints by mutableStateOf<List<TrendPoint>>(emptyList()); private set
    var detailRange by mutableStateOf(TrendRange.DAY); private set
    var detailRefreshing by mutableStateOf(false); private set
    var detailError by mutableStateOf(""); private set
    var threshold by mutableStateOf("")
    internal val validThreshold get() = threshold.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..100000.0 }
    var thresholdLoading by mutableStateOf(false); private set
    var thresholdError by mutableStateOf(""); private set
    internal var updateState by mutableStateOf(UpdateState()); private set
    private var waitingForInstallPermission = false
    private var nextUpdateCheckAt = 0L
    var qqGroup by mutableStateOf(""); private set
    var feedbackLoading by mutableStateOf(false); private set
    var feedbackError by mutableStateOf(""); private set
    private var feedbackLoadedAt: Long? = null
    private val ctx get() = getApplication<Application>()
    private val historyCache = HistoryMemoryCache(clock = elapsed)
    // Manual reads can finish while the foreground timer is asleep. Recompute
    // its deadline on both success and failure, including an immediate failure.
    private val timingChanges = Channel<Unit>(Channel.CONFLATED)
    internal val refreshTimingChanges: ReceiveChannel<Unit> get() = timingChanges
    private val homeSchedule = RefreshSchedule { timingChanges.trySend(Unit) }
    private val detailSchedule = RefreshSchedule { timingChanges.trySend(Unit) }
    private var homeJob: Job? = null
    var homeRefreshing by mutableStateOf(false); private set
    var homeError by mutableStateOf(""); private set
    var homeSyncedAt by mutableLongStateOf(0L); private set
    var detailSyncedAt by mutableLongStateOf(0L); private set

    internal val refreshTarget: String? get() = when {
        sessionStartup != SessionStartup.READY -> "session"
        role.isEmpty() -> null
        page == "home" -> "home"
        page == "detail" -> selected?.let { "detail:${it.optString("id")}:$detailRange" }
        else -> null
    }
    internal fun nextRefreshDelay(trigger: RefreshSchedule.Trigger) =
        (if (page == "detail") detailSchedule else homeSchedule).delayMs(elapsed(), trigger)

    private var detailJob: Job? = null
    private var detailRequest: Pair<String, TrendRange>? = null
    private var detailSerial = 0L
    private var sessionGeneration = 0L
    private var pendingDormId: String? = null
    private val importCache = LinkedHashMap<String, Pair<Long, List<JSONObject>>>()
    private var importJob: Job? = null
    private var importRequest: String? = null
    private var importSerial = 0L
    private var preferencesJob: Job? = null
    private var preferencesLoadedAt: Long? = null

    private fun cancelReads() {
        homeJob?.cancel(); homeJob = null; homeRefreshing = false
        detailSerial++; detailJob?.cancel(); detailJob = null; detailRequest = null
        detailRefreshing = false
    }

    private fun resetDetails() {
        cancelReads()
        homeSchedule.reset(); detailSchedule.reset()
        homeError = ""; homeSyncedAt = 0L; detailSyncedAt = 0L; canImport = true
        importSerial++; importJob?.cancel(); importJob = null; importRequest = null
        importCache.clear(); importChoices = emptyList(); importOptions = emptyList(); importStep = 0; importLoading = false; importError = ""
        preferencesJob?.cancel(); preferencesJob = null; preferencesLoadedAt = null
        threshold = ""; thresholdLoading = false; thresholdError = ""
        sessionGeneration++
        historyCache.clear(); overviewPoints = emptyMap(); detailPoints = emptyList()
        selected = null; detailError = ""; detailRefreshing = false
    }
    private fun handleError(e: Exception): String {
        if (e is DormApiException && e.sessionInvalid && (role.isNotEmpty() || sessionStartup != SessionStartup.READY)) {
            clearSession()
            error = e.message ?: "登录已失效，请重新登录"
        }
        return if (e is DormApiException) e.message ?: "操作失败，请重试" else "连接失败，请检查网络后重试"
    }
    private fun run(action: suspend () -> Unit) {
        if (busy) return
        // A nested Main.immediate launch may not execute until this caller
        // suspends. Reserve the operation now so a timer or second tap cannot
        // start the same work (or spin on an already-due session retry).
        busy = true
        cancelReads()
        error = ""; notice = ""
        viewModelScope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = handleError(e) }
            finally { busy = false }
        }
    }
    private suspend fun call(path: String, method: String = "GET", body: JSONObject? = null) = repository.call(path, method, body)
    init {
        checkForUpdates()
        if (sessionStartup == SessionStartup.RESTORING) restoreSession()
    }
    fun restoreSession() {
        if (busy || sessionStartup == SessionStartup.READY) return
        sessionStartup = SessionStartup.RESTORING
        run {
            try {
                val session = call("/api/session")
                role = session.getString("role"); username = session.optString("username")
                sessionStartup = SessionStartup.READY
                load()
            } finally {
                if (sessionStartup == SessionStartup.RESTORING) {
                    homeSchedule.failure(elapsed())
                    sessionStartup = SessionStartup.RETRY
                }
            }
        }
    }
    private suspend fun load() {
        val generation = sessionGeneration
        try {
            val response = call("/api/dorms?minutes=1440&points=120")
            val (rows, points) = withContext(Dispatchers.Default) {
                val rooms = response.getJSONArray("dorms").uniqueRowsById()
                rooms to rooms.associate { it.getString("id") to trendPoints(historyRows(it)) }
            }
            currentCoroutineContext().ensureActive()
            if (generation != sessionGeneration) return
            canImport = response.optBoolean("canImport", true)
            val previous = dorms.associateBy { it.getString("id") }
            (previous.keys - points.keys).forEach(historyCache::remove)
            rows.forEach { row ->
                val id = row.getString("id")
                if (readingChanged(previous[id], row)) historyCache.invalidate(id)
                historyCache.put(id, TrendRange.DAY, points.getValue(id))
            }
            overviewPoints = points
            dorms = rows
            homeSyncedAt = System.currentTimeMillis()
            homeSchedule.success(elapsed(), rows.any { it.optString("status") == "starting" })
            homeError = ""
            WidgetSync.publishOverview(ctx, rows)
            pendingDormId?.let { id ->
                pendingDormId = null
                val dorm = rows.find { it.optString("id") == id }
                if (dorm != null) detail(dorm)
                else { openOverview(); error = "当前账号无法查看该宿舍，请重新选择小组件宿舍" }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (generation != sessionGeneration) return
            homeSchedule.failure(elapsed())
            val message = handleError(e)
            if (role.isEmpty()) error = message else homeError = message
        }
    }

    private fun readingChanged(old: JSONObject?, new: JSONObject) = old != null &&
        (old.optString("fetchedAt") != new.optString("fetchedAt") || old.optString("remaining") != new.optString("remaining"))

    fun openOverview() {
        pendingDormId = null
        detailSerial++; detailJob?.cancel(); detailJob = null; detailRequest = null
        selected = null; detailPoints = emptyList(); detailRefreshing = false; detailError = ""
        error = ""; page = "home"
    }

    fun openDorm(id: String?) {
        if (id.isNullOrBlank()) return
        val dorm = dorms.find { it.optString("id") == id }
        if (role.isNotEmpty() && dorm != null && !busy) {
            // A widget can be newer than a retained activity's chart cache.
            pendingDormId = null
            detail(dorm, force = true)
        } else {
            openOverview()
            pendingDormId = id
            if (role.isNotEmpty() && !busy) refresh()
        }
    }
    fun auth(user: String, pass: String, register: Boolean) = run {
        val session = call(if (register) "/api/register" else "/api/login", "POST", JSONObject().put("username", user).put("password", pass))
        resetDetails(); role = session.getString("role"); username = session.optString("username"); page = "home"; load()
    }

    /** A refresh never locks navigation, edits or the existing list. */
    fun refresh() {
        if (busy) return
        if (sessionStartup == SessionStartup.RETRY) { restoreSession(); return }
        if (role.isEmpty()) return
        if (page == "detail") {
            selected?.let { detail(it, detailRange, force = true) }
        } else if (page == "home" && !homeRefreshing) {
            homeRefreshing = true
            homeJob = viewModelScope.launch {
                try { load() }
                finally { if (currentCoroutineContext().isActive) homeRefreshing = false }
            }
        }
    }
    fun choose() {
        if (busy) return
        page = "catalog"; clearError()
        if (canImport && importStep < 3) loadImportOptions()
    }
    private fun loadImportOptions(force: Boolean = false) {
        val keys = listOf("campus", "building", "room")
        val query = importChoices.mapIndexed { index, choice -> "&${keys[index]}=" + URLEncoder.encode(choice.getString("id"), "UTF-8") }.joinToString("")
        val path = "/api/upstream/options?level=$importStep$query"
        if (importJob?.isActive == true && importRequest == path) return
        importJob?.cancel()
        val serial = ++importSerial
        val cached = importCache[path]
        importOptions = cached?.second.orEmpty(); importError = ""
        if (!force && cached != null && SystemClock.elapsedRealtime() - cached.first < 300_000L) {
            importLoading = false; importRequest = null
            return
        }
        val generation = sessionGeneration
        importLoading = true; importRequest = path
        importJob = viewModelScope.launch {
            try {
                val options = call(path).getJSONArray("options").uniqueRowsById()
                if (serial != importSerial || generation != sessionGeneration) return@launch
                if (importCache.size >= 64) importCache.remove(importCache.keys.first())
                importCache[path] = SystemClock.elapsedRealtime() to options
                importOptions = options
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (serial == importSerial && generation == sessionGeneration) importError = handleError(e)
            } finally { if (serial == importSerial) { importLoading = false; importRequest = null } }
        }
    }
    fun chooseOption(option: JSONObject) {
        if (busy || importLoading || importStep >= 3 || option !in importOptions) return
        importChoices = importChoices.take(importStep) + option; importStep++; importOptions = emptyList(); error = ""
        importError = ""
        if (importStep < 3) loadImportOptions()
    }
    fun chooseStep(step: Int) {
        if (busy || step !in 0..2 || step > importChoices.size) return
        importChoices = importChoices.take(step); importStep = step; importOptions = emptyList()
        loadImportOptions()
    }
    fun retryImportOptions() { if (!busy && canImport && importStep < 3) loadImportOptions(force = true) }
    fun importSelected() = run {
        val payload = JSONObject()
        listOf("campus", "building", "room").forEachIndexed { index, key -> payload.put(key, importChoices[index].getString("id")) }
        call("/api/imports", "POST", payload)
        importChoices = emptyList(); importOptions = emptyList(); importStep = 0; page = "home"; load()
    }

    fun detail(dorm: JSONObject, range: TrendRange = TrendRange.DAY, force: Boolean = false) {
        val id = dorm.getString("id")
        if (detailRequest == (id to range) && detailJob?.isActive == true) {
            page = "detail"
            return
        }
        val changed = selected?.optString("id") != id || detailRange != range
        cancelReads()
        selected = dorm; detailRange = range; page = "detail"
        if (changed) {
            error = ""; detailError = ""
            val fetchedAt = historyCache.fetchedAt(id, range)
            detailSchedule.reset(fetchedAt, dorm.optString("status") == "starting")
            detailSyncedAt = if (fetchedAt == null) 0L else System.currentTimeMillis() - (elapsed() - fetchedAt)
        }
        detailPoints = historyCache.get(id, range) ?: when (range) {
            TrendRange.DAY -> overviewPoints[id] ?: trendPoints(historyRows(dorm))
            else -> emptyList()
        }
        if (!force && historyCache.isFresh(id, range)) return
        detailRequest = id to range
        val serial = ++detailSerial
        val generation = sessionGeneration
        detailRefreshing = true
        detailJob = viewModelScope.launch {
            try {
                val path = "/api/dorms/${URLEncoder.encode(id, "UTF-8")}?minutes=${range.minutes}&points=${range.points}"
                val updated = call(path).getJSONObject("dorm")
                require(updated.getString("id") == id)
                val points = withContext(Dispatchers.Default) { trendPoints(historyRows(updated)) }
                if (generation != sessionGeneration || serial != detailSerial) return@launch
                if (readingChanged(dorm, updated)) {
                    historyCache.invalidate(id)
                    // The overview for other rooms and the 24h chart can still be older.
                    homeSchedule.reset()
                }
                historyCache.put(id, range, points)
                if (range == TrendRange.DAY) overviewPoints = overviewPoints + (id to points)
                dorms = dorms.map { if (it.optString("id") == id) updated else it }
                selected = updated
                detailError = ""
                detailPoints = points
                detailSyncedAt = System.currentTimeMillis()
                detailSchedule.success(elapsed(), updated.optString("status") == "starting")
                WidgetSync.publishDetail(ctx, updated)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (generation == sessionGeneration && serial == detailSerial) {
                    detailSchedule.failure(elapsed())
                    val message = handleError(e)
                    if (role.isEmpty()) error = message
                    else if (e is DormApiException && e.reason == "dorm_not_found") {
                        forgetDorm(id)
                        error = message
                    } else detailError = message
                }
            } finally {
                if (serial == detailSerial) { detailRefreshing = false; detailRequest = null }
            }
        }
    }
    fun settings() { if (!busy) { clearError(); page = "settings" } }
    fun openThreshold(force: Boolean = false) {
        page = "threshold"; clearError()
        if (preferencesJob?.isActive == true) return
        if (!force && preferencesLoadedAt?.let { SystemClock.elapsedRealtime() - it < 300_000L } == true) return
        val generation = sessionGeneration
        thresholdLoading = true; thresholdError = ""
        preferencesJob = viewModelScope.launch {
            try {
                val value = call("/api/preferences").getDouble("lowThreshold").toString()
                if (generation == sessionGeneration) { threshold = value; preferencesLoadedAt = SystemClock.elapsedRealtime() }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (generation == sessionGeneration) thresholdError = handleError(e) }
            finally { if (generation == sessionGeneration) thresholdLoading = false }
        }
    }
    fun clearError() { error = "" }
    fun loadFeedbackConfig(force: Boolean = false) {
        if (feedbackLoading || !force && feedbackLoadedAt?.let { SystemClock.elapsedRealtime() - it < 60_000L } == true) return
        feedbackLoading = true; feedbackError = ""
        viewModelScope.launch {
            try {
                val config = call("/api/client-config")
                val group = config.optString("qqGroup")
                require(group.isEmpty() || group.matches(Regex("[0-9]{5,12}")))
                qqGroup = group; feedbackLoadedAt = SystemClock.elapsedRealtime()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { feedbackError = "暂时无法读取反馈群，请稍后重试" }
            finally { feedbackLoading = false }
        }
    }
    /** A retained activity can outlive a release. Do not disrupt an offered
     * or downloaded update, or repeatedly prompt on every resume. */
    fun checkForUpdatesOnResume() {
        if (updateState.release == null && elapsed() >= nextUpdateCheckAt) checkForUpdates()
    }

    fun checkForUpdates() {
        if (updateState.busy) return
        updateState = UpdateState(checking = true)
        viewModelScope.launch {
            updateState = try {
                val release = updates.latest()
                nextUpdateCheckAt = elapsed() + 6 * 60 * 60_000L
                when {
                    release == null -> UpdateState(message = "暂未找到可用版本")
                    releaseIsNewer(release, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong()) ->
                        UpdateState(message = "发现新版本 ${release.version}", release = release)
                    else -> UpdateState(message = "已是最新版本")
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                nextUpdateCheckAt = elapsed() + 30 * 60_000L
                UpdateState(message = if (e is IllegalStateException) e.message ?: "暂时无法检查更新，请稍后重试" else "无法连接更新服务，请检查网络后重试")
            }
        }
    }
    fun downloadUpdate() {
        val release = updateState.release ?: return
        val url = release.apk
        if (url == null) { updateState = updateState.copy(message = "该版本暂未提供安装包"); return }
        if (updateState.busy) return
        updateState = updateState.copy(downloading = true, downloadProgress = 0, downloadedFile = null, message = "正在下载更新…")
        viewModelScope.launch {
            try {
                val file = downloadReleaseApk(url, release.sha256, ctx) { progress ->
                    updateState = updateState.copy(downloadProgress = progress)
                }
                val message = if (release.sha256 != null) "下载完成，安装包已通过校验" else "下载完成，安装前将核对签名"
                updateState = updateState.copy(downloading = false, downloadProgress = 100, downloadedFile = file.absolutePath, message = message)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                updateState = updateState.copy(downloading = false, message = e.message ?: "下载失败，请稍后重试")
            }
        }
    }
    fun installDownloadedUpdate() {
        if (updateState.busy) return
        val path = updateState.downloadedFile ?: return
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            waitingForInstallPermission = true
            runCatching {
                ctx.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    "package:${ctx.packageName}".toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure {
                waitingForInstallPermission = false
                updateState = updateState.copy(message = "请在系统设置中允许安装此应用下载的更新")
            }
            return
        }
        waitingForInstallPermission = false
        updateState = updateState.copy(verifying = true, message = "正在检查安装包和签名…")
        viewModelScope.launch {
            try {
                val intent = withContext(Dispatchers.IO) { verifiedInstallIntent(ctx, File(path)) }
                ctx.startActivity(intent)
                updateState = updateState.copy(message = "请在系统安装器中确认安装")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                // Leave a way to download a missing, damaged or mismatched file again.
                val invalid = e is IllegalArgumentException || e is IllegalStateException
                updateState = updateState.copy(
                    downloadedFile = if (invalid) null else path,
                    message = if (invalid) e.message ?: "安装包校验失败，请重新下载" else "无法启动系统安装器"
                )
            } finally { updateState = updateState.copy(verifying = false) }
        }
    }
    fun continueInstallAfterPermission() {
        if (!waitingForInstallPermission) return
        waitingForInstallPermission = false
        if (ctx.packageManager.canRequestPackageInstalls()) installDownloadedUpdate()
        else updateState = updateState.copy(message = "未允许安装未知应用；可稍后返回此页面重试")
    }
    fun saveThreshold() = run {
        val value = validThreshold ?: return@run
        call("/api/preferences", "PUT", JSONObject().put("lowThreshold", value))
        preferencesLoadedAt = SystemClock.elapsedRealtime()
        page = "home"; load()
    }
    fun updateGlobalAuth(json: String, onSaved: () -> Unit) = run {
        val bootstrap = try { JSONObject(json) } catch (_: Exception) { throw DormApiException(400, "授权 JSON 格式不正确，请检查后重试") }
        call("/api/admin/auth", "PUT", JSONObject().put("bootstrap", bootstrap))
        onSaved(); notice = "学校授权已更新"; load()
    }
    private fun forgetDorm(id: String) {
        historyCache.remove(id)
        overviewPoints = overviewPoints - id
        dorms = dorms.filterNot { it.optString("id") == id }
        homeSchedule.reset()
        openOverview()
        WidgetSync.dormRemoved(ctx, id)
    }

    fun delete(d: JSONObject) = run {
        val id = d.getString("id")
        call("/api/selections/" + URLEncoder.encode(id, "UTF-8"), "DELETE")
        forgetDorm(id)
        load()
    }
    private fun clearSession() {
        SessionStore.clear(ctx)
        resetDetails()
        role = ""; username = ""; dorms = emptyList(); notice = ""
        pendingDormId = null; page = "home"; sessionStartup = SessionStartup.READY
        WidgetSync.clearWidgets(ctx)
    }

    fun logout() = run {
        try { call("/api/logout", "POST") }
        finally { clearSession() }
    }
}
