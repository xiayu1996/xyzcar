package com.ryan.xyzcar.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Point
import android.os.Build
import android.view.WindowManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

/**
 * 车机屏幕基准尺寸（参考海豹 08 实车整屏 1920×1080 @ 240dpi = 1280×720 dp）。
 * 任何比例的屏幕取 min(长边/1280, 短边/720)，未触发密度下限时长边 ≥ 1280dp、短边 ≥ 720dp，
 * 既能把 160dpi 的 2K/2.5K/3K 车机放大回清晰可读的物理尺寸，又能在带鱼屏和 720P 屏上防止纵向压扁或溢出。
 */
const val BASE_LONG_DP = 1280f
const val BASE_SHORT_DP = 720f

data class DisplayMetricsInfo(
    val displayWidthPx: Int,
    val displayHeightPx: Int,
    val windowWidthPx: Int,
    val windowHeightPx: Int,
    val systemDensity: Float,
    val fontScale: Float,
    val xdpi: Float,
    val ydpi: Float,
) {
    val autoDensity: Float get() = autoDensityFor(displayWidthPx, displayHeightPx)
}

/** 纯计算，便于单元测试与截图复用 */
fun autoDensityFor(displayWidthPx: Int, displayHeightPx: Int): Float {
    val longPx = maxOf(displayWidthPx, displayHeightPx)
    val shortPx = minOf(displayWidthPx, displayHeightPx)
    if (longPx <= 0 || shortPx <= 0) return 1.5f
    return minOf(longPx / BASE_LONG_DP, shortPx / BASE_SHORT_DP).coerceIn(0.80f, 4.0f)
}

/**
 * 读取整屏最大物理像素（分屏时不变）与当前窗口像素（随分屏变化）。
 * - API 30+：WindowManager.maximumWindowMetrics / currentWindowMetrics
 * - API 24–29：defaultDisplay.getRealSize + resources.displayMetrics
 */
fun readDisplayInfo(context: Context): DisplayMetricsInfo {
    val dm = context.resources.displayMetrics
    val wm = (context.findActivity()?.windowManager)
        ?: context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager

    var dispW = dm.widthPixels
    var dispH = dm.heightPixels
    var winW = dm.widthPixels
    var winH = dm.heightPixels
    var sysDensity = dm.density

    if (wm != null) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val maxBounds = wm.maximumWindowMetrics.bounds
                if (maxBounds.width() > 0 && maxBounds.height() > 0) {
                    dispW = maxBounds.width()
                    dispH = maxBounds.height()
                }
                val curMetrics = wm.currentWindowMetrics
                val curBounds = curMetrics.bounds
                if (curBounds.width() > 0 && curBounds.height() > 0) {
                    winW = curBounds.width()
                    winH = curBounds.height()
                }
                if (Build.VERSION.SDK_INT >= 34 && curMetrics.density > 0f) {
                    sysDensity = curMetrics.density
                }
            }
        } else {
            runCatching {
                val pt = Point()
                @Suppress("DEPRECATION")
                wm.defaultDisplay?.getRealSize(pt)
                if (pt.x > 0 && pt.y > 0) {
                    dispW = pt.x
                    dispH = pt.y
                }
            }
        }
    }

    return DisplayMetricsInfo(
        displayWidthPx = dispW,
        displayHeightPx = dispH,
        windowWidthPx = winW,
        windowHeightPx = winH,
        systemDensity = sysDensity.coerceAtLeast(0.5f),
        fontScale = context.resources.configuration.fontScale.coerceAtLeast(0.5f),
        xdpi = dm.xdpi,
        ydpi = dm.ydpi,
    )
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * 根级自动密度适配：将全局 LocalDensity 归一化到车机标准，并叠加用户「显示大小」档位的外框倍率。
 * [displayWidthPx] / [displayHeightPx] 仅在截图测试模拟分屏时显式传入整屏物理像素；真实运行时自动读取设备整屏。
 */
@Composable
fun CarDisplayScale(
    chromeScale: Float,
    configEpoch: Int = 0,
    displayWidthPx: Int? = null,
    displayHeightPx: Int? = null,
    content: @Composable () -> Unit,
) {
    val ctx = LocalContext.current
    val conf = LocalConfiguration.current
    val base = LocalDensity.current
    val targetBaseDensity = remember(conf, configEpoch, displayWidthPx, displayHeightPx) {
        if (displayWidthPx != null && displayHeightPx != null) {
            autoDensityFor(displayWidthPx, displayHeightPx)
        } else {
            readDisplayInfo(ctx).autoDensity
        }
    }
    val animatedScale by animateFloatAsState(chromeScale, tween(300), label = "chromeScale")
    val clampedFontScale = base.fontScale.coerceIn(0.85f, 1.25f)
    CompositionLocalProvider(
        LocalDensity provides Density(targetBaseDensity * animatedScale, clampedFontScale),
        content = content,
    )
}
