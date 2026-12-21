package com.ryan.xyzcar.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.ryan.xyzcar.data.api.XyzApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/** 登录二维码完整生命周期：交由 ViewModel 持有的 [AuthSessionController] 统一驱动 */
sealed interface QrLifecycleState {
    data object Loading : QrLifecycleState
    data class Ready(
        val qr: XyzApi.LoginQr,
        val state: XyzApi.QrState,
        val pollError: String? = null,
    ) : QrLifecycleState
    data class Retrying(
        val attempt: Int,
        val maxAttempts: Int,
        val reason: String,
    ) : QrLifecycleState
    data class Failed(
        val message: String,
        val waitingForNetwork: Boolean = false,
    ) : QrLifecycleState
}

/** 网络可用性监听边界，便于 JVM 单元测试替换实现 */
interface NetworkMonitor {
    fun isOnline(): Boolean
    fun register(onAvailable: () -> Unit): AutoCloseable
}

class ConnectivityNetworkMonitor(context: Context) : NetworkMonitor {
    private val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    override fun isOnline(): Boolean {
        val manager = cm ?: return false
        val caps = runCatching { manager.getNetworkCapabilities(manager.activeNetwork) }.getOrNull() ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    override fun register(onAvailable: () -> Unit): AutoCloseable {
        val manager = cm ?: return AutoCloseable {}
        val closed = AtomicBoolean(false)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (!closed.get()) onAvailable()
            }
        }
        val registered = runCatching {
            manager.registerDefaultNetworkCallback(callback)
            true
        }.getOrDefault(false)
        return AutoCloseable {
            if (closed.compareAndSet(false, true) && registered) {
                runCatching { manager.unregisterNetworkCallback(callback) }
            }
        }
    }
}

/** API 33+ 通知权限延迟至首次起播时申请一次，拒绝后不再打扰 */
object NotificationPermissionGate {
    fun shouldRequest(sdkInt: Int, alreadyRequested: Boolean, alreadyGranted: Boolean): Boolean =
        sdkInt >= 33 && !alreadyRequested && !alreadyGranted
}

/** 二维码登录流程专用错误映射：始终返回固定中文提示，不透传原始异常或 JSON 片段 */
internal fun qrErrorText(e: Throwable): String = when (e) {
    is com.ryan.xyzcar.data.api.AuthExpiredException -> "登录已过期，请重新扫码登录"
    is com.ryan.xyzcar.data.api.AccountSwitchedException -> ErrorMapper.map(e).message
    is com.ryan.xyzcar.data.api.ResponseFormatException -> ErrorMapper.map(e).message
    is com.ryan.xyzcar.data.api.ApiException -> e.message.orEmpty().ifBlank { "获取登录二维码失败，请稍后重试" }
    is java.io.IOException -> "网络不可用，请检查车机网络"
    else -> "获取登录二维码失败，请稍后重试"
}

/**
 * 集中管理扫码登录的二维码获取、轮询与弱网自动恢复：
 * - 离线创建失败时立即停止转圈并进入 [QrLifecycleState.Failed]，联网后按有界退避最多自动重试 3 次；
 * - 任意时刻支持手动点击二维码区或刷新按钮立即重试；
 * - 离开登录页或登录确认后立即取消所有定时/轮询协程并反注册网络回调，防止后台泄漏。
 */
class AuthSessionController(
    private val scope: CoroutineScope,
    private val createQr: suspend () -> XyzApi.LoginQr,
    private val pollQr: suspend (String, (() -> Boolean) -> Boolean) -> XyzApi.QrState,
    private val onConfirmed: () -> Unit,
    private val networkMonitor: NetworkMonitor,
    private val errorMapper: (Throwable) -> String = ::qrErrorText,
    private val clock: () -> Long = System::currentTimeMillis,
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
    private val pollIntervalMs: Long = POLL_MS,
    private val qrWaitMs: Long = QR_WAIT_MS,
    private val backoffScheduleMs: List<Long> = DEFAULT_BACKOFF_MS,
) {
    private val _state = MutableStateFlow<QrLifecycleState>(QrLifecycleState.Loading)
    val state: StateFlow<QrLifecycleState> = _state.asStateFlow()

    private val stateLock = Any()
    private var uiStarted = false
    private var pollingActive = false
    private var confirming = false
    private var pendingCompletion = false
    private var autoCompletionAttempts = 0
    private var generation = 0L
    private var resetEpoch = 0L
    private var workJob: Job? = null
    private var networkHandle: AutoCloseable? = null

    fun start() {
        val gen = synchronized(stateLock) {
            if (uiStarted) return
            uiStarted = true
            if (confirming) return
            pollingActive = true
            if (pendingCompletion) null else ++generation
        }
        registerNetworkIfNeeded()
        if (gen != null) fetchAndPoll(gen)
    }

    fun refresh() {
        val retryCompletion: Boolean
        val gen: Long?
        val epoch: Long
        synchronized(stateLock) {
            if (confirming) return
            uiStarted = true
            epoch = resetEpoch
            if (pendingCompletion) {
                pendingCompletion = false
                autoCompletionAttempts = 0
                confirming = true
                pollingActive = false
                ++generation
                retryCompletion = true
                gen = null
            } else {
                pollingActive = true
                retryCompletion = false
                gen = ++generation
            }
        }
        if (retryCompletion) {
            workJob?.cancel()
            workJob = null
            unregisterNetwork()
            _state.value = QrLifecycleState.Loading
            dispatchConfirmed(epoch)
        } else {
            registerNetworkIfNeeded()
            fetchAndPoll(gen!!)
        }
    }

    fun stop() {
        synchronized(stateLock) {
            uiStarted = false
            pollingActive = false
            ++generation
        }
        workJob?.cancel()
        workJob = null
        unregisterNetwork()
    }

    /** 离开登录流程（登录成功、取消添加账号、演示模式、ViewModel 清理）时彻底重置状态 */
    fun reset() {
        synchronized(stateLock) {
            uiStarted = false
            pollingActive = false
            confirming = false
            pendingCompletion = false
            autoCompletionAttempts = 0
            ++generation
            ++resetEpoch
        }
        workJob?.cancel()
        workJob = null
        unregisterNetwork()
    }

    fun currentResetEpoch(): Long = synchronized(stateLock) { resetEpoch }

    fun isResetEpochCurrent(epoch: Long): Boolean = synchronized(stateLock) { resetEpoch == epoch }

    /** 登录确认后的收尾校验失败时恢复到可重试失败态，避免界面卡在「登录成功，正在进入…」 */
    fun failAndRecover(
        message: String,
        retryCompletion: Boolean = false,
        expectedResetEpoch: Long? = null,
    ): Boolean {
        val shouldListenNetwork = synchronized(stateLock) {
            if (expectedResetEpoch != null && resetEpoch != expectedResetEpoch) return false
            confirming = false
            pendingCompletion = retryCompletion
            if (!retryCompletion) autoCompletionAttempts = 0
            pollingActive = uiStarted
            ++generation
            uiStarted
        }
        workJob?.cancel()
        workJob = null
        if (expectedResetEpoch == null || isResetEpochCurrent(expectedResetEpoch)) {
            _state.value = QrLifecycleState.Failed(
                message = message,
                waitingForNetwork = !networkMonitor.isOnline(),
            )
            if (shouldListenNetwork) registerNetworkIfNeeded()
        }
        return true
    }

    private fun isGenerationActive(gen: Long): Boolean = synchronized(stateLock) {
        pollingActive && generation == gen
    }

    private fun dispatchConfirmed(epoch: Long) {
        scope.launch {
            val stillValid = synchronized(stateLock) { resetEpoch == epoch && confirming }
            if (!stillValid) return@launch
            onConfirmed()
        }
    }

    private fun tryCommit(qr: XyzApi.LoginQr, gen: Long, block: () -> Boolean): Boolean {
        val handleToClose: AutoCloseable?
        val epoch: Long
        val committed = synchronized(stateLock) {
            if (!pollingActive || generation != gen) return false
            if (!block()) return false
            pollingActive = false
            confirming = true
            pendingCompletion = false
            autoCompletionAttempts = 0
            ++generation
            epoch = resetEpoch
            handleToClose = networkHandle
            networkHandle = null
            true
        }
        if (!committed) return false
        if (synchronized(stateLock) { resetEpoch == epoch }) {
            _state.value = QrLifecycleState.Ready(qr = qr, state = XyzApi.QrState.CONFIRMED, pollError = null)
        }
        handleToClose?.let { runCatching { it.close() } }
        dispatchConfirmed(epoch)
        return true
    }

    private fun registerNetworkIfNeeded() {
        val alreadyRegistered = synchronized(stateLock) { networkHandle != null }
        if (alreadyRegistered) return
        val suppressInitialAvailable = AtomicBoolean(networkMonitor.isOnline())
        val handle = networkMonitor.register {
            if (suppressInitialAvailable.compareAndSet(true, false)) return@register
            onNetworkAvailable()
        }
        val shouldClose = synchronized(stateLock) {
            if (networkHandle != null || !uiStarted || confirming) {
                true
            } else {
                networkHandle = handle
                false
            }
        }
        if (shouldClose) runCatching { handle.close() }
    }

    private fun unregisterNetwork() {
        val handle = synchronized(stateLock) {
            networkHandle.also { networkHandle = null }
        }
        handle?.let { runCatching { it.close() } }
    }

    private fun onNetworkAvailable() {
        scope.launch {
            val schedule = backoffScheduleMs.ifEmpty { listOf(0L) }
            val retryCompletion: Boolean
            val gen: Long
            val epoch: Long
            var completionAttempt = 0
            var completionWaitMs = 0L
            synchronized(stateLock) {
                if (!pollingActive || confirming || _state.value !is QrLifecycleState.Failed) return@launch
                epoch = resetEpoch
                if (pendingCompletion) {
                    if (autoCompletionAttempts >= schedule.size) return@launch
                    completionWaitMs = schedule[autoCompletionAttempts]
                    autoCompletionAttempts++
                    completionAttempt = autoCompletionAttempts
                    retryCompletion = true
                    gen = ++generation
                } else {
                    retryCompletion = false
                    gen = ++generation
                }
            }
            if (retryCompletion) {
                startCompletionAutoRetry(
                    gen = gen,
                    epoch = epoch,
                    attempt = completionAttempt,
                    maxAttempts = schedule.size,
                    waitMs = completionWaitMs,
                )
            } else {
                startAutoRetry(gen)
            }
        }
    }

    private fun startCompletionAutoRetry(
        gen: Long,
        epoch: Long,
        attempt: Int,
        maxAttempts: Int,
        waitMs: Long,
    ) {
        workJob?.cancel()
        val reason = (_state.value as? QrLifecycleState.Failed)?.message ?: "网络已恢复"
        _state.value = QrLifecycleState.Retrying(
            attempt = attempt,
            maxAttempts = maxAttempts,
            reason = reason,
        )
        workJob = scope.launch {
            try {
                if (waitMs > 0L) delayFn(waitMs)
            } catch (e: CancellationException) {
                val restoreFailed = synchronized(stateLock) {
                    resetEpoch == epoch && pendingCompletion && !confirming
                }
                if (restoreFailed) {
                    _state.value = QrLifecycleState.Failed(
                        message = reason,
                        waitingForNetwork = !networkMonitor.isOnline(),
                    )
                }
                throw e
            }
            val shouldConfirm = synchronized(stateLock) {
                if (!pollingActive || generation != gen || resetEpoch != epoch || !pendingCompletion) {
                    false
                } else {
                    pendingCompletion = false
                    confirming = true
                    pollingActive = false
                    ++generation
                    true
                }
            }
            if (!shouldConfirm) return@launch
            unregisterNetwork()
            _state.value = QrLifecycleState.Loading
            dispatchConfirmed(epoch)
        }
    }

    private fun fetchAndPoll(gen: Long) {
        workJob?.cancel()
        workJob = scope.launch {
            if (!isGenerationActive(gen)) return@launch
            _state.value = QrLifecycleState.Loading
            val qr = try {
                createQr()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (isGenerationActive(gen)) {
                    _state.value = QrLifecycleState.Failed(
                        message = errorMapper(e),
                        waitingForNetwork = !networkMonitor.isOnline(),
                    )
                }
                return@launch
            }
            if (!isGenerationActive(gen)) return@launch
            pollLoop(qr, gen)
        }
    }

    private fun startAutoRetry(gen: Long) {
        workJob?.cancel()
        val schedule = backoffScheduleMs.ifEmpty { listOf(0L) }
        val maxAttempts = schedule.size
        workJob = scope.launch {
            var lastError: Throwable? = null
            for (index in schedule.indices) {
                if (!isGenerationActive(gen)) return@launch
                val attempt = index + 1
                val reason = lastError?.let(errorMapper)
                    ?: (_state.value as? QrLifecycleState.Failed)?.message
                    ?: "网络已恢复"
                _state.value = QrLifecycleState.Retrying(
                    attempt = attempt,
                    maxAttempts = maxAttempts,
                    reason = reason,
                )
                val waitMs = schedule[index]
                if (waitMs > 0L) delayFn(waitMs)
                if (!isGenerationActive(gen)) return@launch
                val qr = try {
                    createQr()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    lastError = e
                    null
                }
                if (qr != null) {
                    if (isGenerationActive(gen)) pollLoop(qr, gen)
                    return@launch
                }
            }
            if (isGenerationActive(gen)) {
                _state.value = QrLifecycleState.Failed(
                    message = lastError?.let(errorMapper) ?: "获取登录二维码失败",
                    waitingForNetwork = !networkMonitor.isOnline(),
                )
            }
        }
    }

    private suspend fun pollLoop(qr: XyzApi.LoginQr, gen: Long) {
        var current = XyzApi.QrState.WAITING
        if (!isGenerationActive(gen)) return
        _state.value = QrLifecycleState.Ready(qr = qr, state = current, pollError = null)
        val deadline = clock() + qrWaitMs
        while (isGenerationActive(gen) && clock() < deadline) {
            delayFn(pollIntervalMs)
            if (!isGenerationActive(gen)) return
            val next = try {
                pollQr(qr.id) { block -> tryCommit(qr, gen, block) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (isGenerationActive(gen)) {
                    _state.value = QrLifecycleState.Ready(qr = qr, state = current, pollError = errorMapper(e))
                }
                continue
            }
            if (!isGenerationActive(gen)) return
            current = next
            if (next == XyzApi.QrState.CONFIRMED) {
                // 兜底：若调用方未通过 commit 回调提交，仍原子触发一次确认收尾
                tryCommit(qr, gen) { true }
                return
            }
            _state.value = QrLifecycleState.Ready(qr = qr, state = next, pollError = null)
            if (next == XyzApi.QrState.EXPIRED) return
        }
        if (isGenerationActive(gen)) {
            _state.value = QrLifecycleState.Ready(qr = qr, state = XyzApi.QrState.EXPIRED, pollError = null)
        }
    }

    companion object {
        const val QR_WAIT_MS = 180_000L
        const val POLL_MS = 1_000L
        val DEFAULT_BACKOFF_MS = listOf(0L, 1_000L, 2_000L)
    }
}
