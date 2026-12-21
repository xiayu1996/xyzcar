package com.ryan.xyzcar.ui

import com.ryan.xyzcar.data.DebugLog
import com.ryan.xyzcar.data.api.AccountSwitchedException
import com.ryan.xyzcar.data.api.ApiException
import com.ryan.xyzcar.data.api.AuthExpiredException
import com.ryan.xyzcar.data.api.ResponseFormatException
import java.io.IOException
import java.net.SocketTimeoutException

enum class UiErrorKind {
    AuthExpired,
    AccountSwitched,
    Network,
    ResponseFormat,
    NotFound,
    RateLimited,
    ServerUnavailable,
    PermissionDenied,
    RequestFailed,
    Unknown,
}

/**
 * 面向车机界面的结构化错误模型：
 * - [title] 与 [hint] 始终为纯中文通俗文案，不含 HTTP 状态码、异常类名或服务端原始报文；
 * - 技术排障字段统一通过 [ErrorMapper.logDiagnostic] 写入 [DebugLog]。
 */
data class UiError(
    val kind: UiErrorKind,
    val title: String,
    val hint: String,
    val retryable: Boolean = true,
) {
    val message: String get() = if (hint.isBlank()) title else "$title，$hint"
}

object ErrorMapper {
    fun map(e: Throwable): UiError = when (e) {
        is AuthExpiredException -> UiError(
            kind = UiErrorKind.AuthExpired,
            title = "登录已过期",
            hint = "请重新扫码登录",
            retryable = false,
        )
        is AccountSwitchedException -> UiError(
            kind = UiErrorKind.AccountSwitched,
            title = "账号已切换",
            hint = "请重新加载",
            retryable = true,
        )
        is ResponseFormatException -> if (e.oversized || e.message?.contains("上限") == true) {
            UiError(
                kind = UiErrorKind.ResponseFormat,
                title = "内容体积过大",
                hint = "暂不支持加载",
                retryable = false,
            )
        } else {
            UiError(
                kind = UiErrorKind.ResponseFormat,
                title = "返回内容格式异常",
                hint = "请稍后重试",
                retryable = true,
            )
        }
        is ApiException -> mapApi(e)
        is SocketTimeoutException -> UiError(
            kind = UiErrorKind.Network,
            title = "网络连接超时",
            hint = "请检查车机网络后重试",
            retryable = true,
        )
        is IOException -> UiError(
            kind = UiErrorKind.Network,
            title = "网络不可用",
            hint = "请检查车机网络",
            retryable = true,
        )
        else -> UiError(
            kind = UiErrorKind.Unknown,
            title = "操作未能完成",
            hint = "请稍后重试",
            retryable = true,
        )
    }

    private fun mapApi(e: ApiException): UiError = when {
        e.status == 401 -> UiError(
            kind = UiErrorKind.PermissionDenied,
            title = "当前内容暂无法访问",
            hint = "请稍后重试或重新登录",
            retryable = false,
        )
        e.status == 403 -> UiError(
            kind = UiErrorKind.PermissionDenied,
            title = "当前内容暂无法访问",
            hint = "请稍后重试",
            retryable = false,
        )
        e.status == 404 -> UiError(
            kind = UiErrorKind.NotFound,
            title = "内容不存在或已下架",
            hint = "请返回查看其他内容",
            retryable = false,
        )
        e.status == 408 -> UiError(
            kind = UiErrorKind.Network,
            title = "请求超时",
            hint = "请检查车机网络后重试",
            retryable = true,
        )
        e.status == 429 -> UiError(
            kind = UiErrorKind.RateLimited,
            title = "操作过于频繁",
            hint = "请稍后再试",
            retryable = true,
        )
        e.status >= 500 -> UiError(
            kind = UiErrorKind.ServerUnavailable,
            title = "服务暂时不可用",
            hint = "请稍后重试",
            retryable = true,
        )
        e.status == 0 && e.diagnostic == "podcast_not_found" -> UiError(
            kind = UiErrorKind.NotFound,
            title = "节目不存在",
            hint = "可能已下架或链接无效",
            retryable = false,
        )
        e.status == 0 && e.diagnostic == "episode_not_found" -> UiError(
            kind = UiErrorKind.NotFound,
            title = "单集不存在",
            hint = "可能已下架或链接无效",
            retryable = false,
        )
        else -> UiError(
            kind = UiErrorKind.RequestFailed,
            title = "加载失败",
            hint = "请稍后重试",
            retryable = true,
        )
    }

    /** 记录结构化技术诊断信息到 DebugLog，不包含原始服务端文案 */
    fun logDiagnostic(
        tag: String,
        event: String,
        error: Throwable,
        vararg extra: Pair<String, Any?>,
    ) {
        val fields = ArrayList<Pair<String, Any?>>(extra.size + 4)
        fields.addAll(extra)
        fields += "error_type" to error.javaClass.simpleName
        when (error) {
            is ApiException -> {
                if (error.status > 0) fields += "http" to error.status
                if (error.diagnostic.isNotEmpty()) fields += "diag" to error.diagnostic
            }
            is ResponseFormatException -> {
                if (error.diagnostic.isNotEmpty()) fields += "diag" to error.diagnostic
                if (error.oversized) fields += "oversized" to true
            }
        }
        DebugLog.kv(tag, event, *fields.toTypedArray())
    }
}
