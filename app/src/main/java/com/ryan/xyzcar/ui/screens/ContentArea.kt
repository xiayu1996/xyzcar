package com.ryan.xyzcar.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.layout.onPlaced
import com.ryan.xyzcar.ui.LocalRichMotion
import com.ryan.xyzcar.ui.components.FlyingCover
import com.ryan.xyzcar.ui.components.LocalCoverFlight
import com.ryan.xyzcar.ui.components.CoverFlight
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.data.isTodo
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.MotionEase
import com.ryan.xyzcar.ui.NavDir
import com.ryan.xyzcar.ui.Route
import com.ryan.xyzcar.ui.Tab

private val CarriedTransition: ContentTransform =
    fadeIn(tween(220, delayMillis = 80)) togetherWith fadeOut(tween(160))

private val PlainTransition: ContentTransform = fadeIn(tween(220)) togetherWith fadeOut(tween(160))

private fun Density.transition(dir: NavDir): ContentTransform {
    val tab = dir == NavDir.TabUp || dir == NavDir.TabDown
    val slide = tween<IntOffset>(360, easing = MotionEase)
    val enter = fadeIn(tween(300, easing = MotionEase))
    val exit = fadeOut(tween(if (tab) 220 else 300, easing = MotionEase))
    return if (tab) {
        val offset = 12.dp.roundToPx() * if (dir == NavDir.TabDown) 1 else -1
        (slideInVertically(slide) { offset } + enter) togetherWith
            (slideOutVertically(slide) { -offset / 2 } + exit)
    } else {
        val forward = dir == NavDir.Forward
        val near = 32.dp.roundToPx()
        val far = -16.dp.roundToPx()
        (slideInHorizontally(slide) { if (forward) near else far } + enter) togetherWith
            (slideOutHorizontally(slide) { if (forward) far else near } + exit)
    }
}

@Composable
fun ContentArea(vm: AppViewModel) {
    val density = LocalDensity.current
    val rich = LocalRichMotion.current
    val flight = remember { CoverFlight() }
    val key = vm.current.key
    SideEffect { flight.here = key; flight.rich = rich }
    LaunchedEffect(key, flight.departures) { flight.arrive(key) }
    CompositionLocalProvider(LocalCoverFlight provides flight) {
        Box(Modifier.fillMaxSize().onPlaced { flight.root = it }) {
            Routes(vm, density, rich, flight)
            FlyingCover(flight)
        }
    }
}

@Composable
private fun Routes(vm: AppViewModel, density: Density, rich: Boolean, flight: CoverFlight) {
    AnimatedContent(
        targetState = vm.current,
        contentKey = { it.key },
        transitionSpec = {
            when {
                !rich -> PlainTransition
                flight.carries(initialState.key, targetState.key) -> CarriedTransition
                else -> density.transition(vm.navDir)
            }
        },
        label = "route",
        modifier = Modifier.fillMaxSize(),
    ) { route ->
        val onBack: (() -> Unit)? = if (route !is Route.Home) ({ vm.back() }) else null
        Column(Modifier.fillMaxSize()) {
            when (route) {
                is Route.Home -> when (route.tab) {
                    Tab.Subscriptions -> SubscriptionsScreen(vm)
                    Tab.Discover -> DiscoverScreen(vm)
                    Tab.Search -> SearchScreen(vm)
                    Tab.Me -> MeScreen(vm)
                }
                is Route.PodcastDetail -> PodcastScreen(vm, route.pid, onBack)
                is Route.EpisodeDetail -> EpisodeScreen(vm, route.episode, onBack)
                is Route.TopListRoute -> TopListScreen(vm, route.category, route.title, onBack)
                is Route.CategoryDetail -> CategoryDetailScreen(vm, route.entry, onBack)
                is Route.EditorPicks -> EditorPicksScreen(vm, onBack)
                is Route.History -> HistoryScreen(vm, onBack)
                is Route.Queue -> QueueScreen(vm, onBack)
                is Route.Diagnostics -> DiagnosticsScreen(onBack, vm.sizeLevel)
            }
        }
    }
}

class EpisodeActions(private val vm: AppViewModel) {
    fun open(ep: Episode) = vm.push(Route.EpisodeDetail(ep))
    fun play(ep: Episode) {
        // 还在加载时按钮已是暂停，再点就是不听了
        if (vm.player.loadingEid.value == ep.eid) return vm.player.togglePlay()
        // 列表点播始终保留 ExplicitEpisode 意图（哪怕与底栏同集），正在播则由协调器暂停，未播则查该集最新进度起播
        vm.player.play(ep)
    }
    /** 结果由按钮自己的变化表示，不再弹提示 */
    fun toggleQueued(ep: Episode) {
        if (vm.repo.queueFlow.value.any { it.eid == ep.eid }) vm.repo.removeFromQueue(ep.eid) else vm.enqueue(ep)
    }
    fun playNext(ep: Episode) {
        if (ep.paid) {
            vm.player.messages.value = "付费单集暂不支持播放"
            return
        }
        vm.player.messages.value = if (vm.playNext(ep)) {
            "已设为下一集播放：${ep.title}"
        } else {
            "当前正在播放这一集"
        }
    }
    fun togglePlayed(ep: Episode) {
        val markPlayed = ep.isTodo()
        vm.player.setEpisodePlayed(ep, markPlayed) { result ->
            vm.player.messages.value = when (result) {
                com.ryan.xyzcar.player.PlaybackCoordinator.ManualPlayedResult.Synced,
                com.ryan.xyzcar.player.PlaybackCoordinator.ManualPlayedResult.QueuedOffline ->
                    if (markPlayed) "已标记为已听完" else "已标记为未听"
                com.ryan.xyzcar.player.PlaybackCoordinator.ManualPlayedResult.Failed ->
                    "标记失败，无法获取单集信息"
            }
        }
    }
}
