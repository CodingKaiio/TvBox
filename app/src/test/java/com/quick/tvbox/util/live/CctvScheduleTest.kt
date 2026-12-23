package com.quick.tvbox.util.live

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CctvScheduleTest {
    @Test fun matchesAllTwentyOfficialEditionsOnly() {
        val json = JsonParser.parseString(File("src/main/assets/live.json").readText()).asJsonObject
        val ids = json.getAsJsonArray("lives")[0].asJsonObject.getAsJsonArray("channels").mapNotNull {
            CctvSchedule.channel(TxtSubscribe.livePage(it.asJsonObject.getAsJsonArray("urls")[0].asString))
        }
        assertEquals(20, ids.distinct().size)
        assertEquals("cctvjilu", ids[8])
        assertEquals("cctvchild", ids[13])
        assertEquals("cctv5plus", ids[17])
        assertNull(CctvSchedule.channel("https://tv.cctv.com.example.org/live/cctv1/"))
        assertNull(CctvSchedule.channel("https://tv.cctv.com/live/other/"))
    }

    @Test fun readsOfficialSecondsSortsAndSkipsBrokenOrMissingTimes() {
        val rows = CctvSchedule.parse("cctv1", """{"data":{"cctv1":{"list":[
            {"title":"下档","startTime":1798008155,"endTime":1798010400},
            {"title":"缺失"}, null, {"title":"无效","startTime":5,"endTime":4},
            {"title":"本档","startTime":1798005335,"endTime":1798008155}]}}}""")
        assertEquals(listOf("本档", "下档"), rows.map { it.title })
        assertEquals("13:55–14:42", rows.first().slot)
        val change = 1798008155000L
        assertTrue(rows.first().contains(change - 1))
        assertFalse(rows.first().contains(change))
        assertTrue(rows.last().contains(change))
    }

    @Test fun midnightInBeijingAndMissingSchedulesNeverImplyBroadcastRights() {
        val midnight = 16L * 3_600_000
        assertEquals("19700101", CctvSchedule.date(midnight - 1))
        assertEquals("19700102", CctvSchedule.date(midnight))
        assertEquals("23:59–00:01", CctvProgramme(midnight - 60_000, midnight + 60_000, "跨天").slot)
        for (response in listOf("{}", "unavailable", """{"data":{"cctv2":{"list":[]}}}""")) {
            assertTrue(CctvSchedule.parse("cctv1", response).isEmpty())
        }
    }
}
