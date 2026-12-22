package com.quick.tvbox.download

import com.quick.tvbox.cache.DownloadTaskEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files

class OfflineFilesTest {
    @get:Rule val files = TemporaryFolder()

    // 固定旧版 string2MD5("source|7|高清|0")，不能改成 UTF-8 摘要。
    private val task = DownloadTaskEntity(
        taskId = "78b1c9730dc7e5203022004d5c66eb89", sourceKey = "source", sourceName = "站点",
        vodId = "7", vodName = "影片", vodPic = "", playFlag = "高清", episodeName = "第1集",
        episodeIndex = 0, rawEpisodeUrl = "spider://episode"
    )

    private fun File.fixture(name: String) = resolve(name).apply {
        parentFile!!.mkdirs()
        writeText(name)
    }

    private fun File.link(target: File) = Files.createSymbolicLink(toPath(), target.toPath()).toFile()

    private fun reject(root: File, record: DownloadTaskEntity = task) {
        assertThrows(IOException::class.java) { OfflineFiles.taskDirectory(root, record) }
        assertFalse(OfflineFiles.deleteTaskFiles(root, record))
    }

    @Test fun legacyEmptyPathsUseOnlyTheDerivedDirectoryWithoutCreatingIt() {
        val root = files.newFolder("offline_downloads")
        val dir = root.resolve(task.taskId)
        assertEquals(dir, OfflineFiles.taskDirectory(root, task))
        assertFalse(dir.exists())
        assertTrue(OfflineFiles.deleteTaskFiles(root, task))
        dir.fixture("video.mp4.part")
        dir.fixture("video.mp4.part.validator")
        assertTrue(OfflineFiles.deleteTaskFiles(root, task))
        assertFalse(dir.exists())
        assertTrue(root.isDirectory)
    }

    @Test fun deletesOnlyOneEpisodeIncludingHlsAndPartialFilesAndConfirmsAbsence() {
        val root = files.newFolder("缓存 1", "offline_downloads")
        val dir = root.resolve(task.taskId)
        val other = root.fixture("7d94dda7ea2418450e63438cbb8bcf16/video.mp4")
        val index = dir.fixture("local_index.m3u8")
        listOf("seg_00000.ts", "seg_00001.ts.tmp", "key_0.key", "init_0.mp4", "sub/index.tmp").forEach { dir.fixture(it) }
        for (path in listOf(index.toURI().toASCIIString(), index.absolutePath)) {
            dir.fixture(index.name)
            val record = task.copy(saveDirPath = dir.absolutePath, localPlayPath = path)
            assertEquals(dir, OfflineFiles.taskDirectory(root, record))
            repeat(2) { assertTrue(OfflineFiles.deleteTaskFiles(root, record)) }
            assertFalse(dir.exists())
            assertTrue(other.isFile)
        }
    }

    @Test fun neverTrustsTheRecordToChooseADifferentTarget() {
        val root = files.newFolder("offline_downloads")
        val dir = root.resolve(task.taskId)
        val video = dir.fixture("video.mp4")
        val sibling = root.fixture("7d94dda7ea2418450e63438cbb8bcf16/video.mp4")
        val external = files.newFile("other.mp4")
        reject(root, task.copy(taskId = sibling.parentFile!!.name))
        reject(root, task.copy(episodeIndex = 1))
        reject(root, task.copy(taskId = "../other.mp4"))
        for (path in listOf(root.path, sibling.parent, external.parent, "../${dir.name}", "$dir/../${dir.name}")) {
            reject(root, task.copy(saveDirPath = path!!))
        }
        for (path in listOf(external.path, sibling.toURI().toString(), "$dir/..", "$dir/../other.mp4",
            "${dir.toURI()}%2E%2E", "file://server$video", "file://%invalid", "video.mp4", "https://test/video")) {
            reject(root, task.copy(localPlayPath = path))
        }
        assertTrue(listOf(video, sibling, external).all { it.isFile })
    }

    @Test fun unavailableStorageOrFallbackRootDoesNotCountAsDeletion() {
        val offline = files.root.resolve("missing")
        val fallback = files.newFolder("fallback")
        val previous = offline.resolve(task.taskId)
        reject(offline)
        reject(files.newFile("not-a-directory"))
        reject(fallback, task.copy(saveDirPath = previous.path))
        reject(fallback, task.copy(localPlayPath = previous.resolve("video.mp4").toURI().toString()))
        val notDir = fallback.fixture(task.taskId)
        reject(fallback)
        assertTrue(notDir.isFile)
        assertFalse(offline.exists())
    }

    @Test fun rootTaskAndDanglingLinksAreNotValidEvenWhenTheyStayOnTheSameVolume() {
        val root = files.newFolder("offline_downloads")
        val target = root.fixture("sibling/video.mp4")
        val alias = files.root.resolve("alias").link(root)
        reject(alias)
        assertThrows(IOException::class.java) { OfflineFiles.listFiles(alias, alias) }
        root.resolve(task.taskId).link(target.parentFile!!)
        reject(root)
        val other = files.newFolder("second")
        other.resolve(task.taskId).link(other.resolve("missing"))
        reject(other)
        assertTrue(target.isFile)
    }

    @Test fun detectsLinkedTemporaryFilesBeforeDeletingAnyValidFiles() {
        val root = files.newFolder("offline_downloads")
        val dir = root.resolve(task.taskId)
        val video = dir.fixture("video.mp4")
        val target = files.newFile("outside.mp4")
        dir.resolve("video.mp4.part").link(target)
        reject(root)
        assertTrue(video.isFile)
        assertTrue(target.isFile)

        val second = files.newFolder("second")
        val nested = second.resolve(task.taskId).fixture("nested/seg_00000.ts")
        nested.parentFile!!.resolve("dangling").link(second.resolve("missing"))
        reject(second)
        assertTrue(nested.isFile)
    }

    @Test fun browserShowsOnlyRealChildrenAndRejectsEscapesAndUnreadableDirectories() {
        val root = files.newFolder("offline_downloads")
        val video = root.fixture("z/video.mp4")
        val dir = video.parentFile!!
        val sibling = files.newFolder("offline_downloads_old")
        val alias = root.resolve("alias").link(dir)
        root.resolve("linked.mp4").link(video)
        val b = root.fixture("b")
        val a = root.fixture("a")
        assertEquals(listOf(dir, a, b), OfflineFiles.listFiles(root, root))
        assertEquals(listOf(video), OfflineFiles.listFiles(root, dir))
        for (bad in listOf(alias, sibling, root.parentFile!!, dir.resolve(".."), root.resolve("missing"), video)) {
            assertThrows(IOException::class.java) { OfflineFiles.listFiles(root, bad) }
        }
    }
}
