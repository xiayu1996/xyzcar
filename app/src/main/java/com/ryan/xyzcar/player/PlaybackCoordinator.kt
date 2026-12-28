package com.ryan.xyzcar.player

import android.os.SystemClock
import com.ryan.xyzcar.data.DebugLog
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.LastPlayed
import com.ryan.xyzcar.data.LocalStore
import com.ryan.xyzcar.data.PendingProgress
import com.ryan.xyzcar.data.PlaybackSync
import com.ryan.xyzcar.data.PlaybackSync.PlayOrigin
import com.ryan.xyzcar.data.PlaybackSync.ReconcileAction
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.data.TokenStore
import com.ryan.xyzcar.data.isCompletedAt
import com.ryan.xyzcar.data.api.AccountSwitchedException
import com.ryan.xyzcar.data.api.isRetryableSyncError
import com.ryan.xyzcar.ui.Fmt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class WriteAuthority {
    /** 尚未完成云端对账：禁止上报进度、禁止写 pending、禁止顶置历史、禁止覆写可信 LastPlayed */
    Unverified,
    /** 已与云端对齐（或查证云端无冲突） */
    Verified,
    /** 用户明确拖动进度条或点击章节/时间戳接管进度 */
    UserOverride,
}

data class PlaybackSession(
    val accountId: String?,
    val accountEpoch: Long,
    val sessionId: Long,
    val eid: String,
    val episode: Episode,
    val origin: PlayOrigin,
    val authority: WriteAuthority,
    val remotePlayedAtMs: Long = 0L,
    val remoteProgressSec: Int = -1,
    /** 首次播放明确查证云端无记录，用于在车机时钟偏快时也能识别手机新进度并阻断补发覆盖 */
    val remoteConfirmedEmpty: Boolean = false,
    /** 不可复活的写授权代次：每次撤权即永久作废，即使同 sessionId 经 AutoSeek 重新授权也不复活旧 P2 */
    val writeEpoch: Long = 0L,
)

/** 顶层轻提示事件（底栏与全屏播放页共用，不被遮挡，绑定账号代次、会话与写授权代次防错触） */
data class SyncNotice(
    val id: Long,
    val accountEpoch: Long,
    val sessionId: Long,
    val message: String,
    val actionLabel: String? = null,
    val action: Action? = null,
    val durationMs: Long = 4_000L,
    val writeEpoch: Long = 0L,
    val currentRemotePlayedAtMs: Long = 0L,
    val currentRemoteProgressSec: Int = -1,
    val currentRemoteConfirmedEmpty: Boolean = false,
) {
    sealed interface Action {
        data class SwitchEpisode(val episode: Episode, val positionMs: Long, val playedAtMs: Long) : Action
        data class SeekEarlier(val eid: String, val positionMs: Long, val playedAtMs: Long, val serverSec: Int) : Action
        data object RetryPlayback : Action
    }
}

/** 播放错误状态：绑定出错时的 (accountEpoch, sessionId, eid)，静默切集或切账号立即失效 */
data class PlaybackErrorState(
    val accountEpoch: Long,
    val sessionId: Long,
    val eid: String?,
    val message: String,
)

/**
 * 进程级唯一播放与多端同步协调器（服务侧架构）：
 * - 统一收口 App UI、列表、队列、AutoNext、方向盘媒体键与系统媒体卡片的所有起播意图
 * - 持有 accountSwitching + accountEpoch + engineEpoch + intentId，消除跨账号、跨引擎与慢请求竞态
 * - 单飞复用历史同步并严格按 queriedEids 与统一 canAuthorize() 守卫授予写权限
 * - 联网仲裁冲突时立即降级活跃会话并纠偏，彻底杜绝旧会话或旧 pending 反杀手机进度
 */
class PlaybackCoordinator(
    private val store: Store,
    private val ioScope: CoroutineScope,
    private val mainScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + com.ryan.xyzcar.CrashLog.guard("playback")),
    private val clockElapsedMs: () -> Long = SystemClock::elapsedRealtime,
    private val retryDelaysMs: LongArray = DEFAULT_RETRY_LOOP_MS,
) {
    constructor(
        repo: Repository,
        local: LocalStore,
        tokens: TokenStore,
        ioScope: CoroutineScope,
        mainScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + com.ryan.xyzcar.CrashLog.guard("playback")),
        clockElapsedMs: () -> Long = SystemClock::elapsedRealtime,
    ) : this(DefaultStore(repo, local, tokens), ioScope, mainScope, clockElapsedMs)

    /** 可替换数据访问边界，供 JVM 并发状态机单元测试精确控制时序 */
    interface Store {
        val isLoggedIn: Boolean
        val isDemo: Boolean
        val activeAccountId: String?
        var lastPlayed: LastPlayed?
        val pendingProgress: List<PendingProgress>
        val speed: Float
        suspend fun ensurePlayable(ep: Episode, fast: Boolean = false): Episode
        suspend fun episodeRemoteProgressFast(ep: Episode, account: String?): Pair<Int, Long>?
        suspend fun remoteSyncSnapshot(currentEid: String?, account: String?): Repository.RemoteSyncSnapshot
        suspend fun reconcileAndFlushPending(
            account: String?,
            knownRemoteMap: Map<String, Pair<Int, String>>?,
            knownQueriedEids: Set<String>?,
            onConflicts: (Set<String>) -> Unit = {},
        ): Repository.FlushOutcome
        fun stagePendingProgress(
            ep: Episode,
            progressSec: Int,
            account: String?,
            baseRemotePlayedAtMs: Long,
            baseRemoteProgressSec: Int,
            baseConfirmedEmpty: Boolean = false,
        ): PendingProgress?
        suspend fun uploadVerifiedProgress(item: PendingProgress, account: String?, guard: () -> Boolean): Boolean
        suspend fun markPlayed(ep: Episode, account: String?, guard: () -> Boolean)
        fun recordLocalProgress(
            eid: String,
            progressSec: Int,
            durationSec: Int,
            finished: Boolean = false,
            manualOverride: Boolean = false,
        )
        fun resetHistoryMark(account: String?)
        fun invalidateProgressCaches()
        fun knownRemoteBaseline(eid: String): Repository.RemoteBaseline? = null
    }

    private class DefaultStore(
        private val repo: Repository,
        private val local: LocalStore,
        private val tokens: TokenStore,
    ) : Store {
        override val isLoggedIn: Boolean get() = repo.isLoggedIn
        override val isDemo: Boolean get() = repo.demo
        override val activeAccountId: String? get() = tokens.activeId
        override var lastPlayed: LastPlayed?
            get() = local.lastPlayed
            set(v) { local.lastPlayed = v }
        override val pendingProgress: List<PendingProgress> get() = local.pendingProgress
        override val speed: Float get() = local.speed
        override suspend fun ensurePlayable(ep: Episode, fast: Boolean): Episode = repo.ensurePlayable(ep, fast = fast)
        override suspend fun episodeRemoteProgressFast(ep: Episode, account: String?): Pair<Int, Long>? =
            repo.episodeRemoteProgressFast(ep, account)
        override suspend fun remoteSyncSnapshot(currentEid: String?, account: String?): Repository.RemoteSyncSnapshot =
            repo.remoteSyncSnapshot(currentEid, account)
        override suspend fun reconcileAndFlushPending(
            account: String?,
            knownRemoteMap: Map<String, Pair<Int, String>>?,
            knownQueriedEids: Set<String>?,
            onConflicts: (Set<String>) -> Unit,
        ): Repository.FlushOutcome = repo.reconcileAndFlushPending(account, knownRemoteMap, knownQueriedEids, onConflicts)
        override fun stagePendingProgress(
            ep: Episode,
            progressSec: Int,
            account: String?,
            baseRemotePlayedAtMs: Long,
            baseRemoteProgressSec: Int,
            baseConfirmedEmpty: Boolean,
        ): PendingProgress? = repo.stagePendingProgress(
            ep = ep,
            progressSec = progressSec,
            account = account,
            baseRemotePlayedAtMs = baseRemotePlayedAtMs,
            baseRemoteProgressSec = baseRemoteProgressSec,
            baseConfirmedEmpty = baseConfirmedEmpty,
        )
        override suspend fun uploadVerifiedProgress(item: PendingProgress, account: String?, guard: () -> Boolean): Boolean =
            repo.uploadVerifiedProgress(item, account, guard)
        override suspend fun markPlayed(ep: Episode, account: String?, guard: () -> Boolean) =
            repo.markPlayed(ep, account, guard)
        override fun recordLocalProgress(
            eid: String,
            progressSec: Int,
            durationSec: Int,
            finished: Boolean,
            manualOverride: Boolean,
        ) = repo.recordLocalProgress(eid, progressSec, durationSec, finished, manualOverride, force = true)
        override fun resetHistoryMark(account: String?) = repo.resetHistoryMark(account)
        override fun invalidateProgressCaches() { repo.invalidateProgressCaches() }
        override fun knownRemoteBaseline(eid: String): Repository.RemoteBaseline? = repo.knownRemoteBaseline(eid)
    }

    enum class ManualPlayedResult {
        Synced,
        QueuedOffline,
        Failed,
    }

    interface Engine {
        val isPlaying: Boolean
        val playWhenReady: Boolean
        val isIdle: Boolean
        val isEnded: Boolean
        val hasError: Boolean
        val mediaItemCount: Int
        val currentEid: String?
        val currentPositionMs: Long
        val currentSpeed: Float
        /** 在协调器覆盖 activeSession 前触发，确保异步解锁后的上一集也能精准暂存末段进度 */
        fun flushBeforeSwitch(nextEid: String) {}
        fun loadSilent(ep: Episode, positionMs: Long)
        fun seekSilent(positionMs: Long)
        fun playEpisode(ep: Episode, positionMs: Long)
        fun playCurrent(resetToZero: Boolean)
        fun pauseInternal()
        /** 静默暂停（并可选定位）：不触发暂停落盘/上报，清空未提交脏标记与拖动防抖任务 */
        fun pauseSilent(positionMs: Long? = null) {
            pauseInternal()
            if (positionMs != null) seekSilent(positionMs)
        }
        fun clearInternal()
    }

    private var engine: Engine? = null
    private var engineEpoch = 0L

    private var accountEpoch = 1L
    private var accountSwitching = false
    val isAccountSwitching: Boolean get() = accountSwitching
    private var intentId = 0L
    private var resolvingIntentId: Long? = null
    private var userMutationSeq = 0L
    /** 单集操作代次：防异步补全元数据期间用户点播 / 拖动 / 再次切换同一集时被旧回调覆盖 */
    private val episodeOpSeq = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private fun bumpEpisodeOpSeq(eid: String?): Long {
        if (eid.isNullOrEmpty()) return 0L
        return episodeOpSeq.compute(eid) { _, prev -> (prev ?: 0L) + 1L } ?: 1L
    }
    /** 暂停态拖动防抖保护截止时间（单调时钟），防 1.5s 防抖期内被新同步覆盖用户刚拖动的位置 */
    private var userSeekProtectUntilMs = 0L
    private var nextSessionId = 0L
    private var nextWriteEpoch = 0L
    private var nextUploadSeq = 0L
    private val revokedWriteEpochs = java.util.Collections.synchronizedSet(HashSet<Long>())
    private data class InFlightWriteMeta(
        val accountEpoch: Long,
        val writeEpoch: Long,
        val eid: String,
        val authority: WriteAuthority,
        val remotePlayedAtMs: Long,
    )
    private val inFlightWrites = java.util.concurrent.ConcurrentHashMap<Long, InFlightWriteMeta>()
    private var nextNoticeId = 0L

    @Volatile
    private var _activeSession: PlaybackSession? = null

    /** 当前播放会话及其写权限（权威来源） */
    val activeSession: PlaybackSession?
        get() = _activeSession

    /** 统一更新活跃会话：一旦会话、写授权代次或写权限发生变化，立即清理已失效的冲突提示与旧播放错误 */
    private fun setActiveSession(next: PlaybackSession?) {
        val prev = _activeSession
        _activeSession = next
        if (prev?.sessionId != next?.sessionId || prev?.writeEpoch != next?.writeEpoch || prev?.authority != next?.authority) {
            val cur = _notice.value
            if (cur != null && cur.action != null && (next == null || cur.accountEpoch != next.accountEpoch || cur.sessionId != next.sessionId || cur.writeEpoch != next.writeEpoch)) {
                _notice.value = null
            }
        }
        val err = _playbackError.value
        if (err != null && (next == null || err.accountEpoch != next.accountEpoch || err.sessionId != next.sessionId || err.eid != next.eid)) {
            _playbackError.value = null
        }
    }

    /** 本账号代次是否已完成至少一次完整云端对账及其单调时间 */
    private var fullSyncedEpoch = 0L
    private var lastFullSyncElapsedMs = 0L
    /** 本代次遇到不可重试错误（403/429冷却/格式异常）时封堵重复探测，直到下次前台/联网/切账号 */
    private var nonRetryableErrorEpoch = 0L
    /** 已展示过的纠偏建议 (sessionId, remotePlayedAtMs)，仅防同事件重复弹窗，不阻断新远端事件核对 */
    private var notifiedConflictKey: Pair<Long, Long>? = null
    /** onPlaybackResumption 刚完成仲裁的一次性放行令牌，避免 Media3 随后 play() 二次进 1.5s 门控 */
    private var resumptionPassToken: Pair<Long, Long>? = null
    /** B5: onPlaybackResumption 因取消/失败 setException 时，一次性吞噬 Media3 onFailure 紧接着派发的 play() */
    private var suppressExternalPlayUntilMs = 0L
    private var inForeground = false

    private data class InFlightSync(
        val epoch: Long,
        val deferred: Deferred<FullSyncResult>,
    )

    private data class FullSyncResult(
        val ok: Boolean,
        val retryable: Boolean = true,
        val needsFollowUp: Boolean = false,
    )

    private var inFlightFullSync: InFlightSync? = null
    private var skeletonDelayJob: Job? = null
    private var skeletonTimeoutJob: Job? = null
    private var retryLoopJob: Job? = null

    /** 用户触发起播正在 1.5s 窗内等待同步：让播放键立即转圈反馈，绕过 600ms 缓冲延迟 */
    private val _resolving = MutableStateFlow(false)
    val resolving: StateFlow<Boolean> = _resolving.asStateFlow()

    /** 冷启动 / 切账号首次同步期间的底栏骨架屏状态 */
    private val _syncingBar = MutableStateFlow(false)
    val syncingBar: StateFlow<Boolean> = _syncingBar.asStateFlow()

    /** 顶层同步纠偏 / 错误提示（底栏与全屏页共用） */
    private val _notice = MutableStateFlow<SyncNotice?>(null)
    val notice: StateFlow<SyncNotice?> = _notice.asStateFlow()

    /** 持久化播放错误态：绑定 (accountEpoch, sessionId, eid)，避免 Media3 stop() 残留旧 playerError 串集或串账号 */
    private val _playbackError = MutableStateFlow<PlaybackErrorState?>(null)
    val playbackError: StateFlow<PlaybackErrorState?> = _playbackError.asStateFlow()

    /** 每次与服务端完成同步后递增，驱动播放器状态刷新 */
    private val _syncVersion = MutableStateFlow(0)
    val syncVersion: StateFlow<Int> = _syncVersion.asStateFlow()

    /** 远端收听历史成员或顺序变化（或跨端切集）时递增，驱动收听历史页静默刷新 */
    private val _historyRevision = MutableStateFlow(0)
    val historyRevision: StateFlow<Int> = _historyRevision.asStateFlow()

    private data class RemoteEpisodeState(
        val eid: String,
        val hasProgressEntry: Boolean,
        val hasProgress: Boolean,
        val finished: Boolean,
        val completed: Boolean,
    )

    private data class RemoteHistoryFingerprint(
        val accountEpoch: Long,
        val episodes: List<RemoteEpisodeState>,
        val listeningEids: List<String>,
    )

    private var lastRemoteHistoryFingerprint: RemoteHistoryFingerprint? = null

    /** 当服务尚未挂载时暂存最后一次挂起的用户起播意图（绑定 epoch） */
    private var deferredPlayAction: Pair<Long, () -> Unit>? = null

    fun attachEngine(e: Engine) {
        engineEpoch++
        engine = e
        bumpIntent(clearResolving = true)
        if (accountSwitching) return
        val last = store.lastPlayed
        if (last != null) {
            e.loadSilent(last.episode, last.positionMs)
            setActiveSession(
                newSession(
                    ep = last.episode,
                    origin = PlayOrigin.Resume,
                    authority = WriteAuthority.Unverified,
                    remotePlayedAtMs = last.remotePlayedAtMs,
                    remoteProgressSec = last.remoteProgressSec,
                ),
            )
        } else {
            setActiveSession(null)
        }
        val pending = deferredPlayAction
        deferredPlayAction = null
        if (pending != null && pending.first == accountEpoch) {
            pending.second()
        } else if (store.isLoggedIn && !store.isDemo) {
            triggerColdOrAccountSync(showSkeleton = true)
        }
    }

    /** M8: 服务销毁卸载引擎时递增 engineEpoch 并作废一切在途起播意图，禁止操作已释放播放器 */
    fun detachEngine(e: Engine) {
        if (engine === e) {
            engineEpoch++
            engine = null
            bumpIntent(clearResolving = true)
            resumptionPassToken = null
            retryLoopJob?.cancel()
            retryLoopJob = null
        }
    }

    fun currentEpoch(): Long = accountEpoch

    fun nextIntent(): Long = bumpIntent(clearResolving = true)

    fun isIntentValid(epoch: Long, intent: Long): Boolean =
        !accountSwitching && epoch == accountEpoch && intent == intentId

    private fun isEngineIntentValid(epoch: Long, intent: Long, engEpoch: Long, captured: Engine): Boolean =
        isIntentValid(epoch, intent) && engEpoch == engineEpoch && engine === captured

    fun canWrite(session: PlaybackSession?, account: String?): Boolean {
        val s = session ?: return false
        return !accountSwitching &&
            !store.isDemo &&
            account != null &&
            s.accountId == account &&
            account == store.activeAccountId &&
            s.accountEpoch == accountEpoch &&
            s.authority != WriteAuthority.Unverified &&
            s.writeEpoch !in revokedWriteEpochs
    }

    /** B2: 永久撤销某会话当前写授权代次，并分配新的 Unverified 代次；即使后续同 sessionId 重新授权也不复活旧上传 */
    private fun revokeSessionWriteEpoch(session: PlaybackSession): PlaybackSession {
        if (session.writeEpoch > 0L) revokedWriteEpochs.add(session.writeEpoch)
        return session.copy(authority = WriteAuthority.Unverified, writeEpoch = ++nextWriteEpoch)
    }

    /** B2: 撤销所有受远端冲突或远端更新影响的写授权（含已切集离开 activeSession 的在途旧上传） */
    private fun revokeConflictedWrites(
        epoch: Long,
        conflictEids: Set<String> = emptySet(),
        snap: Repository.RemoteSyncSnapshot? = null,
    ) {
        val cur = activeSession
        if (cur != null && cur.accountEpoch == epoch && cur.authority == WriteAuthority.Verified) {
            val hitConflict = cur.eid in conflictEids
            val remoteEntry = snap?.remoteOf(cur.eid)
            // B2: 含零基线场景（首次播放时云端无记录，cur.remotePlayedAtMs == 0L），只要远端新出现有效时间戳即视为远端已更新
            val remoteAhead = remoteEntry != null && remoteEntry.second > 0L && remoteEntry.second > cur.remotePlayedAtMs
            if (hitConflict || remoteAhead) {
                setActiveSession(revokeSessionWriteEpoch(cur))
                DebugLog.kv("sync", "revoke_active_write", "eid" to cur.eid.take(8), "conflict" to hitConflict, "remoteAhead" to remoteAhead)
            }
        }
        for (meta in inFlightWrites.values) {
            if (meta.accountEpoch != epoch || meta.authority != WriteAuthority.Verified || meta.writeEpoch <= 0L) continue
            val hitConflict = meta.eid in conflictEids
            val remoteEntry = snap?.remoteOf(meta.eid)
            val remoteAhead = remoteEntry != null && remoteEntry.second > 0L && remoteEntry.second > meta.remotePlayedAtMs
            if (hitConflict || remoteAhead) {
                revokedWriteEpochs.add(meta.writeEpoch)
                DebugLog.kv("sync", "revoke_inflight_write", "eid" to meta.eid.take(8), "conflict" to hitConflict, "remoteAhead" to remoteAhead)
            }
        }
    }

    /** M3: 仅在仍属当前账号代次且非切账号切换期内记录不可重试阻断，防旧账号迟到异常污染新账号 */
    private fun markNonRetryableError(epoch: Long) {
        if (!accountSwitching && epoch == accountEpoch) {
            nonRetryableErrorEpoch = epoch
        }
    }

    private fun bumpIntent(clearResolving: Boolean = true): Long {
        val next = ++intentId
        if (clearResolving) {
            resolvingIntentId = null
            _resolving.value = false
        }
        return next
    }

    internal fun beginResolving(intent: Long) {
        if (accountSwitching || intent != intentId) return
        resolvingIntentId = intent
        _resolving.value = true
    }

    internal fun endResolving(intent: Long) {
        if (resolvingIntentId == intent) {
            resolvingIntentId = null
            _resolving.value = false
        }
    }

    /** B5: Media3 onPlaybackResumption 取消/失败时调用，一次性拦截框架 onFailure() 紧接着派发的 play() */
    fun armSuppressResumptionFallbackPlay() {
        suppressExternalPlayUntilMs = clockElapsedMs() + RESUMPTION_FAILURE_GUARD_MS
    }

    /** CarPlayer 外部 PLAY / setPlayWhenReady(true) 入口：先消费恢复失败拦截标记，再走统一续播 */
    fun onExternalPlayCommand() {
        if (suppressExternalPlayUntilMs > 0L) {
            val active = clockElapsedMs() <= suppressExternalPlayUntilMs
            suppressExternalPlayUntilMs = 0L
            if (active) {
                DebugLog.kv("sync", "suppress_resumption_fallback_play")
                return
            }
        }
        requestResume()
    }

    /** 账号即将切换：进入切换护栏，拒绝窗口内所有起播意图并清理暂存动作 */
    fun onAccountChanging() {
        accountSwitching = true
        accountEpoch++
        episodeOpSeq.clear()
        bumpIntent(clearResolving = true)
        fullSyncedEpoch = 0L
        lastFullSyncElapsedMs = 0L
        nonRetryableErrorEpoch = 0L
        lastRemoteHistoryFingerprint = null
        notifiedConflictKey = null
        resumptionPassToken = null
        suppressExternalPlayUntilMs = 0L
        userSeekProtectUntilMs = 0L
        deferredPlayAction = null
        inFlightFullSync?.deferred?.cancel()
        inFlightFullSync = null
        cancelSkeleton()
        retryLoopJob?.cancel()
        retryLoopJob = null
        _notice.value = null
        _playbackError.value = null
        activeSession?.let { if (it.writeEpoch > 0L) revokedWriteEpochs.add(it.writeEpoch) }
        setActiveSession(null)
    }

    /** 新账号挂载完毕：再次递增代次解除切换护栏，冷启动式刷新 */
    fun onAccountAttached() {
        accountEpoch++
        episodeOpSeq.clear()
        bumpIntent(clearResolving = true)
        accountSwitching = false
        fullSyncedEpoch = 0L
        lastFullSyncElapsedMs = 0L
        nonRetryableErrorEpoch = 0L
        notifiedConflictKey = null
        resumptionPassToken = null
        suppressExternalPlayUntilMs = 0L
        userSeekProtectUntilMs = 0L
        lastRemoteHistoryFingerprint = null
        deferredPlayAction = null
        _playbackError.value = null
        val e = engine
        val last = store.lastPlayed
        if (e != null) {
            if (last != null) {
                e.loadSilent(last.episode, last.positionMs)
                setActiveSession(
                    newSession(
                        ep = last.episode,
                        origin = PlayOrigin.Resume,
                        authority = WriteAuthority.Unverified,
                        remotePlayedAtMs = last.remotePlayedAtMs,
                        remoteProgressSec = last.remoteProgressSec,
                    ),
                )
            } else {
                e.clearInternal()
                setActiveSession(null)
            }
        }
        if (store.isLoggedIn && !store.isDemo) {
            triggerColdOrAccountSync(showSkeleton = true)
        }
    }

    /** App 回到前台：热切不闪骨架屏，静默单飞核对 */
    fun onForeground() {
        inForeground = true
        nonRetryableErrorEpoch = 0L
        if (accountSwitching || !store.isLoggedIn || store.isDemo) return
        val e = engine
        val playing = e?.isPlaying == true || e?.playWhenReady == true
        if (!playing) {
            invalidateIdleVerification()
            launchBackgroundSync()
        } else if (activeSession?.authority == WriteAuthority.Unverified) {
            launchBackgroundSync()
        }
    }

    /** 退到后台：若未在播放，立即作废静态已验证态，防止后台按方向盘 PLAY 直接播半小时前旧进度 */
    fun onBackground() {
        inForeground = false
        val playing = engine?.isPlaying == true || engine?.playWhenReady == true
        if (!playing) {
            invalidateIdleVerification()
            retryLoopJob?.cancel()
            retryLoopJob = null
        }
    }

    private fun invalidateIdleVerification() {
        if (fullSyncedEpoch == accountEpoch) {
            fullSyncedEpoch = 0L
        }
        activeSession?.let { s ->
            if (s.authority == WriteAuthority.Verified) {
                setActiveSession(revokeSessionWriteEpoch(s))
            }
        }
    }

    /** 联网事件（可从后台线程调用）：统一转发到主线程先读后仲裁 */
    fun onNetworkAvailable() {
        mainScope.launch {
            nonRetryableErrorEpoch = 0L
            if (accountSwitching || !store.isLoggedIn || store.isDemo) return@launch
            val e = engine
            val playing = e?.isPlaying == true || e?.playWhenReady == true
            val needSync = fullSyncedEpoch != accountEpoch ||
                activeSession?.authority == WriteAuthority.Unverified ||
                store.pendingProgress.isNotEmpty() ||
                !playing
            if (needSync) {
                launchBackgroundSync()
            }
        }
    }

    /** 当播放器在未验证状态下真正出声：说明网络已打通音频流，顺势补齐云端对账；已遇不可重试错误则不再反复打接口 */
    fun onAudioStartedPlaying() {
        if (accountSwitching || !store.isLoggedIn || store.isDemo) return
        if (nonRetryableErrorEpoch == accountEpoch) return
        if (activeSession?.authority == WriteAuthority.Unverified) {
            launchBackgroundSync()
        }
    }

    /** M5: 用户主动拖动进度条或快进快退：立即保存用户位置、设立防抖保护窗并升级写权限 */
    fun onUserSeek(eid: String, positionMs: Long) {
        if (accountSwitching) return
        val s = activeSession ?: return
        if (s.accountEpoch != accountEpoch || s.eid != eid) return
        bumpEpisodeOpSeq(eid)
        bumpIntent(clearResolving = true)
        userMutationSeq++
        userSeekProtectUntilMs = clockElapsedMs() + USER_SEEK_PROTECT_MS
        val updated = s.copy(
            authority = WriteAuthority.UserOverride,
            remoteConfirmedEmpty = false,
            writeEpoch = ++nextWriteEpoch,
        )
        setActiveSession(updated)
        saveVerifiedLocal(updated, positionMs, engine?.currentSpeed ?: store.speed)
        if (_notice.value?.sessionId == s.sessionId) _notice.value = null
        DebugLog.kv("sync", "user_override_seek", "eid" to eid.take(8), "sec" to (positionMs / 1000))
    }

    fun bindVerifiedSession(
        ep: Episode,
        origin: PlayOrigin,
        remotePlayedAtMs: Long,
        remoteProgressSec: Int,
        remoteConfirmedEmpty: Boolean = false,
    ): PlaybackSession {
        val s = newSession(
            ep = ep,
            origin = origin,
            authority = WriteAuthority.Verified,
            remotePlayedAtMs = remotePlayedAtMs,
            remoteProgressSec = remoteProgressSec,
            remoteConfirmedEmpty = remoteConfirmedEmpty && remotePlayedAtMs == 0L,
        )
        setActiveSession(s)
        return s
    }

    fun bindUnverifiedSession(ep: Episode, origin: PlayOrigin, remotePlayedAtMs: Long = 0L, remoteProgressSec: Int = -1): PlaybackSession {
        val s = newSession(ep, origin, WriteAuthority.Unverified, remotePlayedAtMs, remoteProgressSec)
        setActiveSession(s)
        return s
    }

    fun dismissNotice(id: Long? = null, userInitiated: Boolean = true) {
        val cur = _notice.value ?: return
        if (id != null && cur.id != id) return
        _notice.value = null
        // 仅冲突类提示（含纠偏动作）在关闭/超时后视为用户选择保留车机当前进度；普通信息与播放重试提示不改变写权限
        val action = cur.action ?: return
        if (action is SyncNotice.Action.RetryPlayback) return
        if (accountSwitching || cur.accountEpoch != accountEpoch) return
        val s = activeSession ?: return
        if (s.accountEpoch != accountEpoch || s.sessionId != cur.sessionId || s.writeEpoch != cur.writeEpoch || s.authority != WriteAuthority.Unverified) {
            return
        }
        // 自动超时仅在前台且当前集真正出声时才自动授予 UserOverride，防止暂停/缓冲未出声/后台态静默覆写可信 LastPlayed
        if (!userInitiated && (!inForeground || engine?.isPlaying != true || engine?.currentEid != s.eid)) {
            notifiedConflictKey = null
            DebugLog.kv("sync", "notice_timeout_skip_override", "eid" to s.eid.take(8), "fg" to inForeground, "playing" to (engine?.isPlaying == true))
            return
        }
        val (observedTs, observedSec) = when (action) {
            is SyncNotice.Action.SeekEarlier ->
                maxOf(cur.currentRemotePlayedAtMs, action.playedAtMs) to
                    if (cur.currentRemoteProgressSec >= 0) cur.currentRemoteProgressSec else action.serverSec
            is SyncNotice.Action.SwitchEpisode ->
                cur.currentRemotePlayedAtMs to cur.currentRemoteProgressSec
            SyncNotice.Action.RetryPlayback -> return
        }
        val nextRemoteTs = if (observedTs > 0L && observedTs >= s.remotePlayedAtMs) observedTs else s.remotePlayedAtMs
        val nextRemoteSec = if (observedTs > 0L && observedTs >= s.remotePlayedAtMs && observedSec >= 0) observedSec else s.remoteProgressSec
        val nextConfirmedEmpty = nextRemoteTs == 0L && (cur.currentRemoteConfirmedEmpty || s.remoteConfirmedEmpty)
        userMutationSeq++
        val updated = s.copy(
            authority = WriteAuthority.UserOverride,
            remotePlayedAtMs = nextRemoteTs,
            remoteProgressSec = nextRemoteSec,
            remoteConfirmedEmpty = nextConfirmedEmpty,
            writeEpoch = ++nextWriteEpoch,
        )
        setActiveSession(updated)
        retryLoopJob?.cancel()
        retryLoopJob = null
        val posMs = (engine?.currentPositionMs ?: store.lastPlayed?.takeIf { it.episode.eid == s.eid }?.positionMs ?: 0L).coerceAtLeast(0L)
        saveVerifiedLocal(updated, posMs, engine?.currentSpeed ?: store.speed)
        if (engine?.isPlaying == true) {
            markVerifiedPlayed(updated, store.activeAccountId)
        }
        DebugLog.kv("sync", "user_override_dismiss", "eid" to s.eid.take(8), "sec" to (posMs / 1000), "user" to userInitiated)
    }

    /** 若新提示覆盖了尚未处理的跨端同步冲突提示，重置去重键，确保后续对账可再次提醒 */
    private fun clearConflictKeyIfReplacingNotice() {
        val prevAction = _notice.value?.action
        if (prevAction is SyncNotice.Action.SeekEarlier || prevAction is SyncNotice.Action.SwitchEpisode) {
            notifiedConflictKey = null
        }
    }

    fun postMessage(text: String) {
        clearConflictKeyIfReplacingNotice()
        _notice.value = SyncNotice(
            id = ++nextNoticeId,
            accountEpoch = accountEpoch,
            sessionId = activeSession?.sessionId ?: 0L,
            message = text,
            durationMs = 3_500L,
            writeEpoch = activeSession?.writeEpoch ?: 0L,
        )
    }

    /** 播放出错提示：带一键重试按钮，绑定当前账号代次、会话、单集与写授权代次防跨账号/过期错触 */
    fun postPlaybackError(message: String, eid: String? = engine?.currentEid ?: activeSession?.eid) {
        if (accountSwitching) return
        clearConflictKeyIfReplacingNotice()
        val sessionId = activeSession?.sessionId ?: 0L
        _playbackError.value = PlaybackErrorState(
            accountEpoch = accountEpoch,
            sessionId = sessionId,
            eid = eid,
            message = message,
        )
        _notice.value = SyncNotice(
            id = ++nextNoticeId,
            accountEpoch = accountEpoch,
            sessionId = sessionId,
            message = message,
            actionLabel = "重试",
            action = SyncNotice.Action.RetryPlayback,
            durationMs = 6_000L,
            writeEpoch = activeSession?.writeEpoch ?: 0L,
        )
    }

    /** 仅当错误仍归属于当前 (accountEpoch, sessionId, eid) 时才暴露，防止 Media3 stop() 残留旧 playerError 串集/串账号 */
    fun activePlaybackErrorMessage(eid: String? = activeSession?.eid): String? {
        if (accountSwitching) return null
        val err = _playbackError.value ?: return null
        if (err.accountEpoch != accountEpoch) return null
        val currentSessionId = activeSession?.sessionId ?: 0L
        if (err.sessionId != currentSessionId) return null
        if (err.eid != eid) return null
        return err.message
    }

    fun hasActivePlaybackError(eid: String? = activeSession?.eid): Boolean =
        activePlaybackErrorMessage(eid) != null

    /** 清除当前播放错误态与播放重试提示，不影响跨端同步纠偏提示 */
    fun clearPlaybackError() {
        _playbackError.value = null
        clearPlaybackErrorNotice()
    }

    /** 仅清除播放错误类提示，不影响跨端同步纠偏提示 */
    fun clearPlaybackErrorNotice() {
        if (_notice.value?.action is SyncNotice.Action.RetryPlayback) {
            _notice.value = null
        }
    }

    /** 用户点击顶层轻提示条里的「切换 / 跳转 / 重试」按钮：严格校验 accountEpoch、sessionId 与 writeEpoch */
    fun applyNoticeAction(noticeId: Long) {
        if (accountSwitching) return
        val cur = _notice.value ?: return
        if (cur.id != noticeId) return
        val curSession = activeSession
        if (cur.accountEpoch != accountEpoch || curSession == null || curSession.sessionId != cur.sessionId || curSession.writeEpoch != cur.writeEpoch) {
            _notice.value = null
            return
        }
        val action = cur.action ?: return
        _notice.value = null
        userMutationSeq++
        suppressExternalPlayUntilMs = 0L
        when (action) {
            is SyncNotice.Action.SwitchEpisode -> {
                val e = engine ?: return
                val engEpoch = engineEpoch
                val epoch = accountEpoch
                val intent = bumpIntent(clearResolving = false)
                cancelSkeleton()
                mainScope.launch {
                    beginResolving(intent)
                    try {
                        val full = ensurePlayableSafe(action.episode, fast = true)
                        if (!isEngineIntentValid(epoch, intent, engEpoch, e)) return@launch
                        if (full.audioUrl.isEmpty()) {
                            postMessage("无法获取音频地址（可能是付费单集）")
                            return@launch
                        }
                        e.flushBeforeSwitch(full.eid)
                        val s = bindVerifiedSession(full, PlayOrigin.Resume, action.playedAtMs, (action.positionMs / 1000).toInt())
                        retryLoopJob?.cancel()
                        retryLoopJob = null
                        saveVerifiedLocal(s, action.positionMs, e.currentSpeed)
                        e.playEpisode(full, action.positionMs)
                    } finally {
                        endResolving(intent)
                    }
                }
            }
            is SyncNotice.Action.SeekEarlier -> {
                val e = engine ?: return
                if (curSession.eid != action.eid) return
                bumpIntent(clearResolving = true)
                val updated = curSession.copy(
                    authority = WriteAuthority.Verified,
                    remotePlayedAtMs = action.playedAtMs,
                    remoteProgressSec = action.serverSec,
                    writeEpoch = ++nextWriteEpoch,
                )
                setActiveSession(updated)
                retryLoopJob?.cancel()
                retryLoopJob = null
                e.seekSilent(action.positionMs)
                saveVerifiedLocal(updated, action.positionMs, e.currentSpeed)
                if (e.isPlaying) {
                    markVerifiedPlayed(updated, store.activeAccountId)
                }
            }
            SyncNotice.Action.RetryPlayback -> {
                requestResume()
            }
        }
    }

    /** 统一暂停/停止入口：立刻作废任何在途起播与暂存意图，释放 resolving */
    fun requestPause() {
        bumpIntent(clearResolving = true)
        resumptionPassToken = null
        deferredPlayAction = null
        engine?.pauseInternal()
    }

    /**
     * 统一续播入口（底栏、全屏、方控 KEYCODE_MEDIA_PLAY、系统媒体卡片均走这里）：
     * - 快路径均先清除旧 resolving，避免转圈残留
     * - 需要重新验证时先撤销过期 Verified，防止同步无音频或冲突时沿用旧授权
     */
    fun requestResume(waitBudgetMs: Long = PLAY_GATE_TIMEOUT_MS) {
        if (accountSwitching) return
        suppressExternalPlayUntilMs = 0L
        val e = engine
        if (e == null) {
            deferredPlayAction = accountEpoch to { requestResume(waitBudgetMs) }
            return
        }
        val engEpoch = engineEpoch
        val epoch = accountEpoch
        bumpEpisodeOpSeq(activeSession?.eid ?: e.currentEid ?: store.lastPlayed?.episode?.eid)
        cancelSkeleton()

        if (e.isPlaying) {
            bumpIntent(clearResolving = true)
            return
        }

        // M5: onPlaybackResumption 已完成仲裁与会话绑定，Media3 紧接着下发 play() 直接放行不二次门控
        val curSession = activeSession
        val pass = resumptionPassToken
        if (pass != null && curSession != null && curSession.sessionId == pass.first && clockElapsedMs() <= pass.second) {
            resumptionPassToken = null
            bumpIntent(clearResolving = true)
            if (e.mediaItemCount > 0) {
                e.playCurrent(resetToZero = e.isEnded)
            }
            return
        }
        resumptionPassToken = null

        // 快路径：demo / 未登录，或前台新鲜已验证（5 分钟内且仍在前台）→ 0ms 瞬播
        val isFresh = inForeground &&
            fullSyncedEpoch == epoch &&
            lastFullSyncElapsedMs > 0L &&
            clockElapsedMs() - lastFullSyncElapsedMs < SYNC_FRESH_MS
        val alreadyTrusted = store.isDemo || !store.isLoggedIn || (
            isFresh &&
                curSession != null &&
                curSession.accountEpoch == epoch &&
                curSession.authority != WriteAuthority.Unverified &&
                e.mediaItemCount > 0
            )
        if (alreadyTrusted) {
            bumpIntent(clearResolving = true)
            if (e.mediaItemCount > 0) {
                e.playCurrent(resetToZero = e.isEnded)
                return
            }
            val last = store.lastPlayed
            if (last != null) {
                val startMs = PlaybackSync.resumeMs(last.episode, (last.positionMs / 1000).toInt())
                e.flushBeforeSwitch(last.episode.eid)
                bindVerifiedSession(
                    ep = last.episode,
                    origin = PlayOrigin.Resume,
                    remotePlayedAtMs = last.remotePlayedAtMs,
                    remoteProgressSec = last.remoteProgressSec,
                    remoteConfirmedEmpty = last.remoteConfirmedEmpty && last.remotePlayedAtMs == 0L,
                )
                e.playEpisode(last.episode, startMs)
                return
            }
        }

        // B3: 既然需要重新验证，先撤销过期的静态 Verified 授权，绝不因同步跳过赋值而沿用旧权限
        if (curSession != null && curSession.accountEpoch == epoch && curSession.authority == WriteAuthority.Verified) {
            setActiveSession(revokeSessionWriteEpoch(curSession))
        }

        val intent = bumpIntent(clearResolving = false)
        mainScope.launch {
            beginResolving(intent)
            try {
                val syncDeferred = startOrJoinFullSync()
                val res = withTimeoutOrNull(waitBudgetMs) { syncDeferred.await() }
                if (!isEngineIntentValid(epoch, intent, engEpoch, e)) return@launch

                if (res != null && res.ok) {
                    val s = activeSession
                    val last = store.lastPlayed
                    if (s != null && s.accountEpoch == epoch && e.mediaItemCount > 0 && (!e.hasError || e.currentEid == s.eid)) {
                        e.playCurrent(resetToZero = e.isEnded)
                        return@launch
                    }
                    if (last != null) {
                        val full = ensurePlayableSafe(last.episode, fast = true)
                        if (!isEngineIntentValid(epoch, intent, engEpoch, e)) return@launch
                        if (full.audioUrl.isEmpty()) {
                            postMessage("无法获取音频地址（可能是付费单集）")
                            return@launch
                        }
                        val posMs = PlaybackSync.resumeMs(full, (last.positionMs / 1000).toInt())
                        e.flushBeforeSwitch(full.eid)
                        if (s == null || s.eid != full.eid || s.accountEpoch != epoch) {
                            bindUnverifiedSession(full, PlayOrigin.Resume, last.remotePlayedAtMs, last.remoteProgressSec)
                        }
                        e.playEpisode(full, posMs)
                        return@launch
                    }
                    postMessage("暂无可播放的单集")
                    return@launch
                }

                // 弱网超时或同步失败：先出声不卡死，严格挂 Unverified 只读保护
                val fallback = activeSession?.episode ?: store.lastPlayed?.episode
                if (fallback == null) {
                    postMessage("网络较慢，请稍候")
                    if (res == null || res.retryable) ensureRetryLoopIfNeeded()
                    return@launch
                }
                val lastLocal = store.lastPlayed?.takeIf { it.episode.eid == fallback.eid }
                val fallbackPosMs = when {
                    e.mediaItemCount > 0 && e.currentEid == fallback.eid && !e.hasError -> e.currentPositionMs.coerceAtLeast(0L)
                    lastLocal != null -> lastLocal.positionMs.coerceAtLeast(0L)
                    else -> PlaybackSync.resumeMs(fallback, fallback.progressSec)
                }
                val full = ensurePlayableSafe(fallback, fast = true)
                if (!isEngineIntentValid(epoch, intent, engEpoch, e)) return@launch
                if (full.audioUrl.isEmpty()) {
                    postMessage("无法获取音频地址，请检查网络")
                    return@launch
                }
                val hadSameEpisodeError = e.mediaItemCount > 0 && e.currentEid == full.eid && e.hasError
                val resumePosMs = if (hadSameEpisodeError && e.currentPositionMs > 0L) e.currentPositionMs else fallbackPosMs
                e.flushBeforeSwitch(full.eid)
                bindUnverifiedSession(
                    ep = full,
                    origin = PlayOrigin.Resume,
                    remotePlayedAtMs = lastLocal?.remotePlayedAtMs ?: 0L,
                    remoteProgressSec = lastLocal?.remoteProgressSec ?: -1,
                )
                if (e.mediaItemCount > 0 && e.currentEid == full.eid && (!e.isIdle || hadSameEpisodeError)) {
                    e.playCurrent(resetToZero = e.isEnded)
                } else {
                    e.playEpisode(full, resumePosMs)
                }
                if (res == null || res.retryable) ensureRetryLoopIfNeeded()
            } finally {
                endResolving(intent)
            }
        }
    }

    /**
     * 统一明确单集点播入口（列表、搜索、发现、详情、队列、AutoNext）：
     * - M7: 并发短超时补齐必要 audioUrl 与 130 B 单集进度，已有 audioUrl+pid 不卡元数据请求
     * - M2: 切集前先调用 e.flushBeforeSwitch() 暂存上一集（含异步解锁后）末段进度
     */
    fun requestPlayEpisode(
        ep: Episode,
        origin: PlayOrigin = PlayOrigin.ExplicitEpisode,
        onAccepted: (() -> Unit)? = null,
    ) {
        if (accountSwitching) return
        suppressExternalPlayUntilMs = 0L
        val e = engine
        if (e == null) {
            deferredPlayAction = accountEpoch to { requestPlayEpisode(ep, origin, onAccepted) }
            return
        }
        val engEpoch = engineEpoch
        val epoch = accountEpoch
        val account = store.activeAccountId
        bumpEpisodeOpSeq(ep.eid)
        userMutationSeq++
        resumptionPassToken = null
        cancelSkeleton()
        _notice.value = null

        // 若点的正是当前正在播的那一集，按暂停处理
        if (e.isPlaying && e.currentEid == ep.eid && origin == PlayOrigin.ExplicitEpisode) {
            requestPause()
            return
        }

        val intent = bumpIntent(clearResolving = false)
        mainScope.launch {
            beginResolving(intent)
            try {
                val (full, remoteResult) = coroutineScope {
                    // M4: 已有 audioUrl 仅缺 pid 时也受 1.5s 起播预算保护，超时直接用已有 audioUrl 先出声，绝不卡 6 秒
                    val playableJob = async {
                        if (ep.audioUrl.isNotEmpty()) {
                            withTimeoutOrNull(PLAY_GATE_TIMEOUT_MS) { ensurePlayableSafe(ep, fast = true) } ?: ep
                        } else {
                            ensurePlayableSafe(ep, fast = true)
                        }
                    }
                    val progJob = async {
                        if (store.isDemo || !store.isLoggedIn || account == null) {
                            SingleProgResult(queried = true, remote = null, retryable = false)
                        } else {
                            withTimeoutOrNull(PLAY_GATE_TIMEOUT_MS) {
                                try {
                                    SingleProgResult(
                                        queried = true,
                                        remote = store.episodeRemoteProgressFast(ep, account),
                                        retryable = false,
                                    )
                                } catch (ex: Throwable) {
                                    if (ex is CancellationException) throw ex
                                    if (ex is AccountSwitchedException) {
                                        SingleProgResult(queried = false, remote = null, retryable = false)
                                    } else {
                                        val retryable = isRetryableSyncError(ex)
                                        if (!retryable) markNonRetryableError(epoch)
                                        SingleProgResult(queried = false, remote = null, retryable = retryable)
                                    }
                                }
                            } ?: SingleProgResult(queried = false, remote = null, retryable = true)
                        }
                    }
                    playableJob.await() to progJob.await()
                }
                if (!isEngineIntentValid(epoch, intent, engEpoch, e)) return@launch
                if (full.audioUrl.isEmpty()) {
                    postMessage("无法获取音频地址（可能是付费单集）")
                    return@launch
                }

                onAccepted?.invoke()
                // M2: 在覆盖 activeSession 前先提交上一集（含刚异步解锁的旧集）末段进度
                e.flushBeforeSwitch(full.eid)

                val localLast = store.lastPlayed?.takeIf { it.episode.eid == full.eid }
                val pending = store.pendingProgress.lastOrNull { it.eid == full.eid }
                if (remoteResult.queried) {
                    val remoteEntry = remoteResult.remote
                    if (remoteEntry != null && remoteEntry.second <= 0L && remoteEntry.first > 0) {
                        val startMs = PlaybackSync.resumeMs(full, remoteEntry.first)
                        val bound = bindUnverifiedSession(full, origin, 0L, remoteEntry.first)
                        e.playEpisode(full, startMs)
                        if (full.pid.isEmpty()) scheduleBackgroundPidFill(bound)
                        return@launch
                    }
                    var held = false
                    val usePending = if (pending != null) {
                        val map = if (remoteEntry != null) {
                            mapOf(full.eid to (remoteEntry.first to java.time.Instant.ofEpochMilli(remoteEntry.second).toString()))
                        } else {
                            emptyMap()
                        }
                        val resolved = PlaybackSync.resolvePending(listOf(pending), map)
                        held = resolved.hold.isNotEmpty()
                        resolved.safeToUpload.isNotEmpty()
                    } else {
                        false
                    }
                    val startSec = when {
                        usePending -> pending!!.progressSec
                        remoteEntry != null -> remoteEntry.first
                        else -> full.progressSec
                    }
                    val startMs = PlaybackSync.resumeMs(full, startSec)
                    val bound = if (held) {
                        bindUnverifiedSession(full, origin, remoteEntry?.second ?: 0L, remoteEntry?.first ?: -1)
                    } else {
                        bindVerifiedSession(
                            ep = full,
                            origin = origin,
                            remotePlayedAtMs = remoteEntry?.second ?: 0L,
                            remoteProgressSec = remoteEntry?.first ?: -1,
                            remoteConfirmedEmpty = remoteEntry == null,
                        )
                    }
                    e.playEpisode(full, startMs)
                    if (full.pid.isEmpty()) scheduleBackgroundPidFill(bound)
                } else {
                    val fallbackMs = when {
                        pending != null -> PlaybackSync.resumeMs(full, pending.progressSec)
                        localLast != null -> localLast.positionMs.coerceAtLeast(0L)
                        else -> PlaybackSync.resumeMs(full, full.progressSec)
                    }
                    val bound = bindUnverifiedSession(
                        ep = full,
                        origin = origin,
                        remotePlayedAtMs = localLast?.remotePlayedAtMs ?: 0L,
                        remoteProgressSec = localLast?.remoteProgressSec ?: -1,
                    )
                    e.playEpisode(full, fallbackMs)
                    if (full.pid.isEmpty()) scheduleBackgroundPidFill(bound)
                    if (remoteResult.retryable) ensureRetryLoopIfNeeded()
                }
            } finally {
                endResolving(intent)
            }
        }
    }

    /** 章节 / 时间点 / 文字稿点击跳转：明确接管位置（UserOverride） */
    fun requestPlayAt(ep: Episode, ms: Long) {
        if (accountSwitching) return
        suppressExternalPlayUntilMs = 0L
        val e = engine
        if (e == null) {
            deferredPlayAction = accountEpoch to { requestPlayAt(ep, ms) }
            return
        }
        val engEpoch = engineEpoch
        val targetMs = ms.coerceAtLeast(0L)
        val epoch = accountEpoch
        val intent = bumpIntent(clearResolving = true)
        bumpEpisodeOpSeq(ep.eid)
        userMutationSeq++
        userSeekProtectUntilMs = clockElapsedMs() + USER_SEEK_PROTECT_MS
        resumptionPassToken = null
        cancelSkeleton()
        _notice.value = null

        if (e.currentEid == ep.eid && e.mediaItemCount > 0 && !e.hasError) {
            val prev = activeSession
            val s = newSession(
                ep = prev?.episode ?: ep,
                origin = PlayOrigin.ExplicitPosition,
                authority = WriteAuthority.UserOverride,
                remotePlayedAtMs = prev?.remotePlayedAtMs ?: 0L,
                remoteProgressSec = prev?.remoteProgressSec ?: -1,
            )
            setActiveSession(s)
            e.seekSilent(targetMs)
            saveVerifiedLocal(s, targetMs, e.currentSpeed)
            e.playCurrent(resetToZero = false)
            return
        }

        mainScope.launch {
            beginResolving(intent)
            try {
                val full = ensurePlayableSafe(ep, fast = true)
                if (!isEngineIntentValid(epoch, intent, engEpoch, e)) return@launch
                if (full.audioUrl.isEmpty()) {
                    postMessage("无法获取音频地址")
                    return@launch
                }
                e.flushBeforeSwitch(full.eid)
                val s = newSession(full, PlayOrigin.ExplicitPosition, WriteAuthority.UserOverride)
                setActiveSession(s)
                saveVerifiedLocal(s, targetMs, e.currentSpeed)
                e.playEpisode(full, targetMs)
                if (full.pid.isEmpty()) scheduleBackgroundPidFill(s)
            } finally {
                endResolving(intent)
            }
        }
    }

    /**
     * Media3 onPlaybackResumption 异步解析（M5 严控 900ms 总预算）：
     * - 绑定 (epoch, intent, engEpoch)，等待期间若发生暂停/点播/切账号立即作废返回 null
     * - 发放一次性放行令牌，避免 Media3 随后 play() 二次进 1.5s 门控
     */
    suspend fun resolveResumption(): Pair<Episode, Long>? {
        if (accountSwitching) return null
        val epoch = accountEpoch
        val engEpoch = engineEpoch
        val intent = bumpIntent(clearResolving = true)
        var shouldRetry = true
        val resolved = withTimeoutOrNull(RESUMPTION_TIMEOUT_MS) {
            if (store.isLoggedIn && !store.isDemo) {
                val res = startOrJoinFullSync().await()
                if (!isIntentValid(epoch, intent) || engEpoch != engineEpoch) return@withTimeoutOrNull null
                if (!res.ok && !res.retryable) shouldRetry = false
                if (res.ok) {
                    val last = store.lastPlayed ?: return@withTimeoutOrNull null
                    val full = ensurePlayableSafe(last.episode, fast = true)
                    if (!isIntentValid(epoch, intent) || engEpoch != engineEpoch || full.audioUrl.isEmpty()) return@withTimeoutOrNull null
                    val posMs = PlaybackSync.resumeMs(full, (last.positionMs / 1000).toInt())
                    val cur = activeSession
                    val session = if (cur != null && cur.accountEpoch == epoch && cur.eid == full.eid) cur
                    else bindUnverifiedSession(full, PlayOrigin.Resume, last.remotePlayedAtMs, last.remoteProgressSec)
                    resumptionPassToken = session.sessionId to (clockElapsedMs() + RESUMPTION_PASS_TTL_MS)
                    return@withTimeoutOrNull full to posMs
                }
            }
            null
        }
        if (!isIntentValid(epoch, intent) || engEpoch != engineEpoch) return null
        if (resolved != null) return resolved

        val last = store.lastPlayed ?: return null
        val full = last.episode
        if (full.audioUrl.isEmpty()) return null
        val s = bindUnverifiedSession(full, PlayOrigin.Resume, last.remotePlayedAtMs, last.remoteProgressSec)
        resumptionPassToken = s.sessionId to (clockElapsedMs() + RESUMPTION_PASS_TTL_MS)
        // M3: 仅在同步可重试/超时时启动重试循环；遇 403/429/格式异常绝不再发起重试
        if (shouldRetry && nonRetryableErrorEpoch != epoch) ensureRetryLoopIfNeeded()
        return full to last.positionMs.coerceAtLeast(0L)
    }

    /** 将已验证会话写入本地可信 LastPlayed（未验证会话严禁调用） */
    fun saveVerifiedLocal(session: PlaybackSession, positionMs: Long, speed: Float) {
        if (!canWrite(session, store.activeAccountId)) return
        store.lastPlayed = LastPlayed(
            episode = session.episode,
            positionMs = positionMs.coerceAtLeast(0L),
            speed = speed,
            savedAt = System.currentTimeMillis(),
            remotePlayedAtMs = session.remotePlayedAtMs,
            remoteProgressSec = session.remoteProgressSec,
            verified = true,
            remoteConfirmedEmpty = session.remoteConfirmedEmpty && session.remotePlayedAtMs == 0L,
        )
    }

    /** 提交已验证进度到云端（未验证会话直接静默拦截，零写入；锁内按不可变记录身份复核） */
    fun submitVerifiedProgress(session: PlaybackSession?, sec: Int, account: String?) {
        if (!canWrite(session, account)) return
        val s = session!!
        val item = store.stagePendingProgress(
            ep = s.episode,
            progressSec = sec,
            account = account,
            baseRemotePlayedAtMs = s.remotePlayedAtMs,
            baseRemoteProgressSec = s.remoteProgressSec,
            baseConfirmedEmpty = s.remoteConfirmedEmpty && s.remotePlayedAtMs == 0L,
        ) ?: return
        val uploadSeq = ++nextUploadSeq
        inFlightWrites[uploadSeq] = InFlightWriteMeta(
            accountEpoch = s.accountEpoch,
            writeEpoch = s.writeEpoch,
            eid = s.eid,
            authority = s.authority,
            remotePlayedAtMs = s.remotePlayedAtMs,
        )
        ioScope.launch {
            val ok = try {
                runCatching {
                    store.uploadVerifiedProgress(item, account) {
                        // B2: 校验不可复活的 writeEpoch，即使同 sessionId 经 AutoSeek 重授权或已切走新集，被撤权的旧 P2 也永不上传
                        !accountSwitching &&
                            s.accountEpoch == accountEpoch &&
                            account == store.activeAccountId &&
                            s.writeEpoch !in revokedWriteEpochs
                    }
                }.getOrDefault(false)
            } finally {
                inFlightWrites.remove(uploadSeq)
            }
            if (ok) {
                val uploadedTs = PlaybackSync.parseIsoMs(item.playedAt) ?: 0L
                mainScope.launch {
                    advanceBaseline(s.accountEpoch, s.eid, uploadedTs, sec, targetSessionId = s.sessionId)
                }
            }
        }
    }

    fun markVerifiedPlayed(session: PlaybackSession?, account: String?) {
        if (!canWrite(session, account)) return
        val s = session!!
        ioScope.launch {
            runCatching {
                store.markPlayed(s.episode, account) {
                    canWrite(s, account) && activeSession?.sessionId == s.sessionId
                }
            }
        }
    }

    /**
     * 手动切换单集的已听完 / 未听状态：
     * - 先校验元数据完整性（标记已听完需 durationSec > 0，登录态需 pid 非空），缺失时异步补全并用单集操作代次防竞态
     * - 复用当前会话 / lastPlayed / pending / 已知远端基线（兜底保留原 progressSec），避免离线时钟偏差覆写手机新进度
     * - 校验与暂存成功后才提交本地状态与暂停重置，并按实际结果回调 Synced / QueuedOffline / Failed
     */
    fun setEpisodePlayed(
        ep: Episode,
        played: Boolean,
        onResult: ((ManualPlayedResult) -> Unit)? = null,
    ) {
        if (accountSwitching || ep.eid.isEmpty() || ep.paid) return
        val epoch = accountEpoch
        val account = store.activeAccountId
        val capturedIntent = intentId
        val opSeq = bumpEpisodeOpSeq(ep.eid)
        userMutationSeq++

        val needsRemoteSync = !store.isDemo && store.isLoggedIn && account != null
        val needsMetadata = (played && ep.durationSec <= 0) || (needsRemoteSync && ep.pid.isEmpty())
        if (!needsMetadata) {
            applyManualPlayedState(ep, played, epoch, account, capturedIntent, opSeq, onResult)
            return
        }

        mainScope.launch {
            val resolved = ensurePlayableSafe(ep, fast = true)
            if (accountSwitching || epoch != accountEpoch || account != store.activeAccountId || episodeOpSeq[ep.eid] != opSeq) {
                return@launch
            }
            applyManualPlayedState(resolved, played, epoch, account, capturedIntent, opSeq, onResult)
        }
    }

    private fun resolveManualBaseline(ep: Episode, epoch: Long): Repository.RemoteBaseline {
        val candidates = listOfNotNull(
            activeSession?.takeIf { it.accountEpoch == epoch && it.eid == ep.eid }?.let {
                Repository.RemoteBaseline(it.remotePlayedAtMs, it.remoteProgressSec, it.remoteConfirmedEmpty)
            },
            store.lastPlayed?.takeIf { it.episode.eid == ep.eid }?.let {
                Repository.RemoteBaseline(it.remotePlayedAtMs, it.remoteProgressSec, it.remoteConfirmedEmpty)
            },
            store.pendingProgress.lastOrNull { it.eid == ep.eid }?.let {
                Repository.RemoteBaseline(it.baseRemotePlayedAtMs, it.baseRemoteProgressSec, it.baseConfirmedEmpty)
            },
            store.knownRemoteBaseline(ep.eid),
        )
        val bestTimed = candidates.filter { it.playedAtMs > 0L }.maxByOrNull { it.playedAtMs }
        if (bestTimed != null) {
            return Repository.RemoteBaseline(bestTimed.playedAtMs, bestTimed.progressSec, confirmedEmpty = false)
        }
        if (candidates.any { it.confirmedEmpty }) {
            return Repository.RemoteBaseline(0L, -1, confirmedEmpty = true)
        }
        val fallbackSec = candidates.firstOrNull { it.progressSec >= 0 }?.progressSec
            ?: ep.progressSec.takeIf { it >= 0 }
            ?: -1
        return Repository.RemoteBaseline(0L, fallbackSec, confirmedEmpty = false)
    }

    private fun applyManualPlayedState(
        ep: Episode,
        played: Boolean,
        epoch: Long,
        account: String?,
        capturedIntent: Long,
        opSeq: Long,
        onResult: ((ManualPlayedResult) -> Unit)?,
    ) {
        if (accountSwitching || epoch != accountEpoch || account != store.activeAccountId || episodeOpSeq[ep.eid] != opSeq) {
            return
        }
        val needsRemoteSync = !store.isDemo && store.isLoggedIn && account != null
        val metadataValid = (!played || ep.durationSec > 0) && (!needsRemoteSync || ep.pid.isNotEmpty())
        if (!metadataValid) {
            onResult?.invoke(ManualPlayedResult.Failed)
            return
        }

        val targetSec = if (played) ep.durationSec else 0
        val targetMs = targetSec * 1000L
        val baseline = resolveManualBaseline(ep, epoch)

        val staged = if (needsRemoteSync) {
            val item = store.stagePendingProgress(
                ep = ep,
                progressSec = targetSec,
                account = account,
                baseRemotePlayedAtMs = baseline.playedAtMs,
                baseRemoteProgressSec = baseline.progressSec,
                baseConfirmedEmpty = baseline.confirmedEmpty,
            )
            if (item == null) {
                onResult?.invoke(ManualPlayedResult.Failed)
                return
            }
            item
        } else {
            null
        }

        val e = engine
        val isActive = e?.currentEid == ep.eid || activeSession?.eid == ep.eid
        val intentUnchanged = intentId == capturedIntent
        if (isActive && intentUnchanged) {
            bumpIntent(clearResolving = true)
            resumptionPassToken = null
            deferredPlayAction = null
            e?.pauseSilent(if (e.currentEid == ep.eid) targetMs else null)
        } else if (e != null && e.currentEid == ep.eid) {
            // 元数据补全期间已有新起播意图（如点播 B 集解析中）：绝不递增全局 intentId，仅静默暂停并清空脏状态
            e.pauseSilent(targetMs)
        }
        val cur = activeSession
        if (cur != null && cur.accountEpoch == epoch && cur.eid == ep.eid) {
            val updated = cur.copy(
                episode = ep.copy(progressSec = targetSec, finished = played),
                authority = WriteAuthority.UserOverride,
                remotePlayedAtMs = baseline.playedAtMs,
                remoteProgressSec = baseline.progressSec,
                remoteConfirmedEmpty = baseline.confirmedEmpty && baseline.playedAtMs == 0L,
                writeEpoch = ++nextWriteEpoch,
            )
            setActiveSession(updated)
            saveVerifiedLocal(updated, targetMs, e?.currentSpeed ?: store.speed)
        } else {
            store.lastPlayed?.takeIf { it.episode.eid == ep.eid }?.let { lp ->
                store.lastPlayed = lp.copy(
                    episode = ep.copy(progressSec = targetSec, finished = played),
                    positionMs = targetMs,
                    savedAt = System.currentTimeMillis(),
                )
            }
        }

        store.recordLocalProgress(
            eid = ep.eid,
            progressSec = targetSec,
            durationSec = ep.durationSec,
            finished = played,
            manualOverride = true,
        )
        store.invalidateProgressCaches()

        if (staged == null) {
            onResult?.invoke(ManualPlayedResult.Synced)
            return
        }

        ioScope.launch {
            val guard = {
                !accountSwitching &&
                    epoch == accountEpoch &&
                    account == store.activeAccountId &&
                    episodeOpSeq[ep.eid] == opSeq
            }
            val uploaded = runCatching { store.uploadVerifiedProgress(staged, account, guard) }.getOrDefault(false)
            if (!guard()) return@launch
            if (uploaded) {
                val uploadedTs = PlaybackSync.parseIsoMs(staged.playedAt) ?: 0L
                mainScope.launch {
                    advanceBaseline(epoch, ep.eid, uploadedTs, targetSec)
                }
                if (played) {
                    runCatching { store.markPlayed(ep, account, guard) }
                }
                mainScope.launch {
                    if (guard()) onResult?.invoke(ManualPlayedResult.Synced)
                }
            } else {
                mainScope.launch {
                    if (guard()) onResult?.invoke(ManualPlayedResult.QueuedOffline)
                }
            }
        }
    }

    private fun advanceBaseline(
        epoch: Long,
        eid: String,
        remoteTs: Long,
        remoteSec: Int,
        targetSessionId: Long? = null,
    ) {
        if (epoch != accountEpoch || remoteTs <= 0L) return
        val cur = activeSession
        if (cur != null && cur.accountEpoch == epoch && cur.eid == eid && (targetSessionId == null || cur.sessionId == targetSessionId)) {
            if (remoteTs > cur.remotePlayedAtMs) {
                setActiveSession(
                    cur.copy(
                        remotePlayedAtMs = remoteTs,
                        remoteProgressSec = remoteSec,
                        remoteConfirmedEmpty = false,
                    ),
                )
            }
        }
        // 同步推进同账号同集在途写入基线，避免本机自身补发/上传产生的新时间戳被后续同步误判为远端冲突
        for ((seq, meta) in inFlightWrites) {
            if (meta.accountEpoch == epoch && meta.eid == eid && remoteTs > meta.remotePlayedAtMs) {
                inFlightWrites.replace(seq, meta, meta.copy(remotePlayedAtMs = remoteTs))
            }
        }
        store.lastPlayed?.takeIf { it.episode.eid == eid && it.verified }?.let { lp ->
            if (remoteTs > lp.remotePlayedAtMs) {
                store.lastPlayed = lp.copy(
                    remotePlayedAtMs = remoteTs,
                    remoteProgressSec = remoteSec,
                    remoteConfirmedEmpty = false,
                )
            }
        }
    }

    private fun triggerColdOrAccountSync(showSkeleton: Boolean) {
        if (accountSwitching || !store.isLoggedIn || store.isDemo) return
        if (nonRetryableErrorEpoch == accountEpoch) return
        val e = engine
        val busy = e?.isPlaying == true || e?.playWhenReady == true || _resolving.value
        if (showSkeleton && !busy) {
            scheduleSkeletonWindow()
        }
        launchBackgroundSync()
    }

    /** M6 + m3: 启动后台同步；遇可重试失败或会话仍未完成仲裁（StayUnverified）时按阶梯退避继续核对，不可重试错误立即停止 */
    private fun launchBackgroundSync() {
        val epoch = accountEpoch
        mainScope.launch {
            val res = startOrJoinFullSync().await()
            if (accountSwitching || epoch != accountEpoch) return@launch
            if ((!res.ok && res.retryable) || (res.ok && res.needsFollowUp)) {
                ensureRetryLoopIfNeeded()
            }
        }
    }

    private fun scheduleSkeletonWindow() {
        cancelSkeleton()
        val epoch = accountEpoch
        skeletonDelayJob = mainScope.launch {
            delay(SKELETON_SHOW_DELAY_MS)
            val e = engine
            val busy = e?.isPlaying == true || e?.playWhenReady == true || _resolving.value
            if (!accountSwitching && epoch == accountEpoch && fullSyncedEpoch != epoch && !busy) {
                _syncingBar.value = true
            }
        }
        skeletonTimeoutJob = mainScope.launch {
            delay(SKELETON_MAX_MS)
            if (epoch == accountEpoch) {
                _syncingBar.value = false
                skeletonDelayJob?.cancel()
            }
        }
    }

    private fun cancelSkeleton() {
        skeletonDelayJob?.cancel()
        skeletonDelayJob = null
        skeletonTimeoutJob?.cancel()
        skeletonTimeoutJob = null
        _syncingBar.value = false
    }

    /** M4: 已有 audioUrl 但缺 pid 走 1.5s 超时先出声后，在后台静默补齐 pid（按账号代次 + eid 安全合并，同集章节重建会话不丢失） */
    private fun scheduleBackgroundPidFill(session: PlaybackSession) {
        val epoch = session.accountEpoch
        val targetEid = session.eid
        mainScope.launch {
            val resolved = ensurePlayableSafe(session.episode, fast = false)
            if (resolved.pid.isEmpty() || accountSwitching || epoch != accountEpoch) return@launch
            val cur = activeSession
            if (cur != null && cur.accountEpoch == epoch && cur.eid == targetEid && cur.episode.pid.isEmpty()) {
                val patched = cur.episode.copy(
                    pid = resolved.pid,
                    podcastTitle = cur.episode.podcastTitle.ifEmpty { resolved.podcastTitle },
                    coverUrl = cur.episode.coverUrl.ifEmpty { resolved.coverUrl },
                )
                setActiveSession(cur.copy(episode = patched))
            }
            store.lastPlayed?.takeIf { it.episode.eid == targetEid && it.episode.pid.isEmpty() }?.let { lp ->
                store.lastPlayed = lp.copy(
                    episode = lp.episode.copy(
                        pid = resolved.pid,
                        podcastTitle = lp.episode.podcastTitle.ifEmpty { resolved.podcastTitle },
                        coverUrl = lp.episode.coverUrl.ifEmpty { resolved.coverUrl },
                    ),
                )
            }
        }
    }

    private fun ensureRetryLoopIfNeeded() {
        if (accountSwitching || !store.isLoggedIn || store.isDemo || nonRetryableErrorEpoch == accountEpoch) return
        if (retryLoopJob?.isActive == true) return
        val epoch = accountEpoch
        retryLoopJob = mainScope.launch {
            for (d in retryDelaysMs) {
                delay(d)
                // M3: 已在后台收到不可重试错误（如恢复播放先超时后 403）时立即退出，不再重发
                if (accountSwitching || epoch != accountEpoch || nonRetryableErrorEpoch == epoch || !store.isLoggedIn || store.isDemo) return@launch
                val e = engine
                val playing = e?.isPlaying == true || e?.playWhenReady == true
                val cur = activeSession
                val needsWork = fullSyncedEpoch != epoch || cur?.authority == WriteAuthority.Unverified
                if (!needsWork) return@launch
                if (!inForeground && !playing) return@launch
                val res = startOrJoinFullSync().await()
                if (!res.ok && !res.retryable) return@launch
                if (res.ok && activeSession?.authority != WriteAuthority.Unverified) return@launch
            }
        }
    }

    /** 统一授权守卫（B3）：SwitchEpisode / SeekCurrent / KeepLocal 全部走同一套必要条件 */
    private fun canAuthorize(
        eid: String,
        snap: Repository.RemoteSyncSnapshot,
        flushOutcome: Repository.FlushOutcome,
        requireNonZeroRemoteTs: Boolean = false,
    ): Boolean {
        if (eid !in snap.queriedEids) return false
        if (flushOutcome.held.any { it.eid == eid } || store.pendingProgress.any { it.eid == eid }) return false
        val remote = snap.remoteOf(eid)
        if (remote == null) return !requireNonZeroRemoteTs
        return if (requireNonZeroRemoteTs) remote.second > 0L else (remote.second > 0L || remote.first <= 0)
    }

    /** 真正单飞复用的全量同步：调用方超时不取消后台同步任务 */
    private fun startOrJoinFullSync(): Deferred<FullSyncResult> {
        val epoch = accountEpoch
        val existing = inFlightFullSync
        if (existing != null && existing.epoch == epoch && existing.deferred.isActive) {
            return existing.deferred
        }
        val account = store.activeAccountId
        val startedUserSeq = userMutationSeq
        val deferred = mainScope.async {
            if (accountSwitching || !store.isLoggedIn || store.isDemo || account == null) {
                return@async FullSyncResult(ok = false, retryable = false)
            }
            val currentEid = activeSession?.eid ?: engine?.currentEid ?: store.lastPlayed?.episode?.eid
            val snap = try {
                store.remoteSyncSnapshot(currentEid, account)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AccountSwitchedException) {
                return@async FullSyncResult(ok = false, retryable = false)
            } catch (e: Throwable) {
                val retryable = isRetryableSyncError(e)
                if (!retryable) markNonRetryableError(epoch)
                DebugLog.kv("sync", "pull_err", "retryable" to retryable, "error" to "${e.javaClass.simpleName}:${e.message.orEmpty().take(80)}")
                return@async FullSyncResult(ok = false, retryable = retryable)
            }
            if (accountSwitching || epoch != accountEpoch || account != store.activeAccountId) {
                return@async FullSyncResult(ok = false, retryable = false)
            }

            // B2: 拿到远端快照后、挂起补发前立即先按已知远端进度撤销受影响活跃会话及在途旧上传，彻底封堵补发窗口内切集产生旧 P2
            revokeConflictedWrites(epoch = epoch, snap = snap)

            // B2: 冲突发现瞬间在 progressLock 内永久作废当前写授权代次及在途同集写入，彻底封堵仲裁窗口内新 P2 与后续重授权复活
            val flushOutcome = runCatching {
                store.reconcileAndFlushPending(account, snap.rawProgressMap, snap.queriedEids) { conflictEids ->
                    revokeConflictedWrites(epoch = epoch, conflictEids = conflictEids, snap = snap)
                }
            }.getOrElse { e ->
                if (e is CancellationException) throw e
                Repository.FlushOutcome(held = store.pendingProgress)
            }
            if (accountSwitching || epoch != accountEpoch || account != store.activeAccountId) {
                return@async FullSyncResult(ok = false, retryable = false)
            }

            // B3 + M1: 将成功补发结果合并进 effectiveSnap，并同步重算 effectiveLatest，确保跨集切换也消费最新基线
            val mergedRaw = snap.rawProgressMap.toMutableMap()
            val mergedQueried = snap.queriedEids.toMutableSet()
            for (uploaded in flushOutcome.uploaded) {
                val ts = PlaybackSync.parseIsoMs(uploaded.playedAt) ?: 0L
                advanceBaseline(epoch, uploaded.eid, ts, uploaded.progressSec)
                mergedRaw[uploaded.eid] = uploaded.progressSec to uploaded.playedAt
                mergedQueried += uploaded.eid
            }
            val effectiveLatest = when {
                snap.historyEpisodes.isNotEmpty() -> PlaybackSync.pickLatest(snap.historyEpisodes, mergedRaw)
                snap.latest != null -> {
                    val up = flushOutcome.uploaded.lastOrNull { it.eid == snap.latest.episode.eid }
                    if (up != null) {
                        val upTs = PlaybackSync.parseIsoMs(up.playedAt) ?: snap.latest.playedAtMs
                        if (upTs >= snap.latest.playedAtMs) {
                            snap.latest.copy(
                                episode = snap.latest.episode.copy(progressSec = up.progressSec),
                                progressSec = up.progressSec,
                                playedAtMs = upTs,
                            )
                        } else snap.latest
                    } else snap.latest
                }
                else -> null
            }
            val effectiveSnap = Repository.RemoteSyncSnapshot(
                latest = effectiveLatest,
                queriedEids = mergedQueried,
                rawProgressMap = mergedRaw,
                historyEpisodes = snap.historyEpisodes,
            )

            // B2: 补发结束后以原始服务端快照 snap + 冲突集复核活跃会话及在途写入（绝不用含本机自身 uploaded 的 effectiveSnap，防误撤自身共享 writeEpoch）
            val postConflicts = (flushOutcome.dropped + flushOutcome.held).mapTo(HashSet()) { it.eid }
            revokeConflictedWrites(epoch = epoch, conflictEids = postConflicts, snap = snap)

            applyFullSyncResult(epoch, account, effectiveSnap, flushOutcome, startedUserSeq)
        }
        inFlightFullSync = InFlightSync(epoch, deferred)
        deferred.invokeOnCompletion {
            if (inFlightFullSync?.deferred === deferred) inFlightFullSync = null
        }
        return deferred
    }

    private suspend fun applyFullSyncResult(
        epoch: Long,
        account: String,
        snap: Repository.RemoteSyncSnapshot,
        flushOutcome: Repository.FlushOutcome,
        startedUserSeq: Long,
    ): FullSyncResult {
        fullSyncedEpoch = epoch
        lastFullSyncElapsedMs = clockElapsedMs()
        cancelSkeleton()

        val e = engine
        val capturedEngineEpoch = engineEpoch
        val playing = e != null && (e.isPlaying || e.playWhenReady)
        val curSession = activeSession
        var resolvedCrossDeviceSwitch = false

        if (!playing) {
            // M5 + M8: 同步在途发生用户操作，或处于暂停拖动 1.5s 防抖保护期内，禁止旧/新同步覆盖用户刚拖动的位置
            val inSeekProtect = curSession?.authority == WriteAuthority.UserOverride && clockElapsedMs() <= userSeekProtectUntilMs
            if (userMutationSeq != startedUserSeq || inSeekProtect) {
                finishFullSync(epoch, snap)
                return FullSyncResult(ok = true, retryable = false)
            }

            val localNow = store.lastPlayed
            // B1 核心：暂停态若当前加载的是未验证新集 B（与可信 lastPlayed A 不同），绝不拿 A 的决策套在 B 头上！
            if (curSession != null && curSession.accountEpoch == epoch && curSession.authority == WriteAuthority.Unverified && curSession.eid != localNow?.episode?.eid) {
                val subRes = reconcilePausedUnverifiedSession(epoch, account, curSession, snap, flushOutcome, e, capturedEngineEpoch)
                if (subRes.ok) {
                    finishFullSync(epoch, snap)
                }
                return subRes
            }

            val localEid = localNow?.episode?.eid
            val curRemoteForLocal = localEid?.let { snap.remoteOf(it) }
            // 若该集刚在 pending 仲裁中因远端更新而被丢弃，暂停态对账强制按未验证处理，绝不让旧位置反杀手机
            val effectiveLocal = if (localNow != null && flushOutcome.dropped.any { it.eid == localNow.episode.eid }) {
                localNow.copy(verified = false)
            } else {
                localNow
            }
            when (val decision = PlaybackSync.decide(effectiveLocal, store.pendingProgress, snap.latest, curRemoteForLocal)) {
                is PlaybackSync.Decision.SwitchEpisode -> {
                    val full = ensurePlayableSafe(decision.episode, fast = true)
                    // M1: 挂起恢复后严格核对 engineEpoch 与 engine 身份，绝不操作已销毁旧引擎或覆盖新引擎会话
                    if (accountSwitching || epoch != accountEpoch || account != store.activeAccountId || engine !== e || engineEpoch != capturedEngineEpoch) {
                        return FullSyncResult(ok = false, retryable = false)
                    }
                    val stillIdle = e == null || (!e.isPlaying && !e.playWhenReady)
                    if (stillIdle && userMutationSeq == startedUserSeq) {
                        if (full.audioUrl.isNotEmpty()) {
                            resolvedCrossDeviceSwitch = true
                            val remoteSec = snap.latest?.progressSec ?: (decision.positionMs / 1000).toInt()
                            val auth = canAuthorize(full.eid, snap, flushOutcome, requireNonZeroRemoteTs = true) && decision.playedAtMs > 0L
                            val s = if (auth) {
                                bindVerifiedSession(full, PlayOrigin.Resume, decision.playedAtMs, remoteSec)
                            } else {
                                bindUnverifiedSession(full, PlayOrigin.Resume, decision.playedAtMs, remoteSec)
                            }
                            e?.loadSilent(full, decision.positionMs)
                            if (auth) {
                                saveVerifiedLocal(s, decision.positionMs, e?.currentSpeed ?: store.speed)
                            }
                            store.recordLocalProgress(full.eid, (decision.positionMs / 1000).toInt(), full.durationSec, full.finished)
                            store.resetHistoryMark(account)
                            DebugLog.kv("sync", "apply_switch", "eid" to full.eid.take(8), "sec" to (decision.positionMs / 1000), "auth" to auth)
                        } else {
                            if (curSession != null && curSession.accountEpoch == epoch) {
                                setActiveSession(revokeSessionWriteEpoch(curSession))
                            }
                            DebugLog.kv("sync", "switch_unplayable", "eid" to decision.episode.eid.take(8))
                        }
                    }
                }
                is PlaybackSync.Decision.SeekCurrent -> {
                    val ep = localNow?.episode?.takeIf { it.eid == decision.eid }
                        ?: curSession?.episode?.takeIf { it.eid == decision.eid }
                    val stillIdle = e == null || (!e.isPlaying && !e.playWhenReady)
                    if (ep != null && stillIdle && userMutationSeq == startedUserSeq && epoch == accountEpoch && account == store.activeAccountId) {
                        val remoteSec = snap.remoteOf(ep.eid)?.first ?: (decision.positionMs / 1000).toInt()
                        val auth = canAuthorize(ep.eid, snap, flushOutcome)
                        val s = if (auth) {
                            bindVerifiedSession(ep, PlayOrigin.Resume, decision.playedAtMs, remoteSec)
                        } else {
                            bindUnverifiedSession(ep, PlayOrigin.Resume, decision.playedAtMs, remoteSec)
                        }
                        if (e != null) {
                            if (e.mediaItemCount == 0 || e.currentEid != ep.eid || e.hasError) {
                                e.loadSilent(ep, decision.positionMs)
                            } else {
                                e.seekSilent(decision.positionMs)
                            }
                        }
                        if (auth) {
                            saveVerifiedLocal(s, decision.positionMs, e?.currentSpeed ?: store.speed)
                        }
                        store.recordLocalProgress(ep.eid, (decision.positionMs / 1000).toInt(), ep.durationSec, ep.finished)
                        store.resetHistoryMark(account)
                        DebugLog.kv("sync", "apply_seek", "eid" to ep.eid.take(8), "sec" to (decision.positionMs / 1000), "auth" to auth)
                    }
                }
                PlaybackSync.Decision.KeepLocal -> {
                    val ep = localNow?.episode ?: curSession?.episode
                    if (ep != null && epoch == accountEpoch && (curSession == null || curSession.eid == ep.eid)) {
                        if (canAuthorize(ep.eid, snap, flushOutcome)) {
                            val remoteEntry = snap.remoteOf(ep.eid)
                            val curTs = curSession?.remotePlayedAtMs ?: localNow?.remotePlayedAtMs ?: 0L
                            val curSec = curSession?.remoteProgressSec ?: localNow?.remoteProgressSec ?: -1
                            val remoteTs = maxOf(curTs, remoteEntry?.second ?: 0L)
                            val remoteSec = if (remoteEntry != null && remoteEntry.second >= curTs) remoteEntry.first else curSec
                            val s = bindVerifiedSession(
                                ep = ep,
                                origin = curSession?.origin ?: PlayOrigin.Resume,
                                remotePlayedAtMs = remoteTs,
                                remoteProgressSec = remoteSec,
                                remoteConfirmedEmpty = remoteEntry == null && remoteTs == 0L,
                            )
                            store.lastPlayed?.takeIf { it.episode.eid == ep.eid }?.let { lp ->
                                val nextRemoteTs = maxOf(lp.remotePlayedAtMs, remoteTs)
                                val nextEmpty = remoteEntry == null && nextRemoteTs == 0L
                                if (remoteTs > lp.remotePlayedAtMs || !lp.verified || lp.remoteConfirmedEmpty != nextEmpty) {
                                    store.lastPlayed = lp.copy(
                                        remotePlayedAtMs = nextRemoteTs,
                                        remoteProgressSec = if (remoteSec >= 0) remoteSec else lp.remoteProgressSec,
                                        verified = true,
                                        remoteConfirmedEmpty = nextEmpty,
                                    )
                                }
                            }
                            setActiveSession(s)
                        }
                    }
                }
            }
        } else if (curSession != null && curSession.accountEpoch == epoch && curSession.authority == WriteAuthority.Unverified) {
            val covered = curSession.eid in snap.queriedEids
            var curRemoteForSession = if (covered) snap.remoteOf(curSession.eid) else null
            var queriedForSession = covered
            if (!covered) {
                try {
                    curRemoteForSession = store.episodeRemoteProgressFast(curSession.episode, account)
                    queriedForSession = true
                } catch (ex: CancellationException) {
                    throw ex
                } catch (_: AccountSwitchedException) {
                    return FullSyncResult(ok = false, retryable = false)
                } catch (ex: Throwable) {
                    if (!isRetryableSyncError(ex)) {
                        markNonRetryableError(epoch)
                        return FullSyncResult(ok = false, retryable = false)
                    }
                    queriedForSession = false
                }
                // M1: 挂起补查恢复后严格检查 engineEpoch 与 engine 身份
                if (accountSwitching || epoch != accountEpoch || engine !== e || engineEpoch != capturedEngineEpoch || activeSession?.sessionId != curSession.sessionId || activeSession?.authority != WriteAuthority.Unverified) {
                    return FullSyncResult(ok = false, retryable = false)
                }
            }

            val curPosMs = e!!.currentPositionMs.coerceAtLeast(0L)
            val action = PlaybackSync.reconcilePlaying(
                currentEpisode = curSession.episode,
                currentPositionMs = curPosMs,
                origin = curSession.origin,
                localBaseline = store.lastPlayed,
                latestRemote = snap.latest,
                currentEpisodeRemote = curRemoteForSession,
                remoteQueried = queriedForSession,
            )
            when (action) {
                ReconcileAction.StayUnverified -> Unit
                is ReconcileAction.UnlockVerified -> {
                    val nextRemoteTs = maxOf(curSession.remotePlayedAtMs, action.remotePlayedAtMs)
                    val unlocked = curSession.copy(
                        authority = WriteAuthority.Verified,
                        remotePlayedAtMs = nextRemoteTs,
                        remoteProgressSec = if (action.remoteProgressSec >= 0) action.remoteProgressSec else curSession.remoteProgressSec,
                        remoteConfirmedEmpty = curRemoteForSession == null && nextRemoteTs == 0L,
                        writeEpoch = ++nextWriteEpoch,
                    )
                    setActiveSession(unlocked)
                    // M3: 仅在真正出声时落盘与顶置历史；进度上报交给 PlaybackService 严格按单调时钟 3 秒首报，不提前旁路上报
                    if (e.isPlaying) {
                        saveVerifiedLocal(unlocked, curPosMs, e.currentSpeed)
                        markVerifiedPlayed(unlocked, account)
                    }
                    DebugLog.kv("sync", "reconcile_unlock", "eid" to unlocked.eid.take(8), "playing" to e.isPlaying)
                }
                is ReconcileAction.AutoSeek -> {
                    val unlocked = curSession.copy(
                        authority = WriteAuthority.Verified,
                        remotePlayedAtMs = action.playedAtMs,
                        remoteProgressSec = action.serverSec,
                        writeEpoch = ++nextWriteEpoch,
                    )
                    setActiveSession(unlocked)
                    e.seekSilent(action.positionMs)
                    store.recordLocalProgress(unlocked.eid, (action.positionMs / 1000).toInt(), unlocked.episode.durationSec)
                    // M3: 缓冲未出声前不覆写可信 LastPlayed 也不提前顶置历史
                    if (e.isPlaying) {
                        saveVerifiedLocal(unlocked, action.positionMs, e.currentSpeed)
                        markVerifiedPlayed(unlocked, account)
                    }
                    _notice.value = SyncNotice(
                        id = ++nextNoticeId,
                        accountEpoch = epoch,
                        sessionId = unlocked.sessionId,
                        message = "从 ${Fmt.clock(action.positionMs)} 继续播放",
                        durationMs = 3_500L,
                        writeEpoch = unlocked.writeEpoch,
                    )
                    DebugLog.kv("sync", "reconcile_autoseek", "eid" to unlocked.eid.take(8), "sec" to (action.positionMs / 1000))
                }
                is ReconcileAction.SuggestSeekEarlier -> {
                    val key = curSession.sessionId to action.playedAtMs
                    if (notifiedConflictKey != key) {
                        notifiedConflictKey = key
                        _notice.value = SyncNotice(
                            id = ++nextNoticeId,
                            accountEpoch = epoch,
                            sessionId = curSession.sessionId,
                            message = "上次听到 ${Fmt.clock(action.positionMs)}",
                            actionLabel = "跳转",
                            action = SyncNotice.Action.SeekEarlier(curSession.eid, action.positionMs, action.playedAtMs, action.serverSec),
                            durationMs = CONFLICT_NOTICE_DURATION_MS,
                            writeEpoch = curSession.writeEpoch,
                            currentRemotePlayedAtMs = action.playedAtMs,
                            currentRemoteProgressSec = action.serverSec,
                        )
                        DebugLog.kv("sync", "reconcile_suggest_earlier", "eid" to curSession.eid.take(8), "sec" to (action.positionMs / 1000))
                    }
                }
                is ReconcileAction.SuggestSwitchEpisode -> {
                    val key = curSession.sessionId to action.playedAtMs
                    if (notifiedConflictKey != key) {
                        notifiedConflictKey = key
                        val title = action.episode.title.let { if (it.length > 14) it.take(14) + "…" else it }
                        val posText = if (action.positionMs > 0L) " ${Fmt.clock(action.positionMs)}" else ""
                        _notice.value = SyncNotice(
                            id = ++nextNoticeId,
                            accountEpoch = epoch,
                            sessionId = curSession.sessionId,
                            message = "继续听《$title》$posText",
                            actionLabel = "切换",
                            action = SyncNotice.Action.SwitchEpisode(action.episode, action.positionMs, action.playedAtMs),
                            durationMs = CONFLICT_NOTICE_DURATION_MS,
                            writeEpoch = curSession.writeEpoch,
                            currentRemotePlayedAtMs = curRemoteForSession?.second ?: 0L,
                            currentRemoteProgressSec = curRemoteForSession?.first ?: -1,
                            currentRemoteConfirmedEmpty = queriedForSession && curRemoteForSession == null,
                        )
                        DebugLog.kv("sync", "reconcile_suggest_switch", "to" to action.episode.eid.take(8))
                    }
                }
            }
        }

        finishFullSync(epoch, snap, resolvedCrossDeviceSwitch = resolvedCrossDeviceSwitch)
        // m3: 区分“请求成功”与“会话已完成仲裁”：仍为 Unverified 时标记 needsFollowUp 供外层继续温和核对
        val stillUnverified = activeSession?.let { it.accountEpoch == epoch && it.authority == WriteAuthority.Unverified } == true
        return FullSyncResult(ok = true, retryable = false, needsFollowUp = stillUnverified)
    }

    private fun buildRemoteHistoryFingerprint(
        epoch: Long,
        snap: Repository.RemoteSyncSnapshot,
    ): RemoteHistoryFingerprint {
        val episodes = snap.historyEpisodes.map { ep ->
            val entry = snap.rawProgressMap[ep.eid]
            val sec = entry?.first ?: ep.progressSec
            RemoteEpisodeState(
                eid = ep.eid,
                hasProgressEntry = entry != null,
                hasProgress = sec > 0,
                finished = ep.finished,
                completed = ep.isCompletedAt(sec),
            )
        }
        val listeningEids = PlaybackSync.filterListening(snap.historyEpisodes, snap.rawProgressMap).map { it.eid }
        return RemoteHistoryFingerprint(
            accountEpoch = epoch,
            episodes = episodes,
            listeningEids = listeningEids,
        )
    }

    private fun finishFullSync(
        epoch: Long,
        snap: Repository.RemoteSyncSnapshot,
        resolvedCrossDeviceSwitch: Boolean = false,
    ) {
        val next = buildRemoteHistoryFingerprint(epoch, snap)
        val prev = lastRemoteHistoryFingerprint?.takeIf { it.accountEpoch == epoch }
        val historyChanged = if (prev == null) {
            next.episodes.isNotEmpty() || next.listeningEids.isNotEmpty()
        } else {
            prev.episodes != next.episodes || prev.listeningEids != next.listeningEids
        }
        lastRemoteHistoryFingerprint = next
        if (historyChanged || resolvedCrossDeviceSwitch) {
            store.invalidateProgressCaches()
            _historyRevision.value = _historyRevision.value + 1
        }
        _syncVersion.value = _syncVersion.value + 1
    }

    /** B1 + M1: 暂停态下单独仲裁未验证的当前集，恢复后严格校验 engineEpoch */
    private suspend fun reconcilePausedUnverifiedSession(
        epoch: Long,
        account: String,
        curSession: PlaybackSession,
        snap: Repository.RemoteSyncSnapshot,
        flushOutcome: Repository.FlushOutcome,
        e: Engine?,
        capturedEngineEpoch: Long,
    ): FullSyncResult {
        val covered = curSession.eid in snap.queriedEids
        val remoteEntry = if (covered) {
            snap.remoteOf(curSession.eid)
        } else {
            try {
                store.episodeRemoteProgressFast(curSession.episode, account)
            } catch (ex: CancellationException) {
                throw ex
            } catch (_: AccountSwitchedException) {
                return FullSyncResult(ok = false, retryable = false)
            } catch (ex: Throwable) {
                val retryable = isRetryableSyncError(ex)
                if (!retryable) markNonRetryableError(epoch)
                return FullSyncResult(ok = false, retryable = retryable)
            }
        }
        if (accountSwitching || epoch != accountEpoch || engine !== e || engineEpoch != capturedEngineEpoch || activeSession?.sessionId != curSession.sessionId) {
            return FullSyncResult(ok = false, retryable = false)
        }
        val hasConflict = flushOutcome.held.any { it.eid == curSession.eid } || store.pendingProgress.any { it.eid == curSession.eid }
        if (hasConflict || (remoteEntry != null && remoteEntry.second <= 0L && remoteEntry.first > 0)) {
            return FullSyncResult(ok = true, retryable = false, needsFollowUp = true)
        }
        val targetMs = if (remoteEntry != null) PlaybackSync.resumeMs(curSession.episode, remoteEntry.first) else (e?.currentPositionMs ?: 0L)
        val unlocked = curSession.copy(
            authority = WriteAuthority.Verified,
            remotePlayedAtMs = remoteEntry?.second ?: 0L,
            remoteProgressSec = remoteEntry?.first ?: -1,
            remoteConfirmedEmpty = remoteEntry == null,
            writeEpoch = ++nextWriteEpoch,
        )
        setActiveSession(unlocked)
        if (remoteEntry != null && e != null && kotlin.math.abs(targetMs - e.currentPositionMs) > PlaybackSync.POSITION_TOLERANCE_MS) {
            e.seekSilent(targetMs)
        }
        saveVerifiedLocal(unlocked, targetMs, e?.currentSpeed ?: store.speed)
        store.recordLocalProgress(unlocked.eid, (targetMs / 1000).toInt(), unlocked.episode.durationSec)
        return FullSyncResult(ok = true, retryable = false, needsFollowUp = false)
    }

    private suspend fun ensurePlayableSafe(ep: Episode, fast: Boolean = true): Episode = try {
        store.ensurePlayable(ep, fast = fast)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        ep
    }

    private fun newSession(
        ep: Episode,
        origin: PlayOrigin,
        authority: WriteAuthority,
        remotePlayedAtMs: Long = 0L,
        remoteProgressSec: Int = -1,
        remoteConfirmedEmpty: Boolean = false,
    ) = PlaybackSession(
        accountId = store.activeAccountId,
        accountEpoch = accountEpoch,
        sessionId = ++nextSessionId,
        eid = ep.eid,
        episode = ep,
        origin = origin,
        authority = authority,
        remotePlayedAtMs = remotePlayedAtMs,
        remoteProgressSec = remoteProgressSec,
        remoteConfirmedEmpty = remoteConfirmedEmpty && remotePlayedAtMs == 0L,
        writeEpoch = ++nextWriteEpoch,
    )

    private data class SingleProgResult(val queried: Boolean, val remote: Pair<Int, Long>?, val retryable: Boolean)

    companion object {
        const val PLAY_GATE_TIMEOUT_MS = 1_500L
        const val RESUMPTION_TIMEOUT_MS = 900L
        const val RESUMPTION_PASS_TTL_MS = 2_000L
        const val RESUMPTION_FAILURE_GUARD_MS = 250L
        const val USER_SEEK_PROTECT_MS = 2_500L
        const val SYNC_FRESH_MS = 5 * 60 * 1_000L
        const val SKELETON_SHOW_DELAY_MS = 180L
        const val SKELETON_MAX_MS = 1_500L
        const val CONFLICT_NOTICE_DURATION_MS = 9_000L
        private val DEFAULT_RETRY_LOOP_MS = longArrayOf(5_000L, 10_000L, 20_000L, 30_000L, 30_000L, 30_000L)
    }
}
