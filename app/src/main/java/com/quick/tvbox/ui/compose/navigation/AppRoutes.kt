package com.quick.tvbox.ui.compose.navigation

import android.net.Uri
import com.quick.tvbox.bean.Movie
import com.quick.tvbox.bean.VodInfo

object AppRoutes {
    const val HOME = "home"
    const val DETAIL = "detail/{sourceKey}/{vodId}"
    const val VOD_PLAY = "vod_play"
    const val LIVE = "live"
    const val SEARCH = "search?query={query}"
    const val FAST_SEARCH = "fast_search?keyword={keyword}"
    const val DRIVE = "drive"
    const val HISTORY = "history"
    const val COLLECT = "collect"
    const val PUSH = "push"
    const val APPS = "apps"
    const val SETTINGS = "settings"
    const val DOWNLOADS = "downloads"
    const val MOBILE_MINE = "mobile_mine"

    fun detail(sourceKey: String, vodId: String): String {
        val encSource = Uri.encode(sourceKey.ifEmpty { "_empty_" })
        val encId = Uri.encode(vodId.ifEmpty { "_empty_" })
        return "detail/$encSource/$encId"
    }

    fun search(query: String = ""): String {
        return "search?query=${Uri.encode(query)}"
    }

    fun fastSearch(keyword: String): String {
        return "fast_search?keyword=${Uri.encode(keyword)}"
    }
}

/**
 * 内存级播放会话载荷仓库（避免复杂 VodInfo / 网盘播放列表在路由 URL 中序列化损耗或超长截断）
 */
object NavSessionStore {
    @Volatile
    var activeVodInfo: VodInfo? = null

    @Volatile
    var activeSourceKey: String = ""

    @Volatile
    var directPlayUrl: String? = null

    @Volatile
    var directPlayTitle: String? = null

    @Volatile
    var directPlayHeaders: Map<String, String>? = null

    @Volatile
    var directPlaySubtitle: String? = null

    @Volatile
    var pendingVodTitle: String = ""

    @Volatile
    var pendingVodPic: String = ""

    @Volatile
    var cachedSearchQuery: String = ""

    @Volatile
    var cachedSearchResults: List<Movie.Video> = emptyList()

    @Volatile
    var cachedFastSearchWord: String = ""

    @Volatile
    var cachedFastSearchHits: List<Movie.Video> = emptyList()

    fun prepareDetailHint(title: String?, pic: String?) {
        pendingVodTitle = title?.trim().orEmpty()
        pendingVodPic = pic?.trim().orEmpty()
    }

    fun prepareVodPlay(sourceKey: String, vodInfo: VodInfo) {
        activeSourceKey = sourceKey
        activeVodInfo = vodInfo
        directPlayUrl = null
        directPlayTitle = null
        directPlayHeaders = null
        directPlaySubtitle = null
    }

    fun prepareDirectPlay(
        url: String,
        title: String = "直链播放",
        headers: Map<String, String>? = null,
        subtitleUrl: String? = null
    ) {
        activeVodInfo = null
        activeSourceKey = ""
        directPlayUrl = url
        directPlayTitle = title
        directPlayHeaders = headers
        directPlaySubtitle = subtitleUrl
    }
}
