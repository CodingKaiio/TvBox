package com.quick.tvbox.data;

import android.database.sqlite.SQLiteException;

import androidx.annotation.NonNull;
import androidx.room.Room;
import androidx.room.RoomDatabase;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;

import com.quick.tvbox.base.App;


/**
 * 类描述:
 *
 * @author pj567
 * @since 2020/5/15
 */
public class AppDataManager {
    private static final int DB_FILE_VERSION = 3;
    private static final String DB_NAME = "tvbox";
    private static volatile AppDataManager manager;
    private static AppDataBase dbInstance;

    private AppDataManager() {
    }

    public static void init() {
        if (manager == null) {
            synchronized (AppDataManager.class) {
                if (manager == null) {
                    manager = new AppDataManager();
                }
            }
        }
    }

    static final Migration MIGRATION_1_2 = new Migration(1, 2) {
        @Override
        public void migrate(SupportSQLiteDatabase database) {
            try {
                //database.execSQL("ALTER TABLE sourceState ADD COLUMN tidSort TEXT");
                database.execSQL("CREATE TABLE IF NOT EXISTS `storageDrive` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT, `type` INTEGER NOT NULL, `configJson` TEXT)");
            } catch (SQLiteException e) {
                e.printStackTrace();
            }
        }
    };

    static final Migration MIGRATION_2_3 = new Migration(2, 3) {
        @Override
        public void migrate(SupportSQLiteDatabase database) {
            try {
                //database.execSQL("ALTER TABLE sourceState ADD COLUMN tidSort TEXT");
                database.execSQL("CREATE TABLE IF NOT EXISTS t_search (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, searchKeyWords TEXT)");
                //添加索引
                database.execSQL("CREATE INDEX IF NOT EXISTS index_t_search_searchKeyWords ON t_search (searchKeyWords)");

                /*database.execSQL("CREATE TABLE IF NOT EXISTS t_search_temp (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, searchKeyWords TEXT)");
                // Copy the data
                database.execSQL("INSERT INTO t_search_temp (id, searchKeyWords) SELECT id, searchKeyWords FROM t_search");
                // Remove the old table
                database.execSQL("DROP TABLE t_search");
                // Change the table name to the correct one
                database.execSQL("ALTER TABLE t_search_temp RENAME TO t_search");
                //添加索引
                database.execSQL("CREATE INDEX IF NOT EXISTS index_t_search_searchKeyWords ON t_search (searchKeyWords)");*/
            } catch (SQLiteException e) {
                e.printStackTrace();
            }
        }
    };
    static final Migration MIGRATION_3_4 = new Migration(3, 4) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try {
                database.execSQL(
                        "CREATE TABLE IF NOT EXISTS `vod_download` (" +
                                "`taskId` TEXT NOT NULL, " +
                                "`sourceKey` TEXT NOT NULL, " +
                                "`sourceName` TEXT NOT NULL, " +
                                "`vodId` TEXT NOT NULL, " +
                                "`vodName` TEXT NOT NULL, " +
                                "`vodPic` TEXT NOT NULL, " +
                                "`playFlag` TEXT NOT NULL, " +
                                "`episodeName` TEXT NOT NULL, " +
                                "`episodeIndex` INTEGER NOT NULL, " +
                                "`rawEpisodeUrl` TEXT NOT NULL, " +
                                "`resolvedMediaUrl` TEXT NOT NULL, " +
                                "`headersJson` TEXT NOT NULL, " +
                                "`streamType` INTEGER NOT NULL, " +
                                "`status` INTEGER NOT NULL, " +
                                "`downloadedBytes` INTEGER NOT NULL, " +
                                "`totalBytes` INTEGER NOT NULL, " +
                                "`completedSegments` INTEGER NOT NULL, " +
                                "`totalSegments` INTEGER NOT NULL, " +
                                "`progressPermille` INTEGER NOT NULL, " +
                                "`speedBytesPerSec` INTEGER NOT NULL, " +
                                "`saveDirPath` TEXT NOT NULL, " +
                                "`localPlayPath` TEXT NOT NULL, " +
                                "`errorMsg` TEXT NOT NULL, " +
                                "`createdAt` INTEGER NOT NULL, " +
                                "`updatedAt` INTEGER NOT NULL, " +
                                "PRIMARY KEY(`taskId`))"
                );
                database.execSQL("CREATE INDEX IF NOT EXISTS `index_vod_download_sourceKey_vodId` ON `vod_download` (`sourceKey`, `vodId`)");
                database.execSQL("CREATE INDEX IF NOT EXISTS `index_vod_download_status` ON `vod_download` (`status`)");
            } catch (SQLiteException e) {
                e.printStackTrace();
            }
        }
    };

    static String dbPath() {
        return DB_NAME + ".v" + DB_FILE_VERSION + ".db";
    }

    public static synchronized AppDataBase get() {
        if (manager == null) {
            throw new RuntimeException("AppDataManager is no init");
        }
        if (dbInstance == null) {
            dbInstance = builder(dbPath())
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                    .fallbackToDestructiveMigrationOnDowngrade()
                    .allowMainThreadQueries()
                    .build();
        }
        return dbInstance;
    }

    private static RoomDatabase.Builder<AppDataBase> builder(String name) {
        return Room.databaseBuilder(App.getInstance(), AppDataBase.class, name)
                .setJournalMode(RoomDatabase.JournalMode.TRUNCATE);
    }

    // 备份只关闭独立快照，不替换正在被 DAO、Flow 和下载服务持有的数据库。
    static AppDataBase createSnapshot(String name) {
        return builder(name).build();
    }
}
