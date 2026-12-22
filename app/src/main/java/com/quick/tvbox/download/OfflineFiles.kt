package com.quick.tvbox.download

import com.quick.tvbox.cache.DownloadTaskEntity
import com.quick.tvbox.util.MD5
import java.io.File
import java.io.IOException
import java.net.URI

/** 仅在 IO 线程使用；删除前由队列停止并等待该集的写入任务。 */
internal object OfflineFiles {
    fun buildTaskId(sourceKey: String, vodId: String, playFlag: String, episodeIndex: Int): String =
        MD5.string2MD5("$sourceKey|$vodId|$playFlag|$episodeIndex")

    /** 允许尚未创建的单集目录；恢复下载前也要排除指向别处的 .part、分片等。 */
    fun taskDirectory(root: File, task: DownloadTaskEntity): File = Root(root).inspect(task).directory

    /** 只列出直接子项，不让链接成为浏览入口。目录不可用与空目录必须可区分。 */
    fun listFiles(root: File, dir: File): List<File> {
        val boundary = Root(root)
        if (!boundary.accepts(dir)) unsafe()
        val folders = mutableListOf<File>()
        val files = mutableListOf<File>()
        for (entry in dir.children()) {
            if (!boundary.accepts(entry)) continue
            when {
                entry.isDirectory -> folders.add(entry)
                entry.isFile -> files.add(entry)
            }
        }
        folders.sortBy { it.name }
        files.sortBy { it.name }
        return folders + files
    }

    /** 预检整个任务后自底向上逐项删除。任一项不安全、删除失败或卷不可读，都保留数据库记录。 */
    fun deleteTaskFiles(root: File, task: DownloadTaskEntity): Boolean = try {
        val boundary = Root(root)
        val snapshot = boundary.inspect(task)
        root.canWrite() && snapshot.entries.asReversed().all { boundary.accepts(it) && it.delete() } &&
            boundary.confirmAbsent(snapshot.directory)
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private data class Snapshot(val directory: File, val entries: List<File>)

    private class Root(private val root: File) {
        // 与 FileUtils 一致，允许系统提供的父路径别名，但不能替换下载根或根以下的任何一级。
        private val expected = File(root.parentFile?.canonicalFile ?: unsafe(), root.name)

        init {
            if (!root.isAbsolute || root.normalize() != root || !accepts(root) ||
                !root.isDirectory || !root.canRead() || !root.canExecute()
            ) throw IOException("离线缓存目录不可用")
        }

        fun accepts(file: File): Boolean {
            if (file == root) return file.canonicalFile == expected
            val prefix = root.path + File.separator
            return file.path.startsWith(prefix) && file.canonicalFile == File(expected, file.path.removePrefix(prefix))
        }

        // exists() 对断链、权限错误同样返回 false；同时要求能从原根目录确认该名称不存在。
        fun confirmAbsent(dir: File): Boolean = accepts(root) && !dir.exists() &&
            root.list()?.contains(dir.name) == false

        fun inspect(task: DownloadTaskEntity): Snapshot {
            val id = buildTaskId(task.sourceKey, task.vodId, task.playFlag, task.episodeIndex)
            if (task.taskId != id || task.episodeIndex < 0) unsafe()
            val dir = File(root, id)
            if (task.saveDirPath.isNotEmpty() && File(task.saveDirPath) != dir) unsafe()
            val player = task.localPlayPath.takeIf { it.isNotEmpty() }?.let { path ->
                val file = try {
                    if (path.startsWith("file:")) File(URI.create(path)) else File(path)
                } catch (e: IllegalArgumentException) {
                    throw IOException("离线播放路径无效", e)
                }
                if (file.parentFile != dir || file.name == "." || file.name == ".." || '\u0000' in file.name) unsafe()
                file
            }
            if (confirmAbsent(dir)) return Snapshot(dir, emptyList())

            val entries = arrayListOf(dir)
            var index = 0
            while (index < entries.size) {
                val entry = entries[index++]
                if (!accepts(entry)) unsafe()
                if (entry.isDirectory) {
                    if (entry == player) unsafe()
                    entries.addAll(entry.children())
                } else if (entry == dir || !entry.isFile) unsafe()
            }
            return Snapshot(dir, entries)
        }
    }

    private fun File.children(): Array<File> = listFiles() ?: throw IOException("无法读取缓存目录")

    private fun unsafe(): Nothing = throw IOException("离线缓存路径不安全，已停止操作")
}
