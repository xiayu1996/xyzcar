package com.ryan.xyzcar.data

import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import kotlin.concurrent.thread

/** 临时只读 HTTP 服务：网址带随机口令，[MINUTES] 分钟后自动关闭，不经过任何第三方服务器 */
object LanShare {
    const val MINUTES = 10
    private const val PORT = 8765

    data class Session(val urls: List<String>, val until: Long)

    @Volatile private var server: ServerSocket? = null

    @Synchronized
    fun start(text: String): Session? {
        stop()
        val nets = lanInterfaces()
        val ips = nets.map { it.second }.distinct()
        if (ips.isEmpty()) return null.also { DebugLog.kv("export", "lan_start", "result" to "no_lan") }
        val token = token()
        val body = text.toByteArray()
        val ss = runCatching { ServerSocket(PORT) }.getOrElse { ServerSocket(0) }.apply { soTimeout = 1000 }
        val until = System.currentTimeMillis() + MINUTES * 60_000L
        server = ss
        thread(isDaemon = true, name = "lan-share") {
            ss.use {
                while (!ss.isClosed && System.currentTimeMillis() < until) {
                    val sock = try { ss.accept() } catch (_: SocketTimeoutException) { continue } catch (_: IOException) { break }
                    runCatching {
                        sock.use { s ->
                            s.soTimeout = 3000
                            val line = s.getInputStream().bufferedReader().readLine().orEmpty()
                            val path = line.split(' ').getOrNull(1).orEmpty()
                            val ok = line.startsWith("GET ") && (path == "/$token" || path == "/$token.txt")
                            val payload = if (ok) body else "not found\n".toByteArray()
                            val head = (if (ok) "HTTP/1.1 200 OK\r\n" else "HTTP/1.1 404 Not Found\r\n") +
                                "Content-Type: text/plain; charset=utf-8\r\nContent-Length: ${payload.size}\r\n" +
                                "Cache-Control: no-store\r\nConnection: close\r\n\r\n"
                            s.getOutputStream().apply { write(head.toByteArray()); write(payload); flush() }
                            DebugLog.kv("export", "lan_get", "ok" to ok)
                        }
                    }
                }
            }
            DebugLog.kv("export", "lan_stop")
        }
        val urls = ips.map { "http://$it:${ss.localPort}/$token" }
        DebugLog.kv("export", "lan_start", "port" to ss.localPort, "addresses" to ips.size, "nets" to nets.joinToString("+") { it.first }, "bytes" to body.size)
        return Session(urls, until)
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
    }

    /** rmnet / ccmni 是蜂窝网卡，排除运营商地址 */
    private fun lanInterfaces(): List<Pair<String, String>> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.name.startsWith("rmnet") && !it.name.startsWith("ccmni") }
            .flatMap { n -> n.inetAddresses.toList().filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }.map { n.name to it.hostAddress.orEmpty() } }
            .sortedBy { rank(it.first) }
    }.getOrDefault(emptyList())

    /** 二维码默认用第一个地址：车机自己的热点优先，其次是连着的 Wi-Fi；车内部件之间的网卡手机连不到，排最后 */
    internal fun rank(name: String): Int = when {
        HOTSPOT.containsMatchIn(name) -> 0
        name.startsWith("wlan") -> 1
        TETHER.containsMatchIn(name) -> 2
        else -> 3
    }

    private val HOTSPOT = Regex("^(ap|swlan|softap|wlan[1-9])")
    private val TETHER = Regex("^(p2p|rndis|usb|bt-pan)")

    private fun token(): String {
        val chars = "abcdefghjkmnpqrstuvwxyz23456789"
        val r = SecureRandom()
        return (1..8).map { chars[r.nextInt(chars.length)] }.joinToString("")
    }
}
