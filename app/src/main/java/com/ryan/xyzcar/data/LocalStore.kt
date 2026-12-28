package com.ryan.xyzcar.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class LastPlayed(
    val episode: Episode,
    val positionMs: Long,
    val speed: Float = 1f,
    val savedAt: Long = System.currentTimeMillis(),
    /** 最近一次观察到的服务端该集 playedAt 毫秒时间戳（0 表示旧数据或未知） */
    val remotePlayedAtMs: Long = 0L,
    /** 与 [remotePlayedAtMs] 对应的服务端进度秒数（-1 表示未知） */
    val remoteProgressSec: Int = -1,
    /** false 表示尚未经云端验证的临时记录，重启后不能当作可信续播基线 */
    val verified: Boolean = true,
    /** true 表示首次播放已查证云端无记录，暂停态对账时不受车机快钟 savedAt 干扰 */
    val remoteConfirmedEmpty: Boolean = false,
)

@Serializable
data class AuthExpiryNotice(
    val accountNickname: String,
    val expiredAtMs: Long,
)

@Serializable
data class PendingProgress(
    val eid: String,
    val pid: String,
    val progressSec: Int,
    val playedAt: String,
    /** 产生离线进度时本地看到的远端基线时间（0 表示无基线/旧格式） */
    val baseRemotePlayedAtMs: Long = 0L,
    /** 产生离线进度时本地看到的远端基线秒数（-1 表示无基线/旧格式） */
    val baseRemoteProgressSec: Int = -1,
    /** 是否已明确查证起播时云端无记录（区分首次播放确认空基线与旧版本遗留无基线，防车机时钟偏快覆写手机） */
    val baseConfirmedEmpty: Boolean = false,
    /** 记录唯一身份：基线字段推进更新时不改变身份，防止在途 P2 被误判不相等 */
    val id: String = "",
)

/** Repository 依赖的本地存储最小边界，便于 JVM 单元测试直接验证真实 Repository */
interface RepoLocalStore {
    val pendingProgress: List<PendingProgress>
    var recentSearches: List<String>
    var autoRejected: List<String>
    var autoFresh: Boolean
    var queue: List<Episode>
    val queueFlow: StateFlow<List<Episode>> get() = MutableStateFlow(queue)
    fun syncQueue() {}
    fun updatePending(id: String, change: (List<PendingProgress>) -> List<PendingProgress>)
    fun dropAccount(id: String)
    fun putCache(key: String, value: String)
    fun getCache(key: String): Pair<String, Long>?
    fun putCacheForAccount(accountId: String, key: String, value: String) = putCache(key, value)
    fun getCacheForAccount(accountId: String, key: String): Pair<String, Long>? = getCache(key)
}

/**
 * 5 档显示大小：以海豹 08 当前默认观感为「标准」（索引 2），支持向下紧凑与向上放大。
 * - [CHROME_SCALES] 作用于全局（导航栏、迷你播放条、全屏播放页、登录页、弹窗）
 * - [SIZE_SCALES] 为内容区相对整屏基准的总倍率（内容区默认 0.80×，放大时文字图标同步变大）
 */
val CHROME_SCALES = listOf(0.86f, 0.93f, 1.00f, 1.10f, 1.22f)
val SIZE_SCALES = listOf(0.68f, 0.74f, 0.80f, 0.94f, 1.10f)
val SIZE_LABELS = listOf("较小", "小", "标准", "大", "特大")
const val SIZE_DEFAULT = 2

/** 0.0.2–0.0.3 的档位，只用来迁移旧设置 */
private val OLD_SIZE_SCALES = listOf(0.8f, 0.9f, 1.0f, 1.15f, 1.3f)

/** [SCOPED] 和列表缓存按账号存（键名加 @槽位，[AccountStore.MAIN] 沿用原键名），其余设置整台车机共用 */
class LocalStore internal constructor(
    private val prefs: SharedPreferences,
    private val playbackPrefs: SharedPreferences = prefs,
    private val account: () -> String? = { AccountStore.MAIN },
) : RepoLocalStore, QueueStore {
    constructor(context: Context, account: () -> String? = { AccountStore.MAIN }) : this(
        prefs = context.getSharedPreferences("local_state", Context.MODE_PRIVATE),
        playbackPrefs = context.getSharedPreferences("playback_state", Context.MODE_PRIVATE),
        account = account,
    )

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val queueCache = HashMap<String, List<Episode>>()
    private val queueBaseCache = HashMap<String, QueueBase?>()
    private val lastPlayedCache = HashMap<String, LastPlayed?>()
    private val playbackLock = Any()
    private var _queueFlow: MutableStateFlow<List<Episode>>? = null
    override val queueFlow: StateFlow<List<Episode>>
        get() = synchronized(queueCache) {
            _queueFlow ?: MutableStateFlow(queueLocked()).also { _queueFlow = it }
        }.asStateFlow()
    private val playbackDataListeners = CopyOnWriteArrayList<PlaybackDataListener>()

    interface PlaybackDataListener {
        fun onLastPlayedChanged() = Unit
        fun onQueueChanged() = Unit
        fun onQueueAccountChanged() = Unit
    }

    fun addPlaybackDataListener(listener: PlaybackDataListener) {
        playbackDataListeners.addIfAbsent(listener)
    }

    fun removePlaybackDataListener(listener: PlaybackDataListener) {
        playbackDataListeners.remove(listener)
    }

    private fun sameLastPlayedSummary(a: LastPlayed?, b: LastPlayed?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        return a.episode.eid == b.episode.eid &&
            a.episode.title == b.episode.title &&
            a.episode.podcastTitle == b.episode.podcastTitle &&
            a.episode.coverUrl == b.episode.coverUrl
    }

    /** 添加账号的登录页没有当前账号，写到 @none，不碰任何账号的数据 */
    private fun scoped(key: String, id: String? = account()): String = when (id) {
        AccountStore.MAIN -> key
        null -> "$key@none"
        else -> "$key@$id"
    }

    private inline fun <reified T : Any> getScopedJson(key: String, id: String? = account()): T? =
        prefs.getString(scoped(key, id), null)?.let { runCatching { json.decodeFromString<T>(it) }.getOrNull() }

    private inline fun <reified T : Any> putScopedJson(key: String, value: T?, id: String? = account()) {
        val encoded = value?.let { json.encodeToString(it) }
        prefs.edit().putString(scoped(key, id), encoded).apply()
    }

    var lastPlayed: LastPlayed?
        get() = synchronized(playbackLock) {
            val key = scoped("last_played")
            if (lastPlayedCache.containsKey(key)) return@synchronized lastPlayedCache[key]
            val raw = playbackPrefs.getString(key, null)
            if (raw != null) {
                val decoded = runCatching { json.decodeFromString<LastPlayed>(raw) }.getOrNull()
                lastPlayedCache[key] = decoded
                return@synchronized decoded
            }
            if (playbackPrefs !== prefs) {
                val legacy = prefs.getString(key, null)
                if (legacy != null) {
                    val decoded = runCatching { json.decodeFromString<LastPlayed>(legacy) }.getOrNull()
                    if (decoded != null) {
                        if (playbackPrefs.edit().putString(key, legacy).commit()) {
                            prefs.edit().remove(key).apply()
                            lastPlayedCache[key] = decoded
                        }
                        return@synchronized decoded
                    }
                    // 损坏旧数据不盲删，仅缓存为 null 避免重复反序列化
                    lastPlayedCache[key] = null
                    return@synchronized null
                }
            }
            lastPlayedCache[key] = null
            null
        }
        set(v) {
            val notify = synchronized(playbackLock) {
                val key = scoped("last_played")
                val hadCached = lastPlayedCache.containsKey(key)
                val prev = lastPlayedCache[key]
                lastPlayedCache[key] = v
                val encoded = v?.let { json.encodeToString(it) }
                if (playbackPrefs !== prefs && prefs.contains(key)) {
                    if (v == null) {
                        playbackPrefs.edit().putString(key, null).apply()
                        prefs.edit().remove(key).apply()
                    } else if (playbackPrefs.edit().putString(key, encoded).commit()) {
                        prefs.edit().remove(key).apply()
                    }
                } else {
                    playbackPrefs.edit().putString(key, encoded).apply()
                }
                !hadCached || !sameLastPlayedSummary(prev, v)
            }
            if (notify) {
                playbackDataListeners.forEach { it.onLastPlayedChanged() }
            }
        }

    private fun queueLocked(id: String? = account()): List<Episode> {
        val key = scoped("queue", id)
        return queueCache.getOrPut(key) {
            prefs.getString(key, null)?.let {
                runCatching { json.decodeFromString<List<Episode>>(it) }.getOrNull()
            } ?: emptyList()
        }
    }

    override var queue: List<Episode>
        get() = synchronized(queueCache) { queueLocked() }
        set(v) {
            val notify = synchronized(queueCache) {
                val key = scoped("queue")
                val hadCached = queueCache.containsKey(key)
                val prev = queueCache[key]
                val copy = v.toList()
                queueCache[key] = copy
                prefs.edit().putString(key, json.encodeToString(copy)).apply()
                _queueFlow?.value = copy
                !hadCached || prev != copy
            }
            if (notify) {
                playbackDataListeners.forEach { it.onQueueChanged() }
            }
        }

    override fun syncQueue() {
        synchronized(queueCache) {
            _queueFlow?.value = queueLocked()
        }
        playbackDataListeners.forEach { it.onQueueAccountChanged() }
    }

    override fun queueOf(accountId: String): List<Episode> = synchronized(queueCache) { queueLocked(accountId) }

    override fun queueBase(accountId: String): QueueBase? = synchronized(queueCache) {
        queueBaseCache.getOrPut(accountId) {
            if (getScopedJson<List<Episode>>("queue", accountId) == null) null else getScopedJson<QueueBase>("queue_base", accountId)
        }
    }

    override fun commitQueue(accountId: String, base: QueueBase, change: (List<Episode>) -> List<Episode>) {
        val notify = synchronized(queueCache) {
            val prev = queueLocked(accountId)
            val next = change(prev)
            queueCache[scoped("queue", accountId)] = next
            queueBaseCache[accountId] = base
            prefs.edit()
                .putString(scoped("queue", accountId), json.encodeToString(next))
                .putString(scoped("queue_base", accountId), json.encodeToString(base))
                .apply()
            val active = accountId == account()
            if (active) _queueFlow?.value = next
            active && prev != next
        }
        if (notify) playbackDataListeners.forEach { it.onQueueChanged() }
    }

    override val pendingProgress: List<PendingProgress> get() = pendingProgressOf(account())

    private fun pendingProgressOf(id: String?): List<PendingProgress> =
        getScopedJson("pending_progress", id) ?: emptyList()

    // 主线程暂存与 IO 线程确认都在同一把锁内读改写，不跨网络请求持锁。
    @Synchronized
    override fun updatePending(id: String, change: (List<PendingProgress>) -> List<PendingProgress>) {
        val next = change(pendingProgressOf(id))
        putScopedJson("pending_progress", next, id)
    }

    override var recentSearches: List<String>
        get() = getScopedJson("recent_searches") ?: emptyList()
        set(v) = putScopedJson("recent_searches", v.take(10))

    /** 自动续播后被用户换掉的单集，之后不再自动选 */
    override var autoRejected: List<String>
        get() = getScopedJson("auto_rejected") ?: emptyList()
        set(v) = putScopedJson("auto_rejected", v.takeLast(100))

    var autoContinue: Boolean
        get() = prefs.getBoolean("auto_continue", true)
        set(v) = prefs.edit().putBoolean("auto_continue", v).apply()

    /** 自动续播可选订阅新更新；默认关，最容易播到不想听的 */
    override var autoFresh: Boolean
        get() = prefs.getBoolean("auto_fresh", false)
        set(v) = prefs.edit().putBoolean("auto_fresh", v).apply()

    /** 跳过静音片段；默认关，整台车机共用 */
    var skipSilence: Boolean
        get() = prefs.getBoolean("skip_silence", false)
        set(v) = prefs.edit().putBoolean("skip_silence", v).apply()

    /** 人声增强（LoudnessEnhancer）；默认关，整台车机共用 */
    var voiceBoost: Boolean
        get() = prefs.getBoolean("voice_boost", false)
        set(v) = prefs.edit().putBoolean("voice_boost", v).apply()

    @Synchronized
    override fun dropAccount(id: String) {
        synchronized(queueCache) {
            synchronized(playbackLock) {
                val e = prefs.edit()
                prefs.all.keys.filter { k ->
                    if (id == AccountStore.MAIN) k in SCOPED || (k.startsWith("cache_") && '@' !in k) else k.endsWith("@$id")
                }.forEach { e.remove(it) }
                e.apply()
                if (playbackPrefs !== prefs) {
                    val pe = playbackPrefs.edit()
                    playbackPrefs.all.keys.filter { k ->
                        if (id == AccountStore.MAIN) k in SCOPED else k.endsWith("@$id")
                    }.forEach { pe.remove(it) }
                    pe.apply()
                }
                queueCache.remove(scoped("queue", id))
                queueBaseCache.remove(id)
                lastPlayedCache.remove(scoped("last_played", id))
                if (id == account()) _queueFlow?.value = emptyList()
            }
        }
    }

    /** light / dark / system */
    var themeMode: String
        get() = prefs.getString("theme_mode", "system") ?: "system"
        set(v) = prefs.edit().putString("theme_mode", v).apply()

    /** 旧版的 size_level（0.0.2–0.0.3）或 ui_scale（0.0.1）按实际缩放换算成最接近的新档位，升级后内容大小不变 */
    var sizeLevel: Int
        get() {
            if (prefs.contains("content_size")) return prefs.getInt("content_size", SIZE_DEFAULT).coerceIn(0, SIZE_SCALES.lastIndex)
            val old = when {
                prefs.contains("size_level") -> OLD_SIZE_SCALES[prefs.getInt("size_level", 2).coerceIn(0, OLD_SIZE_SCALES.lastIndex)]
                prefs.contains("ui_scale") -> prefs.getFloat("ui_scale", 1f)
                else -> return SIZE_DEFAULT
            }
            return SIZE_SCALES.indices.minBy { kotlin.math.abs(SIZE_SCALES[it] - old) }
        }
        set(v) = prefs.edit().putInt("content_size", v.coerceIn(0, SIZE_SCALES.lastIndex)).remove("size_level").remove("ui_scale").apply()

    /** 全屏播放页右侧默认面板：首次默认展示大封面，用户主动切到文字稿后记住偏好 */
    var transcriptOn: Boolean
        get() = prefs.getBoolean("player_transcript_default", false)
        set(v) = prefs.edit().putBoolean("player_transcript_default", v).apply()

    /** 大窗口里上次停在专注阅读还是左右并排 */
    var playerFocused: Boolean
        get() = prefs.getBoolean("player_focused", false)
        set(v) = prefs.edit().putBoolean("player_focused", v).apply()

    /** 动画效果：true 丰富，false 精简 */
    var richMotion: Boolean
        get() = prefs.getBoolean("rich_motion", true)
        set(v) = prefs.edit().putBoolean("rich_motion", v).apply()

    /** 文字稿字号：0 紧凑 / 1 标准 / 2 放大 */
    var transcriptSize: Int
        get() = prefs.getInt("transcript_size", 1).coerceIn(0, 2)
        set(v) = prefs.edit().putInt("transcript_size", v.coerceIn(0, 2)).apply()

    /** 失败后隔一小时再试，不在每次回到前台时都重试 */
    var lastUpdateFailure: Long
        get() = prefs.getLong("last_update_failure", 0L)
        set(v) = prefs.edit().putLong("last_update_failure", v).apply()

    /** 只对自动检查生效，手动检查照常显示 */
    var skippedUpdate: String
        get() = prefs.getString("skipped_update", "") ?: ""
        set(v) = prefs.edit().putString("skipped_update", v).apply()

    var lastUpdateCheck: Long
        get() = prefs.getLong("last_update_check", 0L)
        set(v) = prefs.edit().putLong("last_update_check", v).apply()

    var notifiedUpdate: String
        get() = prefs.getString("notified_update", "") ?: ""
        set(v) = prefs.edit().putString("notified_update", v).apply()

    /** 是否接受自动升级：开启后自动检查并在后台下载新版本，关闭则仅在用户手动检查时获取 */
    var autoUpdate: Boolean
        get() = prefs.getBoolean("auto_update", true)
        set(v) = prefs.edit().putBoolean("auto_update", v).apply()

    /** 小迪默认音乐设为本应用 */
    var labMusicRole: Boolean
        get() = prefs.getBoolean("lab_music_role", false)
        set(v) = prefs.edit().putBoolean("lab_music_role", v).apply()

    /** 设为本应用之前小迪的默认音乐包名，关闭时恢复 */
    var musicOriginal: String
        get() = prefs.getString("music_original", "") ?: ""
        set(v) = prefs.edit().putString("music_original", v).apply()

    /** 已写进日志的最近一次退出时间 */
    var lastExitSeen: Long
        get() = prefs.getLong("last_exit_seen", 0L)
        set(v) = prefs.edit().putLong("last_exit_seen", v).apply()

    var speed: Float
        get() = prefs.getFloat("speed", 1f)
        set(v) = prefs.edit().putFloat("speed", v).apply()

    /** 单账号登录过期提示：整机持久化，直至重新登录成功或进演示模式后清除 */
    var authExpiryNotice: AuthExpiryNotice?
        get() = prefs.getString("auth_expiry_notice", null)?.let { runCatching { json.decodeFromString<AuthExpiryNotice>(it) }.getOrNull() }
        set(v) = prefs.edit().putString("auth_expiry_notice", v?.let { json.encodeToString(it) }).apply()

    /** 是否已向系统申请过通知权限（API 33+ 首次起播时最多申请一次） */
    var notificationPermissionRequested: Boolean
        get() = prefs.getBoolean("notification_permission_requested", false)
        set(v) = prefs.edit().putBoolean("notification_permission_requested", v).apply()

    override fun putCache(key: String, value: String) = prefs.edit().putString(scoped("cache_$key"), value).putLong(scoped("cache_ts_$key"), System.currentTimeMillis()).apply()
    override fun getCache(key: String): Pair<String, Long>? {
        val v = prefs.getString(scoped("cache_$key"), null) ?: return null
        return v to prefs.getLong(scoped("cache_ts_$key"), 0)
    }

    override fun putCacheForAccount(accountId: String, key: String, value: String) =
        prefs.edit()
            .putString(scoped("cache_$key", accountId), value)
            .putLong(scoped("cache_ts_$key", accountId), System.currentTimeMillis())
            .apply()

    override fun getCacheForAccount(accountId: String, key: String): Pair<String, Long>? {
        val v = prefs.getString(scoped("cache_$key", accountId), null) ?: return null
        return v to prefs.getLong(scoped("cache_ts_$key", accountId), 0)
    }

    private companion object {
        val SCOPED = setOf("last_played", "queue", "queue_base", "pending_progress", "recent_searches", "auto_rejected")
    }
}
