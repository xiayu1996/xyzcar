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
import com.ryan.xyzcar.data.Episode
import com.ryan.xyzcar.ui.AppViewModel
import com.ryan.xyzcar.ui.MotionEase
import com.ryan.xyzcar.ui.NavDir
import com.ryan.xyzcar.ui.Route
import com.ryan.xyzcar.ui.Tab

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
    AnimatedContent(
        targetState = vm.current,
        contentKey = { it.key },
        transitionSpec = { density.transition(vm.navDir) },
        label = "route",
        modifier = Modifier.fillMaxSize(),
    ) { route ->
        val onBack: (() -> Unit)? = if (route !is Route.Home) ({ vm.back() }) else null
        Column(Modifier.fillMaxSize()) {
            when (route) {
                is Route.Home -> when (route.tab) {
                    Tab.Discover -> DiscoverScreen(vm)
                    Tab.Recommend -> RecommendScreen(vm)
                    Tab.Subscriptions -> SubscriptionsScreen(vm)
                    Tab.Search -> SearchScreen(vm)
                    Tab.Me -> MeScreen(vm)
                }
                is Route.PodcastDetail -> PodcastScreen(vm, route.pid, onBack)
                is Route.EpisodeDetail -> EpisodeScreen(vm, route.episode, onBack)
                is Route.TopListRoute -> TopListScreen(vm, route.category, route.title, onBack)
                is Route.EditorPicks -> EditorPicksScreen(vm, onBack)
                is Route.SubsShows -> SubsShowsScreen(vm, onBack)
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
        if (vm.player.state.value.episode?.eid == ep.eid) vm.player.togglePlay() else vm.player.play(ep)
    }
    fun enqueue(ep: Episode) {
        vm.repo.enqueue(ep)
        vm.bumpQueue()
        vm.player.messages.value = "已加入播放列表：${ep.title}"
    }
}
