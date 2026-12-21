package com.ryan.xyzcar.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.LastPlayed
import com.ryan.xyzcar.data.PlaybackSync

/**
 * 车机媒体库访问控制策略：
 * - 放行同应用进程、系统可信控制器（isTrusted）以及经系统应用标记校验的比亚迪车机媒体白名单
 * - 拒绝未受信任的第三方应用浏览私人媒体库、点播单集或读取当前播放项/时间线/元数据
 */
internal object CarLibraryAccessPolicy {
    val BYD_ALLOWED_PACKAGES = setOf(
        "com.byd.mediacenter",
        "com.byd.localmusic",
        "com.byd.autovoice",
    )

    /** 未受信任外部控制器需要剥离的播放器命令（含点播与当前媒体项/时间线/元数据读取权限） */
    val UNTRUSTED_REMOVED_PLAYER_COMMANDS = intArrayOf(
        Player.COMMAND_SET_MEDIA_ITEM,
        Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
        Player.COMMAND_GET_TIMELINE,
        Player.COMMAND_GET_METADATA,
        Player.COMMAND_GET_TRACKS,
        Player.COMMAND_GET_TEXT,
    )

    @OptIn(UnstableApi::class)
    fun filterPlayerCommands(base: Player.Commands, libraryAllowed: Boolean): Player.Commands =
        base.buildUpon()
            .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
            .apply {
                if (!libraryAllowed) {
                    for (cmd in UNTRUSTED_REMOVED_PLAYER_COMMANDS) {
                        remove(cmd)
                    }
                }
            }
            .build()

    fun isAllowed(
        packageName: String,
        uid: Int,
        selfPackageName: String,
        selfUid: Int,
        isTrusted: Boolean,
        isSystemApp: (String) -> Boolean,
    ): Boolean {
        if (packageName == selfPackageName && uid == selfUid) return true
        if (isTrusted) return true
        if (packageName in BYD_ALLOWED_PACKAGES && isSystemApp(packageName)) return true
        return false
    }
}

/**
 * 轻量级车机媒体库（两层浅树）：
 * - 根节点：[ROOT_ID]
 * - 三个分类：[RESUME_ID]（继续播放）、[QUEUE_ID]（播放列表）、[HISTORY_ID]（收听历史）
 * - 三个分类全部只读本地存储/本地缓存快照，离线零等待、不触发任何网络请求
 * - 显式维护账号挂载态与代次：切号/退出开始立即停用浏览与点播，避免刷盘窗口泄漏旧账号内容
 * - 对外浏览条目仅暴露精简展示元数据，不序列化音频直链或完整 Episode extras；付费单集不可播
 * - 所有外部点选统一路由到 [PlaybackCoordinator]
 */
internal class CarMediaLibrary(
    private val isAuthenticated: () -> Boolean,
    private val readLastPlayed: () -> LastPlayed?,
    private val readQueue: () -> List<Episode>,
    private val readRecentHistory: () -> List<Episode>,
    private val buildBrowseItem: (Episode) -> MediaItem = ::buildBrowseEpisodeItem,
    initialMounted: Boolean = true,
) {
    sealed interface Selection {
        val episode: Episode
        data class Resume(override val episode: Episode) : Selection
        data class PlayEpisode(override val episode: Episode, val fromQueue: Boolean) : Selection
    }

    private val stateLock = Any()
    private var accountMounted: Boolean = initialMounted
    private var accountEpoch: Long = 1L

    val currentAccountEpoch: Long
        get() = synchronized(stateLock) { accountEpoch }

    val isAccountMounted: Boolean
        get() = synchronized(stateLock) { accountMounted }

    fun beginAccountChange(): Long = synchronized(stateLock) {
        accountMounted = false
        ++accountEpoch
    }

    fun finishAccountChange(mounted: Boolean): Long = synchronized(stateLock) {
        accountMounted = mounted
        ++accountEpoch
    }

    private fun isLibraryAvailable(): Boolean = synchronized(stateLock) { accountMounted } && isAuthenticated()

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

    /** 同步读取根节点、继续播放、播放列表、本地缓存收听历史（全程零网络请求） */
    fun getChildren(parentId: String, page: Int, pageSize: Int): List<MediaItem>? {
        if (!isKnownParent(parentId)) return null
        if (!isLibraryAvailable()) return emptyList()
        val all = when (parentId) {
            ROOT_ID -> categoryItems()
            RESUME_ID -> readLastPlayed()?.episode?.let { listOf(buildBrowseItem(it)) } ?: emptyList()
            QUEUE_ID -> readQueue().map(buildBrowseItem)
            HISTORY_ID -> readRecentHistory().map(buildBrowseItem)
            else -> return null
        }
        return paginate(all, page, pageSize)
    }

    /** 供 onGetItem 使用：支持根节点、分类节点与已暴露单集 ID */
    fun getItem(mediaId: String): MediaItem? {
        if (mediaId == ROOT_ID) return rootItem()
        if (!isLibraryAvailable()) return null
        return when (mediaId) {
            RESUME_ID -> folderItem(RESUME_ID, TITLE_RESUME, MediaMetadata.MEDIA_TYPE_FOLDER_PODCASTS)
            QUEUE_ID -> folderItem(QUEUE_ID, TITLE_QUEUE, MediaMetadata.MEDIA_TYPE_FOLDER_PODCASTS)
            HISTORY_ID -> folderItem(HISTORY_ID, TITLE_HISTORY, MediaMetadata.MEDIA_TYPE_FOLDER_PODCASTS)
            else -> findExposedEpisode(mediaId)?.let(buildBrowseItem)
        }
    }

    /** 解析外部控制器点选的已暴露可播单集，决定走 requestResume 还是 requestPlayEpisode；付费单集与未挂载/未登录一律拒绝 */
    fun resolveSelection(mediaId: String, currentEid: String?): Selection? {
        if (mediaId.isEmpty() || !isLibraryAvailable()) return null
        val last = readLastPlayed()?.episode
        if (last != null && last.eid == mediaId && (currentEid == null || currentEid == mediaId)) {
            return if (last.paid) null else Selection.Resume(last)
        }
        val inQueue = readQueue().firstOrNull { it.eid == mediaId }
        if (inQueue != null) {
            return if (inQueue.paid) null else Selection.PlayEpisode(inQueue, fromQueue = true)
        }
        if (last != null && last.eid == mediaId) {
            return if (last.paid) null else Selection.PlayEpisode(last, fromQueue = false)
        }
        val inHistory = readRecentHistory().firstOrNull { it.eid == mediaId }
        if (inHistory != null) {
            return if (inHistory.paid) null else Selection.PlayEpisode(inHistory, fromQueue = false)
        }
        return null
    }

    /**
     * 校验外部 onSetMediaItems 参数：
     * - 拒绝空列表
     * - 拒绝越界 startIndex（仅允许 C.INDEX_UNSET -> 0 或合法索引，绝不静默回退到索引 0）
     * - 多条目请求中任意一项未暴露或不可播（如付费单集/分类节点）即整体拒绝
     */
    fun resolveExternalSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        currentEid: String?,
    ): Selection? {
        if (mediaItems.isEmpty() || !isLibraryAvailable()) return null
        val targetIndex = when {
            startIndex == C.INDEX_UNSET -> 0
            startIndex in mediaItems.indices -> startIndex
            else -> return null
        }
        for (item in mediaItems) {
            if (resolveSelection(item.mediaId, currentEid) == null) return null
        }
        return resolveSelection(mediaItems[targetIndex].mediaId, currentEid)
    }

    /** 统一将外部点选委托给播放协调器，返回被接受的单集；未登录、未挂载、付费或未暴露单集返回 null */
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
        if (!isLibraryAvailable()) return 0
        return when (parentId) {
            ROOT_ID -> 3
            RESUME_ID -> if (readLastPlayed() != null) 1 else 0
            QUEUE_ID -> readQueue().size
            HISTORY_ID -> readRecentHistory().size
            else -> 0
        }
    }

    private fun findExposedEpisode(mediaId: String): Episode? {
        readLastPlayed()?.episode?.takeIf { it.eid == mediaId }?.let { return it }
        readQueue().firstOrNull { it.eid == mediaId }?.let { return it }
        return readRecentHistory().firstOrNull { it.eid == mediaId }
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

        /** 构造精简浏览条目：不含音频直链与完整 Episode extras，付费单集标记为不可播 */
        fun buildBrowseEpisodeItem(ep: Episode): MediaItem {
            val meta = MediaMetadata.Builder()
                .setTitle(ep.title)
                .setArtist(ep.podcastTitle)
                .setAlbumTitle(ep.podcastTitle)
                .setArtworkUri(ep.coverUrl.takeIf { it.isNotEmpty() }?.let { Uri.parse(it) })
                .setIsPlayable(!ep.paid)
                .setIsBrowsable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
                .build()
            return MediaItem.Builder()
                .setMediaId(ep.eid)
                .setMediaMetadata(meta)
                .build()
        }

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
 * 外部媒体库待播放目标登记器：
 * - onSetMediaItems（含 prepareFromMediaId / playFromMediaId）仅登记目标，不直接起播，
 *   避免车机仅 prepareFromMediaId() 预加载时意外出声或提前消耗队列
 * - 一次性吸收 Media3 紧接着派发到 CarPlayer 的 setMediaItems / prepare，防止绕过协调器改写 ExoPlayer
 * - 仅在收到匹配的 controller 与 accountEpoch 在有效窗口内发出的真实 PLAY 时消费并交由协调器起播
 * - 独立的方向盘/蓝牙 PLAY（controller 不匹配）不会被吸收，直接清理待播登记并走正常续播流程
 */
internal class PendingExternalSelection(
    private val clockElapsedMs: () -> Long,
    private val windowMs: Long = DEFAULT_WINDOW_MS,
) {
    data class Entry(
        val controllerKey: String,
        val mediaId: String,
        val accountEpoch: Long,
        val expiresAtElapsedMs: Long,
    )

    private var pending: Entry? = null
    private var pendingSetMediaItems = false
    private var pendingPrepare = false

    fun arm(controllerKey: String, mediaId: String, accountEpoch: Long) {
        pending = Entry(
            controllerKey = controllerKey,
            mediaId = mediaId,
            accountEpoch = accountEpoch,
            expiresAtElapsedMs = clockElapsedMs() + windowMs,
        )
        pendingSetMediaItems = true
        pendingPrepare = true
    }

    fun consumeSetMediaItems(controllerKey: String?, accountEpoch: Long): Boolean {
        if (!pendingSetMediaItems) return false
        val current = pending ?: run {
            clear()
            return false
        }
        if (clockElapsedMs() > current.expiresAtElapsedMs || current.accountEpoch != accountEpoch) {
            clear()
            return false
        }
        if (controllerKey == null || current.controllerKey != controllerKey) return false
        pendingSetMediaItems = false
        return true
    }

    fun consumePrepare(controllerKey: String?, accountEpoch: Long): Boolean {
        if (!pendingPrepare) return false
        val current = pending ?: run {
            clear()
            return false
        }
        if (clockElapsedMs() > current.expiresAtElapsedMs || current.accountEpoch != accountEpoch) {
            clear()
            return false
        }
        if (controllerKey == null || current.controllerKey != controllerKey) return false
        pendingPrepare = false
        return true
    }

    /** 收到硬件/方向盘媒体按键事件时立即清空预加载待播目标，防止同来源独立 PLAY 误消费 */
    fun onMediaButtonEvent() {
        clear()
    }

    /**
     * 收到外部 PLAY 时调用：
     * - 仅当存在未过期、且 controllerKey 与 accountEpoch 均匹配的待播放目标时返回 mediaId 并清槽
     * - 否则清槽并返回 null，让调用方按普通外部 PLAY 处理（绝不吞掉独立方向盘播放指令）
     */
    fun consumeForPlay(controllerKey: String?, accountEpoch: Long): String? {
        val current = pending ?: return null
        clear()
        if (controllerKey == null) return null
        if (clockElapsedMs() > current.expiresAtElapsedMs) return null
        if (current.controllerKey != controllerKey || current.accountEpoch != accountEpoch) return null
        return current.mediaId
    }

    fun clear() {
        pending = null
        pendingSetMediaItems = false
        pendingPrepare = false
    }

    companion object {
        /** onSetMediaItems 返回 immediateFuture 后 Media3 在同一主线程消息内紧接着派发 setMediaItems/prepare/play */
        const val DEFAULT_WINDOW_MS = 300L
    }
}
