package com.quick.tvbox.util

import com.quick.tvbox.bean.SourceBean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchHelperTest {
    private val sites = listOf("first", "second", "notSearchable").map { name ->
        SourceBean().apply {
            key = name
            setSearchable(if (name == "notSearchable") 0 else 1)
        }
    }

    @Test
    fun firstUncheckStartsFromAllSearchableSites() {
        val selection = SearchHelper.resolveSelection(null, sites)
        assertEquals(setOf("first", "second"), selection.keys)
        selection.remove("first")
        assertEquals(setOf("second"), SearchHelper.resolveSelection(selection, sites).keys)
    }

    @Test
    fun emptyOrObsoleteSavedSelectionsNeverFallBackToAll() {
        assertTrue(SearchHelper.resolveSelection(hashMapOf(), sites).isEmpty())
        val obsolete = hashMapOf("gone" to "1", "notSearchable" to "1")
        assertTrue(SearchHelper.resolveSelection(obsolete, sites).isEmpty())
    }
}
