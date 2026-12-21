package com.ryan.xyzcar.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.util.UUID

/** 抽成接口供 JVM 上的登录验证工具和单元测试替换实现；不写日志 */
interface AuthTokens {
    var accessToken: String?
    var refreshToken: String?
    var uid: String?
    /** 所有账号共用，退出登录也不变（同官方 App 在一台手机上换号） */
    val deviceId: String
    /** 毫秒；0 表示未知 */
    val savedAt: Long get() = 0L
    val isLoggedIn: Boolean get() = !accessToken.isNullOrEmpty() && !refreshToken.isNullOrEmpty()
    val accountId: String? get() = ""
    fun save(access: String, refresh: String)
    /** 已有登录中的账号时不写、返回 false（如取消添加账号后才返回的扫码结果） */
    fun saveLogin(access: String, refresh: String): Boolean { save(access, refresh); return true }
    fun clear()
    /** 刷新接口明确 401 时只作废 [account] 的登录态 */
    fun expire(account: String?) = clear()
}

/** 值为 null 表示删除 */
interface KeyValue {
    fun get(key: String): String?
    fun put(vararg pairs: Pair<String, String?>)
}

data class Account(val id: String, val uid: String, val nickname: String, val avatarUrl: String, val loggedIn: Boolean)

/**
 * 每个账号一个槽位（a.<id>.字段），accounts 存顺序，active 存当前槽位；切换账号只改 active，不刷新 token。
 * 0.0.5 及以前的单组 token 首次打开时原样迁到 [MAIN]，不用重新扫码
 */
open class AccountStore(private val kv: KeyValue) : AuthTokens {
    private data class Slot(
        val access: String? = null,
        val refresh: String? = null,
        val savedAt: String? = null,
        val uid: String? = null,
        val nick: String? = null,
        val avatar: String? = null,
    )

    private data class Snapshot(
        val ids: List<String>,
        val activeId: String?,
        val deviceId: String?,
        val slots: Map<String, Slot>,
    )

    private val lock = Any()
    @Volatile
    private var snapshot: Snapshot

    init {
        migrate()
        snapshot = loadSnapshot()
    }

    private fun migrate() {
        if (kv.get("accounts") != null) return
        val a = kv.get("access"); val r = kv.get("refresh")
        if (!a.isNullOrEmpty() && !r.isNullOrEmpty()) {
            kv.put(
                k(MAIN, "access") to a, k(MAIN, "refresh") to r, k(MAIN, "saved_at") to kv.get("saved_at"), k(MAIN, "uid") to kv.get("uid"),
                "accounts" to MAIN, "active" to MAIN,
                "access" to null, "refresh" to null, "saved_at" to null, "uid" to null,
            )
        } else {
            kv.put("accounts" to "", "access" to null, "refresh" to null, "saved_at" to null, "uid" to null)
        }
    }

    private fun loadSnapshot(): Snapshot {
        val ids = kv.get("accounts").orEmpty().split(',').filter { it.isNotEmpty() }
        val activeId = kv.get("active")?.takeIf { it in ids }
        val deviceId = kv.get("device_id")
        val slots = LinkedHashMap<String, Slot>(ids.size)
        for (id in ids) {
            slots[id] = Slot(
                access = kv.get(k(id, "access")),
                refresh = kv.get(k(id, "refresh")),
                savedAt = kv.get(k(id, "saved_at")),
                uid = kv.get(k(id, "uid")),
                nick = kv.get(k(id, "nick")),
                avatar = kv.get(k(id, "avatar")),
            )
        }
        return Snapshot(ids = ids, activeId = activeId, deviceId = deviceId, slots = slots)
    }

    private fun k(id: String, field: String) = "a.$id.$field"
    private fun activeSlot(): Slot? = snapshot.let { s -> s.activeId?.let { s.slots[it] } }

    private fun setField(f: String, v: String?) {
        synchronized(lock) {
            val cur = snapshot
            val id = cur.activeId ?: return
            kv.put(k(id, f) to v)
            val oldSlot = cur.slots[id] ?: Slot()
            val newSlot = when (f) {
                "access" -> oldSlot.copy(access = v)
                "refresh" -> oldSlot.copy(refresh = v)
                "uid" -> oldSlot.copy(uid = v)
                else -> oldSlot
            }
            snapshot = cur.copy(slots = cur.slots + (id to newSlot))
        }
    }

    val ids: List<String> get() = snapshot.ids
    val activeId: String? get() = snapshot.activeId
    override val accountId: String? get() = snapshot.activeId

    override var accessToken: String? get() = activeSlot()?.access; set(v) = setField("access", v)
    override var refreshToken: String? get() = activeSlot()?.refresh; set(v) = setField("refresh", v)
    override var uid: String? get() = activeSlot()?.uid; set(v) = setField("uid", v)
    override val savedAt: Long get() = activeSlot()?.savedAt?.toLongOrNull() ?: 0L
    override val isLoggedIn: Boolean get() = activeSlot().let { it != null && !it.access.isNullOrEmpty() && !it.refresh.isNullOrEmpty() }

    override val deviceId: String
        get() {
            snapshot.deviceId?.let { return it }
            return synchronized(lock) {
                val cur = snapshot
                cur.deviceId ?: UUID.randomUUID().toString().uppercase().also { id ->
                    kv.put("device_id" to id)
                    snapshot = cur.copy(deviceId = id)
                }
            }
        }

    override fun save(access: String, refresh: String) {
        synchronized(lock) {
            val cur = snapshot
            val now = System.currentTimeMillis().toString()
            val existingId = cur.activeId
            val id = existingId ?: newId(cur.ids)
            val nextIds = if (existingId == null) cur.ids + id else cur.ids
            if (existingId == null) {
                kv.put(
                    "accounts" to nextIds.joinToString(","),
                    "active" to id,
                    k(id, "access") to access,
                    k(id, "refresh") to refresh,
                    k(id, "saved_at") to now,
                )
            } else {
                kv.put(
                    k(id, "access") to access,
                    k(id, "refresh") to refresh,
                    k(id, "saved_at") to now,
                )
            }
            val oldSlot = cur.slots[id] ?: Slot()
            val newSlot = oldSlot.copy(access = access, refresh = refresh, savedAt = now)
            snapshot = cur.copy(
                ids = nextIds,
                activeId = id,
                slots = cur.slots + (id to newSlot),
            )
        }
    }

    override fun saveLogin(access: String, refresh: String): Boolean {
        synchronized(lock) {
            if (isLoggedIn) return false
            save(access, refresh)
            return true
        }
    }

    override fun clear() {
        synchronized(lock) {
            snapshot.activeId?.let { remove(it) }
        }
    }

    override fun expire(account: String?) {
        synchronized(lock) {
            val cur = snapshot
            if (account == null || account !in cur.ids) return
            kv.put(k(account, "access") to null, k(account, "refresh") to null)
            val oldSlot = cur.slots[account] ?: Slot()
            val newSlot = oldSlot.copy(access = null, refresh = null)
            snapshot = cur.copy(slots = cur.slots + (account to newSlot))
        }
    }

    fun remove(id: String) {
        synchronized(lock) {
            val cur = snapshot
            val nextIds = cur.ids - id
            val nextActive = cur.activeId.takeIf { it != id }
            val fields = FIELDS.map { k(id, it) to null }.toTypedArray()
            kv.put(*fields, "accounts" to nextIds.joinToString(","), "active" to nextActive)
            snapshot = cur.copy(
                ids = nextIds,
                activeId = nextActive,
                slots = cur.slots - id,
            )
        }
    }

    /** null：添加账号的登录页，暂时没有当前账号 */
    fun activate(id: String?) {
        synchronized(lock) {
            val cur = snapshot
            val nextActive = id?.takeIf { it in cur.ids }
            kv.put("active" to nextActive)
            snapshot = cur.copy(activeId = nextActive)
        }
    }

    fun accounts(): List<Account> {
        val s = snapshot
        return s.ids.map { id ->
            val slot = s.slots[id]
            Account(
                id,
                slot?.uid.orEmpty(),
                slot?.nick.orEmpty(),
                slot?.avatar.orEmpty(),
                !slot?.access.isNullOrEmpty() && !slot?.refresh.isNullOrEmpty(),
            )
        }
    }

    fun setProfile(id: String, user: User) {
        synchronized(lock) {
            val cur = snapshot
            if (id !in cur.ids) return
            val uidVal = user.uid.ifEmpty { null }
            kv.put(k(id, "uid") to uidVal, k(id, "nick") to user.nickname, k(id, "avatar") to user.avatarUrl)
            val oldSlot = cur.slots[id] ?: Slot()
            val newSlot = oldSlot.copy(uid = uidVal, nick = user.nickname, avatar = user.avatarUrl)
            snapshot = cur.copy(slots = cur.slots + (id to newSlot))
        }
    }

    /** 同一个人已有槽位时把新 token 并回旧槽位（保留它的播放列表、续播点）并删掉 [id]；返回最终槽位 */
    fun mergeDuplicate(id: String): String {
        synchronized(lock) {
            val cur = snapshot
            val srcSlot = cur.slots[id] ?: return id
            val uid = srcSlot.uid.orEmpty()
            if (uid.isEmpty()) return id
            val old = cur.ids.firstOrNull { it != id && cur.slots[it]?.uid == uid } ?: return id
            val oldSlot = cur.slots[old] ?: Slot()
            val mergedSlot = oldSlot.copy(
                access = srcSlot.access,
                refresh = srcSlot.refresh,
                savedAt = srcSlot.savedAt,
                nick = srcSlot.nick,
                avatar = srcSlot.avatar,
            )
            val moved = arrayOf(
                k(old, "access") to srcSlot.access,
                k(old, "refresh") to srcSlot.refresh,
                k(old, "saved_at") to srcSlot.savedAt,
                k(old, "nick") to srcSlot.nick,
                k(old, "avatar") to srcSlot.avatar,
            )
            val removedFields = FIELDS.map { k(id, it) to null }.toTypedArray()
            val nextIds = cur.ids - id
            kv.put(*moved, *removedFields, "accounts" to nextIds.joinToString(","), "active" to old)
            snapshot = cur.copy(
                ids = nextIds,
                activeId = old,
                slots = (cur.slots - id) + (old to mergedSlot),
            )
            return old
        }
    }

    private fun newId(currentIds: List<String>): String =
        if (MAIN !in currentIds) MAIN else "a" + UUID.randomUUID().toString().replace("-", "").take(8)

    companion object {
        /** 0.0.5 及以前唯一账号迁移后的槽位，本地数据沿用原键名 */
        const val MAIN = "main"
        private val FIELDS = listOf("access", "refresh", "saved_at", "uid", "nick", "avatar")
    }
}

class TokenStore(context: Context) : AccountStore(PrefsKeyValue(securePrefs(context)))

private fun securePrefs(context: Context): SharedPreferences = try {
    val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
    EncryptedSharedPreferences.create(
        context, "auth_secure", key,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )
} catch (e: Exception) {
    // Keystore 异常时退回普通存储，保证能用
    context.getSharedPreferences("auth_fallback", Context.MODE_PRIVATE)
}

private class PrefsKeyValue(private val prefs: SharedPreferences) : KeyValue {
    // 0.0.5 及以前 saved_at 存的是 Long
    override fun get(key: String): String? = try { prefs.getString(key, null) } catch (e: ClassCastException) { prefs.getLong(key, 0L).toString() }
    override fun put(vararg pairs: Pair<String, String?>) {
        val e = prefs.edit()
        pairs.forEach { (k, v) -> if (v == null) e.remove(k) else e.putString(k, v) }
        e.apply()
    }
}
