package com.quick.tvbox.viewmodel

import com.quick.tvbox.bean.Movie
import java.text.Normalizer
import java.util.Locale

/** 首次命中的站点只决定展示顺序和卡片标识，不代表默认播放源。 */
internal data class SearchGroup(val sources: List<Movie.Video>) {
    val first: Movie.Video get() = sources.first()
    val key = "${first.sourceKey.length}:${first.sourceKey}${first.id}"
}

internal data class SearchSite(val key: String, val items: List<SearchGroup>)

/** 每个 SearchSession 一份。上游每站仅交付一次，已按站内 ID 去重并写入 sourceKey。 */
internal class SearchResults(
    private val grouped: MutableList<SearchGroup> = mutableListOf(),
    private val bySite: MutableList<SearchSite> = mutableListOf()
) {
    private val positions = mutableMapOf<FilmIdentity, Int>()
    val all: List<SearchGroup> get() = grouped
    val sites: List<SearchSite> get() = bySite

    fun addSite(key: String, videos: List<Movie.Video>) {
        if (videos.isEmpty()) return
        val rows = videos.map { SearchGroup(listOf(it)) }
        bySite.add(SearchSite(key, rows)) // 单站保留原始顺序、海报、备注和详情入口。
        val identities = videos.map { it.identity() }
        val counts = identities.groupingBy { it }.eachCount()
        val additions = mutableListOf<SearchGroup>()
        rows.forEachIndexed { index, row ->
            // 同站多个 ID 无法判定哪一个与外站对应，全部单列，不按返回顺序猜测配对。
            val identity = identities[index]?.takeIf { counts[it] == 1 }
            val position = identity?.let { positions[it] }
            if (position == null) {
                if (identity != null) positions[identity] = grouped.size + additions.size
                additions.add(row)
            } else {
                grouped[position] = SearchGroup(grouped[position].sources + row.first)
            }
        }
        grouped.addAll(additions)
    }
}

private data class FilmIdentity(
    val title: String,
    val year: Int,
    val kind: String,
    val season: String?,
    val area: String,
    val director: String,
    val leadActor: String
)

private val spaces = Regex("\\s+")
private val hanSpace = Regex("(?<=[一-龥]) (?=[一-龥])")
private val yearHint = Regex("(?<!\\d)(?:19|20)\\d{2}(?![\\d集话期])")
private val seasonHint = Regex("第[零〇一二两三四五六七八九十百0-9]+[季部篇]|(?:season|s)\\d+")
private val episodeHint = Regex("\\d+(?:集|话)|连载")
private val movieType = Regex("(?:动作|喜剧|爱情|科幻|恐怖|剧情|战争|犯罪|悬疑|惊悚|冒险|奇幻|灾难|武侠)片")
private val nameSeparator = Regex("[,、/;|]")

private fun String?.normalized(): String = if (isNullOrBlank()) "" else
    Normalizer.normalize(this, Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT).replace(spaces, " ")

private fun Movie.Video.identity(): FilmIdentity? {
    // 不去掉标题中的数字、季/部、版本或括号内容。未知年份/类型不作为通配符。
    val title = name.normalized().removeSurrounding("《", "》").trim().replace(hanSpace, "")
    if (title.isBlank() || tag == "folder") return null
    val remarks = note.normalized().replace(" ", "")
    val category = type.normalized()
    val kind = when {
        category.contains("短剧") -> "短剧"
        category.contains("纪录") -> "纪录片"
        category.contains("综艺") -> "综艺"
        category.endsWith("电影") || movieType.matches(category) || category == "movie" -> "电影"
        category.endsWith("动漫") || category.endsWith("番剧") -> "动漫"
        category.endsWith("剧") || category == "tv" || category == "series" -> "剧集"
        category.isBlank() && episodeHint.containsMatchIn(remarks) -> "剧集"
        else -> category
    }
    return FilmIdentity(
        title, year.takeIf { it > 0 } ?: yearHint.find(remarks)?.value?.toInt() ?: 0,
        kind, seasonHint.find(remarks)?.value, area.normalized(), director.normalized(),
        actor.normalized().split(nameSeparator, limit = 2).first().trim()
    )
}
