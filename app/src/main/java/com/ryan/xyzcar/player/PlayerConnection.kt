package com.ryan.xyzcar.player

import android.content.ComponentName
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.ryan.xyzcar.App
import com.ryan.xyzcar.data.DebugLog
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.LastPlayed
import com.ryan.xyzcar.data.PlaybackSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class PlayerUi(
    val episode: Episode? = null,
    val isPlaying: Boolean = false,
    val buffering: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val speed: Float = 1f,
    val connected: Boolean = false,
)

class PlayerConnection(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app = App.instance
    private var controller: MediaController? = null

    private val _state = MutableStateFlow(
        app.local.lastPlayed?.let {
            PlayerUi(episode = it.episode, positionMs = it.positionMs, durationMs = it.episode.durationSec * 1000L, speed = app.local.speed)
        } ?: PlayerUi(speed = app.local.speed),
    )
    val state: StateFlow<PlayerUi> = _state.asStateFlow()

    /** 不跟随每 0.5 秒的进度变化，播放时列表页不用一秒重组两次 */
    val playingEid: StateFlow<String?> = _state.map { if (it.isPlaying) it.episode?.eid else null }
        .distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, null)
    val currentEid: StateFlow<String?> = _state.map { it.episode?.eid }
        .distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, _state.value.episode?.eid)

    val messages = MutableStateFlow<String?>(null)
    /** 每次与服务端完成多端进度同步后递增，驱动「正在听 / 订阅更新 / 收听历史」静默刷新 */
    private val _syncVersion = MutableStateFlow(0)
    val syncVersion: StateFlow<Int> = _syncVersion.asStateFlow()

    private val syncLock = Mutex()
    private var pendingSync = false
    private var lastSyncAtMs = 0L

    init {
        scope.launch {
            val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
            val c = runCatching { MediaController.Builder(context, token).buildAsync().await() }.getOrNull() ?: return@launch
            controller = c
            c.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = refresh()
            })
            refresh()
            if (app.repo.isLoggedIn || pendingSync) {
                pendingSync = false
                syncWithServer(force = true)
            }
            while (true) {
                delay(500)
                if (c.isPlaying) refresh()
            }
        }
        // 车机刚启动时常先断网后连上：网络就绪后自动补发并拉取其他端最新进度
        scope.launch {
            app.networkReady.drop(1).collect {
                if (app.repo.isLoggedIn && !app.repo.demo) {
                    delay(800)
                    syncWithServer(force = true)
                }
            }
        }
    }

    private fun refresh() {
        val c = controller ?: return
        val ep = c.currentMediaItem?.let { PlaybackService.episodeOf(it) } ?: _state.value.episode
        val dur = c.duration.takeIf { it > 0 } ?: ((ep?.durationSec ?: 0) * 1000L)
        _state.value = PlayerUi(
            episode = ep,
            isPlaying = c.isPlaying,
            buffering = c.playbackState == Player.STATE_BUFFERING,
            positionMs = if (c.mediaItemCount > 0) c.currentPosition else _state.value.positionMs,
            durationMs = dur,
            speed = c.playbackParameters.speed,
            connected = true,
        )
    }

    /**
     * 多端同步核心：登录、切换账号、冷启动、回到前台、网络恢复时统一走这里。
     * 先补发本端离线进度，再一次性拉取远端最近收听与当前单集进度：
     * - 未在播放时，按 PlaybackSync.decide 静默切集或对齐进度（不改写 savedAt、不反向上报）
     * - 同步成功后递增 syncVersion，让「正在听」与「订阅更新」同步最新多端状态
     */
    private suspend fun syncWithServer(force: Boolean = false) = syncLock.withLock {
        if (!app.repo.isLoggedIn || app.repo.demo) return@withLock
        val c = controller
        if (c == null) {
            pendingSync = true
            return@withLock
        }
        val now = System.currentTimeMillis()
        if (!force && now - lastSyncAtMs < SYNC_COOLDOWN_MS) return@withLock
        val account = app.tokens.activeId ?: return@withLock

        runCatching { app.repo.flushPendingProgress() }
        if (app.tokens.activeId != account) return@withLock

        val currentEid = _state.value.episode?.eid ?: app.local.lastPlayed?.episode?.eid
        val snap = runCatching { app.repo.remoteSyncSnapshot(currentEid) }.getOrElse { e ->
            DebugLog.kv("sync", "pull_err", "error" to "${e.javaClass.simpleName}:${e.message.orEmpty().take(80)}")
            return@withLock
        }
        if (app.tokens.activeId != account) return@withLock
        lastSyncAtMs = System.currentTimeMillis()

        if (!c.isPlaying && !c.playWhenReady) {
            when (val decision = PlaybackSync.decide(app.local.lastPlayed, app.local.pendingProgress, snap.latest, snap.currentRemote)) {
                is PlaybackSync.Decision.SwitchEpisode -> {
                    val full = runCatching { app.repo.ensurePlayable(decision.episode) }.getOrDefault(decision.episode)
                    if (full.audioUrl.isNotEmpty() && !c.isPlaying && !c.playWhenReady && app.tokens.activeId == account) {
                        val applied = PlaybackService.current?.applyRemoteSync(full, decision.positionMs, decision.playedAtMs, switchEpisode = true) == true
                        if (!applied) {
                            app.local.lastPlayed = LastPlayed(full, decision.positionMs, c.playbackParameters.speed, savedAt = decision.playedAtMs)
                            c.setMediaItem(PlaybackService.buildMediaItem(full), decision.positionMs)
                            c.prepare()
                        }
                        _state.value = PlayerUi(
                            episode = full,
                            isPlaying = false,
                            buffering = false,
                            positionMs = decision.positionMs,
                            durationMs = full.durationSec * 1000L,
                            speed = c.playbackParameters.speed,
                            connected = true,
                        )
                        refresh()
                    }
                }
                is PlaybackSync.Decision.SeekCurrent -> {
                    val ep = _state.value.episode ?: app.local.lastPlayed?.episode
                    if (ep != null && !c.isPlaying && !c.playWhenReady && app.tokens.activeId == account) {
                        val applied = PlaybackService.current?.applyRemoteSync(ep, decision.positionMs, decision.playedAtMs, switchEpisode = false) == true
                        if (!applied && c.mediaItemCount > 0) {
                            app.local.lastPlayed = LastPlayed(ep, decision.positionMs, c.playbackParameters.speed, savedAt = decision.playedAtMs)
                            c.seekTo(decision.positionMs)
                        }
                        refresh()
                    }
                }
                PlaybackSync.Decision.KeepLocal -> Unit
            }
        }
        app.repo.invalidateProgressCaches()
        _syncVersion.value = _syncVersion.value + 1
    }

    fun cancelAutoNext(afterEid: String) {
        AutoNext.cancelledAfter.value = afterEid
        AutoNext.plan.value = null
    }

    fun swapAutoNext() { PlaybackService.current?.swapAuto(); refresh() }

    /** 登录成功或切换账号后：先展示新账号本地续播点，同时立刻向服务端强制拉取最新进度 */
    fun reloadAccount() {
        lastSyncAtMs = 0L
        _state.value = app.local.lastPlayed?.let {
            PlayerUi(episode = it.episode, positionMs = it.positionMs, durationMs = it.episode.durationSec * 1000L, speed = app.local.speed, connected = controller != null)
        } ?: PlayerUi(speed = app.local.speed, connected = controller != null)
        scope.launch {
            refresh()
            syncWithServer(force = true)
        }
    }

    /** 手机上可能听过：回到前台时先补发离线进度再对齐服务端进度 */
    fun onForeground() {
        scope.launch { syncWithServer(force = false) }
    }

    fun play(ep: Episode) {
        scope.launch {
            val c = controller ?: return@launch
            val full = runCatching { app.repo.ensurePlayable(ep) }.getOrDefault(ep)
            if (full.audioUrl.isEmpty()) {
                messages.value = "无法获取音频地址（可能是付费单集）"
                return@launch
            }
            val pending = app.local.pendingProgress.lastOrNull { it.eid == full.eid }
            val startSec = pending?.progressSec
                ?: runCatching { app.repo.serverProgress(full) }.getOrNull()
                ?: full.progressSec
            val startMs = if (PlaybackSync.isNearEnd(full, startSec)) 0L else startSec * 1000L
            c.setMediaItem(PlaybackService.buildMediaItem(full), startMs)
            c.prepare()
            c.play()
            refresh()
        }
    }

    fun playAt(ep: Episode, ms: Long) {
        val c = controller ?: return
        if (c.currentMediaItem?.mediaId == ep.eid && c.mediaItemCount > 0) {
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            c.seekTo(ms)
            if (!c.isPlaying) c.play()
            refresh()
            return
        }
        scope.launch {
            val full = runCatching { app.repo.ensurePlayable(ep) }.getOrDefault(ep)
            if (full.audioUrl.isEmpty()) { messages.value = "无法获取音频地址"; return@launch }
            c.setMediaItem(PlaybackService.buildMediaItem(full), ms)
            c.prepare()
            c.play()
            refresh()
        }
    }

    fun togglePlay() {
        val c = controller ?: return
        when {
            c.isPlaying -> c.pause()
            c.mediaItemCount == 0 -> _state.value.episode?.let { play(it) }
            else -> {
                if (c.playbackState == Player.STATE_IDLE) c.prepare()
                if (c.playbackState == Player.STATE_ENDED) c.seekTo(0)
                c.play()
            }
        }
        refresh()
    }

    fun seekBack() { controller?.seekBack(); refresh() }
    fun seekForward() { controller?.seekForward(); refresh() }

    fun seekTo(ms: Long) {
        val c = controller ?: return
        if (c.mediaItemCount == 0) {
            _state.value.episode?.let { ep -> scope.launch { play(ep); delay(300); c.seekTo(ms) } }
            return
        }
        c.seekTo(ms)
        refresh()
    }

    fun cycleSpeed() {
        val c = controller ?: return
        val cur = c.playbackParameters.speed
        val next = SPEEDS.firstOrNull { it > cur + 0.01f } ?: SPEEDS.first()
        c.playbackParameters = PlaybackParameters(next)
        refresh()
    }

    fun release() {
        controller?.release()
    }

    companion object {
        val SPEEDS = listOf(0.8f, 1.0f, 1.25f, 1.5f, 2.0f)
        private const val SYNC_COOLDOWN_MS = 5_000L
    }
}
