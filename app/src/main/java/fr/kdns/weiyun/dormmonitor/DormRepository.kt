package fr.kdns.weiyun.dormmonitor

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class DormApiException(val status: Int, message: String, val reason: String = "") : Exception(message) {
    val sessionInvalid: Boolean get() = status == 401 || reason == "account_disabled"
}

interface DormApi {
    suspend fun call(path: String, method: String = "GET", body: JSONObject? = null): JSONObject
}

/** A few intermediaries reuse a response even with no-cache headers. Give
 * dynamic meter reads a fresh URL without altering write or catalog requests. */
internal fun requestPath(path: String, method: String, now: Long): String {
    val endpoint = path.substringBefore('?')
    if (method != "GET" || endpoint != "/api/dorms" && !endpoint.startsWith("/api/dorms/")) return path
    return path + (if ('?' in path) "&" else "?") + "_ts=$now"
}

class DormRepository(private val ctx: Context) : DormApi {
    override suspend fun call(path: String, method: String, body: JSONObject?): JSONObject =
        withContext(Dispatchers.IO) { request(path, method, body) }
    private suspend fun request(path: String, method: String, body: JSONObject?): JSONObject {
        val caller = currentCoroutineContext()
        val c = URL(BASE + requestPath(path, method, System.currentTimeMillis())).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 15_000
        c.readTimeout = 15_000
        c.setRequestProperty("Accept", "application/json")
        c.instanceFollowRedirects = false
        c.useCaches = false
        c.setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0")
        c.setRequestProperty("Pragma", "no-cache")
        val revision = SessionStore.revision()
        val cookie = SessionStore.get(ctx)
        if (cookie.isNotEmpty()) c.setRequestProperty("Cookie", cookie)
        try {
            caller.ensureActive()
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.bufferedReader()?.use { reader ->
                val buffer = CharArray(8192)
                val result = StringBuilder()
                val deadline = System.nanoTime() + 20_000_000_000L
                while (true) {
                    caller.ensureActive()
                    val count = reader.read(buffer)
                    if (count < 0) break
                    if (result.length + count > MAX_RESPONSE_CHARS || System.nanoTime() - deadline > 0) {
                        throw IOException("Response exceeded size or time limit")
                    }
                    result.append(buffer, 0, count)
                }
                result.toString()
            }.orEmpty()
            caller.ensureActive()
            if (revision != SessionStore.revision()) throw DormApiException(409, "账号已变更，请重试")
            val data = if (code in 200..299) JSONObject(text.ifBlank { "{}" })
                else runCatching { JSONObject(text) }.getOrDefault(JSONObject())
            val reason = data.optString("error")
            if (code !in 200..299) throw DormApiException(code, when (reason) {
                "account_disabled" -> "账号已被禁用，请联系管理员"
                "import_forbidden" -> "当前账号暂不能添加宿舍，请联系管理员"
                "upstream_auth_expired" -> "学校授权已失效，请联系管理员更新后重试"
                "upstream_query_failed", "upstream_invalid_response" -> "学校服务暂时无法查询，请稍后重试"
                "selection_unavailable", "invalid_selection" -> "该宿舍选项已不可用，请重新选择"
                "dorm_not_found" -> "宿舍已移除，请刷新列表"
                "invalid_credentials" -> "用户名或密码错误，请重试"
                "unauthorized" -> "登录已失效，请重新登录"
                "too_many_attempts" -> "尝试次数过多，请稍后重试"
                "username_taken" -> "用户名已被使用"
                "invalid_credentials_format" -> "用户名须为 3–40 位字母、数字或下划线，密码须为 10–200 位"
                else -> if (code == 401) "登录已失效，请重新登录" else "服务暂时不可用，请稍后重试"
            }, reason)
            caller.ensureActive()
            c.getHeaderField("Set-Cookie")?.substringBefore(';')?.let {
                SessionStore.saveIfCurrent(ctx, revision, cookie, it, path == "/api/login" || path == "/api/register")
            }
            return data
        } finally { c.disconnect() }
    }
    private companion object {
        const val BASE = "https://bill.weiyun.kdns.fr"
        const val MAX_RESPONSE_CHARS = 8 * 1024 * 1024
    }
}
