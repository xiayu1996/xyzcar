package com.ryan.xyzcar.player

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.ryan.xyzcar.App
import com.ryan.xyzcar.MainActivity
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.LastPlayed
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

private const val KEY_EPISODE = "episode_json"
private val episodeJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

/** 每个播放器只记最后一份元数据。同一 eid 补全了封面、地址或简介时也必须重新解析。 */
internal class EpisodeReader {
    private var last: Pair<String, Episode?>? = null

    @OptIn(UnstableApi::class)
    fun read(item: MediaItem): Episode? = decode(
        item.mediaMetadata.extras?.getString(KEY_EPISODE) ?: item.requestMetadata.extras?.getString(KEY_EPISODE),
    )

    fun decode(raw: String?): Episode? {
        if (raw == null) return null
        last?.let { if (it.first == raw) return it.second }
        val episode = runCatching { episodeJson.decodeFromString(Episode.serializer(), raw) }.getOrNull()
        last = raw to episode
        return episode
    }
}

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private val episodes = EpisodeReader()
    private var session: MediaSession? = null
    private lateinit var exo: ExoPlayer
    private val scope = MainScope()
    private var tickJob: Job? = null
    private var seekReportJob: Job? = null
    private var lastReportAt = 0L
    private var lastSaveAt = 0L
    /** 追踪当前正在播放的单集与位置：切集时 exo.currentMediaItem 已是新单集，靠它把上一集最后进度报出去 */
    private var trackedEpisode: Episode? = null
    private var trackedPositionMs = 0L
    /** > 0 表示正在做本地恢复或远端静默同步，绝不触发覆写 savedAt 或反向上报 */
    private var suppressSyncDepth = 0
    /** 只有本端真实出声播放或用户主动拖动/快进快退后才为 true，防止“只打开看一眼”污染多端进度与历史 */
    private var sessionDirty = false
    /** 本轮起播是否已经向服务端上报过至少一次（首播 3 秒后尽快上报，防止短听断电丢进度） */
    private var reportedCurrentOnce = false
    private var playingSinceMs = 0L

    private inline fun runSuppressed(block: () -> Unit) {
        suppressSyncDepth++
        try { block() } finally { suppressSyncDepth-- }
    }

    override fun onCreate() {
        super.onCreate()
        val app = App.instance
        val dataSource = OkHttpDataSource.Factory(app.api.mediaHttp)
        exo = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    // MUSIC：导航播报时降低音量；SPEECH 会直接暂停
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(SEEK_BACK_MS)
            .setSeekForwardIncrementMs(SEEK_FORWARD_MS)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    // 预缓冲 ≥ 60 秒，弱网不卡
                    .setBufferDurationsMs(60_000, 180_000, 2_500, 5_000)
                    .build(),
            )
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
            .build()
        exo.playbackParameters = PlaybackParameters(app.local.speed)
        exo.addListener(listener)

        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, CarPlayer(exo) { swapAuto() })
            .setSessionActivity(openApp)
            .setCallback(SessionCallback())
            .build()

        // 启动即静默恢复上次的单集（不自动播放、不改 savedAt、不上报服务端），车机媒体卡片能立刻显示
        app.local.lastPlayed?.let { last ->
            runSuppressed {
                trackedEpisode = last.episode
                trackedPositionMs = last.positionMs
                sessionDirty = false
                reportedCurrentOnce = false
                exo.setMediaItem(buildMediaItem(last.episode), last.positionMs)
                exo.prepare()
            }
        }
        scope.launch { runCatching { app.repo.flushPendingProgress() } }
        current = this
    }

    /**
     * 将远端同步得到的最新单集/进度静默应用到播放器与本地续播点：
     * - 仅在未播放状态下生效，绝不打断用户当前收听
     * - 保留服务端真实 playedAtMs，不触发反向上报与收听历史污染
     */
    fun applyRemoteSync(ep: Episode, positionMs: Long, playedAtMs: Long, switchEpisode: Boolean): Boolean {
        if (!::exo.isInitialized || exo.isPlaying || exo.playWhenReady) return false
        val app = App.instance
        val pos = positionMs.coerceAtLeast(0L)
        seekReportJob?.cancel()
        runSuppressed {
            val needLoad = switchEpisode || exo.mediaItemCount == 0 || currentEpisode()?.eid != ep.eid
            if (needLoad) {
                exo.setMediaItem(buildMediaItem(ep), pos)
                exo.prepare()
            } else {
                exo.seekTo(pos)
            }
            trackedEpisode = ep
            trackedPositionMs = pos
            sessionDirty = false
            reportedCurrentOnce = false
        }
        app.local.lastPlayed = LastPlayed(ep, pos, exo.playbackParameters.speed, savedAt = playedAtMs)
        app.repo.recordLocalProgress(ep.eid, (pos / 1000).toInt(), ep.durationSec, ep.finished)
        app.repo.resetHistoryMark(app.tokens.activeId)
        com.ryan.xyzcar.data.DebugLog.kv("sync", "apply_remote", "eid" to ep.eid.take(8), "sec" to (pos / 1000), "switch" to switchEpisode)
        return true
    }

    /** 退到后台/熄火前的兜底同步：仅在本端真实产生过新进度时上报，未碰过播放器时不打扰服务端 */
    fun flushIfDirty() {
        if (!::exo.isInitialized || !sessionDirty) return
        val now = System.currentTimeMillis()
        if (!exo.isPlaying || now - lastReportAt >= 5_000L) {
            saveAndReport(force = true)
            if (!exo.isPlaying) sessionDirty = false
        }
    }

    /** 先在旧账号名下存续播点；仅当本端真实产生过新进度时才更新 savedAt 并上报（最多等 5 秒） */
    suspend fun detachAccount() {
        val app = App.instance
        val ep = currentEpisode() ?: trackedEpisode
        val pos = if (currentEpisode() != null) exo.currentPosition.coerceAtLeast(0) else trackedPositionMs
        val account = app.tokens.activeId
        val wasDirty = sessionDirty
        if (ep != null && wasDirty) app.local.lastPlayed = LastPlayed(ep, pos, exo.playbackParameters.speed)
        seekReportJob?.cancel()
        runSuppressed {
            trackedEpisode = null
            trackedPositionMs = 0L
            sessionDirty = false
            reportedCurrentOnce = false
            exo.pause()
            exo.clearMediaItems() // 之后的播放回调拿不到单集，不会再记到任何账号
        }
        planJob?.cancel(); plannedFor = null; AutoNext.reset()
        if (ep != null && pos > 0 && wasDirty) {
            if (app.repo.stagePendingProgress(ep, (pos / 1000).toInt(), account)) {
                kotlinx.coroutines.withTimeoutOrNull(5_000) { app.repo.flushPendingProgress(account) }
            }
        }
    }

    fun attachAccount() {
        runSuppressed {
            trackedEpisode = null
            trackedPositionMs = 0L
            sessionDirty = false
            reportedCurrentOnce = false
            exo.clearMediaItems()
            App.instance.local.lastPlayed?.let { last ->
                trackedEpisode = last.episode
                trackedPositionMs = last.positionMs
                exo.setMediaItem(buildMediaItem(last.episode), last.positionMs)
                exo.prepare()
            }
        }
        scope.launch { runCatching { App.instance.repo.flushPendingProgress() } }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        flushOnExit()
        if (!exo.playWhenReady || exo.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        if (current === this) current = null
        flushOnExit()
        session?.run {
            player.release()
            release()
        }
        session = null
        scope.cancel()
        super.onDestroy()
    }

    /** 服务销毁 / 划掉任务时先同步落盘，再用进程级协程上报；仅当本端真实产生过进度时才写入，绝不覆写远端较新记录 */
    private fun flushOnExit() {
        if (!::exo.isInitialized || !sessionDirty) return
        val ep = currentEpisode() ?: trackedEpisode ?: return
        val pos = (if (currentEpisode() != null) exo.currentPosition else trackedPositionMs).coerceAtLeast(0)
        val app = App.instance
        app.local.lastPlayed = LastPlayed(ep, pos, exo.playbackParameters.speed)
        sessionDirty = false
        if (pos <= 0) return
        val sec = (pos / 1000).toInt()
        val account = app.tokens.activeId
        app.repo.recordLocalProgress(ep.eid, sec, ep.durationSec)
        submitProgress(ep, sec, account)
    }

    private fun submitProgress(ep: Episode, sec: Int, account: String?) {
        val app = App.instance
        if (app.repo.stagePendingProgress(ep, sec, account)) {
            app.ioScope.launch { runCatching { app.repo.flushPendingProgress(account) } }
        }
    }

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            tickJob?.cancel()
            // 换一集的 10 秒从真正出声算起，弱网缓冲不占用
            AutoNext.started.value?.let { s ->
                if (isPlaying && !s.begun && currentEpisode()?.eid == s.eid) {
                    AutoNext.started.value = s.copy(atElapsed = android.os.SystemClock.elapsedRealtime(), begun = true)
                }
            }
            if (isPlaying) {
                sessionDirty = true
                playingSinceMs = System.currentTimeMillis()
                currentEpisode()?.let { ep ->
                    val app = App.instance
                    val account = app.tokens.activeId
                    trackedEpisode = ep
                    trackedPositionMs = exo.currentPosition.coerceAtLeast(0)
                    // 开始出声立即写收听历史，确保移动端「收听历史 / 继续听」能感知到
                    scope.launch { runCatching { app.repo.markPlayed(ep, account) } }
                }
                tickJob = scope.launch {
                    while (isActive) {
                        delay(1_000)
                        saveAndReport(force = false)
                    }
                }
            } else if (suppressSyncDepth == 0 && sessionDirty) {
                saveAndReport(force = true)
                sessionDirty = false
            }
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) {
                val ep = currentEpisode() ?: return
                val dur = (exo.duration.takeIf { it > 0 } ?: (ep.durationSec * 1000L)) / 1000
                val account = App.instance.tokens.activeId
                if (sessionDirty || exo.playWhenReady) {
                    sessionDirty = false
                    App.instance.local.lastPlayed = LastPlayed(ep, dur * 1000L, exo.playbackParameters.speed)
                    App.instance.repo.recordLocalProgress(ep.eid, dur.toInt(), ep.durationSec, finished = true)
                    submitProgress(ep, dur.toInt(), account)
                }
                // 恢复到「已播完」位置也会触发 ENDED：只有一直在播时才接着播，避免自己出声
                if (!exo.playWhenReady) return
                if (App.instance.local.queue.isNotEmpty()) playNextInQueue() else continueAfter(ep)
            }
        }

        override fun onPlaybackParametersChanged(params: PlaybackParameters) {
            App.instance.local.speed = params.speed
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (reason != Player.DISCONTINUITY_REASON_SEEK || suppressSyncDepth > 0) return
            val ep = currentEpisode() ?: return
            val pos = newPosition.positionMs.coerceAtLeast(0)
            trackedEpisode = ep
            trackedPositionMs = pos
            sessionDirty = true
            App.instance.repo.recordLocalProgress(ep.eid, (pos / 1000).toInt(), ep.durationSec)
            // 暂停或播放中拖动进度条 / 快进快退：防抖 1.5 秒后立即同步给服务端
            seekReportJob?.cancel()
            seekReportJob = scope.launch {
                delay(1_500)
                saveAndReport(force = true)
                if (!exo.isPlaying) sessionDirty = false
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val next = mediaItem?.let(episodes::read)
            if (suppressSyncDepth > 0) {
                trackedEpisode = next
                trackedPositionMs = exo.currentPosition.coerceAtLeast(0)
                return
            }
            val prev = trackedEpisode
            val prevPos = trackedPositionMs
            if (prev != null && prev.eid != next?.eid && prevPos > 0 && sessionDirty) {
                val app = App.instance
                val account = app.tokens.activeId
                val sec = (prevPos / 1000).toInt()
                app.repo.recordLocalProgress(prev.eid, sec, prev.durationSec)
                submitProgress(prev, sec, account)
            }
            trackedEpisode = next
            trackedPositionMs = exo.currentPosition.coerceAtLeast(0)
            reportedCurrentOnce = false
            lastSaveAt = 0
            // 仅当由用户触发准备播放时才标记为新会话，静默加载绝不改写 savedAt 或误报
            sessionDirty = next != null && exo.playWhenReady
        }
    }

    private fun playNextInQueue() {
        val local = App.instance.local
        val queue = local.queue
        val next = queue.firstOrNull() ?: return
        local.queue = queue.drop(1)
        scope.launch {
            val startSec = runCatching { App.instance.repo.serverProgress(next) }.getOrNull() ?: 0
            val startMs = if (next.durationSec > 0 && startSec >= next.durationSec - 5) 0L else startSec.coerceAtLeast(0) * 1000L
            exo.setMediaItem(buildMediaItem(next), startMs)
            exo.prepare()
            exo.play()
        }
    }

    private var planJob: Job? = null
    private var plannedFor: String? = null

    /** 播放中每秒调用 */
    private fun maybePlan(ep: Episode) {
        val app = App.instance
        val dur = exo.duration.takeIf { it > 0 } ?: return
        if (!app.local.autoContinue || app.local.queue.isNotEmpty() || plannedFor == ep.eid) return
        if (dur - exo.currentPosition > AutoNext.PLAN_AHEAD_MS) return
        plannedFor = ep.eid
        val account = app.tokens.activeId
        planJob?.cancel()
        planJob = scope.launch {
            val pick = runCatching { app.repo.pickNext(ep, emptySet()) }.getOrNull()
            if (pick != null && currentEpisode()?.eid == ep.eid && app.tokens.activeId == account) {
                AutoNext.plan.value = AutoNext.Plan(ep.eid, pick.episode, pick.reason)
            }
        }
    }

    private fun continueAfter(ep: Episode) {
        val app = App.instance
        val cancelled = AutoNext.cancelledAfter.value == ep.eid
        AutoNext.cancelledAfter.value = null
        val plan = AutoNext.plan.value?.takeIf { it.afterEid == ep.eid }
        AutoNext.plan.value = null
        AutoNext.started.value = null
        if (cancelled || !app.local.autoContinue) return
        val account = app.tokens.activeId
        scope.launch {
            val pick = plan?.let { com.ryan.xyzcar.data.NextPicker.Pick(it.next, it.reason) }
                ?: kotlinx.coroutines.withTimeoutOrNull(10_000) { runCatching { app.repo.pickNext(ep, emptySet()) }.getOrNull() }
                ?: return@launch
            // 期间切了账号、点了别的或暂停，都不接着播
            if (app.tokens.activeId != account || exo.playbackState != Player.STATE_ENDED || !exo.playWhenReady) return@launch
            playAuto(pick, setOf(ep.eid), ep)
        }
    }

    private suspend fun playAuto(pick: com.ryan.xyzcar.data.NextPicker.Pick, tried: Set<String>, after: Episode) {
        val app = App.instance
        val full = runCatching { app.repo.ensurePlayable(pick.episode) }.getOrDefault(pick.episode)
        if (full.audioUrl.isEmpty()) return
        val startSec = runCatching { app.repo.serverProgress(full) }.getOrNull() ?: full.progressSec
        val startMs = if (full.durationSec > 0 && startSec >= full.durationSec - 10) 0L else startSec.coerceAtLeast(0) * 1000L
        exo.setMediaItem(buildMediaItem(full), startMs)
        exo.prepare()
        exo.play()
        AutoNext.started.value = AutoNext.Started(full.eid, pick.reason, android.os.SystemClock.elapsedRealtime(), tried + full.eid, after)
        com.ryan.xyzcar.data.DebugLog.kv("player", "auto_next", "reason" to pick.reason.name)
    }

    /** 不在换一集时间窗内返回 false，方向盘「下一曲」照常前进 30 秒 */
    fun swapAuto(): Boolean {
        val s = AutoNext.started.value ?: return false
        val cur = currentEpisode() ?: return false
        if (cur.eid != s.eid || android.os.SystemClock.elapsedRealtime() - s.atElapsed > AutoNext.SWAP_WINDOW_MS) return false
        val app = App.instance
        app.repo.rejectAuto(cur.eid)
        AutoNext.started.value = null
        exo.pause()
        val account = app.tokens.activeId
        scope.launch {
            val pick = kotlinx.coroutines.withTimeoutOrNull(10_000) { runCatching { app.repo.pickNext(s.after, s.tried) }.getOrNull() }
            if (pick == null) { com.ryan.xyzcar.data.DebugLog.kv("player", "auto_swap_none"); return@launch }
            if (app.tokens.activeId != account || currentEpisode()?.eid != cur.eid) return@launch
            playAuto(pick, s.tried, s.after)
        }
        return true
    }

    private fun currentEpisode(): Episode? = exo.currentMediaItem?.let(episodes::read)

    private fun saveAndReport(force: Boolean) {
        if (!::exo.isInitialized) return
        val ep = currentEpisode() ?: return
        val pos = exo.currentPosition.coerceAtLeast(0)
        trackedEpisode = ep
        trackedPositionMs = pos
        val now = System.currentTimeMillis()
        val app = App.instance
        val sec = (pos / 1000).toInt()
        if (force || now - lastSaveAt >= 5_000) {
            lastSaveAt = now
            app.local.lastPlayed = LastPlayed(ep, pos, exo.playbackParameters.speed)
            app.repo.recordLocalProgress(ep.eid, sec, ep.durationSec)
        }
        if (exo.isPlaying) maybePlan(ep)
        val firstPlayDue = !reportedCurrentOnce && exo.isPlaying && playingSinceMs > 0L && now - playingSinceMs >= FIRST_REPORT_DELAY_MS
        if (pos > 0 && (force || firstPlayDue || now - lastReportAt >= REPORT_INTERVAL_MS)) {
            lastReportAt = now
            reportedCurrentOnce = true
            val account = app.tokens.activeId
            submitProgress(ep, sec, account)
        }
    }

    private inner class SessionCallback : MediaSession.Callback {
        // 排查用：记下哪些系统组件（媒体卡片、小迪、方控）连了播放服务、发了什么按键
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            if (controller.packageName != packageName) {
                com.ryan.xyzcar.data.DebugLog.kv("media", "controller_connect", "pkg" to controller.packageName, "uid" to controller.uid, "version" to controller.controllerVersion, "trusted" to controller.isTrusted)
            }
            return super.onConnect(session, controller)
        }

        override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
            if (controller.packageName != packageName) com.ryan.xyzcar.data.DebugLog.kv("media", "controller_disconnect", "pkg" to controller.packageName)
        }

        override fun onMediaButtonEvent(session: MediaSession, controllerInfo: MediaSession.ControllerInfo, intent: android.content.Intent): Boolean {
            val key = runCatching {
                androidx.core.content.IntentCompat.getParcelableExtra(intent, android.content.Intent.EXTRA_KEY_EVENT, android.view.KeyEvent::class.java)
            }.getOrNull()
            com.ryan.xyzcar.data.DebugLog.kv("media", "media_button", "from" to controllerInfo.packageName, "key" to key?.keyCode, "action" to key?.action)
            return super.onMediaButtonEvent(session, controllerInfo, intent)
        }

        // 控制器发来的 MediaItem 会丢掉 uri，这里用 extras 里的单集信息重建
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> =
            Futures.immediateFuture(mediaItems.map { item -> episodes.read(item)?.let { buildMediaItem(it) } ?: item }.toMutableList())

        // 系统「继续播放」，如车机开机后点媒体卡片
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            com.ryan.xyzcar.data.DebugLog.kv("media", "playback_resumption", "from" to controller.packageName)
            val last = App.instance.local.lastPlayed
                ?: return Futures.immediateFailedFuture(UnsupportedOperationException("no last played"))
            return Futures.immediateFuture(
                MediaSession.MediaItemsWithStartPosition(listOf(buildMediaItem(last.episode)), 0, last.positionMs),
            )
        }
    }

    companion object {
        /** 切换账号时直接调用，保证先存旧账号再切 */
        @Volatile var current: PlaybackService? = null
            private set
        const val SEEK_BACK_MS = 15_000L
        const val SEEK_FORWARD_MS = 30_000L
        const val REPORT_INTERVAL_MS = 30_000L
        const val FIRST_REPORT_DELAY_MS = 3_000L

        fun buildMediaItem(ep: Episode): MediaItem {
            val extras = Bundle().apply { putString(KEY_EPISODE, episodeJson.encodeToString(Episode.serializer(), ep)) }
            val meta = MediaMetadata.Builder()
                .setTitle(ep.title)
                .setArtist(ep.podcastTitle)
                .setAlbumTitle(ep.podcastTitle)
                .setArtworkUri(ep.coverUrl.takeIf { it.isNotEmpty() }?.let { android.net.Uri.parse(it) })
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
                .setExtras(extras)
                .build()
            return MediaItem.Builder()
                .setMediaId(ep.eid)
                .setUri(ep.audioUrl)
                .setMediaMetadata(meta)
                .setRequestMetadata(MediaItem.RequestMetadata.Builder().setExtras(extras).build())
                .build()
        }
    }
}

/** 把「上一曲 / 下一曲」改写成「后退 15 秒 / 前进 30 秒」，并始终对系统声明这两个命令可用 */
@OptIn(UnstableApi::class)
class CarPlayer(player: Player, private val swapAuto: () -> Boolean = { false }) : ForwardingPlayer(player) {
    override fun getAvailableCommands(): Player.Commands =
        super.getAvailableCommands().buildUpon()
            .addAll(
                Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD,
            ).build()

    override fun isCommandAvailable(command: Int): Boolean = availableCommands.contains(command)

    override fun seekToNext() { if (!swapAuto()) seekForward() }
    override fun seekToNextMediaItem() { if (!swapAuto()) seekForward() }
    override fun seekToPrevious() = seekBack()
    override fun seekToPreviousMediaItem() = seekBack()
    override fun hasNextMediaItem(): Boolean = true
    override fun hasPreviousMediaItem(): Boolean = true
}
