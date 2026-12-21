package com.ryan.xyzcar.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ryan.xyzcar.App
import com.ryan.xyzcar.data.AuthExpiryNotice
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.Page
import com.ryan.xyzcar.data.api.AuthExpiredException
import com.ryan.xyzcar.player.PlayerConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import com.ryan.xyzcar.BuildConfig
import com.ryan.xyzcar.data.Updater
import com.ryan.xyzcar.data.PublicFiles
import com.ryan.xyzcar.data.DebugLog
import kotlinx.serialization.json.JsonElement
import java.io.IOException

/** 4 Tab 车机导航：更新与订阅一体置首，发现合并推荐，搜索唯一全局入口，我的放历史与设置 */
enum class Tab(val label: String) { Subscriptions("订阅"), Discover("发现"), Search("搜索"), Me("我的") }

sealed class Route(val key: String) {
    data class Home(val tab: Tab) : Route("tab:${tab.name}")
    data class PodcastDetail(val pid: String) : Route("pod:$pid")
    data class EpisodeDetail(val episode: Episode) : Route("ep:${episode.eid}")
    data class TopListRoute(val category: String, val title: String) : Route("top:$category")
    data class CategoryDetail(val id: String, val name: String) : Route("cat:$id")
    data object EditorPicks : Route("picks")
    data object History : Route("history")
    data object Queue : Route("queue")
    data object Diagnostics : Route("diag")
}

enum class NavDir { Forward, Back, TabUp, TabDown }

fun errorText(e: Throwable): String = when (e) {
    is AuthExpiredException -> e.message.orEmpty()
    is com.ryan.xyzcar.data.api.ApiException -> e.message.orEmpty()
    is com.ryan.xyzcar.data.api.ResponseFormatException -> e.message.orEmpty().ifEmpty { "返回内容格式异常" }
    is IOException -> "网络不可用，请检查车机网络"
    else -> "出错了：${e.message ?: e.javaClass.simpleName}"
}

internal sealed interface LoginCompletionResult {
    data object Success : LoginCompletionResult
    data class RetryCompletion(val message: String) : LoginCompletionResult
    data class RestartQr(val message: String) : LoginCompletionResult
}

internal fun evaluateLoginCompletion(err: Throwable?, isLoggedIn: Boolean): LoginCompletionResult = when {
    err == null && isLoggedIn -> LoginCompletionResult.Success
    err != null && isLoggedIn -> LoginCompletionResult.RetryCompletion(
        qrErrorText(err).ifBlank { "获取账号信息失败，请点击重试" },
    )
    else -> LoginCompletionResult.RestartQr(
        err?.let(::qrErrorText)?.takeIf { it.isNotBlank() } ?: "登录校验失败，请重新扫码登录",
    )
}

internal fun transcriptErrorUi(e: Throwable): com.ryan.xyzcar.ui.components.TranscriptUi.None = when (e) {
    is com.ryan.xyzcar.data.api.ApiException ->
        com.ryan.xyzcar.ui.components.TranscriptUi.None("这一集暂时没有文字稿", retryable = false)
    is com.ryan.xyzcar.data.api.ResponseFormatException ->
        com.ryan.xyzcar.ui.components.TranscriptUi.None(
            if (e.message?.contains("上限") == true) "文字稿体积过大，暂不支持加载" else "文字稿格式异常，暂不支持加载",
            retryable = false,
        )
    else -> com.ryan.xyzcar.ui.components.TranscriptUi.None(errorText(e), retryable = true)
}

class LoadHolder<T : Any>(
    private val scope: CoroutineScope,
    private val onAuthExpired: () -> Unit,
    private val loader: suspend (force: Boolean) -> T,
) {
    var data by mutableStateOf<T?>(null)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    val listState = LazyListState()
    private var job: Job? = null

    fun load(force: Boolean = false) {
        if (loading && !force) return
        job?.cancel()
        job = scope.launch {
            loading = true; error = null
            try {
                data = loader(force)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (e is AuthExpiredException) onAuthExpired()
                error = errorText(e)
            } finally {
                loading = false
            }
        }
    }

    fun ensureLoaded() { if (data == null && !loading) load() }

    /** 回到前台 / 多端同步后静默刷新：不闪骨架屏，失败时保留旧数据；401 登录过期交由统一恢复流程处理 */
    fun refreshSilent() {
        if (loading) return
        if (data == null) { load(force = true); return }
        job?.cancel()
        job = scope.launch {
            try {
                data = loader(true)
                error = null
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (e is AuthExpiredException) onAuthExpired()
            }
        }
    }
}

class PagedHolder<T>(
    private val scope: CoroutineScope,
    private val onAuthExpired: () -> Unit,
    private val dedupeKey: (T) -> String,
    private val loader: suspend (key: JsonElement?) -> Page<T>,
) {
    val items = mutableStateListOf<T>()
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var end by mutableStateOf(false)
    var loadedOnce by mutableStateOf(false)
    val listState = LazyListState()
    val gridState = LazyGridState()
    private var key: JsonElement? = null

    fun refresh() {
        key = null; end = false
        fetch(reset = true)
    }

    /** 失败后不自动重试，等用户点「重试」，否则断网或筛选不满一屏时会不停发请求 */
    fun loadMore() {
        if (loading || end || !loadedOnce || error != null) return
        fetch(reset = false)
    }

    fun retry() {
        error = null
        loadMore()
    }

    fun ensureLoaded() { if (!loadedOnce && !loading) refresh() }

    /** 静默刷新第一页并就地合并最新条目与进度：不闪骨架屏、不清空已翻页内容；401 登录过期交由统一恢复流程处理 */
    fun refreshSilent() {
        if (loading) return
        if (!loadedOnce) { refresh(); return }
        scope.launch {
            try {
                val page = loader(null)
                if (page.items.isEmpty()) return@launch
                val seen = HashSet<String>()
                val fresh = page.items.filter { seen.add(dedupeKey(it)) }
                val tail = items.filter { seen.add(dedupeKey(it)) }
                items.clear()
                items.addAll(fresh)
                items.addAll(tail)
                if (tail.isEmpty()) {
                    key = page.loadMoreKey
                    end = page.loadMoreKey == null
                }
                error = null
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (e is AuthExpiredException) onAuthExpired()
            }
        }
    }

    private fun fetch(reset: Boolean) {
        scope.launch {
            loading = true; error = null
            try {
                val page = loader(if (reset) null else key)
                if (reset) items.clear()
                val seen = items.mapTo(HashSet(), dedupeKey)
                items.addAll(page.items.filter { seen.add(dedupeKey(it)) })
                key = page.loadMoreKey
                end = page.loadMoreKey == null || page.items.isEmpty()
                loadedOnce = true
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (e is AuthExpiredException) onAuthExpired()
                error = errorText(e)
            } finally {
                loading = false
            }
        }
    }
}

class AppViewModel(application: Application) : AndroidViewModel(application) {
    val app = App.instance
    val repo = app.repo
    val player = PlayerConnection(application, onPlaybackInitiated = ::onPlaybackInitiated)
    val authController = AuthSessionController(
        scope = viewModelScope,
        createQr = { repo.api.createLoginQr() },
        pollQr = { id, commit -> repo.api.pollLoginQr(id, commit) },
        onConfirmed = ::onLoggedIn,
        networkMonitor = ConnectivityNetworkMonitor(application),
    )

    var loggedIn by mutableStateOf(repo.isLoggedIn)
        private set

    /** 单账号登录过期提示：跨旋转和进程重启保留，直至重新登录成功 */
    var authExpiryNotice by mutableStateOf(app.local.authExpiryNotice)
        private set

    /** 首次起播时由 UI 拉起一次性通知权限申请，不阻塞音频播放 */
    var pendingNotificationPermission by mutableStateOf(false)
        private set

    private fun onPlaybackInitiated() {
        if (pendingNotificationPermission) return
        val granted = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            if (Build.VERSION.SDK_INT >= 33 && !app.local.notificationPermissionRequested) {
                app.local.notificationPermissionRequested = true
            }
            return
        }
        if (NotificationPermissionGate.shouldRequest(
                sdkInt = Build.VERSION.SDK_INT,
                alreadyRequested = app.local.notificationPermissionRequested,
                alreadyGranted = false,
            )
        ) {
            app.local.notificationPermissionRequested = true
            pendingNotificationPermission = true
        }
    }

    fun consumePendingNotificationPermission() {
        pendingNotificationPermission = false
    }

    /** 队列存在 prefs 里，改动后 +1 触发界面刷新 */
    var queueVersion by mutableStateOf(0)
        private set
    fun bumpQueue() { queueVersion++ }

    /** 5 档显示大小：全局联动，内容区与外框按比例协同缩放 */
    var sizeLevel by mutableStateOf(app.local.sizeLevel)
        private set
    val chromeScale: Float get() = com.ryan.xyzcar.data.CHROME_SCALES[sizeLevel]
    val uiScale: Float get() = com.ryan.xyzcar.data.SIZE_SCALES[sizeLevel] / chromeScale
    fun updateSize(level: Int) { sizeLevel = level; app.local.sizeLevel = level }

    var themeMode by mutableStateOf(com.ryan.xyzcar.ui.theme.ThemeMode.of(app.local.themeMode))
        private set
    fun updateTheme(m: com.ryan.xyzcar.ui.theme.ThemeMode) { themeMode = m; app.local.themeMode = m.key }

    var autoUpdate by mutableStateOf(app.local.autoUpdate)
        private set
    fun updateAutoUpdate(enabled: Boolean) {
        autoUpdate = enabled
        app.local.autoUpdate = enabled
        if (enabled && update is UpdateState.Idle) checkUpdate(silent = true)
    }

    var update by mutableStateOf<UpdateState>(UpdateState.Idle)
        private set
    /** 用户主动触发下载完成后置值，由 UI 立即拉起系统直接更新弹窗（无需二次点击） */
    var pendingAutoInstall by mutableStateOf<java.io.File?>(null)
        private set
    fun consumePendingAutoInstall() { pendingAutoInstall = null }
    private var updateJob: Job? = null

    /** silent = 启动或回到前台时的自动检查；关闭自动升级时不主动打扰 */
    fun checkUpdate(silent: Boolean) {
        if (updateJob?.isActive == true) return
        val now = System.currentTimeMillis()
        if (silent && (!autoUpdate || repo.demo || now - app.local.lastUpdateCheck < 24 * 3600_000L || now - app.local.lastUpdateFailure < 3600_000L)) return
        if (!silent) update = UpdateState.Checking
        updateJob = viewModelScope.launch {
            val r = runCatching { withContext(Dispatchers.IO) { app.updater.check(BuildConfig.VERSION_NAME) } }
            r.onSuccess { rel ->
                app.local.lastUpdateCheck = System.currentTimeMillis()
                val newer = Updater.isNewer(rel.version, BuildConfig.VERSION_NAME)
                val busy = update is UpdateState.Downloading || update is UpdateState.Ready
                when {
                    newer && silent && (busy || app.local.skippedUpdate == rel.tag) -> Unit
                    newer && silent && autoUpdate -> {
                        update = UpdateState.Available(rel)
                        startDownload(rel, autoLaunch = false, notifyReady = true)
                    }
                    newer -> {
                        update = UpdateState.Available(rel)
                    }
                    !silent -> update = UpdateState.Latest
                }
            }.onFailure { e ->
                if (silent) app.local.lastUpdateFailure = System.currentTimeMillis()
                else update = UpdateState.Failed("检查失败：${e.message}", null)
            }
        }
    }

    fun skipUpdate() {
        val rel = (update as? UpdateState.Available)?.release ?: return
        app.local.skippedUpdate = rel.tag
        update = UpdateState.Idle
        player.messages.value = "已跳过 ${rel.tag}，有更新的版本时再提示"
    }

    /** 用户手动点击更新：下载校验完成后自动拉起系统更新弹窗，省去二次点击 */
    fun downloadUpdate(autoLaunch: Boolean = true) {
        val rel = when (val s = update) {
            is UpdateState.Available -> s.release
            is UpdateState.Failed -> s.release ?: return
            else -> return
        }
        if (updateJob?.isActive == true) return
        updateJob = viewModelScope.launch { startDownload(rel, autoLaunch = autoLaunch, notifyReady = false) }
    }

    private suspend fun startDownload(rel: Updater.Release, autoLaunch: Boolean, notifyReady: Boolean) {
        update = UpdateState.Downloading(rel, 0f)
        runCatching {
            withContext(Dispatchers.IO) { app.updater.download(rel) { p -> update = UpdateState.Downloading(rel, p) } }
        }.onSuccess { apk ->
            DebugLog.kv("update", "ready", "tag" to rel.tag, "auto_launch" to autoLaunch, "can_install" to Updater.canInstall(app))
            update = UpdateState.Ready(rel, apk)
            if (autoLaunch) {
                pendingAutoInstall = apk
            } else if (notifyReady && app.local.notifiedUpdate != rel.tag) {
                app.local.notifiedUpdate = rel.tag
                player.messages.value = "新版本 ${rel.tag} 已下载就绪，前往「我的」一键更新"
            }
        }.onFailure {
            if (notifyReady) {
                app.local.lastUpdateFailure = System.currentTimeMillis()
                update = UpdateState.Available(rel)
            } else {
                update = UpdateState.Failed("下载失败：${it.message}", rel)
            }
        }
    }

    /** 优先直接调起系统覆盖更新弹窗（海豹 08 等车机可直接完成更新）；仅在系统拒绝调起时才降级保存到下载目录 */
    fun launchDirectInstall(ctx: android.content.Context, file: java.io.File) {
        val r = runCatching { ctx.startActivity(Updater.installIntent(ctx, file)) }
        DebugLog.kv("update", "install_click", "via" to "installer_direct", "ok" to r.isSuccess, "error" to r.exceptionOrNull()?.javaClass?.simpleName)
        if (r.isFailure) {
            val cur = update as? UpdateState.Ready ?: return
            viewModelScope.launch {
                val copies = withContext(Dispatchers.IO) {
                    PublicFiles.prune(app, "xyzcar-%.apk")
                    PublicFiles.save(app, file.name, "application/vnd.android.package-archive") { out -> file.inputStream().use { it.copyTo(out) } }
                }
                update = cur.copy(copies = copies, directFailed = true)
                player.messages.value = if (copies.isNotEmpty()) "当前车机限制直接安装，已保存到下载目录，可用文件管理安装" else "无法调起系统安装器，请通过 U 盘安装"
            }
        }
    }

    fun launchFileManagerInstall(ctx: android.content.Context, file: java.io.File) {
        val fm = Updater.fileManagerIntent(ctx)
        val r = runCatching { ctx.startActivity(fm ?: Updater.installIntent(ctx, file)) }
        DebugLog.kv("update", "install_click", "via" to (fm?.component?.packageName ?: fm?.`package` ?: "installer"), "ok" to r.isSuccess, "error" to r.exceptionOrNull()?.javaClass?.simpleName)
    }

    /** 全屏播放页不进路由栈，返回键先关它 */
    var playerExpanded by mutableStateOf(false)

    var playerPane by mutableStateOf(
        if (app.local.transcriptOn) com.ryan.xyzcar.ui.components.PlayerPane.Transcript
        else com.ryan.xyzcar.ui.components.PlayerPane.Cover,
    )
        private set

    fun selectPlayerPane(pane: com.ryan.xyzcar.ui.components.PlayerPane) {
        playerPane = pane
        if (pane == com.ryan.xyzcar.ui.components.PlayerPane.Cover || pane == com.ryan.xyzcar.ui.components.PlayerPane.Transcript) {
            app.local.transcriptOn = pane == com.ryan.xyzcar.ui.components.PlayerPane.Transcript
        }
    }

    fun toggleQueue() = selectPlayerPane(
        if (playerPane == com.ryan.xyzcar.ui.components.PlayerPane.Queue) com.ryan.xyzcar.ui.components.PlayerPane.Cover
        else com.ryan.xyzcar.ui.components.PlayerPane.Queue,
    )

    fun toggleNotes() = selectPlayerPane(
        if (playerPane == com.ryan.xyzcar.ui.components.PlayerPane.Notes) com.ryan.xyzcar.ui.components.PlayerPane.Cover
        else com.ryan.xyzcar.ui.components.PlayerPane.Notes,
    )

    fun toggleTranscript() = selectPlayerPane(
        if (playerPane == com.ryan.xyzcar.ui.components.PlayerPane.Transcript) com.ryan.xyzcar.ui.components.PlayerPane.Cover
        else com.ryan.xyzcar.ui.components.PlayerPane.Transcript,
    )

    var transcriptSize by mutableStateOf(app.local.transcriptSize)
        private set
    fun cycleTranscriptSize() {
        transcriptSize = (transcriptSize + 1) % 3
        app.local.transcriptSize = transcriptSize
    }

    var transcriptRetry by mutableStateOf(0)
        private set
    fun retryTranscript() { transcriptRetry++ }

    suspend fun loadTranscript(eid: String): com.ryan.xyzcar.ui.components.TranscriptUi = try {
        val lines = repo.transcript(eid)
        if (lines.isEmpty()) com.ryan.xyzcar.ui.components.TranscriptUi.None("这一集没有文字稿", retryable = false)
        else com.ryan.xyzcar.ui.components.TranscriptUi.Ready(lines)
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        if (e is AuthExpiredException) onAuthExpired()
        transcriptErrorUi(e)
    }

    val stack = mutableStateListOf<Route>(Route.Home(Tab.Subscriptions))
    val current: Route get() = stack.last()
    val currentTab: Tab get() = (stack.first() as? Route.Home)?.tab ?: Tab.Subscriptions
    var navDir by mutableStateOf(NavDir.Forward)
        private set

    /** 按 route.key 保存，旋转屏幕、返回上一页都不重新加载 */
    private val holders = HashMap<String, Any>()

    @Suppress("UNCHECKED_CAST")
    fun <H : Any> holder(key: String, create: () -> H): H = holders.getOrPut(key, create) as H

    fun dropHolder(key: String) { holders.remove(key) }

    /** holder key 约定为 route.key 或 route.key + ":xxx" */
    private fun dropRouteHolders(routeKey: String) {
        holders.keys.filter { it == routeKey || it.startsWith("$routeKey:") }.forEach { holders.remove(it) }
    }

    fun <T : Any> loadHolder(key: String, loader: suspend (Boolean) -> T): LoadHolder<T> =
        holder(key) { LoadHolder(viewModelScope, ::onAuthExpired, loader) }

    fun <T> pagedHolder(key: String, id: (T) -> String, loader: suspend (JsonElement?) -> Page<T>): PagedHolder<T> =
        holder(key) { PagedHolder(viewModelScope, ::onAuthExpired, id, loader) }

    fun selectTab(tab: Tab) {
        if (stack.size == 1 && currentTab == tab) return
        navDir = tabTransitionDir(currentTab, tab)
        val leaving = stack.drop(1).map { it.key }
        stack.clear()
        stack.add(Route.Home(tab))
        dropLater(leaving)
    }

    fun push(route: Route) {
        if (stack.lastOrNull()?.key == route.key) return
        navDir = NavDir.Forward
        stack.add(route)
    }

    fun back(): Boolean {
        if (playerExpanded) { playerExpanded = false; return true }
        if (stack.size <= 1) return false
        navDir = NavDir.Back
        val removed = stack.removeAt(stack.lastIndex)
        dropLater(listOf(removed.key))
        return true
    }

    /** 等退场动画播完再丢：动画期间旧页面仍在重组，立即丢会闪骨架屏并多发一次请求 */
    private fun dropLater(keys: List<String>) {
        if (keys.isEmpty()) return
        viewModelScope.launch {
            kotlinx.coroutines.delay(1_000)
            keys.filter { k -> stack.none { it.key == k } }.forEach { dropRouteHolders(it) }
        }
    }

    var accounts by mutableStateOf(repo.accounts())
        private set
    val accountId: String? get() = repo.accountId

    /** 非 null 时登录页显示「取消」，可回到原账号 */
    var addingFrom by mutableStateOf<String?>(null)
        private set

    private var switching: Job? = null
    private var loginCompletionJob: Job? = null

    init {
        // 迁移来的账号缺 uid / 昵称：补取一次，账号列表才有名字，过期重扫也能并回原账号
        if (loggedIn && repo.accounts().any { it.id == repo.accountId && it.uid.isEmpty() }) viewModelScope.launch {
            runCatching { repo.profile() }
            refreshAccounts()
        }
    }

    private fun changeAccount(id: String?, after: () -> Unit = {}) {
        if (switching?.isActive == true) return
        switching = viewModelScope.launch {
            val svc = com.ryan.xyzcar.player.PlaybackService.current
            if (svc != null) svc.detachAccount() else app.coordinator.onAccountChanging()
            repo.switchAccount(id)
            enterAccount()
            after()
        }
    }

    private fun enterAccount() {
        holders.clear()
        playerExpanded = false
        stack.clear(); stack.add(Route.Home(Tab.Subscriptions))
        accounts = repo.accounts()
        loggedIn = repo.isLoggedIn
        if (loggedIn) {
            val svc = com.ryan.xyzcar.player.PlaybackService.current
            if (svc != null) svc.attachAccount() else app.coordinator.onAccountAttached()
            player.reloadAccount()
        }
        bumpQueue()
    }

    fun refreshAccounts() { accounts = repo.accounts() }

    fun openPodcast(pid: String) { playerExpanded = false; push(Route.PodcastDetail(pid)) }

    fun openEpisodeById(eid: String) {
        viewModelScope.launch {
            runCatching { repo.episode(eid) }
                .onSuccess { playerExpanded = false; push(Route.EpisodeDetail(it)) }
                .onFailure { player.messages.value = "打不开这一集：${errorText(it)}" }
        }
    }

    fun switchAccount(id: String) {
        if (id == repo.accountId) return
        val target = accounts.firstOrNull { it.id == id } ?: return
        if (!target.loggedIn) { addAccount(); return } // 过期账号重新扫码后会并回原账号
        changeAccount(id) { player.messages.value = "已切换到「${target.nickname.ifEmpty { "小宇宙账号" }}」" }
    }

    fun addAccount() {
        if (repo.demo) return
        val from = repo.accountId?.takeIf { repo.isLoggedIn }
        changeAccount(null) { addingFrom = from }
    }

    fun cancelAddAccount() {
        val from = addingFrom ?: return
        loginCompletionJob?.cancel()
        loginCompletionJob = null
        authController.reset()
        addingFrom = null
        changeAccount(from)
    }

    fun onLoggedIn() {
        val epoch = authController.currentResetEpoch()
        loginCompletionJob?.cancel()
        loginCompletionJob = viewModelScope.launch {
            repo.demo = false
            runLoginCompletion(
                authController = authController,
                expectedResetEpoch = epoch,
                finishLogin = { repo.finishLogin() },
                isLoggedIn = { repo.isLoggedIn },
                onError = { err ->
                    DebugLog.kv("auth", "profile_after_login_failed", "error" to err.javaClass.simpleName)
                },
                onSuccess = {
                    app.local.authExpiryNotice = null
                    authExpiryNotice = null
                    addingFrom = null
                    enterAccount()
                },
            )
        }
    }

    fun enableDemo() {
        loginCompletionJob?.cancel()
        loginCompletionJob = null
        authController.reset()
        app.local.authExpiryNotice = null
        authExpiryNotice = null
        // debug 包有真实内容快照时优先用快照，否则用合成数据
        runCatching {
            app.assets.open("demo_snapshot.json").bufferedReader().use { r ->
                com.ryan.xyzcar.data.DemoData.install(
                    kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
                        .decodeFromString(com.ryan.xyzcar.data.DemoSnapshot.serializer(), r.readText()),
                )
            }
        }
        repo.demo = true
        if (app.local.lastPlayed == null) app.local.lastPlayed = com.ryan.xyzcar.data.LastPlayed(com.ryan.xyzcar.data.DemoData.episodes.first(), 754_000)
        loggedIn = true
    }

    /** 只处理当前账号的 refresh 401；过期账号留在列表里，重新扫码后并回 */
    fun onAuthExpired() {
        if (repo.demo || !loggedIn || repo.isLoggedIn || addingFrom != null || switching?.isActive == true) return
        val expired = accounts.firstOrNull { it.id == repo.accountId }
        val next = repo.accounts().firstOrNull { it.loggedIn }
        val expiredName = expired?.nickname?.ifEmpty { null } ?: "原账号"
        if (next == null) {
            val notice = AuthExpiryNotice(accountNickname = expiredName, expiredAtMs = System.currentTimeMillis())
            app.local.authExpiryNotice = notice
            authExpiryNotice = notice
        }
        changeAccount(next?.id) {
            if (next != null) player.messages.value = "「$expiredName」登录已过期，已切换到「${next.nickname.ifEmpty { "小宇宙账号" }}」"
        }
    }

    fun logout() {
        if (repo.demo) return
        val id = repo.accountId ?: return
        if (switching?.isActive == true) return
        switching = viewModelScope.launch {
            val svc = com.ryan.xyzcar.player.PlaybackService.current
            if (svc != null) svc.detachAccount() else app.coordinator.onAccountChanging()
            runCatching { repo.flushPendingProgress() }
            repo.removeAccount(id)
            val next = repo.accounts().firstOrNull { it.loggedIn }
            repo.switchAccount(next?.id)
            enterAccount()
        }
    }

    override fun onCleared() {
        authController.reset()
        player.release()
    }
}

internal suspend fun runLoginCompletion(
    authController: AuthSessionController,
    expectedResetEpoch: Long,
    finishLogin: suspend () -> Throwable?,
    isLoggedIn: () -> Boolean,
    onError: (Throwable) -> Unit = {},
    onSuccess: () -> Unit,
) {
    val err = try {
        finishLogin()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        e
    }
    coroutineContext.ensureActive()
    if (!authController.isResetEpochCurrent(expectedResetEpoch)) return
    if (err != null) onError(err)
    when (val result = evaluateLoginCompletion(err, isLoggedIn())) {
        LoginCompletionResult.Success -> {
            if (!authController.isResetEpochCurrent(expectedResetEpoch)) return
            authController.reset()
            onSuccess()
        }
        is LoginCompletionResult.RetryCompletion -> {
            authController.failAndRecover(
                message = result.message,
                retryCompletion = true,
                expectedResetEpoch = expectedResetEpoch,
            )
        }
        is LoginCompletionResult.RestartQr -> {
            authController.failAndRecover(
                message = result.message,
                retryCompletion = false,
                expectedResetEpoch = expectedResetEpoch,
            )
        }
    }
}

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object Latest : UpdateState
    data class Available(val release: Updater.Release) : UpdateState
    data class Downloading(val release: Updater.Release, val progress: Float) : UpdateState
    /** [directFailed]：仅在系统安装器确实拒绝拉起时才降级保存到 [copies] 供文件管理安装 */
    data class Ready(val release: Updater.Release, val file: java.io.File, val copies: List<String> = emptyList(), val directFailed: Boolean = false) : UpdateState
    data class Failed(val message: String, val release: Updater.Release?) : UpdateState
}
