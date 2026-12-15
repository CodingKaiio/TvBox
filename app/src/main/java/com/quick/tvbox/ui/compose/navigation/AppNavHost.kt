package com.quick.tvbox.ui.compose.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.quick.tvbox.event.AppEvent
import com.quick.tvbox.event.AppEventBus
import com.quick.tvbox.event.RefreshEvent
import com.quick.tvbox.ui.compose.screens.AppsScreen
import com.quick.tvbox.ui.compose.screens.CollectScreen
import com.quick.tvbox.ui.compose.screens.DetailScreen
import com.quick.tvbox.ui.compose.screens.DriveScreen
import com.quick.tvbox.ui.compose.screens.FastSearchScreen
import com.quick.tvbox.ui.compose.screens.HistoryScreen
import com.quick.tvbox.ui.compose.screens.HomeScreen
import com.quick.tvbox.ui.compose.screens.LivePlayScreen
import com.quick.tvbox.ui.compose.screens.PushScreen
import com.quick.tvbox.ui.compose.screens.SearchScreen
import com.quick.tvbox.ui.compose.screens.SettingScreen
import com.quick.tvbox.ui.compose.screens.VodPlayScreen

/**
 * 全局唯一 Compose 导航宿主（零转场卡顿配置，保持与原多 Activity 完全一致的跳转与返回栈行为）：
 * 同时全局监听 9978 / 12345 双端口远程投屏推送事件（TYPE_PUSH_URL），在任意页面收到投屏链接立刻平滑拉起播放器！
 */
@Composable
fun AppNavHost(
    navController: NavHostController
) {
    LaunchedEffect(navController) {
        AppEventBus.events.collect { ev ->
            if (ev is AppEvent.Refresh && ev.type == RefreshEvent.TYPE_PUSH_URL) {
                val pushUrl = (ev.obj as? String)?.trim().orEmpty()
                if (pushUrl.isNotEmpty()) {
                    NavSessionStore.prepareDirectPlay(url = pushUrl, title = "远程推送播放")
                    navController.navigate(AppRoutes.VOD_PLAY) {
                        launchSingleTop = true
                    }
                }
            }
        }
    }

    NavHost(
        navController = navController,
        startDestination = AppRoutes.HOME,
        enterTransition = { EnterTransition.None },
        exitTransition = { ExitTransition.None },
        popEnterTransition = { EnterTransition.None },
        popExitTransition = { ExitTransition.None }
    ) {
        composable(route = AppRoutes.HOME) {
            HomeScreen(
                onNavigateDetail = { sk, id ->
                    navController.navigate(AppRoutes.detail(sk, id))
                },
                onNavigateSearch = { q ->
                    navController.navigate(AppRoutes.search(q))
                },
                onNavigateFastSearch = { kw ->
                    navController.navigate(AppRoutes.fastSearch(kw))
                },
                onNavigateLive = {
                    navController.navigate(AppRoutes.LIVE) { launchSingleTop = true }
                },
                onNavigateDrive = {
                    navController.navigate(AppRoutes.DRIVE) { launchSingleTop = true }
                },
                onNavigateHistory = {
                    navController.navigate(AppRoutes.HISTORY) { launchSingleTop = true }
                },
                onNavigateCollect = {
                    navController.navigate(AppRoutes.COLLECT) { launchSingleTop = true }
                },
                onNavigatePush = {
                    navController.navigate(AppRoutes.PUSH) { launchSingleTop = true }
                },
                onNavigateApps = {
                    navController.navigate(AppRoutes.APPS) { launchSingleTop = true }
                },
                onNavigateSettings = {
                    navController.navigate(AppRoutes.SETTINGS) { launchSingleTop = true }
                }
            )
        }

        composable(
            route = AppRoutes.DETAIL,
            arguments = listOf(
                navArgument("sourceKey") { type = NavType.StringType; defaultValue = "" },
                navArgument("vodId") { type = NavType.StringType; defaultValue = "" }
            )
        ) { backStackEntry ->
            val sk = backStackEntry.arguments?.getString("sourceKey").orEmpty()
            val id = backStackEntry.arguments?.getString("vodId").orEmpty()
            DetailScreen(
                initialSourceKey = sk,
                initialVodId = id,
                onNavigateVodPlay = {
                    navController.navigate(AppRoutes.VOD_PLAY) { launchSingleTop = true }
                },
                onNavigateFastSearch = { kw ->
                    navController.navigate(AppRoutes.fastSearch(kw))
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable(route = AppRoutes.VOD_PLAY) {
            VodPlayScreen(
                onBack = { navController.popBackStack() }
            )
        }

        composable(route = AppRoutes.LIVE) {
            LivePlayScreen(
                onBack = { navController.popBackStack() }
            )
        }

        composable(
            route = AppRoutes.SEARCH,
            arguments = listOf(
                navArgument("query") { type = NavType.StringType; defaultValue = "" }
            )
        ) { backStackEntry ->
            val q = backStackEntry.arguments?.getString("query").orEmpty()
            SearchScreen(
                initialQuery = q,
                onNavigateDetail = { sk, id ->
                    navController.navigate(AppRoutes.detail(sk, id))
                },
                onNavigateFastSearch = { kw ->
                    navController.navigate(AppRoutes.fastSearch(kw))
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable(
            route = AppRoutes.FAST_SEARCH,
            arguments = listOf(
                navArgument("keyword") { type = NavType.StringType; defaultValue = "" }
            )
        ) { backStackEntry ->
            val kw = backStackEntry.arguments?.getString("keyword").orEmpty()
            FastSearchScreen(
                initialKeyword = kw,
                onNavigateDetail = { sk, id ->
                    navController.navigate(AppRoutes.detail(sk, id))
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable(route = AppRoutes.DRIVE) {
            DriveScreen(
                onNavigateVodPlay = {
                    navController.navigate(AppRoutes.VOD_PLAY) { launchSingleTop = true }
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable(route = AppRoutes.HISTORY) {
            HistoryScreen(
                onNavigateDetail = { sk, id ->
                    navController.navigate(AppRoutes.detail(sk, id))
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable(route = AppRoutes.COLLECT) {
            CollectScreen(
                onNavigateDetail = { sk, id ->
                    navController.navigate(AppRoutes.detail(sk, id))
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable(route = AppRoutes.PUSH) {
            PushScreen(
                onNavigateVodPlay = {
                    navController.navigate(AppRoutes.VOD_PLAY) { launchSingleTop = true }
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable(route = AppRoutes.APPS) {
            AppsScreen(
                onBack = { navController.popBackStack() }
            )
        }

        composable(route = AppRoutes.SETTINGS) {
            SettingScreen(
                onBack = { navController.popBackStack() }
            )
        }
    }
}
