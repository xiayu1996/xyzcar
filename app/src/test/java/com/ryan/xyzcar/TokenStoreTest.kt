package com.ryan.xyzcar

import android.content.SharedPreferences
import com.google.crypto.tink.Aead
import com.google.crypto.tink.DeterministicAead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.daead.DeterministicAeadConfig
import com.google.crypto.tink.subtle.Base64
import com.ryan.xyzcar.data.AccountStore
import com.ryan.xyzcar.data.LEGACY_KEY_KEYSET_ALIAS
import com.ryan.xyzcar.data.LEGACY_PREFS_NAME
import com.ryan.xyzcar.data.LEGACY_VALUE_KEYSET_ALIAS
import com.ryan.xyzcar.data.LegacyCrypto
import com.ryan.xyzcar.data.PrefsKeyValue
import com.ryan.xyzcar.data.TinkKeyValue
import com.ryan.xyzcar.data.TokenStore
import com.ryan.xyzcar.data.createTokenKeyValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException

class TokenStoreTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun registerTink() {
            AeadConfig.register()
            DeterministicAeadConfig.register()
        }

        private fun newAead(): Aead =
            KeysetHandle.generateNew(KeyTemplates.get("AES256_GCM"))
                .getPrimitive(RegistryConfiguration.get(), Aead::class.java)

        private fun newLegacyCrypto(): LegacyCrypto {
            val keyDaead = KeysetHandle.generateNew(KeyTemplates.get("AES256_SIV"))
                .getPrimitive(RegistryConfiguration.get(), DeterministicAead::class.java)
            val valueAead = newAead()
            return LegacyCrypto(keyDaead = keyDaead, valueAead = valueAead)
        }
    }

    private class FakeSharedPreferences(
        initial: Map<String, Any?> = emptyMap(),
        var commitResult: Boolean = true,
    ) : SharedPreferences {
        val data = LinkedHashMap<String, Any?>(initial)

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String, defValue: String?): String? = when (val v = data[key]) {
            null -> defValue
            is String -> v
            else -> throw ClassCastException("Expected String for key $key")
        }
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? {
            @Suppress("UNCHECKED_CAST")
            return (data[key] as? Set<String>)?.toMutableSet() ?: defValues
        }
        override fun getInt(key: String, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String, defValue: Long): Long = when (val v = data[key]) {
            null -> defValue
            is Long -> v
            else -> throw ClassCastException("Expected Long for key $key")
        }
        override fun getFloat(key: String, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
        override fun contains(key: String): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private var clearAll = false

            override fun putString(key: String, value: String?): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = apply { pending[key] = values?.toSet() }
            override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply { pending[key] = value }
            override fun remove(key: String): SharedPreferences.Editor = apply { pending[key] = null }
            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }

            override fun commit(): Boolean {
                if (!commitResult) return false
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) data.clear()
                pending.forEach { (k, v) -> if (v == null) data.remove(k) else data[k] = v }
            }
        }
    }

    /** Writes entries in the exact wire format used by AndroidX EncryptedSharedPreferences. */
    private fun writeLegacyAuthSecure(
        prefs: FakeSharedPreferences,
        crypto: LegacyCrypto,
        strings: Map<String, String> = emptyMap(),
        longs: Map<String, Long> = emptyMap(),
    ) {
        val fileAad = LEGACY_PREFS_NAME.toByteArray(StandardCharsets.UTF_8)
        prefs.data[LEGACY_KEY_KEYSET_ALIAS] = "legacy-keyset-placeholder"
        prefs.data[LEGACY_VALUE_KEYSET_ALIAS] = "legacy-value-keyset-placeholder"

        fun encryptKey(key: String): String {
            val cipher = crypto.keyDaead.encryptDeterministically(key.toByteArray(StandardCharsets.UTF_8), fileAad)
            return Base64.encode(cipher)
        }

        strings.forEach { (k, v) ->
            val encKey = encryptKey(k)
            val strBytes = v.toByteArray(StandardCharsets.UTF_8)
            val buf = ByteBuffer.allocate(8 + strBytes.size)
            buf.putInt(0) // EncryptedType.STRING
            buf.putInt(strBytes.size)
            buf.put(strBytes)
            val encVal = Base64.encode(crypto.valueAead.encrypt(buf.array(), encKey.toByteArray(StandardCharsets.UTF_8)))
            prefs.data[encKey] = encVal
        }

        longs.forEach { (k, v) ->
            val encKey = encryptKey(k)
            val buf = ByteBuffer.allocate(12)
            buf.putInt(3) // EncryptedType.LONG
            buf.putLong(v)
            val encVal = Base64.encode(crypto.valueAead.encrypt(buf.array(), encKey.toByteArray(StandardCharsets.UTF_8)))
            prefs.data[encKey] = encVal
        }
    }

    @Test
    fun tinkKeyValueEncryptsAndDecryptsRoundTrip() {
        val prefs = FakeSharedPreferences()
        val kv = TinkKeyValue(prefs, newAead())

        kv.put("a.main.access" to "secret-access-token", "a.main.refresh" to "secret-refresh-token")

        assertEquals("secret-access-token", kv.get("a.main.access"))
        assertEquals("secret-refresh-token", kv.get("a.main.refresh"))

        // Stored raw values must be encrypted and never contain plaintext
        val rawAccess = prefs.data["a.main.access"] as String
        assertNotEquals("secret-access-token", rawAccess)
        assertFalse(rawAccess.contains("secret-access-token"))

        // Ciphertext bound to key AAD cannot be decrypted under a different key
        prefs.data["a.main.tampered"] = rawAccess
        assertNull(kv.get("a.main.tampered"))
    }

    @Test
    fun tinkKeyValueRemovesKeysOnNullAndHandlesCorruptedCiphertext() {
        val prefs = FakeSharedPreferences()
        val kv = TinkKeyValue(prefs, newAead())

        kv.put("device_id" to "DEV-123", "active" to "main")
        assertEquals("DEV-123", kv.get("device_id"))

        kv.put("active" to null)
        assertNull(kv.get("active"))
        assertFalse(prefs.contains("active"))

        // Corrupted ciphertext returns null instead of crashing
        prefs.data["device_id"] = "not-valid-ciphertext!!!"
        assertNull(kv.get("device_id"))
    }

    @Test
    fun migratesMultiAccountAuthSecureOnceAndPreservesDeviceId() {
        val v2Prefs = FakeSharedPreferences()
        val legacyPrefs = FakeSharedPreferences()
        val fallbackPrefs = FakeSharedPreferences()
        val v2Aead = newAead()
        val legacyCrypto = newLegacyCrypto()

        writeLegacyAuthSecure(
            prefs = legacyPrefs,
            crypto = legacyCrypto,
            strings = mapOf(
                "accounts" to "main,a12345678",
                "active" to "a12345678",
                "device_id" to "KEEP-THIS-DEVICE-ID",
                "a.main.access" to "A1",
                "a.main.refresh" to "R1",
                "a.main.uid" to "u1",
                "a.main.nick" to "一号",
                "a.main.saved_at" to "1700000001000",
                "a.a12345678.access" to "A2",
                "a.a12345678.refresh" to "R2",
                "a.a12345678.uid" to "u2",
                "a.a12345678.nick" to "二号",
                "a.a12345678.saved_at" to "1700000002000",
            ),
        )

        var legacyCryptoCalls = 0
        val kv1 = createTokenKeyValue(
            v2PrefsProvider = { v2Prefs },
            legacyPrefsProvider = { legacyPrefs },
            fallbackPrefsProvider = { fallbackPrefs },
            v2AeadProvider = { v2Aead },
            legacyCryptoProvider = { legacyCryptoCalls++; legacyCrypto },
        )
        val store1 = TokenStore(kv1)

        assertEquals(1, legacyCryptoCalls)
        assertTrue("auth_secure must be cleared after verified migration", legacyPrefs.data.isEmpty())
        assertTrue("auth_fallback must stay unused", fallbackPrefs.data.isEmpty())
        assertEquals(listOf("main", "a12345678"), store1.ids)
        assertEquals("a12345678", store1.activeId)
        assertEquals("A2", store1.accessToken)
        assertEquals("R2", store1.refreshToken)
        assertEquals("u2", store1.uid)
        assertEquals(1700000002000L, store1.savedAt)
        assertEquals("KEEP-THIS-DEVICE-ID", store1.deviceId)

        store1.activate(AccountStore.MAIN)
        assertEquals("A1", store1.accessToken)
        assertEquals("R1", store1.refreshToken)
        assertEquals("u1", store1.uid)
        assertEquals(1700000001000L, store1.savedAt)

        // Values in auth_v2 must be encrypted
        val rawStored = v2Prefs.data["a.main.access"] as String
        assertNotNull(rawStored)
        assertNotEquals("A1", rawStored)

        // Second launch must not repeat migration or touch legacy crypto
        val kv2 = createTokenKeyValue(
            v2PrefsProvider = { v2Prefs },
            legacyPrefsProvider = { legacyPrefs },
            fallbackPrefsProvider = { fallbackPrefs },
            v2AeadProvider = { v2Aead },
            legacyCryptoProvider = { legacyCryptoCalls++; legacyCrypto },
        )
        val store2 = TokenStore(kv2)
        assertEquals("Legacy crypto should not be invoked on subsequent launches", 1, legacyCryptoCalls)
        assertEquals("KEEP-THIS-DEVICE-ID", store2.deviceId)
        assertEquals(AccountStore.MAIN, store2.activeId)
        assertEquals("A1", store2.accessToken)
    }

    @Test
    fun migratesPre005LegacyAuthSecureWithLongSavedAtBeforeAccountStoreMigrate() {
        val v2Prefs = FakeSharedPreferences()
        val legacyPrefs = FakeSharedPreferences()
        val fallbackPrefs = FakeSharedPreferences()
        val v2Aead = newAead()
        val legacyCrypto = newLegacyCrypto()

        writeLegacyAuthSecure(
            prefs = legacyPrefs,
            crypto = legacyCrypto,
            strings = mapOf(
                "access" to "OLD-A",
                "refresh" to "OLD-R",
                "uid" to "old-uid",
                "device_id" to "OLD-DEV-ID",
            ),
            longs = mapOf("saved_at" to 1699999999000L),
        )

        val kv = createTokenKeyValue(
            v2PrefsProvider = { v2Prefs },
            legacyPrefsProvider = { legacyPrefs },
            fallbackPrefsProvider = { fallbackPrefs },
            v2AeadProvider = { v2Aead },
            legacyCryptoProvider = { legacyCrypto },
        )
        // AccountStore.migrate() runs right after createTokenKeyValue and moves single-slot keys to MAIN
        val store = TokenStore(kv)

        assertTrue(legacyPrefs.data.isEmpty())
        assertEquals(AccountStore.MAIN, store.activeId)
        assertEquals("OLD-A", store.accessToken)
        assertEquals("OLD-R", store.refreshToken)
        assertEquals("old-uid", store.uid)
        assertEquals(1699999999000L, store.savedAt)
        assertEquals("OLD-DEV-ID", store.deviceId)
    }

    @Test
    fun doesNotClearAuthSecureWhenV2CommitFails() {
        val v2Prefs = FakeSharedPreferences(commitResult = false)
        val legacyPrefs = FakeSharedPreferences()
        val fallbackPrefs = FakeSharedPreferences()
        val legacyCrypto = newLegacyCrypto()

        writeLegacyAuthSecure(
            prefs = legacyPrefs,
            crypto = legacyCrypto,
            strings = mapOf("accounts" to "main", "active" to "main", "a.main.access" to "A1", "a.main.refresh" to "R1"),
        )

        createTokenKeyValue(
            v2PrefsProvider = { v2Prefs },
            legacyPrefsProvider = { legacyPrefs },
            fallbackPrefsProvider = { fallbackPrefs },
            v2AeadProvider = { newAead() },
            legacyCryptoProvider = { legacyCrypto },
        )

        assertFalse("auth_secure must NOT be cleared if auth_v2 commit fails", legacyPrefs.data.isEmpty())
    }

    @Test
    fun fallsBackToAuthFallbackWhenKeystoreOrTinkInitFails() {
        val v2Prefs = FakeSharedPreferences()
        val legacyPrefs = FakeSharedPreferences()
        val fallbackPrefs = FakeSharedPreferences(
            mapOf(
                "accounts" to "main",
                "active" to "main",
                "device_id" to "FALLBACK-DEV",
                "a.main.access" to "FB-A",
                "a.main.refresh" to "FB-R",
                "a.main.saved_at" to 1700000009999L, // legacy Long saved_at guard
            ),
        )

        val kv = createTokenKeyValue(
            v2PrefsProvider = { v2Prefs },
            legacyPrefsProvider = { legacyPrefs },
            fallbackPrefsProvider = { fallbackPrefs },
            v2AeadProvider = { throw GeneralSecurityException("Broken Android Keystore") },
            legacyCryptoProvider = { throw AssertionError("Should not run legacy migration when v2 init fails") },
        )

        assertTrue(kv is PrefsKeyValue)
        val store = TokenStore(kv)
        assertEquals("FB-A", store.accessToken)
        assertEquals("FB-R", store.refreshToken)
        assertEquals("FALLBACK-DEV", store.deviceId)
        assertEquals(1700000009999L, store.savedAt)

        // Writes go to auth_fallback
        store.save("FB-A2", "FB-R2")
        assertEquals("FB-A2", fallbackPrefs.data["a.main.access"])
        assertEquals("FB-R2", fallbackPrefs.data["a.main.refresh"])
    }
}
