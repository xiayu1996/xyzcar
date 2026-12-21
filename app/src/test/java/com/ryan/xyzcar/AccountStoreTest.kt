package com.ryan.xyzcar

import com.ryan.xyzcar.data.AccountStore
import com.ryan.xyzcar.data.KeyValue
import com.ryan.xyzcar.data.User
import com.ryan.xyzcar.data.api.XyzApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AccountStoreTest {
    private class MemKv(init: Map<String, String> = emptyMap()) : KeyValue {
        val map = HashMap(init)
        val getCount = AtomicInteger(0)

        @Synchronized
        override fun get(key: String): String? {
            getCount.incrementAndGet()
            return map[key]
        }

        @Synchronized
        override fun put(vararg pairs: Pair<String, String?>) {
            pairs.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
        }
    }

    @Test fun legacySingleAccountMigratesWithoutRescan() {
        val kv = MemKv(mapOf("access" to "A1", "refresh" to "R1", "device_id" to "DEV", "saved_at" to "123"))
        val s = AccountStore(kv)
        assertEquals(AccountStore.MAIN, s.activeId)
        assertEquals("A1", s.accessToken)
        assertEquals("R1", s.refreshToken)
        assertEquals(123L, s.savedAt)
        assertEquals("设备 ID 不能变（refresh token 和它配对）", "DEV", s.deviceId)
        assertNull("旧键迁走后删除", kv.map["access"])
        // 再打开一次不会重复迁移
        assertEquals(listOf(AccountStore.MAIN), AccountStore(kv).ids)
    }

    @Test fun freshInstallFirstLoginCreatesMain() {
        val s = AccountStore(MemKv())
        assertFalse(s.isLoggedIn)
        s.save("A", "R")
        assertEquals(AccountStore.MAIN, s.activeId)
        assertTrue(s.isLoggedIn)
    }

    @Test fun addingAccountDoesNotTouchCurrentOne() {
        val s = AccountStore(MemKv(mapOf("access" to "A1", "refresh" to "R1")))
        s.setProfile(AccountStore.MAIN, User("u1", "一号"))
        s.activate(null) // 添加账号：暂时离开当前账号
        assertFalse(s.isLoggedIn)
        s.save("A2", "R2")
        val second = s.activeId!!
        assertTrue(second != AccountStore.MAIN)
        s.setProfile(second, User("u2", "二号"))
        assertEquals(second, s.mergeDuplicate(second))
        assertEquals(2, s.accounts().size)
        s.activate(AccountStore.MAIN)
        assertEquals("A1", s.accessToken)
        assertEquals("R1", s.refreshToken)
    }

    @Test fun lateQrLoginDoesNotOverwriteActiveAccount() {
        val s = AccountStore(MemKv(mapOf("access" to "A1", "refresh" to "R1")))
        assertFalse(s.saveLogin("X", "Y"))
        assertEquals("A1", s.accessToken)
        assertEquals("R1", s.refreshToken)
        assertEquals(1, s.ids.size)
    }

    @Test fun sameUserLoggingInAgainMergesIntoOriginalSlot() {
        val s = AccountStore(MemKv(mapOf("access" to "A1", "refresh" to "R1")))
        s.setProfile(AccountStore.MAIN, User("u1", "一号"))
        s.expire(AccountStore.MAIN)
        s.activate(null)
        s.save("A1b", "R1b")
        val fresh = s.activeId!!
        s.setProfile(fresh, User("u1", "一号"))
        assertEquals(AccountStore.MAIN, s.mergeDuplicate(fresh))
        assertEquals(listOf(AccountStore.MAIN), s.ids)
        assertEquals(AccountStore.MAIN, s.activeId)
        assertEquals("A1b", s.accessToken)
        assertTrue(s.accounts().single().loggedIn)
    }

    @Test fun expireOnlyAffectsOneAccount() {
        val s = AccountStore(MemKv(mapOf("access" to "A1", "refresh" to "R1")))
        s.activate(null); s.save("A2", "R2")
        val second = s.activeId!!
        s.expire(AccountStore.MAIN)
        assertTrue(s.isLoggedIn)
        assertEquals(listOf(false, true), s.accounts().map { it.loggedIn })
        s.remove(second)
        assertNull(s.activeId)
        assertEquals(listOf(AccountStore.MAIN), s.ids)
    }

    @Test fun refreshIntervalIsPerAccount() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/subscription/list" ->
                    if (request.getHeader("x-jike-access-token")?.endsWith("-new") == true) MockResponse().setBody("""{"data":[]}""")
                    else MockResponse().setResponseCode(401).setBody("{}")
                "/app_auth_tokens.refresh" -> {
                    val r = request.getHeader("x-jike-refresh-token").orEmpty()
                    MockResponse().setHeader("x-jike-access-token", r.removePrefix("R") + "-new").setHeader("x-jike-refresh-token", r + "b").setBody("{}")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val s = AccountStore(MemKv(mapOf("access" to "A1", "refresh" to "R1")))
            s.activate(null); s.save("A2", "R2")
            val second = s.activeId!!
            s.activate(AccountStore.MAIN)
            val base = server.url("").toString().trimEnd('/')
            val api = XyzApi(s, base = base, webBase = base)
            api.subscriptions(null)
            api.withAuthLock { s.activate(second) }
            api.subscriptions(null) // 不应该报「刚刷新过登录态」
            assertEquals("2-new", s.accessToken)
        } finally {
            server.shutdown()
        }
    }

    /** 原请求放弃，不拿新账号重试 */
    @Test fun switchDuringRefreshKeepsTokensWithTheirAccount() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/subscription/list" ->
                    if (request.getHeader("x-jike-access-token") == "A1-new") MockResponse().setBody("""{"data":[]}""")
                    else MockResponse().setResponseCode(401).setBody("{}")
                "/app_auth_tokens.refresh" -> {
                    Thread.sleep(300)
                    if (request.getHeader("x-jike-refresh-token") == "R1") MockResponse().setHeader("x-jike-access-token", "A1-new").setHeader("x-jike-refresh-token", "R1-new").setBody("{}")
                    else MockResponse().setResponseCode(401)
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val s = AccountStore(MemKv(mapOf("access" to "A1", "refresh" to "R1")))
            s.activate(null); s.save("A2", "R2")
            val second = s.activeId!!
            s.activate(AccountStore.MAIN)
            val base = server.url("").toString().trimEnd('/')
            val api = XyzApi(s, base = base, webBase = base)
            val call = async(kotlinx.coroutines.Dispatchers.IO) { runCatching { api.subscriptions(null) } }
            delay(150) // 刷新已经开始
            api.withAuthLock { s.activate(second) }
            val r = call.await()
            if (r.isSuccess) fail("切换账号后不应该拿新账号重试")
            assertTrue(r.exceptionOrNull() is IOException)
            s.activate(AccountStore.MAIN)
            assertEquals("A1-new", s.accessToken)
            assertEquals("R1-new", s.refreshToken)
            s.activate(second)
            assertEquals("A2", s.accessToken)
            assertEquals("R2", s.refreshToken)
        } finally {
            server.shutdown()
        }
    }

    @Test fun steadyStateReadsExecuteZeroKeyValueGetsAfterConstruction() {
        val kv = MemKv(
            mapOf(
                "accounts" to "${AccountStore.MAIN},a2",
                "active" to AccountStore.MAIN,
                "device_id" to "DEV-1",
                "a.${AccountStore.MAIN}.access" to "A1",
                "a.${AccountStore.MAIN}.refresh" to "R1",
                "a.${AccountStore.MAIN}.saved_at" to "456",
                "a.${AccountStore.MAIN}.uid" to "u1",
                "a.${AccountStore.MAIN}.nick" to "一号",
                "a.${AccountStore.MAIN}.avatar" to "https://example.com/1.png",
                "a.a2.access" to "A2",
                "a.a2.refresh" to "R2",
                "a.a2.uid" to "u2",
            ),
        )
        val store = AccountStore(kv)
        assertTrue("Initial construction should hydrate snapshot from KeyValue", kv.getCount.get() > 0)
        kv.getCount.set(0)

        repeat(50) {
            assertEquals(AccountStore.MAIN, store.activeId)
            assertEquals(AccountStore.MAIN, store.accountId)
            assertEquals(listOf(AccountStore.MAIN, "a2"), store.ids)
            assertEquals("A1", store.accessToken)
            assertEquals("R1", store.refreshToken)
            assertEquals("u1", store.uid)
            assertEquals(456L, store.savedAt)
            assertTrue(store.isLoggedIn)
            assertEquals("DEV-1", store.deviceId)
            val accounts = store.accounts()
            assertEquals(2, accounts.size)
            assertEquals("一号", accounts[0].nickname)
            assertEquals("https://example.com/1.png", accounts[0].avatarUrl)
            assertTrue(accounts[0].loggedIn)
        }
        assertEquals(0, kv.getCount.get())

        // Fresh install without device_id still executes 0 KeyValue.get() calls when reading deviceId
        val freshKv = MemKv()
        val fresh = AccountStore(freshKv)
        freshKv.getCount.set(0)
        val generated = fresh.deviceId
        assertTrue(generated.isNotEmpty())
        repeat(20) {
            assertEquals(generated, fresh.deviceId)
        }
        assertEquals(0, freshKv.getCount.get())
        assertEquals(generated, freshKv.map["device_id"])
    }

    @Test fun allWriteMethodsUpdateCacheAndBackingStoreAtomically() {
        val kv = MemKv()
        val store = AccountStore(kv)
        kv.getCount.set(0)

        fun assertMatchesDisk() {
            val getsBeforeReload = kv.getCount.get()
            val reloaded = AccountStore(kv)
            kv.getCount.set(getsBeforeReload)
            assertEquals(reloaded.ids, store.ids)
            assertEquals(reloaded.activeId, store.activeId)
            assertEquals(reloaded.accountId, store.accountId)
            assertEquals(reloaded.accessToken, store.accessToken)
            assertEquals(reloaded.refreshToken, store.refreshToken)
            assertEquals(reloaded.uid, store.uid)
            assertEquals(reloaded.savedAt, store.savedAt)
            assertEquals(reloaded.isLoggedIn, store.isLoggedIn)
            assertEquals(reloaded.accounts(), store.accounts())
        }

        // save creates MAIN
        store.save("A1", "R1")
        assertEquals(AccountStore.MAIN, store.activeId)
        assertTrue(store.savedAt > 0L)
        assertMatchesDisk()

        // property setters
        store.accessToken = "A1-mod"
        store.refreshToken = "R1-mod"
        store.uid = "u1-mod"
        assertEquals("A1-mod", store.accessToken)
        assertEquals("R1-mod", store.refreshToken)
        assertEquals("u1-mod", store.uid)
        assertMatchesDisk()

        // setProfile
        store.setProfile(AccountStore.MAIN, User("u1", "一号", "https://example.com/a1.png"))
        assertEquals("u1", store.uid)
        assertMatchesDisk()

        // saveLogin rejects while logged in
        assertFalse(store.saveLogin("NOPE", "NOPE"))
        assertMatchesDisk()

        // activate(null) + saveLogin creates second slot
        store.activate(null)
        assertNull(store.activeId)
        assertFalse(store.isLoggedIn)
        assertMatchesDisk()

        assertTrue(store.saveLogin("A2", "R2"))
        val second = store.activeId
        assertNotNull(second)
        store.setProfile(second!!, User("u2", "二号", "https://example.com/a2.png"))
        assertMatchesDisk()

        // expire only clears target account tokens
        store.expire(AccountStore.MAIN)
        assertTrue(store.isLoggedIn)
        assertMatchesDisk()

        // mergeDuplicate merges third slot back into MAIN
        store.activate(null)
        store.save("A1-new", "R1-new")
        val dup = store.activeId!!
        store.setProfile(dup, User("u1", "一号新", "https://example.com/a1b.png"))
        assertEquals(AccountStore.MAIN, store.mergeDuplicate(dup))
        assertEquals("A1-new", store.accessToken)
        assertMatchesDisk()

        // clear removes active account (MAIN)
        store.clear()
        assertNull(store.activeId)
        assertEquals(listOf(second), store.ids)
        assertMatchesDisk()

        // activate + remove remaining account
        store.activate(second)
        assertEquals(second, store.activeId)
        assertMatchesDisk()

        store.remove(second)
        assertNull(store.activeId)
        assertEquals(emptyList<String>(), store.ids)
        assertMatchesDisk()

        assertEquals("AccountStore itself must not call kv.get() after init", 0, kv.getCount.get())
    }

    @Test fun concurrentReadsAndWritesStayConsistent() {
        val kv = MemKv(mapOf("access" to "A1", "refresh" to "R1"))
        val store = AccountStore(kv)
        store.setProfile(AccountStore.MAIN, User("u1", "一号"))
        val pool = Executors.newFixedThreadPool(4)
        val start = CountDownLatch(1)
        val done = CountDownLatch(4)
        val errors = AtomicInteger(0)

        try {
            pool.execute {
                start.await()
                runCatching {
                    repeat(100) { i ->
                        store.save("A-$i", "R-$i")
                    }
                }.onFailure { errors.incrementAndGet() }
                done.countDown()
            }
            pool.execute {
                start.await()
                runCatching {
                    repeat(100) { i ->
                        store.setProfile(AccountStore.MAIN, User("u1", "nick-$i", "https://a/$i"))
                    }
                }.onFailure { errors.incrementAndGet() }
                done.countDown()
            }
            pool.execute {
                start.await()
                runCatching {
                    repeat(200) {
                        store.activeId
                        store.accessToken
                        store.refreshToken
                        store.isLoggedIn
                        store.deviceId
                        store.accounts()
                    }
                }.onFailure { errors.incrementAndGet() }
                done.countDown()
            }
            pool.execute {
                start.await()
                runCatching {
                    repeat(200) {
                        store.ids
                        store.uid
                        store.savedAt
                    }
                }.onFailure { errors.incrementAndGet() }
                done.countDown()
            }
            start.countDown()
            assertTrue(done.await(10, TimeUnit.SECONDS))
            assertEquals(0, errors.get())

            val reloaded = AccountStore(kv)
            assertEquals(reloaded.ids, store.ids)
            assertEquals(reloaded.activeId, store.activeId)
            assertEquals(reloaded.accessToken, store.accessToken)
            assertEquals(reloaded.refreshToken, store.refreshToken)
            assertEquals(reloaded.accounts(), store.accounts())
            assertEquals(reloaded.deviceId, store.deviceId)
        } finally {
            pool.shutdownNow()
        }
    }
}
