package com.quick.tvbox.cache

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadTaskDao {

    @Query("SELECT * FROM vod_download ORDER BY createdAt DESC, episodeIndex ASC")
    fun observeAll(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM vod_download WHERE sourceKey = :sourceKey AND vodId = :vodId ORDER BY episodeIndex ASC")
    fun observeByVod(sourceKey: String, vodId: String): Flow<List<DownloadTaskEntity>>

    @Query("SELECT COUNT(*) FROM vod_download WHERE status IN (0, 1, 2)")
    fun observeActiveCount(): Flow<Int>

    @Query("SELECT * FROM vod_download ORDER BY createdAt ASC, episodeIndex ASC")
    fun getAll(): List<DownloadTaskEntity>

    @Query("SELECT * FROM vod_download WHERE taskId = :taskId LIMIT 1")
    fun getById(taskId: String): DownloadTaskEntity?

    @Query("SELECT * FROM vod_download WHERE sourceKey = :sourceKey AND vodId = :vodId ORDER BY episodeIndex ASC")
    fun getByVod(sourceKey: String, vodId: String): List<DownloadTaskEntity>

    @Query("SELECT * FROM vod_download WHERE status = 0 ORDER BY createdAt ASC, episodeIndex ASC")
    fun getQueuedTasks(): List<DownloadTaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(entity: DownloadTaskEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertAll(entities: List<DownloadTaskEntity>)

    @Query(
        """
        UPDATE vod_download
        SET status = :status,
            downloadedBytes = :downloadedBytes,
            totalBytes = :totalBytes,
            completedSegments = :completedSegments,
            totalSegments = :totalSegments,
            progressPermille = :progressPermille,
            speedBytesPerSec = :speedBytesPerSec,
            updatedAt = :updatedAt
        WHERE taskId = :taskId
        """
    )
    fun updateProgress(
        taskId: String,
        status: Int,
        downloadedBytes: Long,
        totalBytes: Long,
        completedSegments: Int,
        totalSegments: Int,
        progressPermille: Int,
        speedBytesPerSec: Long,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        """
        UPDATE vod_download
        SET status = :status,
            speedBytesPerSec = 0,
            errorMsg = :errorMsg,
            updatedAt = :updatedAt
        WHERE taskId = :taskId
        """
    )
    fun updateStatus(
        taskId: String,
        status: Int,
        errorMsg: String = "",
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        """
        UPDATE vod_download
        SET status = 3,
            speedBytesPerSec = 0,
            updatedAt = :updatedAt
        WHERE status IN (0, 1, 2)
        """
    )
    fun resetInFlightToPaused(updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM vod_download WHERE taskId = :taskId")
    fun deleteById(taskId: String)

    @Query("DELETE FROM vod_download WHERE sourceKey = :sourceKey AND vodId = :vodId")
    fun deleteByVod(sourceKey: String, vodId: String)

    @Query("DELETE FROM vod_download")
    fun deleteAll()
}
