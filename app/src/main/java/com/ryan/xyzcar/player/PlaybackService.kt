package com.ryan.xyzcar.player

import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.media.audiofx.AudioEffect
import android.media.audiofx.LoudnessEnhancer
import android.os.Process
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import com.ryan.xyzcar.App
import com.ryan.xyzcar.MainActivity
import com.ryan.xyzcar.data.DebugLog
import com.ryan.xyzcar.data.RunState
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.isCompletedAt
import com.ryan.xyzcar.data.LocalStore
import com.ryan.xyzcar.data.PlaybackSync
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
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

/** 进程内按 mediaId/eid 映射完整 Episode，避免把含音频直链的完整 JSON 写入跨进程可见的 MediaItem extras */
internal class EpisodeRegistry(private val maxEntries: Int = 64) {
    private val map = object : LinkedHashMap<String, Episode>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Episode>?) = size > maxEntries
    }

    fun put(ep: Episode) {
        if (ep.eid.isEmpty()) return
        synchronized(map) { map[ep.eid] = ep }
    }

    fun get(mediaId: String?): Episode? {
        if (mediaId.isNullOrEmpty()) return null
        return synchronized(map) { map[mediaId] }
    }

    fun clear() {
        synchronized(map) { map.clear() }
    }
}

/** 播放中每秒调用前的轻量守卫：先判时长、已规划和 90 秒窗，再读设置与队列，避免无谓主线程存储读取。 */
internal inline fun shouldPlanAutoNext(
    durationMs: Long,
    positionMs: Long,
    episodeId: String,
    plannedFor: String?,
    autoContinue: () -> Boolean,
    hasQueue: () -> Boolean,
): Boolean {
    if (durationMs <= 0L) return false
    if (plannedFor == episodeId) return false
    if (durationMs - positionMs > AutoNext.PLAN_AHEAD_MS) return false
    if (!autoContinue()) return false
    if (hasQueue()) return false
    return true
}

/** 清单里下一集：跳过正在播的、付费的和已听完的，但都留在清单里，想重听可以手动点 */
internal fun nextQueued(queue: List<Episode>, currentEid: String, completed: (Episode) -> Boolean): Episode? =
    queue.firstOrNull { it.eid != currentEid && !it.paid && !completed(it) }

/** 封装人声增强（LoudnessEnhancer）生命周期，不支持该音效的音频 HAL 安全降级为空操作。 */
internal interface VoiceBoostHandle {
    fun setTargetGain(gainMb: Int)
    fun setEnabled(enabled: Boolean): Int
    fun release()
}

@OptIn(UnstableApi::class)
internal class VoiceBoostController(
    private val gainMb: Int = PlaybackService.VOICE_BOOST_GAIN_MB,
    private val factory: (Int) -> VoiceBoostHandle = { sessionId ->
        val enhancer = LoudnessEnhancer(sessionId)
        object : VoiceBoostHandle {
            override fun setTargetGain(gainMb: Int) = enhancer.setTargetGain(gainMb)
            override fun setEnabled(enabled: Boolean): Int = enhancer.setEnabled(enabled)
            override fun release() = enhancer.release()
        }
    },
) {
    private var handle: VoiceBoostHandle? = null
    private var attachedSessionId: Int = C.AUDIO_SESSION_ID_UNSET

    val isAttached: Boolean get() = handle != null
    val sessionId: Int get() = attachedSessionId

    fun update(enabled: Boolean, sessionId: Int) {
        if (!enabled) {
            release()
            return
        }
        if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId <= 0) {
            release()
            return
        }
        if (handle != null && attachedSessionId == sessionId) {
            val status = runCatching { handle!!.setEnabled(true) }.getOrNull()
            if (status != AudioEffect.SUCCESS) {
                release()
            }
            return
        }
        release()
        var created: VoiceBoostHandle? = null
        runCatching {
            val next = factory(sessionId)
            created = next
            next.setTargetGain(gainMb)
            val status = next.setEnabled(true)
            if (status != AudioEffect.SUCCESS) {
                runCatching { next.release() }
                handle = null
                attachedSessionId = C.AUDIO_SESSION_ID_UNSET
                return
            }
            handle = next
            attachedSessionId = sessionId
        }.onFailure {
            runCatching { created?.release() }
            handle = null
            attachedSessionId = C.AUDIO_SESSION_ID_UNSET
        }
    }

    fun release() {
        val current = handle
        handle = null
        attachedSessionId = C.AUDIO_SESSION_ID_UNSET
        if (current != null) {
            runCatching { current.setEnabled(false) }
            runCatching { current.release() }
        }
    }
}

@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {

    private val episodes = EpisodeReader()
    private val voiceBoost = VoiceBoostController()
    private val pendingExternalSelection = PendingExternalSelection(SystemClock::elapsedRealtime)
    private val pendingFutures = java.util.Collections.synchronizedSet(HashSet<ListenableFuture<*>>())
    private lateinit var mediaLibrary: CarMediaLibrary
    private var session: MediaLibrarySession? = null
    private lateinit var exo: ExoPlayer
    private val scope = MainScope() + com.ryan.xyzcar.CrashLog.guard("service")
    private var tickJob: Job? = null
    private var seekReportJob: Job? = null

    private val playbackDataListener = object : LocalStore.PlaybackDataListener {
        override fun onLastPlayedChanged() = notifyLibraryChildrenChanged(CarMediaLibrary.RESUME_ID)
        override fun onQueueChanged() = notifyLibraryChildrenChanged(CarMediaLibrary.QUEUE_ID)
    }
    private val recentHistoryListener: () -> Unit = {
        notifyLibraryChildrenChanged(CarMediaLibrary.HISTORY_ID)
    }

    /** 使用单调时钟管理节流与首报延迟，彻底免疫系统改时与初始值 0 导致的 1 秒误报 */
    private var lastReportElapsedMs = 0L
    private var lastSaveElapsedMs = 0L
    private var playingSinceElapsedMs = 0L

    /** 追踪当前正在播放的单集、位置与会话写权限：切集时靠 prevSession 判断上一集是否有权上报 */
    private var trackedSession: PlaybackSession? = null
    private var trackedEpisode: Episode? = null
    private var trackedPositionMs = 0L

    /** > 0 表示正在做内部恢复或远端静默对齐，绝不触发覆写或用户拖动判定 */
    private var suppressSyncDepth = 0
    /** 仅由外部用户控制器发起的定位操作置 true，用于和内部自动定位严格区分 */
    private var pendingUserSeek = false
    /** 只有具备写权限的本端真实出声或用户主动拖动后才为 true */
    private var sessionDirty = false
    /** 本轮起播是否已经向服务端上报过至少一次（严格等满 FIRST_REPORT_DELAY_MS = 3 秒） */
    private var reportedCurrentOnce = false

    private val coordinator: PlaybackCoordinator get() = App.instance.coordinator

    private inline fun runSuppressed(block: () -> Unit) {
        suppressSyncDepth++
        try { block() } finally { suppressSyncDepth-- }
    }

    private val engineAdapter = object : PlaybackCoordinator.Engine {
        override val isPlaying: Boolean get() = ::exo.isInitialized && exo.isPlaying
        override val playWhenReady: Boolean get() = ::exo.isInitialized && exo.playWhenReady
        override val isIdle: Boolean get() = !::exo.isInitialized || exo.playbackState == Player.STATE_IDLE
        override val isEnded: Boolean get() = ::exo.isInitialized && exo.playbackState == Player.STATE_ENDED
        override val hasError: Boolean
            get() = ::exo.isInitialized && exo.playerError != null && coordinator.hasActivePlaybackError(currentEpisode()?.eid)
        override val mediaItemCount: Int get() = if (::exo.isInitialized) exo.mediaItemCount else 0
        override val currentEid: String? get() = currentEpisode()?.eid
        override val currentPositionMs: Long get() = if (::exo.isInitialized) exo.currentPosition.coerceAtLeast(0L) else 0L
        override val currentSpeed: Float get() = if (::exo.isInitialized) exo.playbackParameters.speed else App.instance.local.speed

        override fun loadSilent(ep: Episode, positionMs: Long) {
            if (!::exo.isInitialized) return
            val pos = positionMs.coerceAtLeast(0L)
            seekReportJob?.cancel()
            runSuppressed {
                // 只设媒体项与位置，不提前 prepare() 抢占刚上车弱网下的同步带宽
                if (exo.playerError != null) exo.stop()
                coordinator.clearPlaybackError()
                exo.setMediaItem(buildMediaItem(ep), pos)
                trackedSession = coordinator.activeSession
                trackedEpisode = ep
                trackedPositionMs = pos
                sessionDirty = false
                reportedCurrentOnce = false
            }
        }

        override fun seekSilent(positionMs: Long) {
            if (!::exo.isInitialized) return
            val pos = positionMs.coerceAtLeast(0L)
            seekReportJob?.cancel()
            runSuppressed {
                exo.seekTo(pos)
                trackedSession = coordinator.activeSession
                trackedPositionMs = pos
                if (!exo.isPlaying && !exo.playWhenReady) {
                    sessionDirty = false
                    reportedCurrentOnce = false
                }
            }
        }

        override fun flushBeforeSwitch(nextEid: String) {
            if (!::exo.isInitialized) return
            // B1: 仅使用协调器实时权威会话，绝不回退可能已过期/被撤销的旧 trackedSession
            val prevSession = currentSession()
            val prevEp = currentEpisode() ?: trackedEpisode
            val prevPos = (if (currentEpisode() != null) exo.currentPosition else trackedPositionMs).coerceAtLeast(0L)
            val account = App.instance.tokens.activeId
            val hasPlayableProgress = prevPos > 0L && (sessionDirty || exo.isPlaying)
            if (prevEp != null && prevEp.eid != nextEid && hasPlayableProgress && coordinator.canWrite(prevSession, account)) {
                val prevSec = (prevPos / 1000).toInt()
                coordinator.saveVerifiedLocal(prevSession!!, prevPos, exo.playbackParameters.speed)
                App.instance.repo.recordLocalProgress(prevEp.eid, prevSec, prevEp.durationSec, force = true)
                coordinator.submitVerifiedProgress(prevSession, prevSec, account)
                sessionDirty = false
            }
        }

        override fun playEpisode(ep: Episode, positionMs: Long) {
            if (!::exo.isInitialized) return
            val pos = positionMs.coerceAtLeast(0L)
            seekReportJob?.cancel()
            // B1: 唯一一次上一集 flush 已由协调器在覆写 activeSession 之前调用，此处绝不二次 flush
            runSuppressed {
                exo.setMediaItem(buildMediaItem(ep), pos)
                exo.prepare()
                exo.play()
                trackedSession = coordinator.activeSession
                trackedEpisode = ep
                trackedPositionMs = pos
                reportedCurrentOnce = false
                lastSaveElapsedMs = 0L
                lastReportElapsedMs = 0L
                // M3: 真正出声前绝不提前置脏，防止缓冲失败/退后台旁路上报
                sessionDirty = false
            }
        }

        override fun playCurrent(resetToZero: Boolean) {
            if (!::exo.isInitialized) return
            runSuppressed {
                trackedSession = coordinator.activeSession
                if (exo.playbackState == Player.STATE_IDLE || exo.playerError != null) exo.prepare()
                if (resetToZero || exo.playbackState == Player.STATE_ENDED) exo.seekTo(0L)
                exo.play()
            }
        }

        override fun pauseInternal() {
            if (!::exo.isInitialized) return
            exo.pause()
        }

        override fun pauseSilent(positionMs: Long?) {
            if (!::exo.isInitialized) return
            seekReportJob?.cancel()
            tickJob?.cancel()
            runSuppressed {
                sessionDirty = false
                reportedCurrentOnce = false
                pendingUserSeek = false
                exo.pause()
                if (positionMs != null) {
                    val pos = positionMs.coerceAtLeast(0L)
                    exo.seekTo(pos)
                    trackedPositionMs = pos
                }
                trackedSession = coordinator.activeSession
            }
        }

        override fun clearInternal() {
            if (!::exo.isInitialized) return
            seekReportJob?.cancel()
            runSuppressed {
                trackedSession = null
                trackedEpisode = null
                trackedPositionMs = 0L
                sessionDirty = false
                reportedCurrentOnce = false
                exo.pause()
                exo.stop()
                exo.clearMediaItems()
                coordinator.clearPlaybackError()
            }
        }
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
                    // 内存预缓冲维持 60s–180s，弱网隧道不卡
                    .setBufferDurationsMs(60_000, 180_000, 2_500, 5_000)
                    .build(),
            )
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
            .build()
        exo.playbackParameters = PlaybackParameters(app.local.speed)
        exo.skipSilenceEnabled = app.local.skipSilence
        if (app.local.voiceBoost) {
            voiceBoost.update(enabled = true, sessionId = exo.audioSessionId)
        }
        exo.addListener(listener)

        mediaLibrary = CarMediaLibrary(
            isAuthenticated = { app.tokens.isLoggedIn || app.repo.demo },
            readLastPlayed = { app.local.lastPlayed },
            readQueue = { val cur = currentEpisode()?.eid; app.local.queue.filter { it.eid != cur } },
            readRecentHistory = { app.repo.cachedRecentHistory() },
            initialMounted = !coordinator.isAccountSwitching,
        )

        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val carPlayer = CarPlayer(
            player = exo,
            swapAuto = { swapAuto() },
            onExternalPlay = { handleExternalPlay() },
            onExternalPause = {
                pendingExternalSelection.clear()
                coordinator.requestPause()
            },
            onExternalSeek = { pendingUserSeek = true },
            onExternalSetMediaItems = {
                pendingExternalSelection.consumeSetMediaItems(
                    controllerKey = session?.controllerForCurrentRequest?.let(::controllerKey),
                    accountEpoch = mediaLibrary.currentAccountEpoch,
                )
            },
            onExternalPrepare = {
                pendingExternalSelection.consumePrepare(
                    controllerKey = session?.controllerForCurrentRequest?.let(::controllerKey),
                    accountEpoch = mediaLibrary.currentAccountEpoch,
                )
            },
            allowExternalPrepare = {
                coordinator.activeSession?.authority != WriteAuthority.Unverified || exo.playWhenReady
            },
        )
        session = MediaLibrarySession.Builder(this, carPlayer, SessionCallback())
            .setSessionActivity(openApp)
            .build()

        app.local.addPlaybackDataListener(playbackDataListener)
        app.repo.addRecentHistoryListener(recentHistoryListener)

        // 挂载到进程级唯一协调器：静默挂元数据（不提前 prepare），由协调器统一先读后仲裁同步
        coordinator.attachEngine(engineAdapter)
        current = this
    }

    fun setSkipSilence(enabled: Boolean) {
        if (::exo.isInitialized) exo.skipSilenceEnabled = enabled
    }

    fun setVoiceBoost(enabled: Boolean) {
        val sessionId = if (::exo.isInitialized) exo.audioSessionId else C.AUDIO_SESSION_ID_UNSET
        voiceBoost.update(enabled = enabled, sessionId = sessionId)
    }

    /** 退到后台/熄火前的兜底同步：仅在具备写权限且本端真实产生过新进度时上报；仍在播且未满 3 秒首报窗时不提前旁路上报 */
    fun flushIfDirty() {
        if (!::exo.isInitialized || !sessionDirty) return
        val s = currentSession()
        val account = App.instance.tokens.activeId
        if (!coordinator.canWrite(s, account)) return
        val nowElapsed = SystemClock.elapsedRealtime()
        // M2: 仍在播放且尚未完成首报（含播放中途重新缓冲）时，退后台绝不绕过 3 秒首报窗
        if (exo.playWhenReady && !reportedCurrentOnce) {
            if (!exo.isPlaying || playingSinceElapsedMs == 0L || nowElapsed - playingSinceElapsedMs < FIRST_REPORT_DELAY_MS) {
                return
            }
        }
        if (!exo.isPlaying || lastReportElapsedMs == 0L || nowElapsed - lastReportElapsedMs >= 5_000L) {
            saveAndReport(force = true)
            if (!exo.isPlaying) sessionDirty = false
        }
    }

    /** 先在旧账号名下存续播点；切号开始立即停用媒体库浏览与点播，防止 5s 刷盘窗口泄漏旧账号内容 */
    suspend fun detachAccount() {
        val app = App.instance
        pendingExternalSelection.clear()
        mediaLibrary.beginAccountChange()
        notifyBrowseTreeChanged()
        val s = currentSession() ?: trackedSession
        val ep = currentEpisode() ?: trackedEpisode
        val pos = if (currentEpisode() != null) exo.currentPosition.coerceAtLeast(0L) else trackedPositionMs
        val account = app.tokens.activeId
        val wasDirty = sessionDirty
        val writable = wasDirty && coordinator.canWrite(s, account)
        if (ep != null && s != null && writable) {
            coordinator.saveVerifiedLocal(s, pos, exo.playbackParameters.speed)
        }
        val pendingItem = if (ep != null && s != null && pos > 0L && writable) {
            app.repo.stagePendingProgress(
                ep = ep,
                progressSec = (pos / 1000).toInt(),
                account = account,
                baseRemotePlayedAtMs = s.remotePlayedAtMs,
                baseRemoteProgressSec = s.remoteProgressSec,
                baseConfirmedEmpty = s.remoteConfirmedEmpty && s.remotePlayedAtMs == 0L,
            )
        } else {
            null
        }
        planJob?.cancel(); plannedFor = null; AutoNext.reset()
        coordinator.onAccountChanging()
        engineAdapter.clearInternal()
        episodeRegistry.clear()
        if (pendingItem != null) {
            kotlinx.coroutines.withTimeoutOrNull(5_000) {
                app.repo.uploadVerifiedProgress(pendingItem, account) { account == app.tokens.activeId }
            }
        }
    }

    fun attachAccount() {
        pendingExternalSelection.clear()
        mediaLibrary.finishAccountChange(mounted = true)
        coordinator.onAccountAttached()
        notifyBrowseTreeChanged()
    }

    /** 退出最后一个账号或切到未登录态：保持未挂载并无条件通知订阅方刷新为空树 */
    fun notifyAccountLoggedOut() {
        pendingExternalSelection.clear()
        episodeRegistry.clear()
        mediaLibrary.finishAccountChange(mounted = false)
        notifyBrowseTreeChanged()
    }

    fun notifyAccountChanged() {
        pendingExternalSelection.clear()
        mediaLibrary.finishAccountChange(mounted = true)
        notifyBrowseTreeChanged()
    }

    private fun handleExternalPlay() {
        val callerKey = session?.controllerForCurrentRequest?.let(::controllerKey)
        val pendingMediaId = pendingExternalSelection.consumeForPlay(
            controllerKey = callerKey,
            accountEpoch = mediaLibrary.currentAccountEpoch,
        )
        if (pendingMediaId != null) {
            val selected = mediaLibrary.dispatchSelection(
                mediaId = pendingMediaId,
                currentEid = currentEpisode()?.eid,
                requestResume = { coordinator.requestResume() },
                requestPlayEpisode = { ep, origin -> coordinator.requestPlayEpisode(ep, origin = origin) },
            )
            if (selected != null) {
                DebugLog.kv("media", "library_play", "eid" to selected.eid.take(8))
            }
        } else {
            coordinator.onExternalPlayCommand()
        }
    }

    private fun controllerKey(controller: MediaSession.ControllerInfo): String =
        "${controller.packageName}:${controller.uid}"

    private fun isSystemApp(pkg: String): Boolean = runCatching {
        val flags = packageManager.getApplicationInfo(pkg, 0).flags
        (flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
    }.getOrDefault(false)

    private fun isLibraryClientAllowed(controller: MediaSession.ControllerInfo): Boolean =
        CarLibraryAccessPolicy.isAllowed(
            packageName = controller.packageName,
            uid = controller.uid,
            selfPackageName = packageName,
            selfUid = Process.myUid(),
            isTrusted = controller.isTrusted,
            isSystemApp = ::isSystemApp,
        )

    private fun <T> trackFuture(future: SettableFuture<T>, job: Job): SettableFuture<T> {
        pendingFutures.add(future)
        future.addListener({
            pendingFutures.remove(future)
            if (future.isCancelled) job.cancel()
        }, MoreExecutors.directExecutor())
        return future
    }

    private fun notifyLibraryChildrenChanged(parentId: String) {
        scope.launch {
            val s = session ?: return@launch
            s.notifyChildrenChanged(parentId, mediaLibrary.childCountHint(parentId).coerceAtLeast(0), null)
        }
    }

    private fun notifyBrowseTreeChanged() {
        scope.launch {
            val s = session ?: return@launch
            for (parentId in CarMediaLibrary.ALL_PARENTS) {
                s.notifyChildrenChanged(parentId, mediaLibrary.childCountHint(parentId).coerceAtLeast(0), null)
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        flushOnExit()
        if (!exo.playWhenReady || exo.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        if (current === this) current = null
        RunState.onPlayer("off", null)
        App.instance.local.removePlaybackDataListener(playbackDataListener)
        App.instance.repo.removeRecentHistoryListener(recentHistoryListener)
        pendingExternalSelection.clear()
        episodeRegistry.clear()
        val toCancel = synchronized(pendingFutures) { pendingFutures.toList().also { pendingFutures.clear() } }
        toCancel.forEach { it.cancel(false) }
        flushOnExit()
        voiceBoost.release()
        coordinator.detachEngine(engineAdapter)
        session?.run {
            player.release()
            release()
        }
        session = null
        scope.cancel()
        super.onDestroy()
    }

    /** 服务销毁 / 划掉任务时先同步落盘，再用进程级协程上报；未验证会话严禁写入 */
    private fun flushOnExit() {
        if (!::exo.isInitialized || !sessionDirty) return
        val s = currentSession() ?: trackedSession
        val account = App.instance.tokens.activeId
        if (!coordinator.canWrite(s, account)) return
        val ep = currentEpisode() ?: trackedEpisode ?: return
        val pos = (if (currentEpisode() != null) exo.currentPosition else trackedPositionMs).coerceAtLeast(0L)
        coordinator.saveVerifiedLocal(s!!, pos, exo.playbackParameters.speed)
        sessionDirty = false
        if (pos <= 0L) return
        val sec = (pos / 1000).toInt()
        App.instance.repo.recordLocalProgress(ep.eid, sec, ep.durationSec, force = true)
        coordinator.submitVerifiedProgress(s, sec, account)
    }

    /** 永远以协调器实时 activeSession 为唯一权限权威，绝不回退可能已被撤权的旧 trackedSession */
    private fun currentSession(): PlaybackSession? {
        val curEid = currentEpisode()?.eid ?: return coordinator.activeSession
        return coordinator.activeSession?.takeIf { it.eid == curEid }
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (!events.containsAny(
                    Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                )
            ) return
            val state = when {
                player.isPlaying -> "playing"
                player.playbackState == Player.STATE_ENDED -> "ended"
                player.playbackState == Player.STATE_IDLE -> "idle"
                !player.playWhenReady -> "paused"
                player.playbackState == Player.STATE_BUFFERING -> "buffering"
                else -> "suppressed"
            }
            RunState.onPlayer(state, currentEpisode()?.eid)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            tickJob?.cancel()
            // 换一集的 10 秒从真正出声算起，弱网缓冲不占用
            AutoNext.started.value?.let { s ->
                if (isPlaying && !s.begun && currentEpisode()?.eid == s.eid) {
                    AutoNext.started.value = s.copy(atElapsed = SystemClock.elapsedRealtime(), begun = true)
                }
            }
            if (isPlaying) {
                coordinator.clearPlaybackError()
                playingSinceElapsedMs = SystemClock.elapsedRealtime()
                val ep = currentEpisode()
                val s = currentSession()
                val account = App.instance.tokens.activeId
                trackedEpisode = ep
                trackedSession = s
                trackedPositionMs = exo.currentPosition.coerceAtLeast(0L)
                if (ep != null) {
                    App.instance.repo.recordRecentHistoryEpisode(ep, account)
                }
                if (s?.authority == WriteAuthority.Unverified) {
                    // 未验证状态绝对不置脏、不写历史，但借“音频已成功出声”信号触发后台补齐同步
                    sessionDirty = false
                    coordinator.onAudioStartedPlaying()
                } else if (coordinator.canWrite(s, account)) {
                    sessionDirty = true
                    coordinator.markVerifiedPlayed(s, account)
                }
                tickJob = scope.launch {
                    while (isActive) {
                        delay(1_000)
                        saveAndReport(force = false)
                    }
                }
            } else if (suppressSyncDepth == 0 && sessionDirty && !exo.playWhenReady) {
                // M2: 仅在明确暂停/失焦（!playWhenReady）时兜底上报，网络波动重新缓冲绝不绕过 3 秒首报限制
                saveAndReport(force = true)
                sessionDirty = false
            }
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_BUFFERING || state == Player.STATE_READY) {
                coordinator.clearPlaybackError()
            }
            if (state == Player.STATE_ENDED) {
                val ep = currentEpisode() ?: return
                val s = currentSession()
                val dur = (exo.duration.takeIf { it > 0 } ?: (ep.durationSec * 1000L)) / 1000
                val account = App.instance.tokens.activeId
                if ((sessionDirty || exo.playWhenReady) && coordinator.canWrite(s, account)) {
                    sessionDirty = false
                    coordinator.saveVerifiedLocal(s!!, dur * 1000L, exo.playbackParameters.speed)
                    App.instance.repo.recordLocalProgress(ep.eid, dur.toInt(), ep.durationSec, finished = true, force = true)
                    coordinator.submitVerifiedProgress(s, dur.toInt(), account)
                }
                // 恢复到「已播完」位置也会触发 ENDED：只有一直在播时才接着播，避免自己出声
                if (!exo.playWhenReady) return
                App.instance.repo.removeFromQueue(ep.eid)
                nextInQueue(ep.eid)?.let(::playQueued) ?: continueAfter(ep)
            }
        }

        override fun onPlaybackParametersChanged(params: PlaybackParameters) {
            App.instance.local.speed = params.speed
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            if (App.instance.local.voiceBoost) {
                voiceBoost.update(enabled = true, sessionId = audioSessionId)
            }
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (reason != Player.DISCONTINUITY_REASON_SEEK || suppressSyncDepth > 0) {
                pendingUserSeek = false
                return
            }
            val isUserSeek = pendingUserSeek
            pendingUserSeek = false
            val ep = currentEpisode() ?: return
            val pos = newPosition.positionMs.coerceAtLeast(0L)
            trackedEpisode = ep
            trackedPositionMs = pos
            // 仅明确由外部用户控制器触发的拖动/快进快退才升级写权限，防止内部定位误升级
            if (isUserSeek) {
                coordinator.onUserSeek(ep.eid, pos)
                trackedSession = coordinator.activeSession
            }
            val s = currentSession()
            val account = App.instance.tokens.activeId
            if (!coordinator.canWrite(s, account)) return
            sessionDirty = true
            App.instance.repo.recordLocalProgress(ep.eid, (pos / 1000).toInt(), ep.durationSec, force = true)
            // 暂停或播放中拖动进度条 / 快进快退：防抖 1.5 秒后立即同步给服务端
            seekReportJob?.cancel()
            seekReportJob = scope.launch {
                delay(1_500)
                saveAndReport(force = true)
                if (!exo.isPlaying) sessionDirty = false
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val next = mediaItem?.let(::resolveEpisodeFromItem)
            val prevSession = trackedSession
            val prev = trackedEpisode
            val prevPos = trackedPositionMs
            if (suppressSyncDepth > 0) {
                trackedSession = coordinator.activeSession
                trackedEpisode = next
                trackedPositionMs = exo.currentPosition.coerceAtLeast(0L)
                return
            }
            // 使用上一集自己的 prevSession 校验写权限，彻底杜绝未验证旧集借用新集权限上报
            val account = App.instance.tokens.activeId
            if (prev != null && prev.eid != next?.eid && prevPos > 0L && sessionDirty && coordinator.canWrite(prevSession, account)) {
                val sec = (prevPos / 1000).toInt()
                App.instance.repo.recordLocalProgress(prev.eid, sec, prev.durationSec, force = true)
                coordinator.submitVerifiedProgress(prevSession, sec, account)
            }
            trackedSession = coordinator.activeSession
            trackedEpisode = next
            trackedPositionMs = exo.currentPosition.coerceAtLeast(0L)
            reportedCurrentOnce = false
            lastSaveElapsedMs = 0L
            lastReportElapsedMs = 0L
            sessionDirty = next != null && exo.playWhenReady && coordinator.canWrite(trackedSession, account)
        }

        override fun onPlayerError(error: PlaybackException) {
            DebugLog.kv(
                "player",
                "player_error",
                "code" to error.errorCodeName,
                "codeInt" to error.errorCode,
                "eid" to currentEpisode()?.eid?.take(8),
            )
            coordinator.postPlaybackError(
                message = formatPlaybackError(error) ?: "播放出错，请重试",
                eid = currentEpisode()?.eid,
            )
        }
    }

    private fun nextInQueue(currentEid: String): Episode? {
        val app = App.instance
        val live = app.repo.progressFlow.value
        return nextQueued(app.local.queue, currentEid) { ep -> live[ep.eid]?.finished ?: ep.isCompletedAt() }
    }

    private fun playQueued(next: Episode) {
        coordinator.requestPlayEpisode(ep = next, origin = PlaybackSync.PlayOrigin.QueueNext)
    }

    private var planJob: Job? = null
    private var plannedFor: String? = null

    /** 播放中每秒调用 */
    private fun maybePlan(ep: Episode) {
        val app = App.instance
        if (!shouldPlanAutoNext(
                durationMs = exo.duration,
                positionMs = exo.currentPosition,
                episodeId = ep.eid,
                plannedFor = plannedFor,
                autoContinue = { app.local.autoContinue },
                hasQueue = { nextInQueue(ep.eid) != null },
            )
        ) return
        plannedFor = ep.eid
        val account = app.tokens.activeId
        val epoch = coordinator.currentEpoch()
        planJob?.cancel()
        planJob = scope.launch {
            val pick = runCatching { app.repo.pickNext(ep, emptySet()) }.getOrNull()
            if (pick != null && currentEpisode()?.eid == ep.eid && app.tokens.activeId == account && coordinator.currentEpoch() == epoch) {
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
        val epoch = coordinator.currentEpoch()
        val intent = coordinator.nextIntent()
        scope.launch {
            val pick = plan?.let { com.ryan.xyzcar.data.NextPicker.Pick(it.next, it.reason) }
                ?: kotlinx.coroutines.withTimeoutOrNull(10_000) { runCatching { app.repo.pickNext(ep, emptySet()) }.getOrNull() }
                ?: return@launch
            if (!coordinator.isIntentValid(epoch, intent) || app.tokens.activeId != account || exo.playbackState != Player.STATE_ENDED || !exo.playWhenReady) return@launch
            playAuto(pick, setOf(ep.eid), ep)
        }
    }

    private fun playAuto(pick: com.ryan.xyzcar.data.NextPicker.Pick, tried: Set<String>, after: Episode) {
        coordinator.requestPlayEpisode(
            ep = pick.episode,
            origin = PlaybackSync.PlayOrigin.AutoNext,
            onAccepted = {
                AutoNext.started.value = AutoNext.Started(
                    pick.episode.eid,
                    pick.reason,
                    SystemClock.elapsedRealtime(),
                    tried + pick.episode.eid,
                    after,
                )
                DebugLog.kv("player", "auto_next", "reason" to pick.reason.name)
            },
        )
    }

    /** 不在换一集时间窗内返回 false，方向盘「下一曲」照常前进 30 秒 */
    fun swapAuto(): Boolean {
        val s = AutoNext.started.value ?: return false
        val cur = currentEpisode() ?: return false
        if (cur.eid != s.eid || SystemClock.elapsedRealtime() - s.atElapsed > AutoNext.SWAP_WINDOW_MS) return false
        val app = App.instance
        app.repo.rejectAuto(cur.eid)
        AutoNext.started.value = null
        exo.pause()
        val account = app.tokens.activeId
        val epoch = coordinator.currentEpoch()
        val intent = coordinator.nextIntent()
        coordinator.beginResolving(intent)
        scope.launch {
            try {
                val pick = kotlinx.coroutines.withTimeoutOrNull(10_000) { runCatching { app.repo.pickNext(s.after, s.tried) }.getOrNull() }
                if (!coordinator.isIntentValid(epoch, intent) || app.tokens.activeId != account || currentEpisode()?.eid != cur.eid) return@launch
                if (pick == null) {
                    DebugLog.kv("player", "auto_swap_none")
                    coordinator.postMessage("暂无可换的下一集")
                    return@launch
                }
                playAuto(pick, s.tried, s.after)
            } finally {
                coordinator.endResolving(intent)
            }
        }
        return true
    }

    private fun resolveEpisodeFromItem(item: MediaItem): Episode? =
        resolveEpisode(item) ?: episodes.read(item)

    private fun currentEpisode(): Episode? = exo.currentMediaItem?.let(::resolveEpisodeFromItem)

    private fun saveAndReport(force: Boolean) {
        if (!::exo.isInitialized) return
        val ep = currentEpisode() ?: return
        val pos = exo.currentPosition.coerceAtLeast(0L)
        trackedEpisode = ep
        trackedPositionMs = pos
        if (exo.isPlaying) maybePlan(ep)

        val s = currentSession()
        val account = App.instance.tokens.activeId
        // 未经验证会话严禁写入可信 LastPlayed 或向云端上报进度
        if (!coordinator.canWrite(s, account)) return
        val sessionObj = s!!
        sessionDirty = true
        val nowElapsed = SystemClock.elapsedRealtime()
        val sec = (pos / 1000).toInt()
        if (force || lastSaveElapsedMs == 0L || nowElapsed - lastSaveElapsedMs >= 5_000L) {
            lastSaveElapsedMs = nowElapsed
            coordinator.saveVerifiedLocal(sessionObj, pos, exo.playbackParameters.speed)
            App.instance.repo.recordLocalProgress(ep.eid, sec, ep.durationSec, force = force)
        }
        val firstPlayDue = !reportedCurrentOnce && exo.isPlaying && playingSinceElapsedMs > 0L && nowElapsed - playingSinceElapsedMs >= FIRST_REPORT_DELAY_MS
        val periodicDue = reportedCurrentOnce && nowElapsed - lastReportElapsedMs >= REPORT_INTERVAL_MS
        if (pos > 0L && (force || firstPlayDue || periodicDue)) {
            lastReportElapsedMs = nowElapsed
            reportedCurrentOnce = true
            coordinator.submitVerifiedProgress(sessionObj, sec, account)
        }
    }

    private inner class SessionCallback : MediaLibrarySession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val base = super.onConnect(session, controller)
            if (controller.packageName != packageName) {
                val libraryAllowed = isLibraryClientAllowed(controller)
                DebugLog.kv(
                    "media",
                    "controller_connect",
                    "pkg" to controller.packageName,
                    "uid" to controller.uid,
                    "version" to controller.controllerVersion,
                    "trusted" to controller.isTrusted,
                    "libraryAllowed" to libraryAllowed,
                )
                val playerCommands = CarLibraryAccessPolicy.filterPlayerCommands(base.availablePlayerCommands, libraryAllowed)
                val sessionCommands = if (libraryAllowed) {
                    base.availableSessionCommands
                } else {
                    base.availableSessionCommands.buildUpon()
                        .remove(SessionCommand.COMMAND_CODE_LIBRARY_GET_LIBRARY_ROOT)
                        .remove(SessionCommand.COMMAND_CODE_LIBRARY_SUBSCRIBE)
                        .remove(SessionCommand.COMMAND_CODE_LIBRARY_UNSUBSCRIBE)
                        .remove(SessionCommand.COMMAND_CODE_LIBRARY_GET_CHILDREN)
                        .remove(SessionCommand.COMMAND_CODE_LIBRARY_GET_ITEM)
                        .remove(SessionCommand.COMMAND_CODE_LIBRARY_SEARCH)
                        .remove(SessionCommand.COMMAND_CODE_LIBRARY_GET_SEARCH_RESULT)
                        .build()
                }
                return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                    .setAvailableSessionCommands(sessionCommands)
                    .setAvailablePlayerCommands(playerCommands)
                    .build()
            }
            return base
        }

        override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
            if (controller.packageName != packageName) DebugLog.kv("media", "controller_disconnect", "pkg" to controller.packageName)
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            if (!isLibraryClientAllowed(browser)) {
                return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
            }
            return Futures.immediateFuture(LibraryResult.ofItem(mediaLibrary.rootItem(), params))
        }

        override fun onSubscribe(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            if (!isLibraryClientAllowed(browser)) {
                return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
            }
            if (!mediaLibrary.isKnownParent(parentId)) {
                return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
            }
            session.notifyChildrenChanged(browser, parentId, mediaLibrary.childCountHint(parentId).coerceAtLeast(0), params)
            return Futures.immediateFuture(LibraryResult.ofVoid(params))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            if (!isLibraryClientAllowed(browser)) {
                return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
            }
            if (!mediaLibrary.isKnownParent(parentId)) {
                return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
            }
            val items = mediaLibrary.getChildren(parentId, page, pageSize).orEmpty()
            return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(items), params))
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            if (!isLibraryClientAllowed(browser)) {
                return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
            }
            val item = mediaLibrary.getItem(mediaId)
                ?: return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
            return Futures.immediateFuture(LibraryResult.ofItem(item, null))
        }

        override fun onMediaButtonEvent(session: MediaSession, controllerInfo: MediaSession.ControllerInfo, intent: android.content.Intent): Boolean {
            val key = runCatching {
                androidx.core.content.IntentCompat.getParcelableExtra(intent, android.content.Intent.EXTRA_KEY_EVENT, android.view.KeyEvent::class.java)
            }.getOrNull()
            pendingExternalSelection.onMediaButtonEvent()
            DebugLog.kv("media", "media_button", "from" to controllerInfo.packageName, "key" to key?.keyCode, "action" to key?.action)
            return super.onMediaButtonEvent(session, controllerInfo, intent)
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            if (controller.packageName != packageName) {
                if (!isLibraryClientAllowed(controller)) {
                    return Futures.immediateFailedFuture(SecurityException("untrusted controller"))
                }
                val resolved = mediaItems.mapNotNull { item ->
                    mediaLibrary.getItem(item.mediaId)?.takeIf { it.mediaMetadata.isPlayable == true }
                }
                if (resolved.isEmpty() || resolved.size != mediaItems.size) {
                    return Futures.immediateFailedFuture(UnsupportedOperationException("external media item not allowed"))
                }
                return Futures.immediateFuture(resolved.toMutableList())
            }
            return Futures.immediateFuture(mediaItems.map { item -> resolveEpisodeFromItem(item)?.let { buildMediaItem(it) } ?: item }.toMutableList())
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            if (controller.packageName == packageName) {
                return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
            }
            if (!isLibraryClientAllowed(controller)) {
                return Futures.immediateFailedFuture(SecurityException("untrusted controller"))
            }
            val selection = mediaLibrary.resolveExternalSetMediaItems(
                mediaItems = mediaItems,
                startIndex = startIndex,
                currentEid = currentEpisode()?.eid,
            ) ?: return Futures.immediateFailedFuture(UnsupportedOperationException("external media item not allowed"))
            // 仅登记待播放目标，不在此处直接触发起播；收到对应控制器的真实 PLAY 后再交由协调器执行
            pendingExternalSelection.arm(
                controllerKey = controllerKey(controller),
                mediaId = selection.episode.eid,
                accountEpoch = mediaLibrary.currentAccountEpoch,
            )
            DebugLog.kv("media", "library_select", "from" to controller.packageName, "eid" to selection.episode.eid.take(8))
            return Futures.immediateFuture(
                MediaSession.MediaItemsWithStartPosition(
                    listOf(CarMediaLibrary.buildBrowseEpisodeItem(selection.episode)),
                    0,
                    C.TIME_UNSET,
                ),
            )
        }

        // 系统「继续播放」（空播放列表恢复入口）：异步走保守 900ms 总预算，失败时一次性拦截 Media3 onFailure 紧接着派发的 play()
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            if (!isLibraryClientAllowed(controller)) {
                return Futures.immediateFailedFuture(SecurityException("untrusted controller"))
            }
            pendingExternalSelection.clear()
            DebugLog.kv("media", "playback_resumption", "from" to controller.packageName)
            val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            val job = scope.launch {
                try {
                    val resolved = coordinator.resolveResumption()
                    if (resolved == null) {
                        coordinator.armSuppressResumptionFallbackPlay()
                        future.setException(UnsupportedOperationException("no last played"))
                    } else {
                        future.set(MediaSession.MediaItemsWithStartPosition(listOf(buildMediaItem(resolved.first)), 0, resolved.second))
                    }
                } catch (e: Throwable) {
                    coordinator.armSuppressResumptionFallbackPlay()
                    future.setException(e)
                }
            }
            return trackFuture(future, job)
        }
    }

    companion object {
        @Volatile var current: PlaybackService? = null
            private set
        const val SEEK_BACK_MS = 15_000L
        const val SEEK_FORWARD_MS = 30_000L
        const val REPORT_INTERVAL_MS = 30_000L
        const val FIRST_REPORT_DELAY_MS = 3_000L
        const val VOICE_BOOST_GAIN_MB = 600

        internal val episodeRegistry = EpisodeRegistry()

        internal fun resolveEpisode(item: MediaItem?): Episode? =
            item?.mediaId?.takeIf { it.isNotEmpty() }?.let(episodeRegistry::get)

        fun buildMediaItem(ep: Episode): MediaItem {
            episodeRegistry.put(ep)
            val meta = MediaMetadata.Builder()
                .setTitle(ep.title)
                .setArtist(ep.podcastTitle)
                .setAlbumTitle(ep.podcastTitle)
                .setArtworkUri(ep.coverUrl.takeIf { it.isNotEmpty() }?.let { android.net.Uri.parse(it) })
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
                .build()
            return MediaItem.Builder()
                .setMediaId(ep.eid)
                .setUri(ep.audioUrl)
                .setMediaMetadata(meta)
                .build()
        }
    }
}

/**
 * 车机播放器外壳：
 * - 把「上一曲 / 下一曲」改写成「后退 15 秒 / 前进 30 秒」，并始终对系统声明可用
 * - 统一拦截外部 play / setPlayWhenReady / pause / seek，保证方向盘媒体键与车机媒体卡片必经协调器门控
 */
@OptIn(UnstableApi::class)
class CarPlayer(
    player: Player,
    private val swapAuto: () -> Boolean = { false },
    private val onExternalPlay: (() -> Unit)? = null,
    private val onExternalPause: (() -> Unit)? = null,
    private val onExternalSeek: (() -> Unit)? = null,
    private val onExternalSetMediaItems: (() -> Boolean)? = null,
    private val onExternalPrepare: (() -> Boolean)? = null,
    private val allowExternalPrepare: () -> Boolean = { true },
) : ForwardingPlayer(player) {
    override fun getAvailableCommands(): Player.Commands =
        super.getAvailableCommands().buildUpon()
            .addAll(
                Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD,
            ).build()

    override fun isCommandAvailable(command: Int): Boolean = availableCommands.contains(command)

    override fun setMediaItem(mediaItem: MediaItem) {
        if (onExternalSetMediaItems?.invoke() == true) return
        super.setMediaItem(mediaItem)
    }

    override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) {
        if (onExternalSetMediaItems?.invoke() == true) return
        super.setMediaItem(mediaItem, startPositionMs)
    }

    override fun setMediaItem(mediaItem: MediaItem, resetPosition: Boolean) {
        if (onExternalSetMediaItems?.invoke() == true) return
        super.setMediaItem(mediaItem, resetPosition)
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>) {
        if (onExternalSetMediaItems?.invoke() == true) return
        super.setMediaItems(mediaItems)
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) {
        if (onExternalSetMediaItems?.invoke() == true) return
        super.setMediaItems(mediaItems, resetPosition)
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long) {
        if (onExternalSetMediaItems?.invoke() == true) return
        super.setMediaItems(mediaItems, startIndex, startPositionMs)
    }

    override fun prepare() {
        if (onExternalPrepare?.invoke() == true) return
        if (allowExternalPrepare()) super.prepare()
    }

    override fun play() {
        val cb = onExternalPlay
        if (cb != null) cb() else super.play()
    }

    override fun pause() {
        val cb = onExternalPause
        if (cb != null) cb() else super.pause()
    }

    override fun stop() {
        onExternalPause?.invoke()
        super.stop()
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (playWhenReady) {
            val cb = onExternalPlay
            if (cb != null) cb() else super.setPlayWhenReady(true)
        } else {
            val cb = onExternalPause
            if (cb != null) cb() else super.setPlayWhenReady(false)
        }
    }

    override fun seekTo(positionMs: Long) {
        onExternalSeek?.invoke()
        super.seekTo(positionMs)
    }

    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        onExternalSeek?.invoke()
        super.seekTo(mediaItemIndex, positionMs)
    }

    override fun seekToDefaultPosition() {
        // 系统 PLAY 键在 ENDED 时会自动先调 seekToDefaultPosition()：未验证前不擅自归零，也不视作用户拖动
        if (allowExternalPrepare()) super.seekToDefaultPosition()
    }

    override fun seekToDefaultPosition(mediaItemIndex: Int) {
        if (allowExternalPrepare()) super.seekToDefaultPosition(mediaItemIndex)
    }

    override fun seekBack() {
        onExternalSeek?.invoke()
        super.seekBack()
    }

    override fun seekForward() {
        onExternalSeek?.invoke()
        super.seekForward()
    }

    override fun seekToNext() { if (!swapAuto()) seekForward() }
    override fun seekToNextMediaItem() { if (!swapAuto()) seekForward() }
    override fun seekToPrevious() = seekBack()
    override fun seekToPreviousMediaItem() = seekBack()
    override fun hasNextMediaItem(): Boolean = true
    override fun hasPreviousMediaItem(): Boolean = true
}
