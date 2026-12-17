package com.quick.tvbox.api

import com.google.gson.JsonParser
import com.quick.tvbox.util.live.TxtSubscribe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ClanAddressTest {
    private val local = "http://127.0.0.1:9982/"
    private val lan = "http://192.168.1.9:9978/file/"
    private fun paths(input: String) = ClanAddress(input, local)

    @Test fun localAddressesUseTheCurrentPortAndDoNotExposeKeys() {
        for (address in listOf("clan://localhost/", "CLAN://LOCALHOST/", "clan:///", "./", "file://", "file:///sdcard/", "/storage/emulated/0/")) {
            val config = paths(address + "TVBox/config.json;pk;secret")
            assertEquals("${local}file/TVBox/config.json", config.url)
            assertTrue(config.localFile)
        }
    }

    @Test fun localPathIsDecodedOnceAndKeepsPlusCharacters() {
        val root = File("build/storage").canonicalFile
        val config = paths("clan://localhost/配置+ 资源/a%2Bb%2520%23.json")
        assertEquals(File(root, "配置+ 资源/a+b%20#.json"), config.fileUnder(root))
        assertEquals("${local}file/a%2Bb.js?token=a+b", config.reference("../a+b.js?token=a+b"))
    }

    @Test fun rejectMissingFileAndEscapes() {
        for (input in listOf("clan://", "clan://host", "clan://localhost/", "clan://localhost/../private", "clan://localhost/..%2Fprivate")) {
            assertThrows(SubscriptionLoader.Failure::class.java) { paths(input).fileUnder(File("build/storage")) }
        }
    }

    @Test fun legacyReferencesAndExplicitServersDoNotMixHosts() {
        val config = paths("clan://192.168.1.9:9978/TVBox/cfg/main.json")
        assertFalse(config.localFile)
        assertEquals("${lan}TVBox/cfg/main.json", config.url)
        assertEquals("${lan}assets/lib.js", config.reference("clan://assets/lib.js"))
        assertEquals("${lan}live.txt", config.reference("clan://live.txt"))
        assertEquals("${lan}TVBox/a.json", config.reference("../a.json"))
        assertEquals("http://nas:8080/file/apps/a.jar", config.reference("clan://nas:8080/apps/a.jar"))
        assertEquals("http://box/file/x.json", paths("clan://box/x.json").url)
    }

    @Test fun rewriteNestedJsonAfterUnescapingAndPreserveJarMetadata() {
        val source = paths("clan://localhost/TVBox/cfg.json")
        val tree = JsonParser.parseString("""{
            "spider":"img+./spider.jar;md5;abc",
            "sites":[{"api":"clan:\/\/lib\/main.js","ext":{"urls":["./a.txt","clan://localhost/js/test.js"]}}],
            "proxy":"proxy://do=live&type=txt&ext=clan://TVBox/channels.txt",
            "other":"https://example.org/keep?q=./ref"
        }""").asJsonObject
        source.fixConfig(tree)
        assertEquals("img+${local}file/TVBox/spider.jar;md5;abc", tree["spider"].asString)
        val site = tree["sites"].asJsonArray[0].asJsonObject
        assertEquals("${local}file/lib/main.js", site["api"].asString)
        val urls = site["ext"].asJsonObject["urls"].asJsonArray
        assertEquals("${local}file/TVBox/a.txt", urls[0].asString)
        assertEquals("${local}file/js/test.js", urls[1].asString)
        assertTrue(tree["proxy"].asString.endsWith("ext=clan://TVBox/channels.txt"))
        assertEquals("https://example.org/keep?q=./ref", tree["other"].asString)
    }

    @Test fun decodedLivePathAndChannelLinesKeepRemoteRootAndLabels() {
        val source = paths("clan://192.168.1.9:9978/app/cfg.json")
        val playlist = paths(source.reference("clan://TVBox/live.txt"))
        assertEquals("${lan}TVBox/live.txt", playlist.url)
        val groups = linkedMapOf<String, LinkedHashMap<String, ArrayList<String>>>()
        val lines = "测试,#genre#\n一台,clan://TVBox/tv+1.mp4\$高清#clan://TVBox/tv2.mp4\n"
        TxtSubscribe.parse(groups, playlist.replaceEmbedded(lines), playlist.url)
        assertEquals(listOf("${lan}TVBox/tv%2B1.mp4\$高清", "${lan}TVBox/tv2.mp4"), groups["测试"]?.get("一台"))
        val m3u = "#EXTM3U\n#EXTINF:-1,二台\nclan://localhost/TVBox/tv.mp4\n"
        TxtSubscribe.parse(groups, paths("clan://localhost/a.m3u").replaceEmbedded(m3u), null)
        assertEquals(listOf("${local}file/TVBox/tv.mp4"), groups["未分组"]?.get("二台"))
    }

    @Test fun plainWebAndDocumentSourcesKeepTheirOwnRules() {
        val web = paths("https://example.org/list/api.json?target=123")
        assertEquals("https://example.org/list/a.js?x=1+2", web.reference("./a.js?x=1+2"))
        assertEquals("${local}file/TVBox/wall.jpg", web.reference("clan://localhost/TVBox/wall.jpg"))
        val doc = paths("content://documents/primary%3Aconfig.json")
        assertEquals("content://documents/primary%3Aconfig.json", doc.url)
        assertThrows(SubscriptionLoader.Failure::class.java) { doc.reference("./a.js") }
    }
}
