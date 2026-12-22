package com.quick.tvbox.ui.compose.screens

import androidx.lifecycle.MutableLiveData
import com.quick.tvbox.bean.Movie
import com.quick.tvbox.bean.MovieSort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeBrowseViewModelTest {
    private val owner = HomeBrowseViewModel()
    private val config = Any()
    private val site = owner.forSite(config, "site")
    private val sort = MovieSort.SortData("films", "电影")

    private fun request(): CategoryRequest {
        site.loadNext(site.category) { _, _ -> MutableLiveData() }
        return checkNotNull(site.category.request)
    }

    private fun movies(vararg ids: String) = Movie().apply {
        pagecount = 2
        videoList = ids.map { value -> Movie.Video().apply { id = value } }
    }

    @Test fun resumeRetainsPagesFiltersScrollAndInFlightRequest() {
        site.select(sort)
        site.filter("year", "2025")
        site.showFilterPanel = true
        site.finish(request(), movies("a", "b"))
        site.category.position.index = 1
        site.category.position.offset = 27
        val pending = request()

        val resumed = owner.forSite(config, "site")
        assertSame(sort, resumed.activeSort)
        assertTrue(resumed.showFilterPanel)
        assertEquals(mapOf("year" to "2025"), resumed.filters)
        assertEquals(1, resumed.category.position.index)
        assertEquals(27, resumed.category.position.offset)
        resumed.loadNext(resumed.category) { _, _ -> error("离页时已请求下一页") }
        resumed.finish(pending, movies("c"))
        resumed.finish(pending, movies("重复回调"))
        assertEquals(listOf("a", "b", "c"), resumed.category.videos.map { it.id })
        assertEquals(2, resumed.category.page)
        resumed.loadNext(resumed.category) { _, _ -> error("已到末页") }
    }

    @Test fun subscriptionSiteAndManualRefreshEachInvalidateState() {
        site.select(sort)
        site.enter("folder")
        val old = request()
        val newConfig = Any()
        val reloaded = owner.forSite(newConfig, "site")
        assertNotSame(site, reloaded)
        assertNull(reloaded.activeSort)
        assertFalse(reloaded.up())
        reloaded.finish(old, movies("stale"))
        assertTrue(reloaded.category.videos.isEmpty())
        val other = owner.forSite(newConfig, "other")
        assertNotSame(reloaded, other)
        assertNotSame(other, owner.forSite(newConfig, "other", refresh = true))
    }

    @Test fun parentRestoresInstantlyAndFilterChangeDropsStaleAncestors() {
        site.select(sort)
        site.enter("first")
        val first = site.category
        site.finish(request(), movies("folder2"))
        site.enter("second")
        val child = request()
        assertTrue(owner.forSite(config, "site").up())
        site.finish(child, movies("child"))
        assertSame(first, site.category)
        assertEquals("folder2", site.category.videos.single().id)
        site.enter("third")
        site.filter("type", "new")
        assertTrue(site.up())
        assertEquals("first", site.category.folderId)
        assertTrue(site.category.videos.isEmpty())
        assertTrue(site.up())
        assertNull(site.category.folderId)
        assertFalse(site.up())
    }

    @Test fun fastFilterSwitchUsesAnImmutableQueryAndIgnoresOldPage() {
        site.select(sort)
        site.enter("folder")
        site.filter("year", "2024")
        lateinit var snapshot: MovieSort.SortData
        val prior = site.category
        site.loadNext(prior) { query, _ -> snapshot = query; MutableLiveData() }
        site.filter("year", "2025")
        val fresh = request()
        site.finish(checkNotNull(prior.request), movies("old"))
        assertEquals("folder", snapshot.id)
        assertEquals("2024", snapshot.filterSelect["year"])
        assertSame(fresh, site.category.request)
        site.loadNext(prior) { _, _ -> error("已失效的分页回调") }
        site.finish(fresh, movies("new"))
        assertEquals("new", site.category.videos.single().id)
    }

    @Test fun timeoutRetainsLoadedPageAndRetriesOnlyMissingPage() {
        site.select(sort)
        site.finish(request(), movies("first"))
        val second = request()
        site.finish(second, null, timedOut = true)
        assertEquals(1, site.category.page)
        assertEquals("第 2 页加载超时", site.category.error)
        val retry = request()
        assertEquals(2, retry.page)
        site.finish(second, movies("late"))
        site.finish(retry, movies())
        assertNull(site.category.error)
        assertEquals("first", site.category.videos.single().id)
        assertEquals(2, site.category.pageCount)
    }

    @Test fun emptyRecommendationResultDoesNotForceReloadOnReturn() {
        assertTrue(site.needsSort(false))
        site.sorts = listOf(sort)
        assertFalse(site.needsSort(false))
        assertTrue(site.needsSort(true))
        site.sortRequest = MutableLiveData()
        assertFalse(site.needsSort(true))
        site.requestedRecommendations = true
        site.sortRequest = null
        assertFalse(owner.forSite(config, "site").needsSort(true))
    }
}
