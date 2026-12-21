package com.ryan.xyzcar.player

import androidx.media3.common.PlaybackException

/**
 * 将 Media3 [PlaybackException] 映射为适合车机单行展示的简短中文提示，
 * 绝不暴露底层堆栈、异常类名或音频 URL。
 */
fun formatPlaybackError(error: PlaybackException?): String? =
    error?.let { formatPlaybackErrorCode(it.errorCode) }

internal fun formatPlaybackErrorCode(errorCode: Int): String = when (errorCode) {
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    PlaybackException.ERROR_CODE_TIMEOUT,
    -> "网络异常，播放已中断"

    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
    PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
    PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
    PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
    -> "音频加载失败，请重试"

    in 3000..4999 -> "音频解码失败"
    in 5000..5999 -> "音频输出异常"
    else -> "播放出错，请重试"
}
