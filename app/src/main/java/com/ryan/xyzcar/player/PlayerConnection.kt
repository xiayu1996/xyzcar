package com.ryan.xyzcar.player

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.flow.combine
import com.ryan.xyzcar.App
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.LastPlayed
import com.ryan.xyzcar.data.PlaybackSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class PlayerUi(
    val episode: Episode? = null,
    val isPlaying: Boolean = false,
    val buffering: Boolean = false,
    /** 缓冲好就会出声；暂停时的缓冲不算 */
    val waiting: Boolean = false,
    val resolving: Boolean = false,
    val syncingBar: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val speed: Float = 1f,
    val connected: Boolean = false,
    val errorMessage: String? = null,
)

/**
 * UI 层播放器连接与薄代理：
 * - 播放意图与多端同步全部收口到进程级唯一的 [PlaybackCoordinator]（服务侧）
 * - 自身仅负责绑定 MediaController、刷新进度显示与转发用户交互
 */
class PlayerConnection(
    private val context: Context,
    private val onPlaybackInitiated: () -> Unit = {},
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + com.ryan.xyzcar.CrashLog.guard("player_ui"))
    private val app = App.instance
    private val coordinator = app.coordinator
    private val episodes = EpisodeReader()
    private var controller: MediaController? = null
    private val ticker = ProgressTicker(
        scope = scope,
        isPlaying = { controller?.isPlaying == true },
        onTick = ::refresh,
    )

    private val _state = MutableStateFlow(
        app.local.lastPlayed?.let {
            PlayerUi(
                episode = it.episode,
                resolving = coordinator.resolving.value,
                syncingBar = coordinator.syncingBar.value,
                positionMs = it.positionMs,
                durationMs = it.episode.durationSec * 1000L,
                speed = app.local.speed,
            )
        } ?: PlayerUi(
            resolving = coordinator.resolving.value,
            syncingBar = coordinator.syncingBar.value,
            speed = app.local.speed,
        ),
    )
    val state: StateFlow<PlayerUi> = _state.asStateFlow()

    /** 不跟随每 0.5 秒的进度变化，播放时列表页不用一秒重组两次 */
    val playingEid: StateFlow<String?> = _state.map { if (it.isPlaying) it.episode?.eid else null }
        .distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, null)
    val currentEid: StateFlow<String?> = _state.map { it.episode?.eid }
        .distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, _state.value.episode?.eid)

    /** 刚点过播放、还在找音频的那一集。此时 [state] 里仍是上一集 */
    private val requestedEid = MutableStateFlow<String?>(null)

    /** 已经点了播放但还没出声的单集 */
    val loadingEid: StateFlow<String?> = combine(_state, requestedEid) { s, asked -> loadingEpisode(s, asked) }
        .distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, null)

    val messages = MutableStateFlow<String?>(null)
    val notice: StateFlow<SyncNotice?> = coordinator.notice
    val syncVersion: StateFlow<Int> = coordinator.syncVersion
    val historyRevision: StateFlow<Int> = coordinator.historyRevision

    init {
        scope.launch {
            coordinator.resolving.collect { r ->
                if (_state.value.resolving != r) _state.value = _state.value.copy(resolving = r)
            }
        }
        scope.launch {
            coordinator.syncingBar.collect { s ->
                if (_state.value.syncingBar != s) _state.value = _state.value.copy(syncingBar = s)
            }
        }
        scope.launch {
            coordinator.syncVersion.collect { refresh() }
        }
        scope.launch {
            coordinator.playbackError.collect { refresh() }
        }
        scope.launch {
            val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
            val c = runCatching { MediaController.Builder(context, token).buildAsync().await() }.getOrNull() ?: return@launch
            controller = c
            c.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = refresh()
                override fun onIsPlayingChanged(isPlaying: Boolean) = ticker.sync()
            })
            refresh()
            ticker.sync()
        }
    }

    private fun refresh() {
        val c = controller ?: return
        val mediaEp = c.currentMediaItem?.let { PlaybackService.resolveEpisode(it) ?: episodes.read(it) }
        val snapshot = resolvePlaybackSnapshot(
            mediaEpisode = mediaEp,
            activeSessionEpisode = coordinator.activeSession?.episode,
            mediaItemCount = c.mediaItemCount,
            currentPositionMs = c.currentPosition,
            readLastPlayed = { app.local.lastPlayed },
        )
        val ep = snapshot.episode
        val dur = c.duration.takeIf { it > 0 } ?: ((ep?.durationSec ?: 0) * 1000L)
        val pos = snapshot.positionMs
        val errorMsg = if (c.isPlaying || c.playbackState == Player.STATE_BUFFERING || c.playbackState == Player.STATE_READY) {
            null
        } else {
            coordinator.activePlaybackErrorMessage(ep?.eid)
        }
        _state.value = PlayerUi(
            episode = ep,
            isPlaying = c.isPlaying,
            buffering = c.playbackState == Player.STATE_BUFFERING,
            waiting = c.playbackState == Player.STATE_BUFFERING && c.playWhenReady,
            resolving = coordinator.resolving.value,
            syncingBar = coordinator.syncingBar.value,
            positionMs = pos,
            durationMs = dur,
            speed = c.playbackParameters.speed,
            connected = true,
            errorMessage = errorMsg,
        )
        if (!coordinator.resolving.value && ep?.eid == requestedEid.value) requestedEid.value = null
    }

    fun cancelAutoNext(afterEid: String) {
        AutoNext.cancelledAfter.value = afterEid
        AutoNext.plan.value = null
    }

    fun swapAutoNext() { PlaybackService.current?.swapAuto(); refresh() }

    fun reloadAccount() {
        _state.value = app.local.lastPlayed?.let {
            PlayerUi(
                episode = it.episode,
                resolving = coordinator.resolving.value,
                syncingBar = coordinator.syncingBar.value,
                positionMs = it.positionMs,
                durationMs = it.episode.durationSec * 1000L,
                speed = app.local.speed,
                connected = controller != null,
            )
        } ?: PlayerUi(
            resolving = coordinator.resolving.value,
            syncingBar = coordinator.syncingBar.value,
            speed = app.local.speed,
            connected = controller != null,
        )
        refresh()
    }

    fun onForeground() {
        coordinator.onForeground()
        ticker.onForeground()
    }

    fun onBackground() {
        ticker.onBackground()
        coordinator.onBackground()
    }

    fun play(ep: Episode) {
        onPlaybackInitiated()
        requestedEid.value = ep.eid
        coordinator.requestPlayEpisode(ep, origin = PlaybackSync.PlayOrigin.ExplicitEpisode)
    }

    /** 队列点播：仅在意图有效且音频可播后才回调 [onAccepted] 移除队列项 */
    /** 听完才移出清单，没听完换别的，它仍留在原位 */
    fun playFromQueue(ep: Episode) {
        onPlaybackInitiated()
        requestedEid.value = ep.eid
        coordinator.requestPlayEpisode(ep, origin = PlaybackSync.PlayOrigin.QueueNext)
    }

    fun playAt(ep: Episode, ms: Long) {
        onPlaybackInitiated()
        requestedEid.value = ep.eid
        coordinator.requestPlayAt(ep, ms)
    }

    fun setEpisodePlayed(
        ep: Episode,
        played: Boolean,
        onResult: ((PlaybackCoordinator.ManualPlayedResult) -> Unit)? = null,
    ) {
        coordinator.setEpisodePlayed(ep, played) { res ->
            refresh()
            onResult?.invoke(res)
        }
        refresh()
    }

    fun togglePlay() {
        requestedEid.value = null
        val c = controller
        val ep = c?.currentMediaItem?.let { PlaybackService.resolveEpisode(it) ?: episodes.read(it) } ?: coordinator.activeSession?.episode ?: app.local.lastPlayed?.episode
        val hasActiveError = coordinator.hasActivePlaybackError(ep?.eid)
        val activePlayback = (c != null && !hasActiveError && (c.isPlaying || (c.playWhenReady && c.playbackState != Player.STATE_ENDED))) || coordinator.resolving.value
        if (activePlayback) {
            coordinator.requestPause()
        } else {
            onPlaybackInitiated()
            coordinator.requestResume()
        }
        refresh()
    }

    fun seekBack() { controller?.seekBack(); refresh() }
    fun seekForward() { controller?.seekForward(); refresh() }

    fun seekTo(ms: Long) {
        val c = controller
        if (c == null || c.mediaItemCount == 0) {
            val ep = _state.value.episode ?: app.local.lastPlayed?.episode
            if (ep != null) {
                onPlaybackInitiated()
                coordinator.requestPlayAt(ep, ms)
            }
            return
        }
        c.seekTo(ms)
        refresh()
    }

    fun cycleSpeed() {
        val c = controller ?: return
        val next = nextSpeed(c.playbackParameters.speed)
        c.playbackParameters = PlaybackParameters(next)
        refresh()
    }

    fun dismissNotice(id: Long? = null, userInitiated: Boolean = true) =
        coordinator.dismissNotice(id, userInitiated = userInitiated)

    fun applyNoticeAction(id: Long) = coordinator.applyNoticeAction(id)

    fun release() {
        ticker.stop()
        controller?.release()
        controller = null
        scope.cancel()
    }

    companion object {
        val SPEEDS = listOf(0.8f, 1.0f, 1.25f, 1.5f, 2.0f)

        fun nextSpeed(current: Float): Float =
            SPEEDS.firstOrNull { it > current + 0.01f } ?: SPEEDS.first()
    }
}

internal data class ResolvedPlaybackSnapshot(
    val episode: Episode?,
    val positionMs: Long,
)

/** 换集时播放器里还是上一集，以刚点的 [asked] 为准 */
internal fun loadingEpisode(s: PlayerUi, asked: String?): String? = when {
    s.resolving -> asked ?: s.episode?.eid
    s.waiting && !s.isPlaying -> s.episode?.eid
    else -> null
}

/** 单次 refresh 内最多读取一次 lastPlayed，避免 mediaItemCount == 0 时重复读 SharedPreferences 与 JSON 解码 */
internal fun resolvePlaybackSnapshot(
    mediaEpisode: Episode?,
    activeSessionEpisode: Episode?,
    mediaItemCount: Int,
    currentPositionMs: Long,
    readLastPlayed: () -> LastPlayed?,
): ResolvedPlaybackSnapshot {
    var cachedLastPlayed: LastPlayed? = null
    var lastPlayedLoaded = false
    fun lastPlayed(): LastPlayed? {
        if (!lastPlayedLoaded) {
            cachedLastPlayed = readLastPlayed()
            lastPlayedLoaded = true
        }
        return cachedLastPlayed
    }

    val ep = mediaEpisode ?: activeSessionEpisode ?: lastPlayed()?.episode
    val pos = when {
        mediaItemCount > 0 -> currentPositionMs.coerceAtLeast(0L)
        ep != null -> lastPlayed()?.takeIf { it.episode.eid == ep.eid }?.positionMs ?: 0L
        else -> 0L
    }
    return ResolvedPlaybackSnapshot(episode = ep, positionMs = pos)
}

/**
 * 前台播放进度轮询器：仅在处于前台且正在播放时启动 500ms 协程循环，
 * 暂停、退后台或释放时立即取消，避免长驻车机进程空闲唤醒主线程。
 */
internal class ProgressTicker(
    private val scope: CoroutineScope,
    private val intervalMs: Long = 500L,
    private val isPlaying: () -> Boolean,
    private val onTick: () -> Unit,
    private val waitNextTick: suspend (Long) -> Unit = ::delay,
) {
    private var inForeground: Boolean = true
    private var tickerJob: Job? = null

    val isRunning: Boolean get() = tickerJob?.isActive == true

    fun sync() {
        if (inForeground && isPlaying()) {
            if (tickerJob?.isActive == true) return
            val job = scope.launch {
                while (isActive && inForeground && isPlaying()) {
                    waitNextTick(intervalMs)
                    if (!isActive || !inForeground || !isPlaying()) break
                    onTick()
                }
            }
            tickerJob = job
            job.invokeOnCompletion {
                if (tickerJob === job) tickerJob = null
            }
        } else {
            stop()
        }
    }

    fun onForeground() {
        inForeground = true
        onTick()
        sync()
    }

    fun onBackground() {
        inForeground = false
        stop()
    }

    fun stop() {
        tickerJob?.cancel()
        tickerJob = null
    }
}
