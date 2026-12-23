package com.ryan.xyzcar.data

import android.content.Context
import android.content.SharedPreferences
import com.google.crypto.tink.Aead
import com.google.crypto.tink.DeterministicAead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.daead.DeterministicAeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import com.google.crypto.tink.subtle.Base64
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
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

class TokenStore internal constructor(kv: KeyValue) : AccountStore(kv) {
    constructor(context: Context) : this(createTokenKeyValue(context))
}

internal const val AUTH_V2_PREFS_NAME = "auth_v2"
internal const val AUTH_V2_KEYSET_ALIAS = "__xyzcar_tink_keyset__"
internal const val AUTH_V2_MASTER_KEY_URI = "android-keystore://xyzcar_auth_v2_master_key"

internal const val LEGACY_PREFS_NAME = "auth_secure"
internal const val LEGACY_MASTER_KEY_URI = "android-keystore://_androidx_security_master_key_"
internal const val LEGACY_KEY_KEYSET_ALIAS = "__androidx_security_crypto_encrypted_prefs_key_keyset__"
internal const val LEGACY_VALUE_KEYSET_ALIAS = "__androidx_security_crypto_encrypted_prefs_value_keyset__"
private const val LEGACY_NULL_VALUE = "__NULL__"

internal const val AUTH_FALLBACK_PREFS_NAME = "auth_fallback"

private const val LEGACY_TYPE_STRING = 0
private const val LEGACY_TYPE_INT = 2
private const val LEGACY_TYPE_LONG = 3
private const val LEGACY_TYPE_FLOAT = 4
private const val LEGACY_TYPE_BOOLEAN = 5

internal data class LegacyCrypto(
    val keyDaead: DeterministicAead,
    val valueAead: Aead,
)

private fun createTokenKeyValue(context: Context): KeyValue {
    val appContext = context.applicationContext ?: context
    return createTokenKeyValue(
        v2PrefsProvider = { appContext.getSharedPreferences(AUTH_V2_PREFS_NAME, Context.MODE_PRIVATE) },
        legacyPrefsProvider = { appContext.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE) },
        fallbackPrefsProvider = { appContext.getSharedPreferences(AUTH_FALLBACK_PREFS_NAME, Context.MODE_PRIVATE) },
        v2AeadProvider = {
            AeadConfig.register()
            val handle = AndroidKeysetManager.Builder()
                .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
                .withSharedPref(appContext, AUTH_V2_KEYSET_ALIAS, AUTH_V2_PREFS_NAME)
                .withMasterKeyUri(AUTH_V2_MASTER_KEY_URI)
                .build()
                .keysetHandle
            handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        },
        legacyCryptoProvider = {
            AeadConfig.register()
            DeterministicAeadConfig.register()
            val keyHandle = AndroidKeysetManager.Builder()
                .withSharedPref(appContext, LEGACY_KEY_KEYSET_ALIAS, LEGACY_PREFS_NAME)
                .withMasterKeyUri(LEGACY_MASTER_KEY_URI)
                .build()
                .keysetHandle
            val valueHandle = AndroidKeysetManager.Builder()
                .withSharedPref(appContext, LEGACY_VALUE_KEYSET_ALIAS, LEGACY_PREFS_NAME)
                .withMasterKeyUri(LEGACY_MASTER_KEY_URI)
                .build()
                .keysetHandle
            LegacyCrypto(
                keyDaead = keyHandle.getPrimitive(RegistryConfiguration.get(), DeterministicAead::class.java),
                valueAead = valueHandle.getPrimitive(RegistryConfiguration.get(), Aead::class.java),
            )
        },
    )
}

internal fun createTokenKeyValue(
    v2PrefsProvider: () -> SharedPreferences,
    legacyPrefsProvider: () -> SharedPreferences,
    fallbackPrefsProvider: () -> SharedPreferences,
    v2AeadProvider: () -> Aead,
    legacyCryptoProvider: () -> LegacyCrypto,
): KeyValue = try {
    val v2Kv = TinkKeyValue(v2PrefsProvider(), v2AeadProvider())
    try {
        migrateLegacyAuthSecure(legacyPrefsProvider(), v2Kv, legacyCryptoProvider)
    } catch (_: Exception) {
        // 旧 auth_secure 解密失败不影响新的 auth_v2 正常使用
    }
    v2Kv
} catch (_: Exception) {
    // Keystore 或 Tink 初始化异常时退回普通存储，保证能用
    PrefsKeyValue(fallbackPrefsProvider())
}

/**
 * 一次性幂等迁移：用 Tink 直接解密旧 EncryptedSharedPreferences（auth_secure），
 * 写入 auth_v2 并回读校验通过后再清空 auth_secure。
 */
internal fun migrateLegacyAuthSecure(
    legacyPrefs: SharedPreferences,
    target: TinkKeyValue,
    legacyCryptoProvider: () -> LegacyCrypto,
): Boolean {
    val legacyAll = legacyPrefs.all
    if (legacyAll.isEmpty()) return false

    val dataEntries = legacyAll.filterKeys { it != LEGACY_KEY_KEYSET_ALIAS && it != LEGACY_VALUE_KEYSET_ALIAS }
    if (dataEntries.isEmpty()) {
        legacyPrefs.edit().clear().apply()
        return false
    }
    if (!legacyAll.containsKey(LEGACY_KEY_KEYSET_ALIAS) || !legacyAll.containsKey(LEGACY_VALUE_KEYSET_ALIAS)) {
        return false
    }

    val crypto = legacyCryptoProvider()
    val fileNameAad = LEGACY_PREFS_NAME.toByteArray(StandardCharsets.UTF_8)
    val decrypted = LinkedHashMap<String, String>(dataEntries.size)
    for ((encKey, rawVal) in dataEntries) {
        val encVal = rawVal as? String ?: continue
        val plainKeyBytes = crypto.keyDaead.decryptDeterministically(Base64.decode(encKey, 0), fileNameAad)
        val plainKey = String(plainKeyBytes, StandardCharsets.UTF_8)
        if (plainKey == LEGACY_NULL_VALUE || plainKey == AUTH_V2_KEYSET_ALIAS) continue

        val plainValBytes = crypto.valueAead.decrypt(
            Base64.decode(encVal, 0),
            encKey.toByteArray(StandardCharsets.UTF_8),
        )
        val plainVal = decodeLegacyEncryptedPrefValue(plainValBytes) ?: continue
        decrypted[plainKey] = plainVal
    }

    if (decrypted.isEmpty()) {
        legacyPrefs.edit().clear().commit()
        return false
    }

    val toWrite = decrypted.filterKeys { target.get(it) == null }
    if (toWrite.isNotEmpty()) {
        if (!target.putAllCommit(toWrite)) return false
        if (toWrite.any { (k, v) -> target.get(k) != v }) return false
    }
    if (decrypted.keys.any { target.get(it) == null }) return false

    legacyPrefs.edit().clear().commit()
    return true
}

private fun decodeLegacyEncryptedPrefValue(bytes: ByteArray): String? {
    val buf = ByteBuffer.wrap(bytes)
    if (buf.remaining() < 4) return null
    return when (buf.int) {
        LEGACY_TYPE_STRING -> {
            if (buf.remaining() < 4) return null
            val len = buf.int
            if (len < 0 || len > buf.remaining()) return null
            val strBytes = ByteArray(len)
            buf.get(strBytes)
            val str = String(strBytes, StandardCharsets.UTF_8)
            if (str == LEGACY_NULL_VALUE) null else str
        }
        LEGACY_TYPE_INT -> if (buf.remaining() >= 4) buf.int.toString() else null
        LEGACY_TYPE_LONG -> if (buf.remaining() >= 8) buf.long.toString() else null
        LEGACY_TYPE_FLOAT -> if (buf.remaining() >= 4) buf.float.toString() else null
        LEGACY_TYPE_BOOLEAN -> if (buf.remaining() >= 1) (buf.get() != 0.toByte()).toString() else null
        else -> null
    }
}

internal class TinkKeyValue(
    private val prefs: SharedPreferences,
    private val aead: Aead,
) : KeyValue {
    override fun get(key: String): String? {
        if (key == AUTH_V2_KEYSET_ALIAS) return null
        val encoded = try {
            prefs.getString(key, null)
        } catch (_: ClassCastException) {
            return null
        } ?: return null
        return try {
            val plain = aead.decrypt(Base64.decode(encoded, 0), key.toByteArray(StandardCharsets.UTF_8))
            String(plain, StandardCharsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    override fun put(vararg pairs: Pair<String, String?>) {
        val e = prefs.edit()
        pairs.forEach { (k, v) ->
            if (k == AUTH_V2_KEYSET_ALIAS) return@forEach
            if (v == null) e.remove(k) else e.putString(k, encrypt(k, v))
        }
        e.apply()
    }

    internal fun putAllCommit(entries: Map<String, String>): Boolean {
        val e = prefs.edit()
        entries.forEach { (k, v) ->
            if (k != AUTH_V2_KEYSET_ALIAS) e.putString(k, encrypt(k, v))
        }
        return e.commit()
    }

    private fun encrypt(key: String, value: String): String {
        val cipher = aead.encrypt(
            value.toByteArray(StandardCharsets.UTF_8),
            key.toByteArray(StandardCharsets.UTF_8),
        )
        return Base64.encode(cipher)
    }
}

internal class PrefsKeyValue(private val prefs: SharedPreferences) : KeyValue {
    // 0.0.5 及以前 saved_at 存的是 Long
    override fun get(key: String): String? = try { prefs.getString(key, null) } catch (_: ClassCastException) { prefs.getLong(key, 0L).toString() }
    override fun put(vararg pairs: Pair<String, String?>) {
        val e = prefs.edit()
        pairs.forEach { (k, v) -> if (v == null) e.remove(k) else e.putString(k, v) }
        e.apply()
    }
}
