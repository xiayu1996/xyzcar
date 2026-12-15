package com.ryan.xyzcar.data

import java.time.Instant
import kotlin.math.abs

/**
 * 多端播放进度与「正在听」同步的纯决策逻辑：
 * 1. 从服务端历史 + 批量进度中按 playedAtMs 选出真正最近收听的一集（不局限于历史第 1 条）
 * 2. 合并生成全端「正在听」列表（所有端已开始且未听完的单集，按最近收听时间倒序）
 * 3. 综合本地 LastPlayed、未补发队列与服务端记录，决定「切集」「对齐进度」或「保持本地」
 */
object PlaybackSync {
    const val POSITION_TOLERANCE_MS = 5_000L
    const val DONE_MARGIN_SEC = 10

    internal fun stage(queue: List<PendingProgress>, item: PendingProgress) =
        (queue.filterNot { it.eid == item.eid } + item).takeLast(50)

    /** 等待网络期间，同一集也可能产生更新的进度。按整条记录确认，不能只比 eid。 */
    internal fun acknowledge(queue: List<PendingProgress>, sent: List<PendingProgress>) =
        queue - sent.toSet()

    data class RemotePlayed(
        val episode: Episode,
        val progressSec: Int,
        val playedAtMs: Long,
    )

    sealed interface Decision {
        data object KeepLocal : Decision
        data class SwitchEpisode(val episode: Episode, val positionMs: Long, val playedAtMs: Long) : Decision
        data class SeekCurrent(val positionMs: Long, val playedAtMs: Long) : Decision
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
     * 决策当前播放器是否应该静默对齐到服务端：
     * - 本地有未上报的 pendingProgress 时，保护本地更新的进度不被服务端旧值覆盖
     * - 新登录 / 切账号无本地记录（local == null）：只要服务端有记录就直接加载
     * - 服务端最近收听是另一集且时间更新（remote.playedAtMs > local.savedAt）：切换过去
     * - 同一集：优先比对服务端该集时间，服务端更新且位置差 > 5s 时对齐
     */
    fun decide(
        local: LastPlayed?,
        localPending: List<PendingProgress>,
        latestRemote: RemotePlayed?,
        currentEpisodeRemote: Pair<Int, Long>?,
    ): Decision {
        val latestPendingTs = localPending.asSequence().mapNotNull { parseIsoMs(it.playedAt) }.maxOrNull() ?: 0L

        if (latestRemote != null) {
            val remoteNewerThanLocal = local == null || latestRemote.playedAtMs > local.savedAt
            val remoteNewerThanPending = latestPendingTs == 0L || latestRemote.playedAtMs > latestPendingTs
            if (local == null || (latestRemote.episode.eid != local.episode.eid && remoteNewerThanLocal && remoteNewerThanPending)) {
                val posMs = resumeMs(latestRemote.episode, latestRemote.progressSec)
                val ts = latestRemote.playedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
                return Decision.SwitchEpisode(latestRemote.episode, posMs, ts)
            }
        }

        if (local == null) return Decision.KeepLocal
        if (localPending.any { it.eid == local.episode.eid }) return Decision.KeepLocal

        val (serverSec, serverTs) = currentEpisodeRemote
            ?: latestRemote?.takeIf { it.episode.eid == local.episode.eid }?.let { it.progressSec to it.playedAtMs }
            ?: return Decision.KeepLocal

        if (serverTs > 0L && local.savedAt > 0L && serverTs <= local.savedAt) {
            return Decision.KeepLocal
        }
        val targetMs = resumeMs(local.episode, serverSec)
        return if (abs(targetMs - local.positionMs) > POSITION_TOLERANCE_MS) {
            Decision.SeekCurrent(targetMs, if (serverTs > 0L) serverTs else local.savedAt)
        } else {
            Decision.KeepLocal
        }
    }

    fun resumeMs(ep: Episode, sec: Int): Long =
        if (isNearEnd(ep, sec)) 0L else sec.coerceAtLeast(0) * 1000L

    fun isNearEnd(ep: Episode, progressSec: Int): Boolean =
        ep.finished || (ep.durationSec > 0 && progressSec >= ep.durationSec - DONE_MARGIN_SEC)

    fun parseIsoMs(iso: String): Long? =
        if (iso.isEmpty()) null else runCatching { Instant.parse(iso).toEpochMilli() }.getOrNull()
}
