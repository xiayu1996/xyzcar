package com.ryan.xyzcar.player

import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.LastPlayed
import com.ryan.xyzcar.data.PlaybackSync
import kotlinx.coroutines.CancellationException

/**
 * 轻量级车机媒体库（两层浅树）：
 * - 根节点：[ROOT_ID]
 * - 三个分类：[RESUME_ID]（继续播放）、[QUEUE_ID]（播放列表）、[HISTORY_ID]（收听历史）
 * - 继续播放与播放列表直接读本地存储，离线无网络请求；收听历史读缓存首页，离线失败降级返回缓存或空列表
 * - 未登录会话返回空树；所有外部点选统一路由到 [PlaybackCoordinator]
 */
internal class CarMediaLibrary(
    private val isAuthenticated: () -> Boolean,
    private val activeAccountKey: () -> String?,
    private val readLastPlayed: () -> LastPlayed?,
    private val readQueue: () -> List<Episode>,
    private val loadRecentHistory: suspend () -> List<Episode>,
    private val buildPlayableItem: (Episode) -> MediaItem = PlaybackService::buildMediaItem,
) {
    sealed interface Selection {
        data class Resume(val episode: Episode) : Selection
        data class PlayEpisode(val episode: Episode, val fromQueue: Boolean) : Selection
    }

    private val historyLock = Any()
    private var cachedHistoryAccount: String? = null
    private var cachedHistory: List<Episode> = emptyList()

    fun isKnownParent(parentId: String): Boolean =
        parentId == ROOT_ID || parentId == RESUME_ID || parentId == QUEUE_ID || parentId == HISTORY_ID

    fun rootItem(): MediaItem = folderItem(
        id = ROOT_ID,
        title = TITLE_ROOT,
        mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
    )

    fun categoryItems(): List<MediaItem> = listOf(
        folderItem(RESUME_ID, TITLE_RESUME, MediaMetadata.MEDIA_TYPE_FOLDER_PODCASTS),
        folderItem(QUEUE_ID, TITLE_QUEUE, MediaMetadata.MEDIA_TYPE_FOLDER_PODCASTS),
        folderItem(HISTORY_ID, TITLE_HISTORY, MediaMetadata.MEDIA_TYPE_FOLDER_PODCASTS),
    )

    /** 同步读取根节点、继续播放、播放列表（无网络请求） */
    fun getLocalChildren(parentId: String, page: Int, pageSize: Int): List<MediaItem>? {
        if (!isKnownParent(parentId) || parentId == HISTORY_ID) return null
        if (!isAuthenticated()) return emptyList()
        val all = when (parentId) {
            ROOT_ID -> categoryItems()
            RESUME_ID -> readLastPlayed()?.episode?.let { listOf(buildPlayableItem(it)) } ?: emptyList()
            QUEUE_ID -> readQueue().map(buildPlayableItem)
            else -> return null
        }
        return paginate(all, page, pageSize)
    }

    /** 异步读取收听历史第 1 页；离线失败时降级返回当前账号缓存或空列表，绝不向车机宿主抛异常 */
    suspend fun getHistoryChildren(page: Int, pageSize: Int): List<MediaItem> {
        if (!isAuthenticated()) return emptyList()
        val account = activeAccountKey()
        val episodes = try {
            val loaded = loadRecentHistory()
            if (isAuthenticated() && activeAccountKey() == account) {
                synchronized(historyLock) {
                    cachedHistoryAccount = account
                    cachedHistory = loaded
                }
                loaded
            } else {
                emptyList()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            if (!isAuthenticated() || activeAccountKey() != account) {
                emptyList()
            } else {
                cachedHistoryFor(account)
            }
        }
        return paginate(episodes.map(buildPlayableItem), page, pageSize)
    }

    /** 供 onGetItem 使用：支持根节点、分类节点与已暴露单集 ID */
    fun getItem(mediaId: String): MediaItem? {
        if (mediaId == ROOT_ID) return rootItem()
        if (!isAuthenticated()) return null
        return when (mediaId) {
            RESUME_ID -> folderItem(RESUME_ID, TITLE_RESUME, MediaMetadata.MEDIA_TYPE_FOLDER_PODCASTS)
            QUEUE_ID -> folderItem(QUEUE_ID, TITLE_QUEUE, MediaMetadata.MEDIA_TYPE_FOLDER_PODCASTS)
            HISTORY_ID -> folderItem(HISTORY_ID, TITLE_HISTORY, MediaMetadata.MEDIA_TYPE_FOLDER_PODCASTS)
            else -> findExposedEpisode(mediaId)?.let(buildPlayableItem)
        }
    }

    /** 解析外部控制器点选的已暴露单集，决定走 requestResume 还是 requestPlayEpisode */
    fun resolveSelection(mediaId: String, currentEid: String?): Selection? {
        if (mediaId.isEmpty() || !isAuthenticated()) return null
        val last = readLastPlayed()?.episode
        if (last != null && last.eid == mediaId && (currentEid == null || currentEid == mediaId)) {
            return Selection.Resume(last)
        }
        val inQueue = readQueue().firstOrNull { it.eid == mediaId }
        if (inQueue != null) {
            return Selection.PlayEpisode(inQueue, fromQueue = true)
        }
        if (last != null && last.eid == mediaId) {
            return Selection.PlayEpisode(last, fromQueue = false)
        }
        val inHistory = cachedHistoryFor(activeAccountKey()).firstOrNull { it.eid == mediaId }
        if (inHistory != null) {
            return Selection.PlayEpisode(inHistory, fromQueue = false)
        }
        return null
    }

    /** 统一将外部点选委托给播放协调器，返回被接受的单集；未登录或未暴露单集返回 null */
    fun dispatchSelection(
        mediaId: String,
        currentEid: String?,
        requestResume: () -> Unit,
        requestPlayEpisode: (Episode, PlaybackSync.PlayOrigin, (() -> Unit)?) -> Unit,
        removeFromQueue: (String) -> Unit,
    ): Episode? {
        return when (val sel = resolveSelection(mediaId, currentEid)) {
            null -> null
            is Selection.Resume -> {
                requestResume()
                sel.episode
            }
            is Selection.PlayEpisode -> {
                val origin = if (sel.fromQueue) PlaybackSync.PlayOrigin.QueueNext else PlaybackSync.PlayOrigin.ExplicitEpisode
                val onAccepted: (() -> Unit)? = if (sel.fromQueue) {
                    { removeFromQueue(sel.episode.eid) }
                } else {
                    null
                }
                requestPlayEpisode(sel.episode, origin, onAccepted)
                sel.episode
            }
        }
    }

    fun childCountHint(parentId: String): Int {
        if (!isAuthenticated()) return 0
        return when (parentId) {
            ROOT_ID -> 3
            RESUME_ID -> if (readLastPlayed() != null) 1 else 0
            QUEUE_ID -> readQueue().size
            HISTORY_ID -> cachedHistoryFor(activeAccountKey()).size
            else -> 0
        }
    }

    fun clearAccountCache() {
        synchronized(historyLock) {
            cachedHistoryAccount = null
            cachedHistory = emptyList()
        }
    }

    private fun findExposedEpisode(mediaId: String): Episode? {
        readLastPlayed()?.episode?.takeIf { it.eid == mediaId }?.let { return it }
        readQueue().firstOrNull { it.eid == mediaId }?.let { return it }
        return cachedHistoryFor(activeAccountKey()).firstOrNull { it.eid == mediaId }
    }

    private fun cachedHistoryFor(account: String?): List<Episode> = synchronized(historyLock) {
        if (cachedHistoryAccount == account) cachedHistory else emptyList()
    }

    private fun folderItem(id: String, title: String, mediaType: Int): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(mediaType)
                    .build(),
            )
            .build()

    companion object {
        const val ROOT_ID = "xyzcar_root"
        const val RESUME_ID = "xyzcar_resume"
        const val QUEUE_ID = "xyzcar_queue"
        const val HISTORY_ID = "xyzcar_history"

        const val TITLE_ROOT = "小宇宙"
        const val TITLE_RESUME = "继续播放"
        const val TITLE_QUEUE = "播放列表"
        const val TITLE_HISTORY = "收听历史"

        val ALL_PARENTS = listOf(ROOT_ID, RESUME_ID, QUEUE_ID, HISTORY_ID)

        internal fun <T> paginate(items: List<T>, page: Int, pageSize: Int): List<T> {
            if (page < 0 || pageSize <= 0 || items.isEmpty()) return emptyList()
            val fromIndex = page.toLong() * pageSize.toLong()
            if (fromIndex >= items.size) return emptyList()
            val toIndex = minOf(fromIndex + pageSize.toLong(), items.size.toLong()).toInt()
            return items.subList(fromIndex.toInt(), toIndex)
        }
    }
}

/**
 * 外部媒体库点选交接闸门：
 * 当外部控制器通过 onSetMediaItems（含 playFromMediaId）点选已暴露单集并已交由 PlaybackCoordinator 处理后，
 * 吸收 Media3 紧接着派发到 CarPlayer 的 setMediaItems / prepare / play，
 * 避免绕过协调器覆写 ExoPlayer 或用 requestResume 取消在途 requestPlayEpisode；
 * 同时不影响 onPlaybackResumption 与普通方向盘播控。
 */
internal class ExternalSelectionGate(
    private val clockElapsedMs: () -> Long,
    private val windowMs: Long = DEFAULT_WINDOW_MS,
) {
    private var pendingSetMediaItems = false
    private var playAbsorbUntilMs = 0L

    fun arm() {
        pendingSetMediaItems = true
        playAbsorbUntilMs = clockElapsedMs() + windowMs
    }

    fun consumeSetMediaItems(): Boolean {
        if (!pendingSetMediaItems) return false
        pendingSetMediaItems = false
        return true
    }

    fun shouldAbsorbPrepare(): Boolean = clockElapsedMs() <= playAbsorbUntilMs

    fun consumePlay(): Boolean {
        if (clockElapsedMs() <= playAbsorbUntilMs) {
            playAbsorbUntilMs = 0L
            return true
        }
        return false
    }

    fun clear() {
        pendingSetMediaItems = false
        playAbsorbUntilMs = 0L
    }

    companion object {
        const val DEFAULT_WINDOW_MS = 1_500L
    }
}
