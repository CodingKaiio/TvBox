package com.quick.tvbox.viewmodel

import com.quick.tvbox.bean.Movie
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class SearchResultsTest {
    private fun video(site: String, title: String = "星 海", id: String = "1") = Movie.Video().apply {
        sourceKey = site
        this.id = id
        name = title
        type = "电视剧"
        year = 2024
    }

    @Test
    fun lateSitesAppendWithoutReorderingOrReplacingTheChosenDetailData() {
        val results = SearchResults()
        val a = video("a", "《星 海 Ａ》").apply { note = "更新至3集" }
        val b = video("b", "星海 a", "b-id").apply { type = "国产剧"; note = "更新至7集"; pic = "b-pic" }
        val other = video("a", "第二部", "2")
        val firstInB = video("b", "另一部")
        results.addSite("a", listOf(a, other))
        val firstKey = results.all.first().key
        results.addSite("empty", emptyList())
        results.addSite("b", listOf(firstInB, b))

        assertEquals(firstKey, results.all.first().key)
        assertEquals(listOf(a, other, firstInB), results.all.map { it.first })
        val options = results.all.first().sources
        assertEquals(listOf("更新至3集", "更新至7集"), options.map { it.note })
        assertSame(b, options[1])
        assertEquals(listOf("a", "b"), results.sites.map { it.key })
        assertEquals(listOf(firstInB, b), results.sites[1].items.map { it.sources.single() })
    }

    @Test
    fun differentYearsTypesVersionsAndSeasonsDoNotMerge() {
        val results = SearchResults()
        val videos = listOf(
            video("a"), video("b").apply { year = 2020 }, video("c").apply { year = 0 },
            video("d").apply { type = "剧情片" }, video("e", "星海 第二季"), video("f", "星海 第一季"),
            video("g").apply { note = "第 二 季 更新至4集" }, video("h").apply { note = "第一季 全10集" },
            video("i", "星海（剧场版）"), video("j", "星海 2"), video("k").apply { type = "短剧" },
            video("l").apply { type = "电影解说" }, video("m").apply { type = "动画片" },
            video("n").apply { type = "预告片" }
        )
        videos.forEach { results.addSite(it.sourceKey, listOf(it)) }
        assertEquals(videos, results.all.map { it.sources.single() })
    }

    @Test
    fun missingMetadataCannotBridgeConflictingFilmIdentities() {
        val results = SearchResults()
        val videos = listOf(
            video("a").apply { note = "HD" }, video("b").apply { note = "第9集" },
            video("c").apply { note = "2022年 HD" }, video("d").apply { note = "2021年 HD" },
            video("e").apply { area = "英国" }, video("f").apply { area = "日本" },
            video("g").apply { director = "导演甲" }, video("h").apply { director = "导演乙" },
            video("i", ""), video("j", " "), video("k").apply { tag = "folder" }
        )
        videos.forEach {
            it.year = 0
            it.type = null
            results.addSite(it.sourceKey, listOf(it))
        }
        assertEquals(videos, results.all.map { it.sources.single() })
    }

    @Test
    fun ambiguousSameSiteIdsAreNeverPairedEvenWhenTheOtherSiteArrivesFirst() {
        val a = video("a", id = "first")
        val a2 = video("a", id = "second")
        val b = video("b")
        for (sites in listOf(listOf(listOf(a, a2), listOf(b)), listOf(listOf(b), listOf(a, a2)))) {
            val results = SearchResults()
            sites.forEach { results.addSite(it.first().sourceKey, it) }
            assertEquals(sites.flatten(), results.all.map { it.sources.single() })
            assertEquals(3, results.all.distinctBy { it.key }.size)
        }
    }
}
