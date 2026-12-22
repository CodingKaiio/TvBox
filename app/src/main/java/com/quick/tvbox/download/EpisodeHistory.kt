package com.quick.tvbox.download

import android.net.Uri
import com.quick.tvbox.cache.DownloadTaskEntity
import com.quick.tvbox.data.AppDataManager
import com.quick.tvbox.util.MD5
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun episodeProgressKey(sourceKey: String, vodId: String?, flag: String, index: Int, url: String) =
    if (sourceKey.isEmpty() && url.isNotBlank()) "local_${Uri.encode(url)}" else "$sourceKey$vodId$flag$index"

// 已看和断点独立。播完会清除断点；重播、手动清断点不会抹掉已看记录。
internal fun watchedKey(progressHash: String) = "watched:$progressHash"

internal suspend fun watchedEpisodeIds(tasks: List<DownloadTaskEntity>): Set<String> = withContext(Dispatchers.IO) {
    val keys = tasks.filter { it.isCompleted }.associate { task ->
        val online = episodeProgressKey(task.sourceKey, task.vodId, task.playFlag, task.episodeIndex, task.rawEpisodeUrl)
        val local = episodeProgressKey("", null, "", 0, task.localPlayPath)
        task.taskId to listOf(online, local).map { watchedKey(MD5.string2MD5(it)) }
    }
    val watched = keys.values.flatten().distinct().chunked(500).flatMapTo(mutableSetOf()) {
        AppDataManager.get().cacheDao.existingKeys(it)
    }
    keys.filterValues { hashes -> hashes.any { it in watched } }.keys
}
