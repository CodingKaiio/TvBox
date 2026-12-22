package com.quick.tvbox.ui.compose.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.navArgument
import com.quick.tvbox.data.AppDataManager
import com.quick.tvbox.download.OfflineDownloadManager
import com.quick.tvbox.event.AppEvent
import com.quick.tvbox.event.AppEventBus
import com.quick.tvbox.event.RefreshEvent
import com.quick.tvbox.ui.compose.dialogs.SubscriptionDialogs
import com.quick.tvbox.ui.compose.screens.AppsScreen
import com.quick.tvbox.ui.compose.screens.CollectScreen
import com.quick.tvbox.ui.compose.screens.DetailScreen
import com.quick.tvbox.ui.compose.screens.DownloadScreen
import com.quick.tvbox.ui.compose.screens.DriveScreen
import com.quick.tvbox.ui.compose.screens.FastSearchScreen
import com.quick.tvbox.ui.compose.screens.HistoryScreen
import com.quick.tvbox.ui.compose.screens.HomeScreen
import com.quick.tvbox.ui.compose.screens.LivePlayScreen
import com.quick.tvbox.ui.compose.screens.MobileMineScreen
import com.quick.tvbox.ui.compose.screens.PushScreen
import com.quick.tvbox.ui.compose.screens.SearchScreen
import com.quick.tvbox.ui.compose.screens.SettingScreen
import com.quick.tvbox.ui.compose.screens.VodPlayScreen
import com.quick.tvbox.ui.compose.theme.LocalIsMobile
import com.quick.tvbox.ui.compose.theme.LocalTvBoxPalette
import com.quick.tvbox.viewmodel.SubscriptionViewModel

private data class MobileBottomTabItem(
    val label: String,
    val icon: ImageVector,
    val matchPrefix: String,
    val targetRoute: String,
    val isLiveFullscreen: Boolean = false,
    val showDownloadBadge: Boolean = false
)

private val MOBILE_BOTTOM_TABS = listOf(
    MobileBottomTabItem("首页", Icons.Default.Home, AppRoutes.HOME, AppRoutes.HOME),
    MobileBottomTabItem("搜索", Icons.Default.Search, "search", AppRoutes.search("")),
    MobileBottomTabItem("直播", Icons.Default.LiveTv, AppRoutes.LIVE, AppRoutes.LIVE, isLiveFullscreen = true),
    MobileBottomTabItem("缓存", Icons.Default.CloudDownload, AppRoutes.DOWNLOADS, AppRoutes.DOWNLOADS, showDownloadBadge = true),
    MobileBottomTabItem("我的", Icons.Default.Person, AppRoutes.MOBILE_MINE, AppRoutes.MOBILE_MINE)
)

/**
 * 全局唯一 Compose 导航宿主（零转场卡顿配置，同时驱动 TV 横屏沉浸模式与 Mobile 竖屏底部导航架构）：
 * - 全局监听 9978 / 12345 双端口远程投屏推送事件（TYPE_PUSH_URL），在任意页面收到投屏链接立刻平滑拉起播放器；
 * - 手机竖屏版（LocalIsMobile == true）自动注入顶部状态栏安全区与底部 5 Tab 导航栏（首页 / 搜索 / 直播 / 缓存 / 我的），进入横屏全屏播放页时自动隐藏导航栏与安全区。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppNavHost(
    navController: NavHostController
) {
    val isMobile = LocalIsMobile.current
    val palette = LocalTvBoxPalette.current
    val subscriptions: SubscriptionViewModel = viewModel()

    // 启动初始化离线下载引擎（自动恢复上次未完成的活跃状态）
    LaunchedEffect(Unit) {
        OfflineDownloadManager.ensureInitialized()
    }

    LaunchedEffect(navController) {
        AppEventBus.events.collect { ev ->
            if (ev is AppEvent.Refresh && ev.type == RefreshEvent.TYPE_API_URL_CHANGE &&
                navController.currentDestination?.route in setOf(AppRoutes.HOME, AppRoutes.SETTINGS, AppRoutes.MOBILE_MINE)) {
                val url = (ev.obj as? String)?.trim().orEmpty()
                if (url.isNotEmpty()) subscriptions.load(url)
            }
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

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route.orEmpty()
    val currentQueryArg = navBackStackEntry?.arguments?.getString("query").orEmpty()

    val isFullscreenVideoRoute = currentRoute == AppRoutes.VOD_PLAY || currentRoute == AppRoutes.LIVE
    // 详情或通知打开的缓存中心是二级页，不把「搜索 → 详情 → 缓存」整串保存到搜索 Tab。
    val isRootTab = currentRoute == AppRoutes.HOME || navController.previousBackStackEntry?.destination?.route == AppRoutes.HOME
    val showMobileBottomBar = isMobile && isRootTab && (
        currentRoute == AppRoutes.HOME ||
            (currentRoute == AppRoutes.SEARCH && currentQueryArg.isEmpty()) ||
            currentRoute == AppRoutes.DOWNLOADS ||
            currentRoute == AppRoutes.MOBILE_MINE
        )

    val activeDownloadCountFlow = remember { AppDataManager.get().downloadTaskDao.observeActiveCount() }
    val activeDownloadCount by activeDownloadCountFlow.collectAsState(initial = 0)

    fun switchMobileRootTab(tab: MobileBottomTabItem) {
        if (tab.isLiveFullscreen) {
            navController.navigate(AppRoutes.LIVE) { launchSingleTop = true }
            return
        }
        navController.navigate(tab.targetRoute) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    // 各页共用底层壁纸。即使转场为 None，NavHost 的预测返回也会在侧滑时同时绘制两个透明页面。
    // 先注册页面级兜底，再组合内容：仅提交时退栈，播放器、抽屉和目录等内部返回仍优先。
    fun NavGraphBuilder.page(
        route: String,
        arguments: List<NamedNavArgument> = emptyList(),
        content: @Composable (NavBackStackEntry, onBack: () -> Unit) -> Unit
    ) {
        composable(route = route, arguments = arguments) { entry ->
            val back: () -> Unit = {
                if (navController.currentBackStackEntry === entry && navController.previousBackStackEntry != null) {
                    navController.popBackStack()
                }
            }
            if (isMobile) BackHandler(onBack = back)
            content(entry, back)
        }
    }

    Column(
        modifier = Modifier.fillMaxSize()
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .then(
                    if (showMobileBottomBar || (isMobile && currentRoute == AppRoutes.SETTINGS)) {
                        Modifier.windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility)
                    } else if (isMobile && !isFullscreenVideoRoute) {
                        Modifier.statusBarsPadding()
                    } else {
                        Modifier
                    }
                )
                .then(
                    if (isMobile && !isFullscreenVideoRoute && !showMobileBottomBar) {
                        Modifier.navigationBarsPadding()
                    } else {
                        Modifier
                    }
                )
        ) {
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
                        subscriptions = subscriptions,
                        onNavigateDetail = { sk, id ->
                            navController.navigate(AppRoutes.detail(sk, id))
                        },
                        onNavigateSearch = { q ->
                            if (isMobile && q.isEmpty()) {
                                switchMobileRootTab(MOBILE_BOTTOM_TABS[1])
                            } else {
                                navController.navigate(AppRoutes.search(q))
                            }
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
                        onNavigateDownloads = {
                            navController.navigate(AppRoutes.DOWNLOADS) { launchSingleTop = true }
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

                page(
                    route = AppRoutes.DETAIL,
                    arguments = listOf(
                        navArgument("sourceKey") { type = NavType.StringType; defaultValue = "" },
                        navArgument("vodId") { type = NavType.StringType; defaultValue = "" }
                    )
                ) { backStackEntry, back ->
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
                        onNavigateDownloads = {
                            navController.navigate(AppRoutes.DOWNLOADS) { launchSingleTop = true }
                        },
                        onBack = back
                    )
                }

                page(route = AppRoutes.VOD_PLAY) { _, back ->
                    VodPlayScreen(onBack = back)
                }

                page(route = AppRoutes.LIVE) { _, back ->
                    LivePlayScreen(
                        config = subscriptions.config,
                        onConfigure = { navController.navigate(AppRoutes.SETTINGS) { launchSingleTop = true } },
                        onBack = back
                    )
                }

                page(
                    route = AppRoutes.SEARCH,
                    arguments = listOf(
                        navArgument("query") { type = NavType.StringType; defaultValue = "" }
                    )
                ) { backStackEntry, back ->
                    val q = backStackEntry.arguments?.getString("query").orEmpty()
                    SearchScreen(
                        config = subscriptions.config,
                        initialQuery = q,
                        showBackButton = !(isMobile && q.isEmpty()),
                        onNavigateDetail = { sk, id ->
                            navController.navigate(AppRoutes.detail(sk, id))
                        },
                        onNavigateFastSearch = { kw ->
                            navController.navigate(AppRoutes.fastSearch(kw))
                        },
                        onBack = back
                    )
                }

                page(
                    route = AppRoutes.FAST_SEARCH,
                    arguments = listOf(
                        navArgument("keyword") { type = NavType.StringType; defaultValue = "" }
                    )
                ) { backStackEntry, back ->
                    val kw = backStackEntry.arguments?.getString("keyword").orEmpty()
                    FastSearchScreen(
                        config = subscriptions.config,
                        initialKeyword = kw,
                        onNavigateDetail = { sk, id ->
                            navController.navigate(AppRoutes.detail(sk, id))
                        },
                        onBack = back
                    )
                }

                page(route = AppRoutes.DOWNLOADS) { entry, back ->
                    val nested = remember(entry) { navController.previousBackStackEntry?.destination?.route != AppRoutes.HOME }
                    DownloadScreen(
                        showBackButton = !isMobile || nested,
                        onNavigateVodPlay = {
                            navController.navigate(AppRoutes.VOD_PLAY) { launchSingleTop = true }
                        },
                        onBack = back
                    )
                }

                page(route = AppRoutes.MOBILE_MINE) { _, _ ->
                    MobileMineScreen(
                        subscriptions = subscriptions,
                        onNavigateDetail = { sk, id ->
                            navController.navigate(AppRoutes.detail(sk, id))
                        },
                        onNavigateHistory = {
                            navController.navigate(AppRoutes.HISTORY) { launchSingleTop = true }
                        },
                        onNavigateCollect = {
                            navController.navigate(AppRoutes.COLLECT) { launchSingleTop = true }
                        },
                        onNavigateDownloads = {
                            switchMobileRootTab(MOBILE_BOTTOM_TABS[3])
                        },
                        onNavigateDrive = {
                            navController.navigate(AppRoutes.DRIVE) { launchSingleTop = true }
                        },
                        onNavigatePush = {
                            navController.navigate(AppRoutes.PUSH) { launchSingleTop = true }
                        },
                        onNavigateSettings = {
                            navController.navigate(AppRoutes.SETTINGS) { launchSingleTop = true }
                        }
                    )
                }

                page(route = AppRoutes.DRIVE) { _, back ->
                    DriveScreen(
                        onNavigateVodPlay = {
                            navController.navigate(AppRoutes.VOD_PLAY) { launchSingleTop = true }
                        },
                        onBack = back
                    )
                }

                page(route = AppRoutes.HISTORY) { _, back ->
                    HistoryScreen(
                        onNavigateDetail = { sk, id ->
                            navController.navigate(AppRoutes.detail(sk, id))
                        },
                        onBack = back
                    )
                }

                page(route = AppRoutes.COLLECT) { _, back ->
                    CollectScreen(
                        onNavigateDetail = { sk, id ->
                            navController.navigate(AppRoutes.detail(sk, id))
                        },
                        onBack = back
                    )
                }

                page(route = AppRoutes.PUSH) { _, back ->
                    PushScreen(
                        onNavigateVodPlay = {
                            navController.navigate(AppRoutes.VOD_PLAY) { launchSingleTop = true }
                        },
                        onBack = back
                    )
                }

                page(route = AppRoutes.APPS) { _, back ->
                    AppsScreen(onBack = back)
                }

                page(route = AppRoutes.SETTINGS) { _, back ->
                    SettingScreen(
                        subscriptions = subscriptions,
                        configureLive = remember { navController.previousBackStackEntry?.destination?.route == AppRoutes.LIVE },
                        onBack = back
                    )
                }
            }
        }

        if (showMobileBottomBar) {
            MobileBottomNavBar(
                currentRoute = currentRoute,
                activeDownloadCount = activeDownloadCount,
                accentColor = palette.primary,
                onSelectTab = { switchMobileRootTab(it) }
            )
        }
    }
    SubscriptionDialogs(subscriptions)
}

@Composable
private fun MobileBottomNavBar(
    currentRoute: String,
    activeDownloadCount: Int,
    accentColor: Color,
    onSelectTab: (MobileBottomTabItem) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xF210131C))
            .navigationBarsPadding()
    ) {
        HorizontalDivider(color = Color(0x26FFFFFF), thickness = 0.5.dp)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
        ) {
            MOBILE_BOTTOM_TABS.forEach { tab ->
                val isSelected = currentRoute.startsWith(tab.matchPrefix)
                val tint = if (isSelected) accentColor else Color(0x99FFFFFF)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .height(56.dp)
                        .clickable { onSelectTab(tab) }
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Box(contentAlignment = Alignment.TopEnd) {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.label,
                                tint = tint,
                                modifier = Modifier.size(22.dp)
                            )
                            if (tab.showDownloadBadge && activeDownloadCount > 0) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .offset(x = 8.dp, y = (-4).dp)
                                        .background(Color(0xFFFF5252), CircleShape)
                                        .padding(horizontal = 4.dp, vertical = 1.dp)
                                ) {
                                    Text(
                                        text = if (activeDownloadCount > 99) "99+" else activeDownloadCount.toString(),
                                        color = Color.White,
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = tab.label,
                            color = tint,
                            fontSize = 11.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                }
            }
        }
    }
}
