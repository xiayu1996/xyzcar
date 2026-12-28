package com.ryan.xyzcar.ui

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf

/** 动画效果：丰富为 true；精简为 false，只留淡入淡出，不做移动和变形 */
val LocalRichMotion = staticCompositionLocalOf { true }

/** 弹簧参数取自 Material 3 Expressive：小元素快而有弹性，常规位移几乎不回弹 */
object Motion {
    @Composable
    @ReadOnlyComposable
    fun <T> fast(): FiniteAnimationSpec<T> = if (LocalRichMotion.current) spring(0.6f, 800f) else snap()

    @Composable
    @ReadOnlyComposable
    fun <T> move(): FiniteAnimationSpec<T> = if (LocalRichMotion.current) spring(0.8f, 380f) else snap()

    fun <T> fade(): FiniteAnimationSpec<T> = tween(180)
}
