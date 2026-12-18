package com.quick.tvbox.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class FileUtilsTest {
    @get:Rule val files = TemporaryFolder()

    private fun File.fixture(path: String): File = resolve(path).apply {
        parentFile!!.mkdirs()
        writeText(path)
    }

    @Test fun cleansOnlyTemporaryChildrenOnBothVolumes() {
        val jars = files.newFolder("files").fixture("spider.jar")
        val downloaded = files.newFolder("externalFiles").fixture("offline_downloads/show/1.mp4")
        for (root in listOf(files.newFolder("cache"), files.newFolder("externalCache"))) {
            val protected = listOf("catvod_csp/a.dex", "catvod_jsapi/sub/jsapi.jar", "offline_downloads/1.mp4",
                "thunder/offline_downloads/second.ts").map { root.fixture(it) }
            val temp = listOf("catvod_csp_old/a.dex", "exo-video-cache/0/1.exo", "thunder/file.tmp",
                "qjscache_a.js", "jpali/Downloads/movie", "ijkcaches/item", "zimu/temp.srt").map { root.fixture(it) }

            repeat(2) { FileUtils.cleanTemporaryFiles(root) { false } }

            assertTrue(root.isDirectory)
            protected.forEach { assertEquals(it.relativeTo(root).path, it.readText()) }
            temp.forEach { assertFalse(it.exists()) }
            assertFalse(root.resolve("exo-video-cache").exists())
        }
        assertTrue(jars.isFile)
        assertTrue(downloaded.isFile)
        FileUtils.cleanTemporaryFiles(null) { error("externalCacheDir unavailable") }
    }

    @Test fun activeCachesUseEvictorsInsteadOfDeletingTheirIndices() {
        val root = files.newFolder("cache")
        val indices = listOf("image_cache/journal", "dohcache/journal", "exo-video-cache/1.uid").map { root.fixture(it) }
        val dex = root.fixture("catvod_csp/a.dex")
        val stale = root.fixture("unused/file")
        val handled = mutableSetOf<String>()

        FileUtils.cleanTemporaryFiles(root) { dir ->
            handled += dir.name
            dir.name != "unused"
        }

        assertEquals(setOf("image_cache", "dohcache", "exo-video-cache", "unused"), handled)
        indices.forEach { assertTrue(it.isFile) }
        assertTrue(dex.isFile)
        assertFalse(stale.exists())
    }

    @Test fun neverFollowsNestedOrRootLinks() {
        val root = files.newFolder("cache")
        val dex = root.fixture("catvod_jsapi/1.dex")
        val offline = files.newFolder("files").fixture("offline_downloads/show/1.ts")
        val nested = root.resolve("tmp").apply { mkdir() }
        Files.createSymbolicLink(nested.resolve("alias").toPath(), dex.parentFile!!.toPath())
        Files.createSymbolicLink(root.resolve("thunder").toPath(), offline.parentFile!!.toPath())
        val alias = Files.createSymbolicLink(files.root.resolve("externalCache").toPath(), offline.parentFile!!.toPath())

        FileUtils.cleanTemporaryFiles(root) { false }
        FileUtils.cleanTemporaryFiles(alias.toFile()) { false }

        assertTrue(dex.isFile)
        assertTrue(offline.isFile)
    }
}
