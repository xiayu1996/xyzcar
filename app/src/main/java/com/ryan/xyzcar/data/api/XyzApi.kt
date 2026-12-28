package com.ryan.xyzcar.data.api

import com.ryan.xyzcar.data.Category
import com.ryan.xyzcar.data.CloudQueue
import com.ryan.xyzcar.data.DailyCategory
import com.ryan.xyzcar.data.DailyPicks
import com.ryan.xyzcar.data.DiscoverySection
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.Page
import com.ryan.xyzcar.data.PendingProgress
import com.ryan.xyzcar.data.Podcast
import com.ryan.xyzcar.data.QueueOp
import com.ryan.xyzcar.data.QueuePatchResult
import com.ryan.xyzcar.data.SearchResult
import com.ryan.xyzcar.data.AuthTokens
import com.ryan.xyzcar.data.ThemeColor
import com.ryan.xyzcar.data.TopList
import com.ryan.xyzcar.data.TranscriptLine
import com.ryan.xyzcar.data.User
import com.ryan.xyzcar.data.lite
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ApiException(
    val status: Int,
    message: String,
    val retryable: Boolean = false,
    val diagnostic: String = "",
) : IOException(message)

class ResponseFormatException(
    message: String,
    val diagnostic: String = "",
    val oversized: Boolean = false,
) : IOException(message)

class AuthExpiredException : IOException("登录已过期，请重新登录")

class AccountSwitchedException : IOException("账号已切换")

/** 严格按异常类型判断是否允许同步重试：绝不重试取消、登录失效、账号切换、格式异常、4xx 与本地刷新冷却 429 */
fun isRetryableSyncError(e: Throwable): Boolean = when (e) {
    is CancellationException -> false
    is AuthExpiredException -> false
    is AccountSwitchedException -> false
    is ResponseFormatException -> false
    is ApiException -> e.retryable || e.status == 408 || e.status >= 500
    is IOException -> true
    else -> false
}

/** 接口参考 ultrazg/xyz。appVersion / appBuild 太旧会被服务端拒绝，登录验证工具可用环境变量临时覆盖 */
class XyzApi(
    private val tokens: AuthTokens,
    private val appVersion: String = APP_VERSION,
    private val appBuild: String = APP_BUILD,
    private val base: String = BASE,
    private val webBase: String = WEB_BASE,
    private val clock: () -> Long = System::nanoTime,
) {
    /** 只在 refreshLock 内读写 */
    private val lastRefreshAttempt = HashMap<String?, Long>()


    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    /** 高优先级进度同步短超时通道：共享连接池，避免车库弱网连接假死卡满 15 秒 */
    private val syncHttp: OkHttpClient = http.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(4, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .build()

    /** 刷新 token 专用有限超时通道：已发出的轮换事务在独立作用域安全完成，防起播取消丢新 refresh token */
    private val refreshHttp: OkHttpClient = http.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    private val refreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.ryan.xyzcar.CrashLog.guard("api"))

    val mediaHttp: OkHttpClient = http.newBuilder().readTimeout(30, TimeUnit.SECONDS).build()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val refreshLock = Mutex()

    private fun localTime(): String =
        OffsetDateTime.now().truncatedTo(ChronoUnit.SECONDS).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

    private val userAgent get() = "Xiaoyuzhou/$appVersion (build:$appBuild; iOS $OS_VERSION)"

    private fun Request.Builder.iosHeaders(
        abtest: String? = "{\"old_user_discovery_feed\":\"enable\"}",
        acceptLanguage: String = "zh-Hant-HK;q=1.0, zh-Hans-CN;q=0.9",
        withTime: Boolean = true,
        accessToken: String? = tokens.accessToken,
    ): Request.Builder {
        header("User-Agent", userAgent)
        header("Market", "AppStore")
        header("App-BuildNo", appBuild)
        header("OS", "ios")
        header("Manufacturer", "Apple")
        header("BundleID", "app.podcast.cosmos")
        if (abtest != null) header("abtest-info", abtest)
        header("Accept-Language", acceptLanguage)
        header("Model", MODEL)
        header("app-permissions", "4")
        header("Accept", "*/*")
        header("App-Version", appVersion)
        header("WifiConnected", "true")
        header("OS-Version", OS_VERSION)
        header("x-jike-device-id", tokens.deviceId)
        header("x-custom-xiaoyuzhou-app-dev", "")
        if (withTime) {
            header("Local-Time", localTime())
            header("Timezone", "Asia/Shanghai")
        }
        accessToken?.let { header("x-jike-access-token", it) }
        return this
    }

    private data class Call(
        val method: String,
        val path: String,
        val body: JsonElement? = null,
        val query: Map<String, String> = emptyMap(),
        val abtest: String? = "{\"old_user_discovery_feed\":\"enable\"}",
        val acceptLanguage: String = "zh-Hant-HK;q=1.0, zh-Hans-CN;q=0.9",
        val extraHeaders: Map<String, String> = emptyMap(),
    )

    private fun build(call: Call, accessToken: String? = tokens.accessToken): Request {
        val url = (base + call.path).toHttpUrl().newBuilder().apply {
            call.query.forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()
        val b = Request.Builder().url(url).iosHeaders(call.abtest, call.acceptLanguage, accessToken = accessToken)
        call.extraHeaders.forEach { (k, v) -> b.header(k, v) }
        if (call.method == "GET") {
            b.get()
        } else {
            // 用 ByteArray 构造，保证 Content-Type 精确为 application/json（不追加 charset）
            val bytes = (call.body ?: JsonObject(emptyMap())).toString().toByteArray()
            b.post(bytes.toRequestBody(JSON_TYPE))
        }
        return b.build()
    }

    /** 切换账号与刷新互斥，保证新 token 写回发起刷新的那个账号 */
    suspend fun <T> withAuthLock(block: () -> T): T = refreshLock.withLock { block() }

    private data class HttpResult(
        val code: Int,
        val successful: Boolean,
        val body: String,
        val headers: okhttp3.Headers,
    )

    /**
     * 支持协程取消的异步执行与响应读取：
     * - 在 OkHttp onResponse 回调内通过 use{} 完成读取并立即关闭连接，彻底消灭响应泄漏窗口
     * - 协程超时或取消时调用 call.cancel()，同步中断慢响应体读取
     */
    private suspend fun OkHttpClient.awaitExecuteAndRead(req: Request): HttpResult = suspendCancellableCoroutine { cont ->
        val call = newCall(req)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: okhttp3.Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }
            override fun onResponse(call: okhttp3.Call, response: Response) {
                try {
                    val result = response.use { r ->
                        HttpResult(r.code, r.isSuccessful, r.body?.string().orEmpty(), r.headers)
                    }
                    if (cont.isActive) cont.resume(result)
                } catch (e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
            }
        })
    }

    /** 在 refreshLock 内原子校验活跃账号并捕获对应 token 构造请求，防止切号竞态把旧账号数据发到新账号 */
    private suspend fun buildBound(call: Call, expectedAccount: String?): Triple<Request, String?, String?> =
        refreshLock.withLock {
            if (!tokens.isLoggedIn) throw AuthExpiredException()
            val account = tokens.accountId
            if (expectedAccount != null && account != expectedAccount) throw AccountSwitchedException()
            val token = tokens.accessToken
            Triple(build(call, token), account, token)
        }

    /** 中途切换了账号就放弃，不拿新账号去刷新或重试；fast = true 走短超时可取消通道，仍复用同一套 refreshLock */
    private suspend fun exec(call: Call, fast: Boolean = false, expectedAccount: String? = null): JsonObject = withContext(Dispatchers.IO) {
        val client = if (fast) syncHttp else http
        val (firstReq, account, sentToken) = buildBound(call, expectedAccount)
        val first = client.awaitExecuteAndRead(firstReq)
        if (first.code == 401) {
            if (tokens.accountId != account) throw AccountSwitchedException()
            refreshToken(sentToken)
            val (secondReq, _, _) = buildBound(call, account)
            val second = client.awaitExecuteAndRead(secondReq)
            if (second.code == 401) {
                // 刚刷新成功还被拒：登录态本身是好的（刷新接口认它），是这个接口不认，不能因此退出登录
                throw ApiException(401, "当前内容暂无法访问", diagnostic = "endpoint_rejected_401")
            }
            return@withContext parse(second).also { if (tokens.accountId != account) throw AccountSwitchedException() }
        }
        // 慢请求在切换账号之后才返回：丢掉，免得旧账号的数据进了新账号的缓存
        parse(first).also { if (tokens.accountId != account) throw AccountSwitchedException() }
    }

    private fun parse(resp: HttpResult): JsonObject {
        val text = resp.body
        if (!resp.successful) {
            val retryable = resp.code == 408 || resp.code >= 500
            val message = when {
                resp.code == 408 -> "请求超时，请稍后重试"
                resp.code == 429 -> "操作过于频繁，请稍后再试"
                resp.code >= 500 -> "服务暂时不可用，请稍后重试"
                else -> "加载失败，请稍后重试"
            }
            throw ApiException(resp.code, message, retryable = retryable, diagnostic = "http_${resp.code}")
        }
        if (text.isBlank()) return JsonObject(emptyMap())
        val el = runCatching { json.parseToJsonElement(text) }.getOrElse { throw ResponseFormatException("返回内容无法解析", diagnostic = "json_parse_failed") }
        return el as? JsonObject ?: JsonObject(mapOf("data" to el))
    }

    // 只做扫码登录：2026-11 实测短信验证码接口都要求阿里云人机验证 captchaVerifyParam，只能在官方页面由真人完成
    data class LoginQr(val id: String, val url: String)

    enum class QrState { WAITING, SCANNED, CONFIRMED, EXPIRED }

    private fun webPost(path: String, body: JsonObject): Request =
        Request.Builder().url(webBase + path)
            .header("x-midway-app-id", WEB_APP_ID)
            .header("Origin", "https://accounts.xiaoyuzhoufm.com")
            .header("Referer", "https://accounts.xiaoyuzhoufm.com/")
            .header("x-jike-allow-app-token-in-cookie", "true")
            .post(body.toString().toByteArray().toRequestBody(JSON_TYPE))
            .build()

    suspend fun createLoginQr(): LoginQr = withContext(Dispatchers.IO) {
        val resp = http.awaitExecuteAndRead(webPost("/v1/auth/qrcode/create", buildJsonObject { put("clientId", WEB_CLIENT_ID) }))
        val text = resp.body
        if (!resp.successful) {
            val message = when {
                resp.code == 408 || resp.code == 429 || resp.code >= 500 -> "服务暂时不可用，请稍后重试"
                else -> "获取登录二维码失败，请稍后重试"
            }
            throw ApiException(resp.code, message, retryable = resp.code == 408 || resp.code >= 500)
        }
        val o = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: throw ApiException(resp.code, "登录二维码格式异常，请稍后重试")
        LoginQr(o.str("id"), o.str("url")).also {
            if (it.id.isEmpty() || it.url.isEmpty()) throw ApiException(resp.code, "登录二维码格式异常，请稍后重试")
        }
    }

    /** 扫码状态的诊断信息，只记头和 cookie 的名字，不含 token 值 */
    @Volatile var lastQrDiag: String = ""
        private set

    internal object QrPollErrorMapper {
        private val KNOWN_STATUSES = setOf("WAITTING", "WAITING", "SCANNED", "CONFIRMED", "USED")

        private fun allowlistedStatus(status: String): String =
            if (status in KNOWN_STATUSES) status else "unknown"

        fun missingToken(httpCode: Int, status: String): ApiException {
            com.ryan.xyzcar.data.DebugLog.kv(
                "auth",
                "qr_poll_error",
                "reason" to "missing_token",
                "http" to httpCode,
                "status" to allowlistedStatus(status),
            )
            return ApiException(httpCode, "手机已确认登录，但未收到登录凭证，请刷新二维码重试")
        }

        fun unknownStatus(httpCode: Int): ApiException {
            com.ryan.xyzcar.data.DebugLog.kv(
                "auth",
                "qr_poll_error",
                "reason" to "unknown_status",
                "http" to httpCode,
                "status" to "unknown",
            )
            return ApiException(httpCode, "扫码状态异常，请刷新二维码重试")
        }

        fun httpFailure(httpCode: Int): ApiException {
            com.ryan.xyzcar.data.DebugLog.kv(
                "auth",
                "qr_poll_error",
                "reason" to "http_error",
                "http" to httpCode,
            )
            val message = when {
                httpCode == 408 || httpCode == 429 || httpCode >= 500 -> "服务暂时不可用，请稍后重试"
                else -> "查询扫码状态失败，请刷新二维码重试"
            }
            return ApiException(httpCode, message, retryable = httpCode == 408 || httpCode >= 500)
        }
    }

    /** 官方网页把 CONFIRMED 和 USED 都当登录成功，token 随这次响应返回；只有 401 + code 21 或 400「无效二维码」算失效 */
    suspend fun pollLoginQr(
        id: String,
        commitLogin: ((() -> Boolean) -> Boolean) = { block -> block() },
    ): QrState = withContext(Dispatchers.IO) {
        val resp = http.awaitExecuteAndRead(webPost("/v1/auth/qrcode/login", buildJsonObject { put("id", id) }))
        val text = resp.body
        val o = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        val status = o.str("status")
        val code = o?.get("code")?.toString().orEmpty()
        val toast = o.str("toast")
        lastQrDiag = buildString {
            append("HTTP ${resp.code}")
            if (status.isNotEmpty()) append(" status=$status")
            if (code.isNotEmpty()) append(" code=$code")
            toast.takeIf { it.isNotEmpty() }?.let { append(" toast=$it") }
            o.str("message").takeIf { it.isNotEmpty() }?.let { append(" message=$it") }
            val tokenHeaders = resp.headers.names().filter { it.startsWith("x-jike", ignoreCase = true) }
            if (tokenHeaders.isNotEmpty()) append(" headers=$tokenHeaders")
            val cookieNames = resp.headers.values("Set-Cookie").map { it.substringBefore('=').trim() }
            if (cookieNames.isNotEmpty()) append(" cookies=$cookieNames")
            o?.keys?.filter { it != "status" && it != "code" && it != "toast" && it != "message" }?.takeIf { it.isNotEmpty() }
                ?.let { append(" bodyKeys=$it") }
        }
        if ((resp.code == 401 && code == "21") || (resp.code == 400 && toast == "无效二维码")) return@withContext QrState.EXPIRED
        if (!resp.successful) throw QrPollErrorMapper.httpFailure(resp.code)
        when (status) {
            "WAITTING", "WAITING" -> QrState.WAITING // 服务端拼写就是 WAITTING
            "SCANNED" -> QrState.SCANNED
            "CONFIRMED", "USED" -> {
                val (access, refresh) = tokensFrom(resp.headers, o)
                if (access.isNotEmpty() && refresh.isNotEmpty()) {
                    // 原子校验当前登录会话代数，避免已取消/已刷新的旧二维码在 IO 线程晚到并覆盖当前账号
                    val committed = commitLogin { tokens.saveLogin(access, refresh) }
                    if (committed) QrState.CONFIRMED else QrState.EXPIRED
                } else if (tokens.isLoggedIn) {
                    if (commitLogin { true }) QrState.CONFIRMED else QrState.EXPIRED
                } else {
                    throw QrPollErrorMapper.missingToken(resp.code, status)
                }
            }
            else -> throw QrPollErrorMapper.unknownStatus(resp.code)
        }
    }

    private fun tokensFrom(headers: okhttp3.Headers, o: JsonObject?): Pair<String, String> {
        val cookies = headers.values("Set-Cookie").associate { c ->
            val kv = c.substringBefore(';'); kv.substringBefore('=').trim() to kv.substringAfter('=', "").trim()
        }
        fun find(name: String) = headers[name].orEmpty()
            .ifEmpty { o.str(name) }.ifEmpty { o.obj("data").str(name) }.ifEmpty { cookies[name].orEmpty() }
        return find("x-jike-access-token") to find("x-jike-refresh-token")
    }

    /**
     * 只在 401 时刷新，不定时、不提前。同一账号两次刷新至少隔 [MIN_REFRESH_INTERVAL_MS]，
     * 免得接口本身不认 token 或 5xx / 断网时每个请求都去刷新；用单调时钟，不受车机改时间影响。
     * M9: 刷新事务在独立 [refreshScope] 内完整落盘新轮换的 refresh token，起播方超时取消等待时绝不丢失凭证。
     */
    suspend fun refreshToken(staleAccess: String?) {
        val tx = refreshScope.async {
            refreshLock.withLock {
                if (tokens.accessToken != staleAccess && tokens.accessToken != null) return@withLock // 别人已经刷新过
                val account = tokens.accountId
                val last = lastRefreshAttempt[account] ?: 0L
                if (last != 0L && clock() - last < MIN_REFRESH_INTERVAL_MS * 1_000_000) {
                    throw ApiException(429, "刚刷新过登录态，请稍后再试", diagnostic = "refresh_cooldown")
                }
                lastRefreshAttempt[account] = clock()
                val refresh = tokens.refreshToken ?: throw AuthExpiredException()
                // 2026-11 实测每次刷新都会换新 refresh token；只有 401 算登录过期，5xx 和网络错误保留登录态
                val req = Request.Builder().url("$base/app_auth_tokens.refresh")
                    .iosHeaders(abtest = null, withTime = false)
                    .header("x-jike-refresh-token", refresh)
                    .post("null".toByteArray().toRequestBody("application/x-www-form-urlencoded; charset=utf-8".toMediaType()))
                    .build()
                // M5: 所有刷新事务统一走有限超时 refreshHttp（8s），避免挂死或状态长期不确定
                val resp = refreshHttp.awaitExecuteAndRead(req)
                val text = resp.body
                if (resp.code == 401) { tokens.expire(account); throw AuthExpiredException() }
                if (!resp.successful) {
                    throw ApiException(
                        resp.code,
                        "刷新登录态失败，请稍后重试",
                        retryable = resp.code == 408 || resp.code >= 500,
                        diagnostic = "refresh_http_${resp.code}",
                    )
                }
                val o = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                val (access, newRefresh) = tokensFrom(resp.headers, o)
                if (access.isEmpty()) throw ResponseFormatException("返回内容格式异常", diagnostic = "refresh_missing_token")
                if (tokens.accountId == account) {
                    tokens.save(access, newRefresh.ifEmpty { refresh })
                }
            }
        }
        tx.await()
    }

    /** sortBy=latestEpisodePubDate 按最新单集倒序（2026-11 实测可用，与官方默认排序一致） */
    suspend fun subscriptions(loadMoreKey: JsonElement? = null, sortBy: String = "latestEpisodePubDate"): Page<Podcast> {
        val body = buildJsonObject {
            put("limit", "20"); put("sortOrder", "desc"); put("sortBy", sortBy)
            if (loadMoreKey != null && loadMoreKey !is JsonNull) put("loadMoreKey", loadMoreKey)
        }
        val r = exec(Call("POST", "/v1/subscription/list", body))
        return Page(r.arr("data").mapObj { parsePodcast(it).copy(subscribed = true) }, r["loadMoreKey"].nonNull())
    }

    suspend fun starredSubscriptions(): List<Podcast> =
        exec(Call("POST", "/v1/subscription-star/list")).arr("data").mapObj { parsePodcast(it).copy(subscribed = true, starred = true) }

    suspend fun updateSubscription(pid: String, on: Boolean): Podcast? {
        val r = exec(
            Call(
                "POST", "/v1/subscription/update",
                buildJsonObject { put("pid", pid); put("mode", if (on) "ON" else "OFF") },
                abtest = "{}", acceptLanguage = "zh-Hans-CN;q=1.0, zh-Hant-TW;q=0.9",
            ),
        )
        return (r["data"] as? JsonObject)?.let { parsePodcast(it) }
    }

    suspend fun updateStar(pid: String, star: Boolean): Podcast? {
        val r = exec(Call("POST", "/v1/subscription-star/update", buildJsonObject { put("pid", pid); put("withStar", star) }))
        return (r["data"] as? JsonObject)?.let { parsePodcast(it) }
    }

    suspend fun podcast(pid: String): Podcast =
        parsePodcast(exec(Call("GET", "/v1/podcast/get", query = mapOf("pid" to pid))).obj("data") ?: throw ApiException(0, "节目不存在", diagnostic = "podcast_not_found"))

    suspend fun episodes(pid: String, loadMoreKey: JsonElement? = null, order: String = "desc"): Page<Episode> {
        val body = buildJsonObject {
            put("limit", "20"); put("pid", pid); put("order", order)
            if (loadMoreKey != null && loadMoreKey !is JsonNull) put("loadMoreKey", loadMoreKey)
        }
        val r = exec(Call("POST", "/v1/episode/list", body))
        return Page(r.arr("data").mapObj { parseListEpisode(it) }, r["loadMoreKey"].nonNull())
    }

    suspend fun episode(eid: String, fast: Boolean = false): Episode {
        val ep = parseEpisode(exec(Call("GET", "/v1/episode/get", query = mapOf("eid" to eid)), fast = fast).obj("data") ?: throw ApiException(0, "单集不存在", diagnostic = "episode_not_found"))
        if (ep.eid != eid) throw ResponseFormatException("单集详情 eid 与请求不一致", diagnostic = "episode_eid_mismatch")
        return ep
    }

    /** eid → 已播放秒数 */
    suspend fun progress(eids: List<String>): Map<String, Int> {
        if (eids.isEmpty()) return emptyMap()
        val body = buildJsonObject { put("eids", JsonArray(eids.map { JsonPrimitive(it) })) }
        val r = exec(Call("POST", "/v1/playback-progress/list", body, abtest = null))
        return r.arr("data").mapObj { it.str("eid") to it.int("progress") }.toMap()
    }

    /** eid → (已播放秒数, playedAt ISO 时间)；同步专用，严格校验响应结构、数值有限性与查询身份 */
    suspend fun progressWithTime(
        eids: List<String>,
        fast: Boolean = false,
        expectedAccount: String? = null,
    ): Map<String, Pair<Int, String>> {
        if (eids.isEmpty()) return emptyMap()
        val requested = eids.toSet()
        val body = buildJsonObject { put("eids", JsonArray(eids.map { JsonPrimitive(it) })) }
        val r = exec(Call("POST", "/v1/playback-progress/list", body, abtest = null), fast = fast, expectedAccount = expectedAccount)
        val arr = r["data"] as? JsonArray ?: throw ResponseFormatException("进度响应缺少合法 data 数组")
        val out = LinkedHashMap<String, Pair<Int, String>>(arr.size)
        for (el in arr) {
            val obj = el as? JsonObject ?: throw ResponseFormatException("进度条目格式异常")
            val eid = obj.str("eid")
            if (eid.isEmpty() || eid !in requested) throw ResponseFormatException("进度条目 eid 不在请求集合中")
            val rawProg = (obj["progress"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
                ?: throw ResponseFormatException("进度条目缺少 progress")
            val d = rawProg.toDoubleOrNull()
            if (d == null || !d.isFinite() || d < 0.0 || d > MAX_PROGRESS_SEC) {
                throw ResponseFormatException("进度条目 progress 数值非法")
            }
            val entry = d.toInt() to obj.str("playedAt")
            val prev = out[eid]
            if (prev != null && prev != entry) throw ResponseFormatException("进度条目存在冲突重复 eid")
            out[eid] = entry
        }
        return out
    }

    suspend fun updateProgress(items: List<PendingProgress>, expectedAccount: String? = null) {
        if (items.isEmpty()) return
        val body = buildJsonObject {
            put("data", JsonArray(items.map {
                buildJsonObject { put("pid", it.pid); put("eid", it.eid); put("progress", it.progressSec); put("playedAt", it.playedAt) }
            }))
        }
        exec(Call("POST", "/v1/playback-progress/update", body), expectedAccount = expectedAccount)
    }

    /** 写入 / 顶置收听历史：仅更新 playback-progress 不会让移动端「收听历史 / 继续听」感知到新播放的单集 */
    suspend fun markEpisodePlayed(eid: String, expectedAccount: String? = null) {
        if (eid.isEmpty()) return
        exec(
            Call(
                "POST", "/v1/episode-played/create",
                buildJsonObject { put("eid", eid) },
                abtest = "{}",
                acceptLanguage = "zh-Hans-CN;q=1.0, zh-Hant-TW;q=0.9",
                extraHeaders = mapOf("X-Online-Host" to "api.xiaoyuzhoufm.com"),
            ),
            expectedAccount = expectedAccount,
        )
    }

    /** 官方「订阅 → 更新」：订阅节目的新单集，按发布时间倒序 */
    suspend fun inbox(loadMoreKey: JsonElement? = null): Page<Episode> {
        val body = buildJsonObject { put("limit", "20"); if (loadMoreKey != null && loadMoreKey !is JsonNull) put("loadMoreKey", loadMoreKey) }
        val r = exec(Call("POST", "/v1/inbox/list", body))
        return Page(r.arr("data").mapObj { parseListEpisode(it) }, r["loadMoreKey"].nonNull())
    }

    /** 返回里还有手机号等字段，只取 uid、昵称和头像 */
    suspend fun profile(): User = XyzParser.parseUser(exec(Call("GET", "/v1/profile/get")).obj("data"))

    suspend fun history(
        loadMoreKey: JsonElement? = null,
        fast: Boolean = false,
        expectedAccount: String? = null,
    ): Page<Episode> {
        val body = buildJsonObject { if (loadMoreKey != null && loadMoreKey !is JsonNull) put("loadMoreKey", loadMoreKey) }
        val r = exec(Call("POST", "/v1/episode-played/list-history", body, abtest = null), fast = fast, expectedAccount = expectedAccount)
        val arr = r["data"] as? JsonArray ?: throw ResponseFormatException("历史响应缺少合法 data 数组")
        val items = ArrayList<Episode>(arr.size)
        for (el in arr) {
            val obj = el as? JsonObject ?: throw ResponseFormatException("历史条目格式异常")
            val epObj = obj.obj("episode") ?: throw ResponseFormatException("历史条目缺少 episode")
            val ep = parseListEpisode(epObj)
            if (ep.eid.isEmpty()) throw ResponseFormatException("历史条目缺少 eid")
            items += ep
        }
        return Page(items, r["loadMoreKey"].nonNull())
    }

    suspend fun discovery(loadMoreKey: String? = null): Pair<List<DiscoverySection>, String?> {
        val body = buildJsonObject { put("returnAll", "false"); if (loadMoreKey != null) put("loadMoreKey", loadMoreKey) }
        val r = exec(Call("POST", "/v1/discovery-feed/list", body))
        val sections = XyzParser.parseDiscovery(r)
        return sections to (r["loadMoreKey"] as? JsonPrimitive)?.content?.takeIf { it.isNotEmpty() && it != "null" }
    }

    /** 批量查单集，单次最多约 100 个；查不到的不会出现在结果里 */
    suspend fun episodesByIds(eids: List<String>, expectedAccount: String? = null): List<Episode> {
        val body = buildJsonObject { put("eids", JsonArray(eids.map(::JsonPrimitive))) }
        val list = exec(Call("POST", "/v1/episode/list-by-ids", body), expectedAccount = expectedAccount)["data"] as? JsonArray
            ?: throw ResponseFormatException("单集返回内容不完整", diagnostic = "episodes_malformed")
        return list.mapObj { parseListEpisode(it) }
    }

    /** 云端待播清单，只有单集 ID */
    suspend fun pullQueue(expectedAccount: String? = null): CloudQueue =
        XyzParser.parseCloudQueue(exec(Call("POST", "/v1/playlist/pull"), expectedAccount = expectedAccount).obj("data"))

    /**
     * 增量写入云端待播清单。[base] 是改动所依据的清单版本，过期时服务端拒绝并返回最新清单。
     * 另有整份覆盖的 /v1/playlist/push，会抹掉其他设备刚加的内容，不使用。
     */
    suspend fun patchQueue(base: String, ops: List<QueueOp>, deviceName: String, expectedAccount: String? = null): QueuePatchResult {
        require(base.isNotEmpty() && ops.isNotEmpty())
        val body = buildJsonObject {
            put("id", java.util.UUID.randomUUID().toString())
            put("base", base)
            put("ops", JsonArray(ops.map { op ->
                buildJsonObject {
                    put("action", if (op.add) "add" else "rem")
                    put("item", op.eid)
                    put("pos", op.pos)
                }
            }))
        }
        val headers = mapOf("x-jike-device-name" to java.net.URLEncoder.encode(deviceName, "UTF-8").replace("+", "%20"))
        return XyzParser.parseQueuePatch(exec(Call("POST", "/v1/playlist/patch", body, extraHeaders = headers), expectedAccount = expectedAccount).obj("data"))
    }

    /** 诊断用：只输出结构，不含内容 */
    suspend fun discoveryShape(loadMoreKey: String? = null): String = shapeOf(exec(Call("POST", "/v1/discovery-feed/list",
        buildJsonObject { put("returnAll", "false"); if (loadMoreKey != null) put("loadMoreKey", loadMoreKey) })))

    /** 只给登录验证工具的 probe 步骤用，只发只读请求 */
    suspend fun rawForProbe(method: String, path: String, body: JsonObject?): JsonObject = exec(Call(method, path, body))

    suspend fun newEpisodesSquareShape(): String =
        shapeOf(exec(Call("POST", "/v1/pilot-discovery/list", abtest = "{}", acceptLanguage = "zh-Hant-CN;q=1.0, zh-Hans-HK;q=0.9")))

    private fun shapeOf(r: JsonObject): String {
        fun shape(e: JsonElement?, depth: Int): String = when {
            e == null || e is JsonNull -> "null"
            e is JsonArray -> "[${e.size}]" + if (depth > 0 && e.isNotEmpty()) shape(e[0], depth - 1) else ""
            e is JsonObject -> if (depth > 0) e.entries.joinToString(",", "{", "}") { (k, v) ->
                if (k == "type") "type=${(v as? JsonPrimitive)?.content}" else "$k:" + shape(v, depth - 1)
            } else "{${e.keys.size} keys}"
            else -> "v"
        }
        return buildString {
            append("顶层 ").append(r.keys).append('\n')
            r.arr("data").forEachIndexed { i, it -> append("data[$i] ").append(shape(it, 5)).append('\n') }
        }
    }

    suspend fun topList(category: String): TopList {
        val d = exec(Call("GET", "/v1/top-list/get", query = mapOf("category" to category))).obj("data")
        return TopList(
            title = d.str("title"),
            category = category,
            // 列表用 id 当 key，服务器给出重复项会直接闪退，下面各处同理
            episodes = d.arr("items").mapObj { it.obj("item")?.let { e -> parseListEpisode(e) } }.filterNotNull().distinctBy { it.eid },
        )
    }

    suspend fun editorPicks(loadMoreKey: JsonElement? = null): Page<Episode> {
        val body = buildJsonObject { if (loadMoreKey != null && loadMoreKey !is JsonNull) put("loadMoreKey", loadMoreKey) }
        val r = exec(
            Call(
                "POST", "/v1/editor-pick/list-history", body, abtest = "{}",
                acceptLanguage = "zh-Hant-CN;q=1.0, zh-Hans-HK;q=0.9",
                extraHeaders = mapOf("X-Online-Host" to "api.xiaoyuzhoufm.com"),
            ),
        )
        val eps = r.arr("data").flatMap { day -> (day as? JsonObject).arr("picks").mapObj { p -> p.obj("episode")?.let { parseListEpisode(it) } }.filterNotNull() }
        return Page(eps, r["loadMoreKey"].nonNull())
    }

    suspend fun newEpisodesSquare(): List<Episode> {
        val r = exec(Call("POST", "/v1/pilot-discovery/list", abtest = "{}", acceptLanguage = "zh-Hant-CN;q=1.0, zh-Hans-HK;q=0.9"))
        return r.arr("data").mapObj { it.obj("episode")?.let { e -> parseListEpisode(e) } }.filterNotNull()
    }

    suspend fun categories(): List<Category> = XyzParser.parseCategories(exec(Call("POST", "/v1/category/list-all", abtest = null)))

    /** 有每日推荐的分类，分页返回；ID 与 [categories] 不通用 */
    suspend fun dailyCategories(): List<DailyCategory> {
        val out = LinkedHashMap<String, DailyCategory>()
        var key: JsonElement? = null
        repeat(MAX_CATEGORY_PAGES) {
            val r = exec(Call("POST", "/v1/tab/category/list", buildJsonObject { key?.let { put("loadMoreKey", it) } }))
            XyzParser.parseDailyCategories(r).forEach { c -> out[c.id] = c }
            key = r["loadMoreKey"].nonNull() ?: return out.values.toList()
        }
        return out.values.toList()
    }

    /** 每日推荐：只返回今天和账号近 7 天里看过的那几天；一次最多 3 天，再多会报错 */
    suspend fun categoryDaily(categoryId: String): List<DailyPicks> {
        val body = buildJsonObject { put("categoryId", categoryId); put("limit", 3) }
        return XyzParser.parseCategoryDaily(exec(Call("POST", "/v1/category-daily/list", body)))
    }

    /** 分类无限流，每页 10 条，不带时长和音频地址 */
    suspend fun categoryFeed(categoryId: String, loadMoreKey: JsonElement? = null): Page<Episode> {
        val body = buildJsonObject {
            put("categoryId", categoryId); put("count", 10)
            if (loadMoreKey != null && loadMoreKey !is JsonNull) put("loadMoreKey", loadMoreKey)
        }
        val r = exec(Call("POST", "/v1/category-feed/list", body))
        return Page(XyzParser.parseCategoryFeed(r), r["loadMoreKey"].nonNull())
    }

    /** 签名地址有效期很短，不缓存；CDN 只认小宇宙 App 的 UA（否则 403），只带 UA，不带 token 和设备号 */
    suspend fun transcript(eid: String, mediaId: String): List<TranscriptLine> {
        val body = buildJsonObject { put("eid", eid); put("mediaId", mediaId) }
        val url = exec(Call("POST", "/v1/episode-transcript/get", body)).obj("data").str("transcriptUrl")
        if (url.isEmpty()) return emptyList()
        return withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                // 显式指定 identity，禁用 OkHttp 透明解压，保留 Content-Length 并确保压缩体积上限在解压前生效
                .header("Accept-Encoding", "identity")
                .build()
            mediaHttp.newCall(req).execute().use { r ->
                if (!r.isSuccessful) {
                    throw ApiException(
                        r.code,
                        "文字稿加载失败",
                        retryable = r.code == 408 || r.code >= 500,
                        diagnostic = "transcript_http_${r.code}",
                    )
                }
                val respBody = r.body ?: return@use emptyList()
                val contentLength = respBody.contentLength()
                if (contentLength > XyzParser.MAX_TRANSCRIPT_BYTES) {
                    throw ResponseFormatException(
                        "文字稿体积超过上限（${XyzParser.MAX_TRANSCRIPT_BYTES} 字节）",
                        diagnostic = "transcript_oversized",
                        oversized = true,
                    )
                }
                val bytes = respBody.byteStream().use { XyzParser.gunzipIfNeeded(it) }
                XyzParser.parseTranscript(bytes.decodeToString())
            }
        }
    }

    /** 每次返回 3 集，只在用户点「换一批」时调用 */
    suspend fun refreshRecommend(): List<Episode> {
        val r = exec(Call("POST", "/v1/discovery-collection/refresh-episode-recommend"))
        return when (val d = r["data"]) {
            is JsonObject -> XyzParser.parseModule(d)?.episodes.orEmpty()
            is JsonArray -> d.mapObj { XyzParser.parseModule(it) }.flatMap { it.episodes }
            else -> emptyList()
        }
    }

    suspend fun categoryTabs(categoryId: String): List<Category> =
        exec(Call("POST", "/v1/category/podcast/list-tabs", buildJsonObject { put("categoryId", categoryId) }, abtest = null))
            .arr("data").mapObj { Category(it.str("id"), it.str("name")) }

    suspend fun categoryPodcasts(categoryId: String, tab: String, loadMoreKey: JsonElement? = null): Page<Podcast> {
        val body = buildJsonObject {
            put("categoryId", categoryId); put("tab", tab); put("omitSubscribed", false)
            if (loadMoreKey != null && loadMoreKey !is JsonNull) put("loadMoreKey", loadMoreKey)
        }
        val r = exec(Call("POST", "/v1/category/podcast/list-by-tab", body, abtest = null))
        return Page(r.arr("data").mapObj { it.obj("podcast")?.let { p -> parsePodcast(p) } }.filterNotNull(), r["loadMoreKey"].nonNull())
    }

    suspend fun search(keyword: String, type: String = "ALL", loadMoreKey: JsonElement? = null): Pair<SearchResult, JsonElement?> {
        val body = buildJsonObject {
            put("limit", "20"); put("sourcePageName", "4"); put("currentPageName", "4")
            put("type", type); put("keyword", keyword)
            if (loadMoreKey != null && loadMoreKey !is JsonNull) put("loadMoreKey", loadMoreKey)
        }
        val r = exec(Call("POST", "/v1/search/create", body))
        return XyzParser.parseSearch(r) to r["loadMoreKey"].nonNull()
    }

    suspend fun searchPresets(): List<String> =
        exec(Call("GET", "/v1/search/get-preset", abtest = null)).arr("data").mapObj { it.str("text").takeIf { t -> t.isNotEmpty() } }.filterNotNull()

    fun parsePodcast(o: JsonObject): Podcast = XyzParser.parsePodcast(o)
    fun parseEpisode(o: JsonObject): Episode = XyzParser.parseEpisode(o)
    private fun parseListEpisode(o: JsonObject): Episode = XyzParser.parseListEpisode(o)

    companion object {
        const val BASE = "https://api.xiaoyuzhoufm.com"
        const val WEB_BASE = "https://web-api.xiaoyuzhoufm.com"
        /** 不论上次刷新成败都要隔满，防止异常时高频刷新 */
        const val MIN_REFRESH_INTERVAL_MS = 60_000L
        /** 取自 accounts.xiaoyuzhoufm.com 前端代码 */
        const val WEB_APP_ID = "v6worU4NnWyL"
        const val WEB_CLIENT_ID = "xyz-web"
        /** 伪装 iOS 客户端：取自 2026-08 仍在维护的开源客户端的真实版本 / 构建号组合 */
        const val APP_VERSION = "2.98.0"
        const val APP_BUILD = "2908"
        const val OS_VERSION = "26.2.1"
        const val MODEL = "iPhone18,1"
        private const val MAX_CATEGORY_PAGES = 5
        private const val MAX_PROGRESS_SEC = 86_400.0 * 30.0
        private val JSON_TYPE = "application/json".toMediaType()
    }
}

object XyzParser {
    /** 结构不对一律报错，不能当成空清单，否则会误判成用户清空了清单 */
    fun parseCloudQueue(d: JsonObject?): CloudQueue {
        val sha = d?.str("sha").orEmpty()
        val list = d?.get("list") as? JsonArray
        val eids = list?.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content.orEmpty() }
        if (sha.isEmpty() || eids == null || eids.any { it.isEmpty() }) {
            throw ResponseFormatException("播放列表返回内容不完整", diagnostic = "queue_malformed")
        }
        return CloudQueue(sha, eids.distinct())
    }

    fun parseQueuePatch(d: JsonObject?): QueuePatchResult = when {
        d?.get("list") is JsonArray -> QueuePatchResult.Rejected(parseCloudQueue(d))
        d?.get("patch") is JsonObject -> QueuePatchResult.Merged
        d?.str("sha").isNullOrEmpty() -> throw ResponseFormatException("播放列表返回内容不完整", diagnostic = "queue_patch_malformed")
        else -> QueuePatchResult.Accepted(d!!.str("sha"))
    }

    /**
     * 2026-11 实测 data 是一组卡片：DISCOVERY_EPISODE_RECOMMEND（data 是单个模块）、EDITOR_PICK、第二页的 TOP_LIST；
     * 旧版的 DISCOVERY_COLLECTION（data 是模块数组）、NEW_POWER 也兼容
     */
    fun parseDiscovery(r: JsonObject): List<DiscoverySection> {
        val sections = mutableListOf<DiscoverySection>()
        r.arr("data").forEach { item ->
            val o = item as? JsonObject ?: return@forEach
            val data = o["data"]
            when (o.str("type")) {
                "DISCOVERY_HEADER", "CATEGORY_ENTRANCE" -> {} // App 里有单独的分类页
                "TOP_LIST" -> (data as? JsonArray)?.forEach { t ->
                    val tl = t as? JsonObject ?: return@forEach
                    val eps = tl.arr("items").mapObj { it.obj("item")?.let(::parseListEpisode) }.filterNotNull().distinctBy { it.eid }
                    if (eps.isNotEmpty()) sections += DiscoverySection(tl.str("title").ifEmpty { "榜单" }, episodes = eps, topCategory = tl.str("category"))
                }
                "NEW_POWER" -> {
                    val pods = o.obj("data").arr("items").mapObj { parsePodcast(it) }.distinctBy { it.pid }
                    if (pods.isNotEmpty()) sections += DiscoverySection("新节目", podcasts = pods)
                }
                "EDITOR_PICK" -> {
                    val eps = o.obj("data").arr("picks").mapObj { it.obj("episode")?.let(::parseListEpisode) }.filterNotNull().distinctBy { it.eid }
                    if (eps.isNotEmpty()) sections += DiscoverySection("编辑精选", episodes = eps)
                }
                else -> when (data) {
                    is JsonArray -> data.forEach { m -> (m as? JsonObject)?.let { parseModule(it) }?.let(sections::add) }
                    is JsonObject -> parseModule(data)?.let(sections::add)
                    else -> {}
                }
            }
        }
        return sections
    }

    fun parseModule(m: JsonObject): DiscoverySection? {
        val title = m.str("title").ifEmpty { return null }
        val targets = m.arr("target")
        val eps = targets.mapObj { t -> t.obj("episode")?.let { parseListEpisode(it) } }.filterNotNull().distinctBy { it.eid }
        val pods = targets.mapObj { t -> t.obj("podcast")?.let { parsePodcast(it) } }.filterNotNull().distinctBy { it.pid }
        if (eps.isEmpty() && pods.isEmpty()) return null
        return DiscoverySection(title, podcasts = pods, episodes = eps)
    }

    fun parseSearch(r: JsonObject): SearchResult {
        val pods = mutableListOf<Podcast>()
        val eps = mutableListOf<Episode>()
        r.arr("data").forEach { item ->
            val o = item as? JsonObject ?: return@forEach
            when (o.str("type")) {
                "PODCAST" -> pods += parsePodcast(o)
                "EPISODE" -> eps += parseListEpisode(o)
            }
        }
        val words = r.obj("highlightWord").arr("words").mapNotNull { (it as? JsonPrimitive)?.content?.takeIf { w -> w.isNotBlank() } }
        return SearchResult(pods.distinctBy { it.pid }, eps.distinctBy { it.eid }, words)
    }

    fun parseCategories(r: JsonObject): List<Category> =
        r.arr("data").mapObj { c ->
            val icon = c.obj("icon")
            Category(c.str("id"), c.str("name"), icon.str("smallPicUrl").ifEmpty { icon.str("picUrl") })
        }.filter { it.id.isNotEmpty() && it.name.isNotEmpty() }

    fun parseDailyCategories(r: JsonObject): List<DailyCategory> =
        r.arr("data").flatMap { block -> block.arr("data") }.mapNotNull { item ->
            val c = item.obj("data") ?: return@mapNotNull null
            val icon = c.obj("icon")
            DailyCategory(
                id = c.str("id"),
                name = c.str("name"),
                description = c.str("description"),
                color = c.str("color").takeIf { it.isNotEmpty() }?.let { ThemeColor(original = it) },
                iconUrl = icon.str("smallPicUrl").ifEmpty { icon.str("picUrl") },
                covers = c.arr("episodes").mapObj { parseListEpisode(it).coverUrl.takeIf { u -> u.isNotEmpty() } }.filterNotNull().distinct(),
            ).takeIf { it.id.isNotEmpty() && it.name.isNotEmpty() }
        }

    fun parseCategoryDaily(r: JsonObject): List<DailyPicks> {
        val items = r.obj("data")?.get("items") as? JsonArray
            ?: throw ResponseFormatException("每日推荐返回内容不完整", diagnostic = "daily_malformed")
        return items.mapObj { d -> DailyPicks(d.str("date"), d.arr("episodes").mapObj { parseListEpisode(it) }.filter { it.eid.isNotEmpty() }) }
            .filter { it.date.isNotEmpty() }
    }

    fun parseCategoryFeed(r: JsonObject): List<Episode> =
        r.arr("data").mapObj { item -> item.obj("data")?.takeIf { item.str("type") == "EPISODE" }?.let { parseListEpisode(it) } }
            .filterNotNull().filter { it.eid.isNotEmpty() }

    /** 2026-11 实测是 JSON 数组 [{text, startMs}]；也兼容外面再包一层对象 */
    fun parseTranscript(text: String): List<TranscriptLine> {
        val root = runCatching { Json.parseToJsonElement(text) }.getOrNull() ?: return emptyList()
        val arr = root as? JsonArray ?: (root as? JsonObject)?.values?.firstOrNull { it is JsonArray } as? JsonArray ?: return emptyList()
        return arr.mapObj { o ->
            val t = o.str("text").trim()
            val start = o.str("startMs").toDoubleOrNull()?.toLong()
            if (t.isEmpty() || start == null) null else TranscriptLine(start, t)
        }.sortedBy { it.startMs }
    }

    /** 单集文字稿压缩包与解压后体积上限（正常单集约数百 KB，5 MiB 留足余量同时防 GZIP 炸弹 OOM） */
    const val MAX_TRANSCRIPT_BYTES = 5 * 1024 * 1024

    /** 文字稿 CDN 返回 gzip 字节但不一定带 Content-Encoding，按魔数判断并限制解压体积 */
    @JvmOverloads
    fun gunzipIfNeeded(b: ByteArray, maxBytes: Int = MAX_TRANSCRIPT_BYTES): ByteArray {
        require(maxBytes >= 0) { "maxBytes must be non-negative" }
        if (b.size > maxBytes) {
            throw ResponseFormatException("文字稿体积超过上限（$maxBytes 字节）")
        }
        return if (b.size > 2 && b[0] == 0x1f.toByte() && b[1] == 0x8b.toByte()) {
            GZIPInputStream(b.inputStream()).use { readBounded(it, maxBytes) }
        } else {
            b
        }
    }

    /** 流式检测 gzip 魔数并限制输入与解压体积，避免同时在内存中保留完整压缩体与解压体 */
    @JvmOverloads
    fun gunzipIfNeeded(input: InputStream, maxBytes: Int = MAX_TRANSCRIPT_BYTES): ByteArray {
        require(maxBytes >= 0) { "maxBytes must be non-negative" }
        val bounded = BoundedInputStream(input, maxBytes)
        val pushback = PushbackInputStream(bounded, 3)
        val header = ByteArray(3)
        var headerLen = 0
        while (headerLen < header.size) {
            val n = pushback.read(header, headerLen, header.size - headerLen)
            if (n == -1) break
            headerLen += n
        }
        if (headerLen == 0) return ByteArray(0)
        pushback.unread(header, 0, headerLen)
        return if (headerLen > 2 && header[0] == 0x1f.toByte() && header[1] == 0x8b.toByte()) {
            GZIPInputStream(pushback).use { readBounded(it, maxBytes) }
        } else {
            readBounded(pushback, maxBytes)
        }
    }

    private fun readBounded(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n == -1) break
            if (n > maxBytes - total) {
                throw ResponseFormatException("文字稿体积超过上限（$maxBytes 字节）")
            }
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    private class BoundedInputStream(
        private val delegate: InputStream,
        private val maxBytes: Int,
    ) : InputStream() {
        private var read = 0

        override fun read(): Int {
            val v = delegate.read()
            if (v != -1) {
                if (read >= maxBytes) throw ResponseFormatException("文字稿体积超过上限（$maxBytes 字节）")
                read++
            }
            return v
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val n = delegate.read(b, off, len)
            if (n > 0) {
                if (n > maxBytes - read) throw ResponseFormatException("文字稿体积超过上限（$maxBytes 字节）")
                read += n
            }
            return n
        }

        override fun close() = delegate.close()
    }

    fun parseUser(o: JsonObject?): User = User(
        uid = o.str("uid"),
        nickname = o.str("nickname"),
        avatarUrl = o.obj("avatar").obj("picture").let { it.str("middlePicUrl").ifEmpty { it.str("picUrl") } },
    )

    fun parsePodcast(o: JsonObject): Podcast {
        val img = o.obj("image")
        return Podcast(
            pid = o.str("pid"),
            title = o.str("title"),
            author = o.str("author"),
            description = o.str("description").ifEmpty { o.str("brief") },
            coverUrl = img.str("middlePicUrl").ifEmpty { img.str("picUrl") },
            subscriptionCount = o.int("subscriptionCount"),
            episodeCount = o.int("episodeCount"),
            latestEpisodePubDate = o.str("latestEpisodePubDate"),
            subscribed = o.str("subscriptionStatus") == "ON",
            starred = o.bool("subscriptionStar"),
            color = parseColor(o),
        )
    }

    fun parseColor(o: JsonObject?): ThemeColor? {
        val c = o.obj("color") ?: return null
        return ThemeColor(c.str("original"), c.str("light"), c.str("dark")).takeIf { it.original.isNotEmpty() }
    }

    fun parseListEpisode(o: JsonObject): Episode = parseEpisode(o).lite()

    fun parseEpisode(o: JsonObject): Episode {
        val pod = o.obj("podcast")
        val img = o.obj("image") ?: pod.obj("image")
        val audio = o.obj("enclosure").str("url")
            .ifEmpty { o.obj("media").obj("source").str("url") }
            .ifEmpty { o.obj("media").obj("backupSource").str("url") }
        return Episode(
            eid = o.str("eid"),
            pid = o.str("pid").ifEmpty { pod.str("pid") },
            title = o.str("title"),
            podcastTitle = pod.str("title"),
            description = o.str("description"),
            shownotes = o.str("shownotes"),
            durationSec = o.int("duration"),
            pubDate = o.str("pubDate"),
            audioUrl = audio,
            coverUrl = img.str("middlePicUrl").ifEmpty { img.str("picUrl") },
            playCount = o.int("playCount"),
            color = parseColor(pod) ?: parseColor(o),
            paid = o.str("payType").let { it.isNotEmpty() && it != "FREE" },
            finished = o.bool("isFinished"),
            transcriptMediaId = if (o.str("isTranscriptEnabled") == "false") "" else o.obj("transcript").str("mediaId").ifEmpty { o.str("transcriptMediaId") },
        )
    }

}

internal fun JsonElement?.obj(key: String): JsonObject? = (this as? JsonObject)?.get(key) as? JsonObject
internal fun JsonElement?.arr(key: String): JsonArray = ((this as? JsonObject)?.get(key) as? JsonArray) ?: JsonArray(emptyList())
internal fun JsonElement?.str(key: String): String =
    (((this as? JsonObject)?.get(key)) as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content.orEmpty()
internal fun JsonElement?.int(key: String): Int = str(key).toDoubleOrNull()?.toInt() ?: 0
internal fun JsonElement?.bool(key: String): Boolean = str(key) == "true"
internal fun JsonElement?.nonNull(): JsonElement? = this?.takeIf { it !is JsonNull }
internal fun <T> JsonArray.mapObj(f: (JsonObject) -> T?): List<T> = mapNotNull { (it as? JsonObject)?.let(f) }
