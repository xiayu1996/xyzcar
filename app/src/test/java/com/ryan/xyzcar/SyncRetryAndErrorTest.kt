package com.ryan.xyzcar

import com.ryan.xyzcar.data.AccountStore
import com.ryan.xyzcar.data.AuthTokens
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.KeyValue
import com.ryan.xyzcar.data.PendingProgress
import com.ryan.xyzcar.data.PlaybackSync
import com.ryan.xyzcar.data.RepoLocalStore
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.data.api.AccountSwitchedException
import com.ryan.xyzcar.data.api.ApiException
import com.ryan.xyzcar.data.api.AuthExpiredException
import com.ryan.xyzcar.data.api.ResponseFormatException
import com.ryan.xyzcar.data.api.XyzApi
import com.ryan.xyzcar.data.api.isRetryableSyncError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CountDownLatch
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SyncRetryAndErrorTest {
    private class StubTokens : AuthTokens {
        override var accessToken: String? = "tok"
        override var refreshToken: String? = "ref"
        override var uid: String? = "u1"
        override val deviceId: String = "DEV-SYNC-TEST"
        override fun save(access: String, refresh: String) { accessToken = access; refreshToken = refresh }
        override fun clear() { accessToken = null; refreshToken = null }
    }

    @Test
    fun errorClassificationNeverRetriesAuthOrClientErrorsOrThrottle429() {
        assertFalse(isRetryableSyncError(CancellationException("cancel")))
        assertFalse(isRetryableSyncError(AuthExpiredException()))
        assertFalse(isRetryableSyncError(AccountSwitchedException()))
        assertFalse(isRetryableSyncError(ResponseFormatException("malformed")))
        assertFalse(isRetryableSyncError(ApiException(401, "unauth")))
        assertFalse(isRetryableSyncError(ApiException(403, "forbidden")))
        assertFalse(isRetryableSyncError(ApiException(404, "not found")))
        assertFalse(isRetryableSyncError(ApiException(429, "刚刷新过登录态，请稍后再试")))
        assertTrue(isRetryableSyncError(ApiException(408, "timeout")))
        assertTrue(isRetryableSyncError(ApiException(502, "bad gateway")))
        assertTrue(isRetryableSyncError(SocketTimeoutException("weak signal")))
        assertTrue(isRetryableSyncError(IOException("reset")))
    }

    @Test
    fun syncRetryRecoversTransientIoAndStopsImmediatelyOnNonRetryable() = runBlocking {
        var calls = 0
        val ok = Repository.withSyncRetry(delaysMs = longArrayOf(1L, 1L)) {
            if (++calls < 3) throw SocketTimeoutException("garage")
            "synced"
        }
        assertEquals("synced", ok)
        assertEquals(3, calls)

        // 401 / AuthExpired / 账号切换 绝不重试
        var authCalls = 0
        val authErr = runCatching {
            Repository.withSyncRetry(delaysMs = longArrayOf(1L, 1L)) {
                authCalls++
                throw AuthExpiredException()
            }
        }
        assertTrue(authErr.isFailure)
        assertEquals(1, authCalls)

        // guard 失效时立即中止重试
        var guardCalls = 0
        var active = true
        val guardErr = runCatching {
            Repository.withSyncRetry(delaysMs = longArrayOf(1L, 1L), guard = { active }) {
                guardCalls++
                active = false
                throw IOException("drop")
            }
        }
        assertTrue(guardErr.isFailure)
        assertEquals(1, guardCalls)
    }

    @Test(expected = CancellationException::class)
    fun syncRetryPropagatesCancellationWithoutSwallowing() = runBlocking {
        Repository.withSyncRetry(delaysMs = longArrayOf(1L, 1L)) {
            throw CancellationException("aborted")
        }
        Unit
    }

    @Test
    fun fastSyncRequestRespectsCoroutineTimeoutCancellationAndRetries5xx() = runBlocking {
        val hits = AtomicInteger()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/v1/playback-progress/list" -> {
                        val n = hits.incrementAndGet()
                        when (n) {
                            1 -> MockResponse().setResponseCode(502).setBody("{}")
                            2 -> MockResponse().setBody("""{"data":[{"eid":"e1","pid":"p1","progress":2400,"playedAt":"2026-12-17T08:00:00.000Z"}]}""")
                            else -> MockResponse().setHeadersDelay(3, TimeUnit.SECONDS).setBody("""{"data":[]}""")
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val api = XyzApi(StubTokens(), base = base, webBase = base)
            // 1. 502 自动重试后拿到进度
            val prog = Repository.withSyncRetry(delaysMs = longArrayOf(10L, 10L)) {
                api.progressWithTime(listOf("e1"), fast = true)
            }
            assertEquals(2400, prog["e1"]?.first)
            assertEquals(2, hits.get())

            // 2. 慢响应时 withTimeoutOrNull 在 200ms 左右立刻取消，不卡满 3 秒
            val t0 = System.nanoTime()
            val timedOut = withTimeoutOrNull(200L) {
                api.progressWithTime(listOf("e1"), fast = true)
            }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            assertNull(timedOut)
            assertTrue("expected prompt cancellation, got ${elapsedMs}ms", elapsedMs < 1500L)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun malformedProgressResponseThrowsFormatExceptionAndSlowBodyCancelsPromptly() = runBlocking {
        val server = MockWebServer()
        val bodies = ArrayDeque(
            listOf(
                MockResponse().setBody("{}"),
                MockResponse().setBody("""{"data":null}"""),
                MockResponse().setBody("""{"data":[{"eid":"e1"}]}"""), // 缺 progress 字段，绝不能默认转 0
                MockResponse()
                    .setBody("""{"data":[]}""" + " ".repeat(8192))
                    .throttleBody(16, 100, TimeUnit.MILLISECONDS),
            ),
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                bodies.removeFirstOrNull() ?: MockResponse().setResponseCode(404)
        }
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val api = XyzApi(StubTokens(), base = base, webBase = base)
            repeat(3) { idx ->
                val err = runCatching { api.progressWithTime(listOf("e1"), fast = true) }.exceptionOrNull()
                assertTrue("case $idx expected ResponseFormatException, got $err", err is ResponseFormatException)
                assertFalse(isRetryableSyncError(err!!))
            }
            // 慢响应体在 200ms 超时时能立即打断 socket 读取
            val t0 = System.nanoTime()
            val slowBody = withTimeoutOrNull(200L) {
                api.progressWithTime(listOf("e1"), fast = true)
            }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            assertNull(slowBody)
            assertTrue("slow body cancellation took ${elapsedMs}ms", elapsedMs < 1500L)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun rejectsMalformedValuesWrongEidDuplicateConflictAndBrokenHistory() = runBlocking {
        val server = MockWebServer()
        val progressBodies = ArrayDeque(
            listOf(
                MockResponse().setBody("""{"data":[{"eid":"e1","progress":-0.5,"playedAt":"2026-12-17T08:00:00.000Z"}]}"""),
                MockResponse().setBody("""{"data":[{"eid":"e1","progress":"NaN","playedAt":"2026-12-17T08:00:00.000Z"}]}"""),
                MockResponse().setBody("""{"data":[{"eid":"e1","progress":"Infinity","playedAt":"2026-12-17T08:00:00.000Z"}]}"""),
                MockResponse().setBody("""{"data":[{"eid":"eOther","progress":100,"playedAt":"2026-12-17T08:00:00.000Z"}]}"""),
                MockResponse().setBody("""{"data":[{"eid":"e1","progress":100,"playedAt":"2026-12-17T08:00:00.000Z"},{"eid":"e1","progress":200,"playedAt":"2026-12-17T08:00:00.000Z"}]}"""),
            ),
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/playback-progress/list" -> progressBodies.removeFirstOrNull() ?: MockResponse().setResponseCode(404)
                "/v1/episode-played/list-history" -> MockResponse().setBody("""{"data":[null,{}]}""")
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val api = XyzApi(StubTokens(), base = base, webBase = base)
            repeat(5) { idx ->
                val err = runCatching { api.progressWithTime(listOf("e1"), fast = true) }.exceptionOrNull()
                assertTrue("progress malformed #$idx expected ResponseFormatException, got $err", err is ResponseFormatException)
                assertFalse(isRetryableSyncError(err!!))
            }
            val histErr = runCatching { api.history(null, fast = true) }.exceptionOrNull()
            assertTrue("history malformed expected ResponseFormatException, got $histErr", histErr is ResponseFormatException)
            assertFalse(isRetryableSyncError(histErr!!))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun episodeDetailRejectsMismatchedEid() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setBody("""{"data":{"eid":"eOther","pid":"p1","title":"错集","duration":600,"enclosure":{"url":"https://a.example/x.m4a"}}}""")
        }
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val api = XyzApi(StubTokens(), base = base, webBase = base)
            val err = runCatching { api.episode("eTarget", fast = true) }.exceptionOrNull()
            assertTrue("expected ResponseFormatException for mismatched eid, got $err", err is ResponseFormatException)
            assertFalse(isRetryableSyncError(err!!))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun callerTimeoutDuring401RefreshPreservesRotatedTokens() = runBlocking {
        val server = MockWebServer()
        val refreshHits = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/playback-progress/list" -> {
                    if (request.getHeader("x-jike-access-token") == "rotated-access") {
                        MockResponse().setBody("""{"data":[{"eid":"e1","pid":"p1","progress":1800,"playedAt":"2026-12-17T08:00:00.000Z"}]}""")
                    } else {
                        MockResponse().setResponseCode(401).setBody("{}")
                    }
                }
                "/app_auth_tokens.refresh" -> {
                    refreshHits.incrementAndGet()
                    MockResponse()
                        .setHeadersDelay(350, TimeUnit.MILLISECONDS)
                        .setHeader("x-jike-access-token", "rotated-access")
                        .setHeader("x-jike-refresh-token", "rotated-refresh")
                        .setBody("{}")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val tokens = StubTokens()
            val base = server.url("").toString().trimEnd('/')
            val api = XyzApi(tokens, base = base, webBase = base)
            // 起播方在 150ms 时取消等待，但已发出的刷新事务必须在后台保存新轮换的 token
            val timedOut = withTimeoutOrNull(150L) {
                api.progressWithTime(listOf("e1"), fast = true)
            }
            assertNull(timedOut)
            delay(500)
            assertEquals(1, refreshHits.get())
            assertEquals("rotated-access", tokens.accessToken)
            assertEquals("rotated-refresh", tokens.refreshToken)
            // 后续请求直接使用新 token 成功，不会重放旧 refresh token
            val prog = api.progressWithTime(listOf("e1"), fast = true)
            assertEquals(1800, prog["e1"]?.first)
            assertEquals(1, refreshHits.get())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun realRepositoryPendingIdentityBlocksDroppedAndPreservesUpdatedBaselineP2() = runBlocking {
        val memKv = object : KeyValue {
            private val map = HashMap<String, String>()
            override fun get(key: String): String? = map[key]
            override fun put(vararg pairs: Pair<String, String?>) {
                pairs.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
        val accounts = AccountStore(memKv).apply { save("tok", "ref") }
        val local = object : RepoLocalStore {
            private val queues = HashMap<String, List<PendingProgress>>()
            override val pendingProgress: List<PendingProgress> get() = queues[accounts.activeId].orEmpty()
            override var recentSearches: List<String> = emptyList()
            override var autoRejected: List<String> = emptyList()
            override var autoFresh: Boolean = false
            override var queue: List<Episode> = emptyList()
            @Synchronized
            override fun updatePending(id: String, change: (List<PendingProgress>) -> List<PendingProgress>) {
                queues[id] = change(queues[id].orEmpty())
            }
            override fun dropAccount(id: String) { queues.remove(id) }
            override fun putCache(key: String, value: String) = Unit
            override fun getCache(key: String): Pair<String, Long>? = null
        }

        val uploadedPayloads = mutableListOf<String>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/playback-progress/update" -> {
                    uploadedPayloads += request.body.readUtf8()
                    MockResponse().setBody("{}")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val repo = Repository(XyzApi(accounts, base = base, webBase = base), local, accounts)
            val acc = accounts.activeId!!
            val epA = Episode("eA", "pA", "单集A", durationSec = 3600)

            // 1. P1 暂存后被 reconcileAndFlushPending 仲裁淘汰（手机已有更新的 2400s），随后旧上传任务拿锁 -> 零上传！
            val p1 = repo.stagePendingProgress(epA, 30, acc, 0L, -1)!!
            val outcome = repo.reconcileAndFlushPending(
                account = acc,
                knownRemoteMap = mapOf("eA" to (2400 to "2099-01-01T00:00:00.000Z")),
                knownQueriedEids = setOf("eA"),
            )
            assertEquals(1, outcome.dropped.size)
            assertTrue(outcome.uploaded.isEmpty())
            assertFalse(repo.uploadVerifiedProgress(p1, acc))
            assertTrue(uploadedPayloads.isEmpty())

            // 1b. 首次播放确认空基线（baseConfirmedEmpty=true）：即便车机本地时钟明显快于手机（手机时间 2020 年），真实补发仲裁也必须丢弃，零上传！
            val pZeroFastClock = repo.stagePendingProgress(epA, 55, acc, 0L, -1, baseConfirmedEmpty = true)!!
            val zeroOutcome = repo.reconcileAndFlushPending(
                account = acc,
                knownRemoteMap = mapOf("eA" to (1800 to "2020-01-01T00:00:00.000Z")),
                knownQueriedEids = setOf("eA"),
            )
            assertEquals(listOf(pZeroFastClock), zeroOutcome.dropped)
            assertTrue(zeroOutcome.uploaded.isEmpty())
            assertTrue(uploadedPayloads.isEmpty())

            // 2. 同集连续产生 P2(100s) -> P3(200s)，P2 不得覆盖 P3；P3 上传成功后再来推 P2 必须返回 false
            val p2 = repo.stagePendingProgress(epA, 100, acc, 1_000L, 50)!!
            val p3 = repo.stagePendingProgress(epA, 200, acc, 1_000L, 50)!!
            assertFalse(repo.uploadVerifiedProgress(p2, acc))
            assertTrue(repo.uploadVerifiedProgress(p3, acc))
            assertEquals(1, uploadedPayloads.size)
            assertTrue(uploadedPayloads[0].contains("\"progress\":200"))

            // 3. 真实并发：P1 HTTP 在途阻塞，期间暂存 P2 并启动 P2 等待 progressLock -> 放行 P1 后推进 P2 基线且 P2 随后以相同 id 成功上传！
            val p1InFlight = CountDownLatch(1)
            val releaseP1 = CountDownLatch(1)
            val concurrentPayloads = java.util.Collections.synchronizedList(mutableListOf<String>())
            val server2 = MockWebServer()
            server2.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val body = request.body.readUtf8()
                    concurrentPayloads += body
                    if (body.contains("\"progress\":300")) {
                        p1InFlight.countDown()
                        releaseP1.await(5, TimeUnit.SECONDS)
                    }
                    return MockResponse().setBody("{}")
                }
            }
            server2.start()
            try {
                val repo2 = Repository(XyzApi(accounts, base = server2.url("").toString().trimEnd('/'), webBase = server2.url("").toString().trimEnd('/')), local, accounts)
                val pFirst = repo2.stagePendingProgress(epA, 300, acc, 1_000L, 200)!!
                val job1 = async(Dispatchers.IO) { repo2.uploadVerifiedProgress(pFirst, acc) }
                assertTrue("P1 should reach MockWebServer", p1InFlight.await(3, TimeUnit.SECONDS))
                // P1 在途期间产生新拖动 P2，并立刻启动 P2 上传协程等待 progressLock
                val pSecond = repo2.stagePendingProgress(epA, 450, acc, 1_000L, 200)!!
                var observedP2BeforeUpload: PendingProgress? = null
                val job2 = async(Dispatchers.IO) {
                    repo2.uploadVerifiedProgress(pSecond, acc) {
                        // 在 progressLock 内、P2 发出前观测：P1 已把队列中 P2 的基线推进到 P1.playedAt 且保持 P2.id 不变
                        observedP2BeforeUpload = local.pendingProgress.singleOrNull { it.eid == "eA" }
                        true
                    }
                }
                delay(50)
                releaseP1.countDown()
                assertTrue(job1.await())
                assertTrue(job2.await())
                val p1UploadedTs = PlaybackSync.parseIsoMs(pFirst.playedAt)!!
                assertEquals(pSecond.id, observedP2BeforeUpload?.id)
                assertEquals(p1UploadedTs, observedP2BeforeUpload?.baseRemotePlayedAtMs)
                assertEquals(300, observedP2BeforeUpload?.baseRemoteProgressSec)
                assertEquals(2, concurrentPayloads.size)
                assertTrue(concurrentPayloads[0].contains("\"progress\":300"))
                assertTrue(concurrentPayloads[1].contains("\"progress\":450"))
                assertTrue(local.pendingProgress.isEmpty())
            } finally {
                server2.shutdown()
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun conflictNoticeDismissalAndActionStopRetryLoopWhileStayUnverifiedRetries() = runBlocking {
        val mainExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
        try {
            val epA = Episode("eA", "pA", "单集A", durationSec = 3600, audioUrl = "https://cdn.example/eA.m4a")
            val t1 = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
            val t2 = PlaybackSync.parseIsoMs("2026-12-17T09:00:00.000Z")!!
            val t3 = PlaybackSync.parseIsoMs("2026-12-17T10:00:00.000Z")!!

            val snapshotCalls = AtomicInteger(0)
            var snapshotProvider: suspend () -> Repository.RemoteSyncSnapshot = {
                Repository.RemoteSyncSnapshot(
                    latest = PlaybackSync.RemotePlayed(epA, 600, t2),
                    queriedEids = setOf("eA"),
                    rawProgressMap = mapOf("eA" to (600 to "2026-12-17T09:00:00.000Z")),
                )
            }
            val store = object : com.ryan.xyzcar.player.PlaybackCoordinator.Store {
                override val isLoggedIn = true
                override val isDemo = false
                override val activeAccountId = "accA"
                override var lastPlayed: com.ryan.xyzcar.data.LastPlayed? =
                    com.ryan.xyzcar.data.LastPlayed(epA, 1800_000L, savedAt = t1, remotePlayedAtMs = t1, remoteProgressSec = 1800, verified = true)
                override val pendingProgress: List<PendingProgress> = emptyList()
                override val speed = 1f
                override suspend fun ensurePlayable(ep: Episode, fast: Boolean) = ep
                override suspend fun episodeRemoteProgressFast(ep: Episode, account: String?): Pair<Int, Long>? = throw IOException("offline")
                override suspend fun remoteSyncSnapshot(currentEid: String?, account: String?): Repository.RemoteSyncSnapshot {
                    snapshotCalls.incrementAndGet()
                    return snapshotProvider()
                }
                override suspend fun reconcileAndFlushPending(
                    account: String?,
                    knownRemoteMap: Map<String, Pair<Int, String>>?,
                    knownQueriedEids: Set<String>?,
                    onConflicts: (Set<String>) -> Unit,
                ) = Repository.FlushOutcome()
                override fun stagePendingProgress(
                    ep: Episode,
                    progressSec: Int,
                    account: String?,
                    baseRemotePlayedAtMs: Long,
                    baseRemoteProgressSec: Int,
                    baseConfirmedEmpty: Boolean,
                ): PendingProgress? = null
                override suspend fun uploadVerifiedProgress(item: PendingProgress, account: String?, guard: () -> Boolean) = false
                override suspend fun markPlayed(ep: Episode, account: String?, guard: () -> Boolean) = Unit
                override fun recordLocalProgress(eid: String, progressSec: Int, durationSec: Int, finished: Boolean, manualOverride: Boolean) = Unit
                override fun resetHistoryMark(account: String?) = Unit
                override fun invalidateProgressCaches() = Unit
            }
            val engine = object : com.ryan.xyzcar.player.PlaybackCoordinator.Engine {
                override var isPlaying = true
                override var playWhenReady = true
                override var isIdle = false
                override var isEnded = false
                override var hasError = false
                override var mediaItemCount = 1
                override var currentEid: String? = "eA"
                override var currentPositionMs = 1800_000L
                override var currentSpeed = 1f
                override fun loadSilent(ep: Episode, positionMs: Long) { currentEid = ep.eid; currentPositionMs = positionMs }
                override fun seekSilent(positionMs: Long) { currentPositionMs = positionMs }
                override fun playEpisode(ep: Episode, positionMs: Long) { currentEid = ep.eid; currentPositionMs = positionMs; isPlaying = true; playWhenReady = true }
                override fun playCurrent(resetToZero: Boolean) { isPlaying = true; playWhenReady = true }
                override fun pauseInternal() { isPlaying = false; playWhenReady = false }
                override fun clearInternal() { currentEid = null; isPlaying = false; playWhenReady = false }
            }

            val coord = com.ryan.xyzcar.player.PlaybackCoordinator(
                store = store,
                ioScope = scope,
                mainScope = scope,
                retryDelaysMs = longArrayOf(120L, 120L, 120L, 120L),
            )
            withContext(mainDispatcher) {
                coord.onForeground()
                coord.attachEngine(engine)
            }

            // 1. 冲突提示弹出后启动重试循环；关闭提示后应立刻升级 UserOverride 并停止重试轮询
            val notice1 = kotlinx.coroutines.withTimeout(2_000L) {
                coord.notice.first { it != null }!!
            }
            val callsAfterDismiss = withContext(mainDispatcher) {
                coord.dismissNotice(notice1.id)
                assertEquals(com.ryan.xyzcar.player.WriteAuthority.UserOverride, coord.activeSession?.authority)
                snapshotCalls.get()
            }
            delay(300)
            assertEquals(callsAfterDismiss, snapshotCalls.get())

            // 2. 再次遇到冲突提示并通过 applyNoticeAction 采纳后，同样应立即停止重试轮询
            withContext(mainDispatcher) {
                coord.bindUnverifiedSession(epA, PlaybackSync.PlayOrigin.Resume, t1, 1800)
                snapshotProvider = {
                    Repository.RemoteSyncSnapshot(
                        latest = PlaybackSync.RemotePlayed(epA, 600, t3),
                        queriedEids = setOf("eA"),
                        rawProgressMap = mapOf("eA" to (600 to "2026-12-17T10:00:00.000Z")),
                    )
                }
                coord.onNetworkAvailable()
            }
            val notice2 = kotlinx.coroutines.withTimeout(2_000L) {
                coord.notice.first { it != null }!!
            }
            val callsAfterApply = withContext(mainDispatcher) {
                coord.applyNoticeAction(notice2.id)
                assertEquals(com.ryan.xyzcar.player.WriteAuthority.Verified, coord.activeSession?.authority)
                snapshotCalls.get()
            }
            delay(300)
            assertEquals(callsAfterApply, snapshotCalls.get())

            // 3. StayUnverified（缺服务端时间戳）不弹冲突提示，继续保持 Unverified 并按退避重试
            val callsBeforeStay = withContext(mainDispatcher) {
                coord.bindUnverifiedSession(epA, PlaybackSync.PlayOrigin.Resume, t1, 1800)
                snapshotProvider = {
                    Repository.RemoteSyncSnapshot(
                        latest = PlaybackSync.RemotePlayed(epA, 600, 0L),
                        queriedEids = setOf("eA"),
                        rawProgressMap = mapOf("eA" to (600 to "")),
                    )
                }
                val before = snapshotCalls.get()
                coord.onNetworkAvailable()
                before
            }
            kotlinx.coroutines.withTimeout(2_000L) {
                while (snapshotCalls.get() < callsBeforeStay + 2) delay(10)
            }
            withContext(mainDispatcher) {
                assertNull(coord.notice.value)
                assertEquals(com.ryan.xyzcar.player.WriteAuthority.Unverified, coord.activeSession?.authority)
                assertTrue("expected retry loop to keep polling on StayUnverified", snapshotCalls.get() >= callsBeforeStay + 2)
            }
        } finally {
            scope.cancel()
            mainExecutor.shutdownNow()
        }
    }

    private fun newMultiAccountFixture(vararg accountIds: String): Pair<AccountStore, RepoLocalStore> {
        val memKv = object : KeyValue {
            private val map = java.util.concurrent.ConcurrentHashMap<String, String>()
            override fun get(key: String): String? = map[key]
            override fun put(vararg pairs: Pair<String, String?>) {
                pairs.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
        memKv.put(
            "accounts" to accountIds.joinToString(","),
            "active" to accountIds.firstOrNull(),
        )
        accountIds.forEach { id ->
            memKv.put(
                "a.$id.access" to "tok-$id",
                "a.$id.refresh" to "ref-$id",
                "a.$id.uid" to "uid-$id",
            )
        }
        val accounts = AccountStore(memKv)
        val local = object : RepoLocalStore {
            private val queues = HashMap<String, List<PendingProgress>>()
            @Synchronized
            override fun updatePending(id: String, change: (List<PendingProgress>) -> List<PendingProgress>) {
                queues[id] = change(queues[id].orEmpty())
            }
            override val pendingProgress: List<PendingProgress>
                @Synchronized get() = queues[accounts.activeId].orEmpty()
            override var recentSearches: List<String> = emptyList()
            override var autoRejected: List<String> = emptyList()
            override var autoFresh: Boolean = false
            override var queue: List<Episode> = emptyList()
            @Synchronized
            override fun dropAccount(id: String) { queues.remove(id) }
            override fun putCache(key: String, value: String) = Unit
            override fun getCache(key: String): Pair<String, Long>? = null
        }
        return accounts to local
    }

    @Test
    fun switchAccountDoesNotBlockOnStalledAccountAUploadAndAllowsAccountBFlush() = runBlocking {
        val (accounts, local) = newMultiAccountFixture("acct_a", "acct_b")
        val acctAInFlight = CountDownLatch(1)
        val releaseAcctA = CountDownLatch(1)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val tok = request.getHeader("x-jike-access-token")
                return when (request.path) {
                    "/v1/playback-progress/update" -> {
                        if (tok == "tok-acct_a") {
                            acctAInFlight.countDown()
                            releaseAcctA.await(10, TimeUnit.SECONDS)
                        }
                        MockResponse().setBody("{}")
                    }
                    "/v1/playback-progress/list" -> MockResponse().setBody("""{"data":[]}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val repo = Repository(XyzApi(accounts, base = base, webBase = base), local, accounts)
            val epA = Episode("eA", "pA", "单集A", durationSec = 3600)
            val epB = Episode("eB", "pB", "单集B", durationSec = 3600)

            val itemA = repo.stagePendingProgress(epA, 320, "acct_a", 0L, -1)!!
            repo.stagePendingProgress(epB, 640, "acct_b", 0L, -1)!!

            val acctAJob = async(Dispatchers.IO) {
                runCatching { repo.uploadVerifiedProgress(itemA, "acct_a") }
            }
            assertTrue("Account A upload should reach MockWebServer", acctAInFlight.await(3, TimeUnit.SECONDS))

            val t0 = System.nanoTime()
            repo.switchAccount("acct_b")
            val switchMs = (System.nanoTime() - t0) / 1_000_000L
            assertTrue("switchAccount took ${switchMs}ms, expected < 1000ms", switchMs < 1_000L)
            assertEquals("acct_b", repo.accountId)

            // Account B must complete reconcileAndFlushPending while Account A's HTTP call is still stalled on server
            val bOutcome = repo.reconcileAndFlushPending("acct_b")
            assertEquals(listOf("eB"), bOutcome.uploaded.map { it.eid })
            assertEquals("Account A upload should still be stalled on server", 1L, releaseAcctA.count)

            // Account A's in-flight coroutine must have been cancelled by switchAccount without waiting for releaseAcctA
            val acctAResult = withTimeoutOrNull(1_500L) { acctAJob.await() }
            assertTrue("Account A upload should cancel promptly on switchAccount", acctAResult?.exceptionOrNull() is CancellationException)
        } finally {
            releaseAcctA.countDown()
            server.shutdown()
        }
    }

    @Test
    fun stalledMarkPlayedDoesNotBlockReconcileAndFlushPendingOnSameAccount() = runBlocking {
        val (accounts, local) = newMultiAccountFixture("acct_a")
        val markInFlight = CountDownLatch(1)
        val releaseMark = CountDownLatch(1)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/episode-played/create" -> {
                    markInFlight.countDown()
                    releaseMark.await(10, TimeUnit.SECONDS)
                    MockResponse().setBody("{}")
                }
                "/v1/playback-progress/list" -> MockResponse().setBody("""{"data":[]}""")
                "/v1/playback-progress/update" -> MockResponse().setBody("{}")
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val base = server.url("").toString().trimEnd('/')
            val repo = Repository(XyzApi(accounts, base = base, webBase = base), local, accounts)
            val epHist = Episode("eHist", "pHist", "历史单集", durationSec = 1800)
            val epPending = Episode("ePend", "pPend", "待补发单集", durationSec = 3600)
            repo.stagePendingProgress(epPending, 420, "acct_a", 0L, -1)!!

            val markJob = scope.async { repo.markPlayed(epHist, "acct_a") }
            assertTrue("markPlayed should reach MockWebServer", markInFlight.await(3, TimeUnit.SECONDS))

            val t0 = System.nanoTime()
            val outcome = repo.reconcileAndFlushPending("acct_a")
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L

            assertEquals(listOf("ePend"), outcome.uploaded.map { it.eid })
            assertEquals("markPlayed should still be stalled on server", 1L, releaseMark.count)
            assertTrue("reconcileAndFlushPending took ${elapsedMs}ms while markPlayed stalled, expected < 1500ms", elapsedMs < 1_500L)
            markJob.cancel()
        } finally {
            releaseMark.countDown()
            scope.cancel()
            server.shutdown()
        }
    }

    @Test
    fun overlappingUploadVerifiedProgressForSameAccountSerializeOnUploadLock() = runBlocking {
        val (accounts, local) = newMultiAccountFixture("acct_a")
        val firstInFlight = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val observedOrder = java.util.Collections.synchronizedList(mutableListOf<String>())
        var secondHitWhileFirstInFlight = false
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path != "/v1/playback-progress/update") return MockResponse().setResponseCode(404)
                val body = request.body.readUtf8()
                return when {
                    body.contains("\"eid\":\"e1\"") -> {
                        observedOrder += "e1"
                        firstInFlight.countDown()
                        releaseFirst.await(5, TimeUnit.SECONDS)
                        MockResponse().setBody("{}")
                    }
                    body.contains("\"eid\":\"e2\"") -> {
                        if (releaseFirst.count > 0) secondHitWhileFirstInFlight = true
                        observedOrder += "e2"
                        MockResponse().setBody("{}")
                    }
                    else -> MockResponse().setResponseCode(400)
                }
            }
        }
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val repo = Repository(XyzApi(accounts, base = base, webBase = base), local, accounts)
            val p1 = repo.stagePendingProgress(Episode("e1", "p1", "单集1", durationSec = 3600), 120, "acct_a", 0L, -1)!!
            val p2 = repo.stagePendingProgress(Episode("e2", "p2", "单集2", durationSec = 3600), 240, "acct_a", 0L, -1)!!

            val job1 = async(Dispatchers.IO) { repo.uploadVerifiedProgress(p1, "acct_a") }
            assertTrue("first upload should reach MockWebServer", firstInFlight.await(3, TimeUnit.SECONDS))

            val job2 = async(Dispatchers.IO) { repo.uploadVerifiedProgress(p2, "acct_a") }
            delay(80)
            assertEquals("second upload must wait on same-account uploadLock", listOf("e1"), observedOrder.toList())

            releaseFirst.countDown()
            assertTrue(job1.await())
            assertTrue(job2.await())
            assertFalse("second upload must never overtake first upload", secondHitWhileFirstInFlight)
            assertEquals(listOf("e1", "e2"), observedOrder.toList())
            assertTrue(local.pendingProgress.isEmpty())
        } finally {
            releaseFirst.countDown()
            server.shutdown()
        }
    }

    @Test
    fun chunkedSyncRetryInReconcileCancelsImmediatelyOnSwitchAccount() = runBlocking {
        val (accounts, local) = newMultiAccountFixture("acct_a", "acct_b")
        val listInFlight = CountDownLatch(1)
        val releaseList = CountDownLatch(1)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/playback-progress/list" -> {
                    listInFlight.countDown()
                    releaseList.await(10, TimeUnit.SECONDS)
                    MockResponse().setBody("""{"data":[]}""")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val repo = Repository(XyzApi(accounts, base = base, webBase = base), local, accounts)
            repo.stagePendingProgress(Episode("eA", "pA", "单集A", durationSec = 3600), 180, "acct_a", 0L, -1)!!

            val flushJob = async(Dispatchers.IO) {
                runCatching { repo.reconcileAndFlushPending("acct_a") }
            }
            assertTrue("progressWithTime should reach MockWebServer", listInFlight.await(3, TimeUnit.SECONDS))

            val t0 = System.nanoTime()
            repo.switchAccount("acct_b")
            val result = withTimeoutOrNull(1_500L) { flushJob.await() }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L

            assertTrue("reconcileAndFlushPending should cancel promptly on switchAccount", result?.exceptionOrNull() is CancellationException)
            assertEquals("list request should still be stalled on server", 1L, releaseList.count)
            assertTrue("cancellation took ${elapsedMs}ms, expected < 1500ms", elapsedMs < 1_500L)
        } finally {
            releaseList.countDown()
            server.shutdown()
        }
    }

    @Test
    fun callerTimeoutCancelsInFlightUploadAndUploadLockWaitPromptly() = runBlocking {
        val (accounts, local) = newMultiAccountFixture("acct_a")
        val firstInFlight = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val secondRunInFlight = CountDownLatch(1)
        val releaseSecondRun = CountDownLatch(1)
        val updateCalls = AtomicInteger(0)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path != "/v1/playback-progress/update") return MockResponse().setResponseCode(404)
                val n = updateCalls.incrementAndGet()
                if (n == 1) {
                    firstInFlight.countDown()
                    releaseFirst.await(10, TimeUnit.SECONDS)
                } else {
                    secondRunInFlight.countDown()
                    releaseSecondRun.await(10, TimeUnit.SECONDS)
                }
                return MockResponse().setBody("{}")
            }
        }
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val repo = Repository(XyzApi(accounts, base = base, webBase = base), local, accounts)
            val p1 = repo.stagePendingProgress(Episode("e1", "p1", "单集1", durationSec = 3600), 120, "acct_a", 0L, -1)!!
            val p2 = repo.stagePendingProgress(Episode("e2", "p2", "单集2", durationSec = 3600), 240, "acct_a", 0L, -1)!!

            // 1) Caller timeout while HTTP call is in-flight must abort promptly
            val t0 = System.nanoTime()
            val timedOutHttp = withTimeoutOrNull(250L) {
                repo.uploadVerifiedProgress(p1, "acct_a")
            }
            val httpCancelMs = (System.nanoTime() - t0) / 1_000_000L
            assertTrue("first upload should have reached server", firstInFlight.await(1, TimeUnit.SECONDS))
            assertEquals("caller timeout should abort in-flight HTTP", null, timedOutHttp)
            assertEquals("server handler should still be stalled", 1L, releaseFirst.count)
            assertTrue("caller timeout took ${httpCancelMs}ms, expected < 1500ms", httpCancelMs < 1_500L)

            // 2) Caller timeout while waiting on same-account uploadLock must abort promptly without cancelling the holder
            val holderJob = async(Dispatchers.IO) { repo.uploadVerifiedProgress(p1, "acct_a") }
            assertTrue("holder upload should reach server", secondRunInFlight.await(3, TimeUnit.SECONDS))

            val t1 = System.nanoTime()
            val timedOutLock = withTimeoutOrNull(200L) {
                repo.uploadVerifiedProgress(p2, "acct_a")
            }
            val lockCancelMs = (System.nanoTime() - t1) / 1_000_000L
            assertEquals("caller timeout should abort uploadLock wait", null, timedOutLock)
            assertTrue("lock wait timeout took ${lockCancelMs}ms, expected < 1500ms", lockCancelMs < 1_500L)

            releaseSecondRun.countDown()
            assertTrue("holder upload should complete normally after waiter timed out", holderJob.await())
        } finally {
            releaseFirst.countDown()
            releaseSecondRun.countDown()
            server.shutdown()
        }
    }

    @Test
    fun expectedAccountBindingPreventsCrossAccountProgressUpload() = runBlocking {
        val (accounts, local) = newMultiAccountFixture("acct_a", "acct_b")
        val seenTokensForAcctA = java.util.Collections.synchronizedList(mutableListOf<String>())
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/v1/playback-progress/update") {
                    val body = request.body.readUtf8()
                    if (body.contains("\"eid\":\"eA\"")) {
                        seenTokensForAcctA += request.getHeader("x-jike-access-token").orEmpty()
                    }
                    return MockResponse().setBody("{}")
                }
                return MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val api = XyzApi(accounts, base = base, webBase = base)
            val repo = Repository(api, local, accounts)
            val itemA = repo.stagePendingProgress(Episode("eA", "pA", "单集A", durationSec = 3600), 300, "acct_a", 0L, -1)!!

            // Once switched to acct_b, an API call bound to acct_a must fail with AccountSwitchedException and send 0 HTTP requests
            repo.switchAccount("acct_b")
            val result = runCatching { api.updateProgress(listOf(itemA), expectedAccount = "acct_a") }
            assertTrue("expected AccountSwitchedException, got $result", result.exceptionOrNull() is AccountSwitchedException)
            assertEquals("no request for eA should be sent after switchAccount", 0, server.requestCount)
            assertTrue("eA must never be uploaded with Account B's token", seenTokensForAcctA.none { it == "tok-acct_b" })
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun concurrentUploadVerifiedProgressCannotRaceAheadOfReconcileConflictRevocation() = runBlocking {
        val (accounts, local) = newMultiAccountFixture("acct_a")
        val listInFlight = CountDownLatch(1)
        val releaseList = CountDownLatch(1)
        val updateCalls = AtomicInteger(0)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/playback-progress/list" -> {
                    listInFlight.countDown()
                    releaseList.await(10, TimeUnit.SECONDS)
                    // Phone progressed further than local base -> conflict!
                    MockResponse().setBody("""{"data":[{"eid":"e1","progress":900,"playedAt":"2026-12-20T12:00:00.000Z"}]}""")
                }
                "/v1/playback-progress/update" -> {
                    updateCalls.incrementAndGet()
                    MockResponse().setBody("{}")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val repo = Repository(XyzApi(accounts, base = base, webBase = base), local, accounts)
            val p1 = repo.stagePendingProgress(
                ep = Episode("e1", "p1", "单集1", durationSec = 3600),
                progressSec = 300,
                account = "acct_a",
                baseRemotePlayedAtMs = 1_700_000_000_000L,
                baseRemoteProgressSec = 100,
            )!!

            val conflicts = java.util.Collections.synchronizedSet(HashSet<String>())
            val flushJob = async(Dispatchers.IO) {
                repo.reconcileAndFlushPending("acct_a", onConflicts = { conflicts += it })
            }
            assertTrue("reconcileAndFlushPending should start remote list query", listInFlight.await(3, TimeUnit.SECONDS))

            val realtimeJob = async(Dispatchers.IO) {
                repo.uploadVerifiedProgress(p1, "acct_a")
            }
            delay(80)
            assertEquals("real-time upload must wait behind reconcileAndFlushPending", 0, updateCalls.get())

            releaseList.countDown()
            val outcome = flushJob.await()
            val realtimeUploaded = realtimeJob.await()

            assertEquals("conflict on e1 must be reported via onConflicts", setOf("e1"), conflicts.toSet())
            assertEquals(listOf("e1"), outcome.dropped.map { it.eid })
            assertTrue("conflicted record must not be uploaded by reconcile", outcome.uploaded.isEmpty())
            assertFalse("real-time upload must see record dropped and return false", realtimeUploaded)
            assertEquals("no update request should be sent for conflicted record", 0, updateCalls.get())
            assertTrue(local.pendingProgress.isEmpty())
        } finally {
            releaseList.countDown()
            server.shutdown()
        }
    }

    @Test
    fun concurrentMarkPlayedForSameAccountSerializesInOrderAndRechecksGuard() = runBlocking {
        val (accounts, local) = newMultiAccountFixture("acct_a")
        val firstInFlight = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val observedOrder = java.util.Collections.synchronizedList(mutableListOf<String>())
        var secondHitWhileFirstInFlight = false
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path != "/v1/episode-played/create") return MockResponse().setResponseCode(404)
                val body = request.body.readUtf8()
                return when {
                    body.contains("\"eid\":\"e1\"") -> {
                        observedOrder += "e1"
                        firstInFlight.countDown()
                        releaseFirst.await(5, TimeUnit.SECONDS)
                        MockResponse().setBody("{}")
                    }
                    body.contains("\"eid\":\"e2\"") -> {
                        if (releaseFirst.count > 0) secondHitWhileFirstInFlight = true
                        observedOrder += "e2"
                        MockResponse().setBody("{}")
                    }
                    body.contains("\"eid\":\"e3\"") -> {
                        observedOrder += "e3"
                        MockResponse().setBody("{}")
                    }
                    else -> MockResponse().setResponseCode(400)
                }
            }
        }
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val repo = Repository(XyzApi(accounts, base = base, webBase = base), local, accounts)
            val ep1 = Episode("e1", "p1", "单集1", durationSec = 1800)
            val ep2 = Episode("e2", "p2", "单集2", durationSec = 1800)
            val ep3 = Episode("e3", "p3", "单集3", durationSec = 1800)
            val allowThird = java.util.concurrent.atomic.AtomicBoolean(true)

            val job1 = async(Dispatchers.IO) { repo.markPlayed(ep1, "acct_a") }
            assertTrue("first markPlayed should reach server", firstInFlight.await(3, TimeUnit.SECONDS))

            val job2 = async(Dispatchers.IO) { repo.markPlayed(ep2, "acct_a") }
            val job3 = async(Dispatchers.IO) { repo.markPlayed(ep3, "acct_a") { allowThird.get() } }
            delay(80)
            assertEquals("second markPlayed must wait on per-account historyLock", listOf("e1"), observedOrder.toList())

            // Invalidate guard for ep3 while it is queued on historyLock
            allowThird.set(false)
            releaseFirst.countDown()

            job1.await()
            job2.await()
            job3.await()

            assertFalse("second markPlayed must not overtake first", secondHitWhileFirstInFlight)
            assertEquals("e1 then e2 in order, e3 skipped by re-checked guard", listOf("e1", "e2"), observedOrder.toList())

            // Dedupe marker must reflect e2 (last completed markPlayed), so repeating ep2 sends no request
            repo.markPlayed(ep2, "acct_a")
            assertEquals("duplicate ep2 should be deduped", listOf("e1", "e2"), observedOrder.toList())
        } finally {
            releaseFirst.countDown()
            server.shutdown()
        }
    }

    @Test
    fun syncReadPathsBindExpectedAccountDuringBuildWindow() = runBlocking {
        val (accounts, local) = newMultiAccountFixture("acct_a", "acct_b")
        val seenTokens = java.util.Collections.synchronizedList(mutableListOf<String>())
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seenTokens += "${request.path}:${request.getHeader("x-jike-access-token").orEmpty()}"
                return MockResponse().setBody("""{"data":[]}""")
            }
        }
        server.start()
        val lockHeld = CountDownLatch(1)
        val releaseLock = CountDownLatch(1)
        try {
            val base = server.url("").toString().trimEnd('/')
            val api = XyzApi(accounts, base = base, webBase = base)
            val repo = Repository(api, local, accounts)
            val ep = Episode("e1", "p1", "单集1", durationSec = 1800)

            // Hold refreshLock so sync read calls pass outer guard() and suspend inside XyzApi.buildBound()
            val switchJob = async(Dispatchers.IO) {
                api.withAuthLock {
                    lockHeld.countDown()
                    releaseLock.await(5, TimeUnit.SECONDS)
                    accounts.activate("acct_b")
                }
            }
            assertTrue("authLock should be acquired", lockHeld.await(3, TimeUnit.SECONDS))

            val fastJob = async(Dispatchers.IO) { runCatching { repo.episodeRemoteProgressFast(ep, "acct_a") } }
            val snapJob = async(Dispatchers.IO) { runCatching { repo.remoteSyncSnapshot("e1", "acct_a") } }
            delay(80)

            releaseLock.countDown()
            switchJob.await()

            val fastRes = fastJob.await()
            val snapRes = snapJob.await()
            assertTrue("episodeRemoteProgressFast must fail with AccountSwitchedException, got $fastRes", fastRes.exceptionOrNull() is AccountSwitchedException)
            assertTrue("remoteSyncSnapshot must fail with AccountSwitchedException, got $snapRes", snapRes.exceptionOrNull() is AccountSwitchedException)
            assertEquals("no sync read request should be sent with acct_b credentials", emptyList<String>(), seenTokens.toList())
        } finally {
            releaseLock.countDown()
            server.shutdown()
        }
    }

    @Test
    fun syncReadPathsAbortOnAccountSwitchDuring401RetryWindow() = runBlocking {
        // 1) episodeRemoteProgressFast: 401 -> refresh in flight -> account switched to acct_b before retry buildBound
        run {
            val (accounts, local) = newMultiAccountFixture("acct_a", "acct_b")
            val progressTokens = java.util.Collections.synchronizedList(mutableListOf<String>())
            val server = MockWebServer()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                    "/v1/playback-progress/list" -> {
                        progressTokens += request.getHeader("x-jike-access-token").orEmpty()
                        if (progressTokens.size == 1) MockResponse().setResponseCode(401)
                        else MockResponse().setBody("""{"data":[]}""")
                    }
                    "/app_auth_tokens.refresh" -> {
                        accounts.activate("acct_b")
                        MockResponse()
                            .addHeader("x-jike-access-token", "tok-acct_a-new")
                            .addHeader("x-jike-refresh-token", "ref-acct_a-new")
                            .setBody("{}")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
            server.start()
            try {
                val base = server.url("").toString().trimEnd('/')
                val repo = Repository(XyzApi(accounts, base = base, webBase = base), local, accounts)
                val ep = Episode("e1", "p1", "单集1", durationSec = 1800)

                val res = runCatching { repo.episodeRemoteProgressFast(ep, "acct_a") }
                assertTrue("expected AccountSwitchedException on 401 retry, got $res", res.exceptionOrNull() is AccountSwitchedException)
                assertEquals("only initial acct_a attempt should be sent", listOf("tok-acct_a"), progressTokens.toList())
            } finally {
                server.shutdown()
            }
        }

        // 2) remoteSyncSnapshot (history): 401 -> refresh in flight -> account switched to acct_b before retry buildBound
        run {
            val (accounts, local) = newMultiAccountFixture("acct_a", "acct_b")
            val historyTokens = java.util.Collections.synchronizedList(mutableListOf<String>())
            val server = MockWebServer()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                    "/v1/episode-played/list-history" -> {
                        historyTokens += request.getHeader("x-jike-access-token").orEmpty()
                        if (historyTokens.size == 1) MockResponse().setResponseCode(401)
                        else MockResponse().setBody("""{"data":[]}""")
                    }
                    "/app_auth_tokens.refresh" -> {
                        accounts.activate("acct_b")
                        MockResponse()
                            .addHeader("x-jike-access-token", "tok-acct_a-new")
                            .addHeader("x-jike-refresh-token", "ref-acct_a-new")
                            .setBody("{}")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
            server.start()
            try {
                val base = server.url("").toString().trimEnd('/')
                val repo = Repository(XyzApi(accounts, base = base, webBase = base), local, accounts)

                val res = runCatching { repo.remoteSyncSnapshot(currentEid = null, account = "acct_a") }
                assertTrue("expected AccountSwitchedException on history 401 retry, got $res", res.exceptionOrNull() is AccountSwitchedException)
                assertEquals("only initial acct_a history attempt should be sent", listOf("tok-acct_a"), historyTokens.toList())
            } finally {
                server.shutdown()
            }
        }
    }

    @Test
    fun rapidSwitchABAMarkPlayedDoesNotFalseDedupeSecondA() = runBlocking {
        val (accounts, local) = newMultiAccountFixture("acct_a")
        val bInFlight = CountDownLatch(1)
        val releaseB = CountDownLatch(1)
        val observedOrder = java.util.Collections.synchronizedList(mutableListOf<String>())
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path != "/v1/episode-played/create") return MockResponse().setResponseCode(404)
                val body = request.body.readUtf8()
                return when {
                    body.contains("\"eid\":\"eA\"") -> {
                        observedOrder += "eA"
                        MockResponse().setBody("{}")
                    }
                    body.contains("\"eid\":\"eB\"") -> {
                        observedOrder += "eB"
                        bInFlight.countDown()
                        releaseB.await(5, TimeUnit.SECONDS)
                        MockResponse().setBody("{}")
                    }
                    else -> MockResponse().setResponseCode(400)
                }
            }
        }
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val repo = Repository(XyzApi(accounts, base = base, webBase = base), local, accounts)
            val epA = Episode("eA", "pA", "单集A", durationSec = 1800)
            val epB = Episode("eB", "pB", "单集B", durationSec = 1800)
            val activeEid = java.util.concurrent.atomic.AtomicReference("eA")

            // 1. Report A -> lastHistoryEid = eA
            repo.markPlayed(epA, "acct_a") { activeEid.get() == "eA" }
            assertEquals(listOf("eA"), observedOrder.toList())

            // 2. Switch to B; B reaches server and stalls before response returns
            activeEid.set("eB")
            val jobB = async(Dispatchers.IO) { repo.markPlayed(epB, "acct_a") { activeEid.get() == "eB" } }
            assertTrue("B markPlayed should reach server", bInFlight.await(3, TimeUnit.SECONDS))

            // 3. Rapidly switch back to A while B's response is still in flight (B's guard is now false)
            activeEid.set("eA")
            val jobA2 = async(Dispatchers.IO) { repo.markPlayed(epA, "acct_a") { activeEid.get() == "eA" } }
            delay(50)

            // 4. B returns 200 and must update lastHistoryEid to eB even though B's session guard is false,
            //    so queued A2 is not falsely deduped and reports eA again
            releaseB.countDown()
            jobB.await()
            jobA2.await()

            assertEquals("server history must receive A -> B -> A without false dedupe", listOf("eA", "eB", "eA"), observedOrder.toList())
        } finally {
            releaseB.countDown()
            server.shutdown()
        }
    }

    @Test
    fun reconcileAndFlushPendingDoesNotReportConcurrentlyStagedUnqueriedPendingAsHeld() = runBlocking {
        val (accounts, local) = newMultiAccountFixture("acct_a")
        val listInFlight = CountDownLatch(1)
        val releaseList = CountDownLatch(1)
        val errListInFlight = CountDownLatch(1)
        val errReleaseList = CountDownLatch(1)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/playback-progress/list" -> {
                    listInFlight.countDown()
                    releaseList.await(5, TimeUnit.SECONDS)
                    MockResponse().setBody("""{"data":[{"eid":"eOld","progress":80,"playedAt":"2026-12-17T08:00:00.000Z"}]}""")
                }
                "/v1/playback-progress/update" -> MockResponse().setBody("{}")
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val repo = Repository(XyzApi(accounts, base = base, webBase = base), local, accounts)
            val t1 = PlaybackSync.parseIsoMs("2026-12-17T08:00:00.000Z")!!
            repo.stagePendingProgress(Episode("eOld", "pOld", "旧集", durationSec = 1800), 100, "acct_a", t1, 80)

            val conflicts = mutableSetOf<String>()
            val flushJob = async(Dispatchers.IO) {
                repo.reconcileAndFlushPending("acct_a", onConflicts = { conflicts += it })
            }
            assertTrue("eOld backfill should reach server", listInFlight.await(3, TimeUnit.SECONDS))

            // Stage an unqueried newly verified episode eB while eOld backfill is in flight
            repo.stagePendingProgress(Episode("eB", "pB", "新集B", durationSec = 1800), 360, "acct_a", t1, 300)
            releaseList.countDown()

            val outcome = flushJob.await()
            assertEquals(listOf("eOld"), outcome.uploaded.map { it.eid })
            assertTrue("unqueried eB must not be included in FlushOutcome.held", outcome.held.isEmpty())
            assertTrue("unqueried eB must not be reported in onConflicts", conflicts.isEmpty())
            assertEquals("unqueried eB must remain in local pending queue", listOf("eB"), local.pendingProgress.map { it.eid })

            // Error path: backfill fails for eOld2 while eC is staged concurrently -> eC must still not be in held
            local.updatePending("acct_a") { emptyList() }
            repo.stagePendingProgress(Episode("eOld2", "pOld2", "旧集2", durationSec = 1800), 100, "acct_a", t1, 80)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    errListInFlight.countDown()
                    errReleaseList.await(5, TimeUnit.SECONDS)
                    return MockResponse().setResponseCode(500)
                }
            }
            val errFlushJob = async(Dispatchers.IO) { repo.reconcileAndFlushPending("acct_a") }
            assertTrue("eOld2 backfill should reach server", errListInFlight.await(3, TimeUnit.SECONDS))
            repo.stagePendingProgress(Episode("eC", "pC", "新集C", durationSec = 1800), 200, "acct_a", t1, 150)
            errReleaseList.countDown()

            val errOutcome = errFlushJob.await()
            assertEquals(listOf("eOld2"), errOutcome.held.map { it.eid })
            assertTrue("concurrently staged eC must not be in error FlushOutcome.held", errOutcome.held.none { it.eid == "eC" })
            assertTrue("eC must remain in local pending queue", local.pendingProgress.any { it.eid == "eC" })
        } finally {
            releaseList.countDown()
            errReleaseList.countDown()
            server.shutdown()
        }
    }
}
