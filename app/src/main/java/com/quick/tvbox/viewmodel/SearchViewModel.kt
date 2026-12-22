package com.quick.tvbox.viewmodel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import com.quick.tvbox.api.ApiConfig
import com.quick.tvbox.bean.Movie
import com.quick.tvbox.util.SearchHelper
import java.lang.ref.WeakReference

/** 每个导航栈条目只保留自身最近一次搜索，不跨页面共享结果或持有已替换的订阅。 */
internal class SearchViewModel : SourceViewModel() {
    private var cached: SearchSession? = null

    fun session(config: ApiConfig, word: String, quick: Boolean, requestId: Int): SearchSession {
        val keys = if (word.isBlank()) emptyList() else {
            val checked = SearchHelper.getSourcesForSearch(config)
            config.sourceBeanList.filter { it.key in checked && (!quick || it.isQuickSearch) }.map { it.key }
        }
        return cached?.takeIf {
            it.config.get() === config && it.word == word && it.quick == quick &&
                it.requestId == requestId && it.keys == keys
        } ?: SearchSession(config, word, quick, requestId, keys)
    }

    // 由 LaunchedEffect 持有任务。离开页面即取消，详情返回只补齐未完成站点。
    suspend fun resumeSearch(session: SearchSession) {
        cached = session
        val config = session.config.get() ?: return
        searchSites(config, session.pending.toList(), session.word, session.quick, session::complete)
    }
}

internal class SearchSession(
    config: ApiConfig,
    val word: String,
    val quick: Boolean,
    val requestId: Int,
    val keys: List<String>
) {
    val config = WeakReference(config)
    val pending = keys.toMutableSet()
    val results = SearchResults(mutableStateListOf(), mutableStateListOf())
    var remaining by mutableIntStateOf(pending.size)
        private set
    var failures by mutableIntStateOf(0)
        private set

    fun complete(key: String, videos: List<Movie.Video>?) {
        if (!pending.remove(key)) return
        if (videos == null) failures++ else results.addSite(key, videos)
        remaining = pending.size
    }
}
