package com.quick.tvbox.data;

import androidx.room.Database;
import androidx.room.RoomDatabase;

import com.quick.tvbox.cache.Cache;
import com.quick.tvbox.cache.CacheDao;
import com.quick.tvbox.cache.DownloadTaskDao;
import com.quick.tvbox.cache.DownloadTaskEntity;
import com.quick.tvbox.cache.SearchDao;
import com.quick.tvbox.cache.SearchHistory;
import com.quick.tvbox.cache.StorageDrive;
import com.quick.tvbox.cache.StorageDriveDao;
import com.quick.tvbox.cache.VodCollect;
import com.quick.tvbox.cache.VodCollectDao;
import com.quick.tvbox.cache.VodRecord;
import com.quick.tvbox.cache.VodRecordDao;


/**
 * 类描述:
 *
 * @author pj567
 * @since 2020/5/15
 */
@Database(
        entities = {
                Cache.class,
                VodRecord.class,
                VodCollect.class,
                StorageDrive.class,
                SearchHistory.class,
                DownloadTaskEntity.class
        },
        version = 4
)
public abstract class AppDataBase extends RoomDatabase {
    public abstract CacheDao getCacheDao();

    public abstract VodRecordDao getVodRecordDao();

    public abstract VodCollectDao getVodCollectDao();

    public abstract StorageDriveDao getStorageDriveDao();

    public abstract SearchDao getSearchDao();

    public abstract DownloadTaskDao getDownloadTaskDao();
}
