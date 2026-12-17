package com.ryan.xyzcar

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.imageLoader
import coil.memory.MemoryCache
import android.net.ConnectivityManager
import android.net.Network
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import com.ryan.xyzcar.data.CarLab
import com.ryan.xyzcar.data.DebugLog
import com.ryan.xyzcar.data.LocalStore
import com.ryan.xyzcar.data.Repository
import com.ryan.xyzcar.data.TokenStore
import com.ryan.xyzcar.data.Updater
import com.ryan.xyzcar.player.PlaybackCoordinator
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit
import com.ryan.xyzcar.data.api.XyzApi

class App : Application(), ImageLoaderFactory {
    lateinit var tokens: TokenStore
    lateinit var local: LocalStore
    lateinit var api: XyzApi
    lateinit var repo: Repository
    lateinit var updater: Updater
    lateinit var coordinator: PlaybackCoordinator
    /** 存活于整个应用进程，用于服务销毁时完成最后一次进度上报 */
    val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** 车机冷启动断网→联网时递增，通知播放器及时补发并拉取其他端最新进度 */
    private val _networkReady = MutableStateFlow(0)
    val networkReady: StateFlow<Int> = _networkReady.asStateFlow()

    override fun onCreate() {
        super.onCreate()
        instance = this
        tokens = TokenStore(this)
        local = LocalStore(this) { tokens.activeId }
        api = XyzApi(tokens)
        repo = Repository(api, local, tokens)
        coordinator = PlaybackCoordinator(repo, local, tokens, ioScope)
        updater = Updater(
            OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build(),
            File(cacheDir, "updates"),
        )
        DebugLog.init(this)
        CrashLog.install(this)
        watchNetwork()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching { CarLab.onAppStart(this@App, local, BuildConfigInfo.VERSION) }
                .onFailure { DebugLog.kv("start", "snapshot_error", "error" to "${it.javaClass.simpleName}:${it.message.orEmpty()}") }
        }
    }

    /** 内存缓存 15%，比 Coil 默认的 20% 小 */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.15).build() }
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("covers")).maxSizeBytes(64L * 1024 * 1024).build() }
        .crossfade(220)
        .respectCacheHeaders(false)
        .build()

    /** 车机上界面隐藏多半是在后台播放，放掉内存缓存，回来从磁盘缓存重新解码 */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            imageLoader.memoryCache?.clear()
            repo.trimMemory()
        }
    }

    private fun watchNetwork() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    // 不在此处绕过仲裁盲目补发 pending；只发出网络就绪事件，由播放协调器统一先读后仲裁
                    _networkReady.value = _networkReady.value + 1
                    coordinator.onNetworkAvailable()
                }
            })
        }
    }

    companion object {
        lateinit var instance: App
            private set
    }
}
