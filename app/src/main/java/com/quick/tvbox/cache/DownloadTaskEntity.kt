package com.quick.tvbox.cache

import androidx.compose.runtime.Immutable
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 离线视频缓存任务持久化实体（同时支持 MP4/MKV/FLV 直链 Range 断点续传与 HLS M3U8 多分片 + AES-128 密钥本地化离线缓存）
 */
@Immutable
@Entity(
    tableName = "vod_download",
    indices = [
        Index(value = ["sourceKey", "vodId"]),
        Index(value = ["status"])
    ]
)
data class DownloadTaskEntity(
    @PrimaryKey
    val taskId: String,
    val sourceKey: String,
    val sourceName: String,
    val vodId: String,
    val vodName: String,
    val vodPic: String,
    val playFlag: String,
    val episodeName: String,
    val episodeIndex: Int,
    val rawEpisodeUrl: String,
    val resolvedMediaUrl: String = "",
    val headersJson: String = "",
    val streamType: Int = STREAM_UNKNOWN,
    val status: Int = STATUS_QUEUED,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val completedSegments: Int = 0,
    val totalSegments: Int = 0,
    val progressPermille: Int = 0, // 0..1000 => 0.0%..100.0%
    val speedBytesPerSec: Long = 0L,
    val saveDirPath: String = "",
    val localPlayPath: String = "",
    val errorMsg: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
) {
    companion object {
        const val STREAM_UNKNOWN = 0
        const val STREAM_DIRECT = 1
        const val STREAM_HLS = 2

        const val STATUS_QUEUED = 0
        const val STATUS_RESOLVING = 1
        const val STATUS_DOWNLOADING = 2
        const val STATUS_PAUSED = 3
        const val STATUS_COMPLETED = 4
        const val STATUS_FAILED = 5
    }

    val isCompleted: Boolean get() = status == STATUS_COMPLETED && localPlayPath.isNotEmpty()
    val isActive: Boolean get() = status == STATUS_QUEUED || status == STATUS_RESOLVING || status == STATUS_DOWNLOADING
    val progressFraction: Float get() = (progressPermille.coerceIn(0, 1000)) / 1000f
}
