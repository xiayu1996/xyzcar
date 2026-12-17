package com.ryan.xyzcar.data

import java.time.Instant
import kotlin.math.abs

/**
 * 多端播放进度与「正在听」同步的纯决策逻辑：
 * 1. 从服务端历史 + 批量进度中按 playedAtMs 选出真正最近收听的一集（不局限于历史第 1 条）
 * 2. 合并生成全端「正在听」列表（所有端已开始且未听完的单集，按最近收听时间倒序）
 * 3. 先读后仲裁本地 pendingProgress，防止旧离线记录反杀手机端新进度
 * 4. 综合本地 LastPlayed、远端基线锚点与服务端记录，决定未播时的续播对齐与已播后的纠偏策略
 */
object PlaybackSync {
    const val POSITION_TOLERANCE_MS = 5_000L
    const val RECONCILE_TOLERANCE_MS = 10_000L
    const val DONE_MARGIN_SEC = 10

    internal fun stage(queue: List<PendingProgress>, item: PendingProgress) =
        (queue.filterNot { it.eid == item.eid } + item).takeLast(50)

    internal fun sameRecord(a: PendingProgress, b: PendingProgress): Boolean =
        if (a.id.isNotEmpty() || b.id.isNotEmpty()) a.id == b.id
        else a.eid == b.eid && a.pid == b.pid && a.progressSec == b.progressSec && a.playedAt == b.playedAt

    /** 等待网络期间，同一集也可能产生更新的进度。按记录身份确认（不受基线字段推进影响），不能只比 eid。 */
    internal fun acknowledge(queue: List<PendingProgress>, sent: List<PendingProgress>): List<PendingProgress> =
        if (sent.isEmpty()) queue else queue.filterNot { q -> sent.any { s -> sameRecord(q, s) } }

    enum class PlayOrigin {
        Resume,
        ExplicitEpisode,
        ExplicitPosition,
        QueueNext,
        AutoNext,
    }

    data class RemotePlayed(
        val episode: Episode,
        val progressSec: Int,
        val playedAtMs: Long,
    )

    data class PendingResolution(
        val safeToUpload: List<PendingProgress>,
        val dropAsStale: List<PendingProgress>,
        val hold: List<PendingProgress> = emptyList(),
    )

    sealed interface Decision {
        data object KeepLocal : Decision
        data class SwitchEpisode(val episode: Episode, val positionMs: Long, val playedAtMs: Long) : Decision
        /** 显式携带目标 eid，防止暂停态下把 A 集的远端进度张冠李戴应用到未验证 B 集 */
        data class SeekCurrent(val eid: String, val positionMs: Long, val playedAtMs: Long) : Decision
    }

    sealed interface ReconcileAction {
        /** 远端数据不足或时间不可解析：继续保持未验证保护，不覆写云端 */
        data object StayUnverified : ReconcileAction
        /** 云端无更新冲突：静默解锁为已验证，允许本端后续正常上报 */
        data class UnlockVerified(val remotePlayedAtMs: Long, val remoteProgressSec: Int) : ReconcileAction
        /** 同集云端明显更远（> 10s）：自动平滑跳转至云端进度并提示 */
        data class AutoSeek(val positionMs: Long, val playedAtMs: Long, val serverSec: Int) : ReconcileAction
        /** 同集云端更新但明显更近（如手机主动回拖重听）：提示用户选择，未决期间保持保护 */
        data class SuggestSeekEarlier(val positionMs: Long, val playedAtMs: Long, val serverSec: Int) : ReconcileAction
        /** 手机端在听另一集（仅 Resume 意图）：不强行打断当前发声，提示用户一键切换 */
        data class SuggestSwitchEpisode(
            val episode: Episode,
            val positionMs: Long,
            val playedAtMs: Long,
        ) : ReconcileAction
    }

    /** 将 progressWithTime 合并到历史单集上，一次扫描选取最新记录，同一时间保留第一条 */
    fun pickLatest(
        history: List<Episode>,
        progressMap: Map<String, Pair<Int, String>>,
    ): RemotePlayed? {
        val first = history.firstOrNull() ?: return null
        var best: Episode? = null
        var time = 0L
        var progress = 0
        for (ep in history) {
            val (sec, iso) = progressMap[ep.eid] ?: continue
            val ts = parseIsoMs(iso) ?: continue
            if (best == null || ts > time) {
                best = ep
                time = ts
                progress = sec
            }
        }
        return if (best == null) RemotePlayed(first, first.progressSec, 0L)
        else RemotePlayed(best.copy(progressSec = progress), progress, time)
    }

    /** 全端「正在听」列表：所有端已开始且未听完的单集，按最近收听时间倒序 */
    fun filterListening(
        history: List<Episode>,
        progressMap: Map<String, Pair<Int, String>>,
    ): List<Episode> {
        val seen = HashSet<String>()
        return history.mapNotNull { ep ->
            if (!seen.add(ep.eid)) return@mapNotNull null
            val entry = progressMap[ep.eid]
            val sec = entry?.first ?: ep.progressSec
            if (sec <= 0) return@mapNotNull null
            val merged = if (sec == ep.progressSec) ep else ep.copy(progressSec = sec)
            if (merged.isTodo()) merged to (entry?.second?.let(::parseIsoMs) ?: 0L) else null
        }.sortedByDescending { it.second }.map { it.first }
    }

    /**
     * 先读后仲裁离线待补发队列：
     * - 远端尚无记录 → 安全补发
     * - 远端时间不可解析 → 一致则丢弃，否则隔离保留不盲写
     * - 有远端基线（baseRemotePlayedAtMs > 0）：只要远端自基线后变过（时间更大或同时间不同位置），禁止盲写并丢弃旧 pending
     * - 无基线（旧版本遗留）：仅当本地 playedAt 严格晚于远端且未发生基线冲突时才补发
     */
    fun resolvePending(
        pending: List<PendingProgress>,
        remoteMap: Map<String, Pair<Int, String>>,
    ): PendingResolution {
        if (pending.isEmpty()) return PendingResolution(emptyList(), emptyList(), emptyList())
        val safe = mutableListOf<PendingProgress>()
        val drop = mutableListOf<PendingProgress>()
        val hold = mutableListOf<PendingProgress>()
        for (item in pending) {
            val remote = remoteMap[item.eid]
            if (remote == null) {
                safe += item
                continue
            }
            val (remoteSec, remoteIso) = remote
            val remoteTs = parseIsoMs(remoteIso)
            if (remoteTs == null) {
                if (remoteSec == item.progressSec) drop += item else hold += item
                continue
            }
            if (item.baseRemotePlayedAtMs > 0L) {
                val remoteNewer = remoteTs > item.baseRemotePlayedAtMs
                val sameTsConflict = remoteTs == item.baseRemotePlayedAtMs &&
                    item.baseRemoteProgressSec >= 0 &&
                    remoteSec != item.baseRemoteProgressSec
                if (remoteNewer || sameTsConflict) {
                    drop += item
                } else {
                    safe += item
                }
            } else if (item.baseConfirmedEmpty) {
                // 首次播放已确认云端无记录：如今云端出现有效进度必然来自其他端，无视车机时钟快慢严格丢弃
                if (remoteTs > 0L) drop += item else safe += item
            } else {
                val itemTs = parseIsoMs(item.playedAt) ?: 0L
                val sameProgress = remoteSec == item.progressSec
                val baseConflict = item.baseRemoteProgressSec >= 0 && remoteSec != item.baseRemoteProgressSec
                when {
                    remoteTs > itemTs -> drop += item
                    remoteTs == itemTs && sameProgress -> drop += item
                    remoteTs == itemTs -> drop += item // 同时间戳不同位置，不盲写覆盖云端
                    baseConflict -> drop += item
                    else -> safe += item
                }
            }
        }
        return PendingResolution(safe, drop, hold)
    }

    private fun baselineTs(local: LastPlayed): Long = when {
        !local.verified -> 0L
        local.remotePlayedAtMs > 0L -> local.remotePlayedAtMs
        local.remoteConfirmedEmpty -> 0L
        else -> local.savedAt
    }

    private fun isRemoteNewerForSameEpisode(
        local: LastPlayed,
        serverSec: Int,
        serverTs: Long,
    ): Boolean {
        if (!local.verified) return serverTs > 0L || serverSec > 0
        if (local.remotePlayedAtMs > 0L) {
            if (serverTs > local.remotePlayedAtMs) return true
            if (serverTs == local.remotePlayedAtMs && local.remoteProgressSec >= 0 && serverSec != local.remoteProgressSec) return true
            return false
        }
        if (local.remoteConfirmedEmpty) return serverTs > 0L
        if (serverTs > 0L && local.savedAt > 0L && serverTs <= local.savedAt) return false
        return true
    }

    /**
     * 决策当前播放器（未在播放时）是否应该静默对齐到服务端：
     * - 本地有未上报的 pendingProgress 时，保护本地更新的进度不被服务端旧值覆盖
     * - 新登录 / 切账号无本地记录（local == null）：只要服务端有记录就直接加载
     * - 服务端最近收听是另一集且时间晚于本地远端锚点（或本地未验证）：切换过去
     * - 同一集：优先用服务端锚点比对，服务端更新且位置差 > 5s 时对齐
     */
    fun decide(
        local: LastPlayed?,
        localPending: List<PendingProgress>,
        latestRemote: RemotePlayed?,
        currentEpisodeRemote: Pair<Int, Long>?,
    ): Decision {
        val latestPendingTs = localPending.asSequence().mapNotNull { parseIsoMs(it.playedAt) }.maxOrNull() ?: 0L

        if (latestRemote != null) {
            val remoteNewerThanLocal = local == null || !local.verified || latestRemote.playedAtMs > baselineTs(local)
            val remoteNewerThanPending = latestPendingTs == 0L || latestRemote.playedAtMs > latestPendingTs
            if (local == null || (latestRemote.episode.eid != local.episode.eid && remoteNewerThanLocal && remoteNewerThanPending)) {
                val posMs = resumeMs(latestRemote.episode, latestRemote.progressSec)
                // B3: 禁止用设备当前时间伪造服务端基线；时间缺失时原样传 0L，由上层决定是否授权
                return Decision.SwitchEpisode(latestRemote.episode, posMs, latestRemote.playedAtMs)
            }
        }

        if (local == null) return Decision.KeepLocal
        if (localPending.any { it.eid == local.episode.eid }) return Decision.KeepLocal

        val (serverSec, serverTs) = currentEpisodeRemote
            ?: latestRemote?.takeIf { it.episode.eid == local.episode.eid }?.let { it.progressSec to it.playedAtMs }
            ?: return Decision.KeepLocal

        if (!isRemoteNewerForSameEpisode(local, serverSec, serverTs)) {
            return Decision.KeepLocal
        }
        val targetMs = resumeMs(local.episode, serverSec)
        return if (abs(targetMs - local.positionMs) > POSITION_TOLERANCE_MS) {
            Decision.SeekCurrent(local.episode.eid, targetMs, if (serverTs > 0L) serverTs else 0L)
        } else {
            Decision.KeepLocal
        }
    }

    /**
     * 未对账降级起播后，后台同步终于返回时的纠偏决策：
     * - ExplicitPosition（用户已主动点章节/时间点）直接解锁
     * - Resume 起播且手机在听另一集且时间晚于基线 → 提示用户一键切换（不强行打断发声）
     * - 同集云端更新且明显更远（> 10s）→ 自动平滑跳到云端进度
     * - 同集云端更新但明显更近（< -10s，手机主动回拖）→ 提示用户选择，未决前保持保护
     * - 同集无更新或差距 ≤ 10s → 静默解锁，恢复正常上报
     */
    fun reconcilePlaying(
        currentEpisode: Episode,
        currentPositionMs: Long,
        origin: PlayOrigin,
        localBaseline: LastPlayed?,
        latestRemote: RemotePlayed?,
        currentEpisodeRemote: Pair<Int, Long>?,
        remoteQueried: Boolean,
    ): ReconcileAction {
        if (origin == PlayOrigin.ExplicitPosition) {
            return ReconcileAction.UnlockVerified(currentEpisodeRemote?.second ?: 0L, currentEpisodeRemote?.first ?: -1)
        }
        if (!remoteQueried) return ReconcileAction.StayUnverified

        val baseline = localBaseline?.takeIf { it.episode.eid == currentEpisode.eid }
        val baseTs = localBaseline?.let(::baselineTs) ?: 0L
        val curRemote = currentEpisodeRemote
            ?: latestRemote?.takeIf { it.episode.eid == currentEpisode.eid }?.let { it.progressSec to it.playedAtMs }

        if (origin == PlayOrigin.Resume && latestRemote != null && latestRemote.episode.eid != currentEpisode.eid) {
            val remoteNewer = localBaseline == null || !localBaseline.verified || latestRemote.playedAtMs > baseTs
            if (remoteNewer && latestRemote.playedAtMs > 0L) {
                return ReconcileAction.SuggestSwitchEpisode(
                    episode = latestRemote.episode,
                    positionMs = resumeMs(latestRemote.episode, latestRemote.progressSec),
                    playedAtMs = latestRemote.playedAtMs,
                )
            }
        }

        if (curRemote == null) {
            // 服务端完全没有这集的进度记录：确认手机未听过此集，可安全解锁
            return ReconcileAction.UnlockVerified(0L, -1)
        }

        val (serverSec, serverTs) = curRemote
        if (serverTs <= 0L && serverSec > 0) {
            // 服务端时间缺失/无法解析且有进度，不能确认新旧，继续保持保护
            return ReconcileAction.StayUnverified
        }

        val targetMs = resumeMs(currentEpisode, serverSec)
        val sameEpisodeRemoteNewer = when {
            baseline == null -> serverSec > 0 && serverTs > 0L
            !baseline.verified -> serverTs > 0L
            baseline.remotePlayedAtMs > 0L ->
                serverTs > baseline.remotePlayedAtMs ||
                    (serverTs == baseline.remotePlayedAtMs && baseline.remoteProgressSec >= 0 && serverSec != baseline.remoteProgressSec)
            // B2: 无远端基线锚点（旧记录或断网持续本地保存）时，禁止拿本地时钟 savedAt 压死远端有效进度
            else -> serverSec > 0 && serverTs > 0L
        }

        if (!sameEpisodeRemoteNewer) {
            return ReconcileAction.UnlockVerified(serverTs, serverSec)
        }

        val diffMs = targetMs - currentPositionMs
        return when {
            diffMs > RECONCILE_TOLERANCE_MS -> ReconcileAction.AutoSeek(targetMs, serverTs, serverSec)
            diffMs < -RECONCILE_TOLERANCE_MS -> ReconcileAction.SuggestSeekEarlier(targetMs, serverTs, serverSec)
            else -> ReconcileAction.UnlockVerified(serverTs, serverSec)
        }
    }

    fun resumeMs(ep: Episode, sec: Int): Long =
        if (isNearEnd(ep, sec)) 0L else sec.coerceAtLeast(0) * 1000L

    /** 仅当存在明确进度且已到片尾时归零，不再因历史 finished=true 抹零重听中的有效进度 */
    fun isNearEnd(ep: Episode, progressSec: Int): Boolean {
        if (progressSec <= 0 || ep.durationSec <= 0) return false
        return if (ep.durationSec > DONE_MARGIN_SEC) {
            progressSec >= ep.durationSec - DONE_MARGIN_SEC
        } else {
            progressSec >= ep.durationSec
        }
    }

    fun parseIsoMs(iso: String): Long? =
        if (iso.isEmpty()) null else runCatching { Instant.parse(iso).toEpochMilli() }.getOrNull()
}
