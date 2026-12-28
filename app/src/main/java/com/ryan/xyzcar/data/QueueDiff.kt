package com.ryan.xyzcar.data

/** 云端待播清单的一份快照；[sha] 是清单版本，写入时用来判断有没有被别的设备改过 */
data class CloudQueue(val sha: String, val eids: List<String>)

/** 单步增删，[pos] 从 0 开始，按顺序逐条作用在清单上 */
data class QueueOp(val add: Boolean, val eid: String, val pos: Int)

sealed interface QueuePatchResult {
    /** 服务端原样接受 */
    data class Accepted(val sha: String) : QueuePatchResult
    /** 服务端已并入其他设备的改动，需要重新拉取 */
    data object Merged : QueuePatchResult
    /** 版本过期未写入，返回服务端当前清单 */
    data class Rejected(val current: CloudQueue) : QueuePatchResult
}

object QueueDiff {
    /** 把 [old] 变成 [new] 的最少增删；两份清单各自不含重复 */
    fun diff(old: List<String>, new: List<String>): List<QueueOp> {
        val kept = keptItems(old, new)
        val ops = mutableListOf<QueueOp>()
        for (i in old.indices.reversed()) if (old[i] !in kept) ops += QueueOp(false, old[i], i)
        new.forEachIndexed { i, eid -> if (eid !in kept) ops += QueueOp(true, eid, i) }
        return ops
    }

    fun apply(list: List<String>, ops: List<QueueOp>): List<String> {
        val out = list.toMutableList()
        ops.forEach { op ->
            if (op.add) out.add(op.pos, op.eid)
            else require(out.removeAt(op.pos) == op.eid) { "queue op mismatch" }
        }
        return out
    }

    /**
     * 三方合并：把 [base] → [local] 的增删和移动套用到 [remote] 上。
     * [remote] 等于 [base] 时结果就是 [local]；别的设备已删掉的单集，不会因为本地移动过又加回来。
     */
    fun merge(base: List<String>, local: List<String>, remote: List<String>): List<String> {
        val ops = diff(base, local)
        if (ops.isEmpty()) return remote
        val removed = ops.filter { !it.add }.mapTo(HashSet()) { it.eid }
        val added = ops.filter { it.add }.mapTo(HashSet()) { it.eid }
        val inRemote = remote.toHashSet()
        val out = remote.filterTo(mutableListOf()) { it !in removed }
        val lastKept = local.indexOfLast { it !in added }
        local.forEachIndexed { i, eid ->
            if (eid !in added || eid in out || (eid in removed && eid !in inRemote)) return@forEachIndexed
            val anchor = local.subList(0, i).lastOrNull { it in out }
            when {
                i > lastKept -> out.add(eid) // 加在末尾的，仍放到最新清单的末尾
                anchor != null -> out.add(out.indexOf(anchor) + 1, eid)
                else -> out.add(0, eid)
            }
        }
        return out
    }

    /** 相对顺序不变、不需要移动的单集：[new] 中按 [old] 位置取最长递增子序列 */
    private fun keptItems(old: List<String>, new: List<String>): Set<String> {
        val posInOld = HashMap<String, Int>(old.size * 2)
        old.forEachIndexed { i, e -> posInOld[e] = i }
        val seq = new.filter { it in posInOld }
        val tails = ArrayList<Int>()
        val prev = IntArray(seq.size) { -1 }
        seq.forEachIndexed { i, e ->
            val p = posInOld.getValue(e)
            var lo = 0
            var hi = tails.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (posInOld.getValue(seq[tails[mid]]) < p) lo = mid + 1 else hi = mid
            }
            if (lo > 0) prev[i] = tails[lo - 1]
            if (lo == tails.size) tails.add(i) else tails[lo] = i
        }
        val kept = HashSet<String>()
        var k = tails.lastOrNull() ?: -1
        while (k >= 0) { kept += seq[k]; k = prev[k] }
        return kept
    }
}
