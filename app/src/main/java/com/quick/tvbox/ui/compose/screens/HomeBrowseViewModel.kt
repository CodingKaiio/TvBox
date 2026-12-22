package com.quick.tvbox.ui.compose.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.LiveData
import androidx.lifecycle.ViewModel
import com.quick.tvbox.bean.AbsSortXml
import com.quick.tvbox.bean.AbsXml
import com.quick.tvbox.bean.Movie
import com.quick.tvbox.bean.MovieSort

/** 只属于首页导航条目。海报、筛选和请求不写入 Bundle，也不持有界面或观察者。 */
internal class HomeBrowseViewModel : ViewModel() {
    private var retained: HomeSiteState? = null
    var history by mutableStateOf<List<Movie.Video>>(emptyList())
    var hot by mutableStateOf<List<Movie.Video>>(emptyList())
    var hotDay: String? = null

    fun forSite(config: Any, key: String, refresh: Boolean = false): HomeSiteState {
        val previous = retained
        // 同地址重新订阅也是新配置，不能仅比较 URL 或站点 key。
        if (!refresh && previous != null && previous.config === config && previous.key == key) return previous
        return HomeSiteState(config, key).also { retained = it }
    }
}

internal class HomeSiteState(val config: Any, val key: String) {
    var sorts by mutableStateOf<List<MovieSort.SortData>>(emptyList())
    var recommendations by mutableStateOf<List<Movie.Video>>(emptyList())
    var sortRequest by mutableStateOf<LiveData<AbsSortXml>?>(null)
    var sortStartedNanos = 0L
    var siteError by mutableStateOf<String?>(null)
    var requestedRecommendations = false
    val dashboard = HomeGridPosition()
    var activeSort by mutableStateOf<MovieSort.SortData?>(null)
        private set
    var filters by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    var showFilterPanel by mutableStateOf(false)
    var category by mutableStateOf(HomeCategory())
        private set
    private val parents = mutableListOf<String?>()
    private var cachedParent: HomeCategory? = null

    fun needsSort(showRecommendations: Boolean): Boolean {
        if (key.isEmpty() || sortRequest != null || siteError != null) return false
        return sorts.isEmpty() || (showRecommendations && recommendations.isEmpty() && !requestedRecommendations)
    }

    fun select(sort: MovieSort.SortData?) {
        activeSort = sort?.takeUnless { it.id == "my0" }
        filters = activeSort?.filterSelect.orEmpty().toMap()
        showFilterPanel = false
        parents.clear()
        cachedParent = null
        category = HomeCategory()
    }

    fun filter(name: String, value: String) {
        val sort = activeSort ?: return
        if (filters[name].orEmpty() == value) return
        filters = if (value.isEmpty()) filters - name else filters + (name to value)
        sort.filterSelect = HashMap(filters)
        cachedParent = null
        category = HomeCategory(category.folderId)
    }

    fun enter(folderId: String) {
        parents.add(category.folderId)
        // 只保留直接父目录的一份列表；更深层的路径只存 ID，避免目录越深内存越大。
        cachedParent = category
        category = HomeCategory(folderId)
    }

    fun up(): Boolean {
        if (parents.isEmpty()) return false
        val parent = parents.removeAt(parents.lastIndex)
        category = cachedParent ?: HomeCategory(parent)
        cachedParent = null
        return true
    }

    fun loadNext(target: HomeCategory, load: (MovieSort.SortData, Int) -> LiveData<AbsXml>) {
        val sort = activeSort ?: return
        if (target !== category || target.request != null || target.page >= target.pageCount) return
        // 异步爬虫只读本次请求快照，不与下一次筛选共享可变 Map。
        val query = MovieSort.SortData(target.folderId ?: sort.id, sort.name).apply {
            filters = sort.filters
            filterSelect = HashMap(this@HomeSiteState.filters)
            flag = sort.flag
        }
        val page = target.page + 1
        target.error = null
        target.request = CategoryRequest(page, load(query, page))
    }

    fun finish(request: CategoryRequest, movie: Movie?, timedOut: Boolean = false) {
        val target = category
        if (target.request !== request) return
        target.request = null
        if (movie == null) {
            target.error = "第 ${request.page} 页加载" + if (timedOut) "超时" else "失败"
            return
        }
        val items = movie.videoList.orEmpty()
        items.forEach { if (it.sourceKey.isNullOrEmpty()) it.sourceKey = key }
        target.videos.addAll(items)
        target.page = request.page
        target.pageCount = when {
            items.isEmpty() -> target.page
            movie.pagecount > 0 -> movie.pagecount
            items.size >= 15 -> target.page + 1
            else -> target.page
        }
    }
}

internal class HomeGridPosition {
    var index = 0
    var offset = 0
    var returnFocus: Int? = null
}

internal class HomeCategory(val folderId: String? = null) {
    val position = HomeGridPosition()
    val videos = mutableStateListOf<Movie.Video>()
    var page = 0
    var pageCount = 1
    var error by mutableStateOf<String?>(null)
    var request by mutableStateOf<CategoryRequest?>(null)
}

internal class CategoryRequest(val page: Int, val result: LiveData<AbsXml>) {
    val startedNanos = System.nanoTime()
}
