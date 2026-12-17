package com.quick.tvbox.data

import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.graphics.BitmapFactory
import android.os.Environment
import android.util.Base64
import android.util.JsonReader
import android.util.JsonToken
import androidx.sqlite.db.SupportSQLiteDatabase
import com.orhanobut.hawk.Hawk
import org.json.JSONObject
import java.io.File
import java.io.InputStreamReader
import java.security.DigestInputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** 仅从 IO 线程调用。外部存储中的存档不可信，绝不作为应用的 Room 数据库打开。 */
internal object LocalBackup {
    private val root get() = File(Environment.getExternalStorageDirectory(), "tvbox_backup")
    private val files = setOf("sqlite", "hawk", "wp", "manifest.json")
    // 各版新增的表。历史版本已有表的字段未变；不迁入设备路径、下载请求头和序列化缓存。
    private val userTables = mapOf("vodRecord" to 1, "vodCollect" to 1, "storageDrive" to 2, "t_search" to 3)
    private val schema = userTables + mapOf("cache" to 1, "vod_download" to 4)
    // Hawk 2 会按存档中声明的类名反射加载类型，只允许应用实际使用的值类型。
    private val hawkType = Regex("""(?:java\.lang\.(?:String|Boolean|Integer|Long|Double|Float))?#(?:java\.util\.HashMap|java\.lang\.String)?#[0-3]V""")

    @Synchronized
    fun list(): List<String> {
        val dir = root
        if (!dir.exists()) return emptyList()
        return (dir.listFiles() ?: error("无法读取备份目录，请检查存储权限"))
            .filter { !it.name.startsWith('.') && it.isDirectory && (File(it, "sqlite").isFile || File(it, "hawk").isFile) }
            .map { it.name }.sortedDescending().take(10)
    }

    private fun archive(name: String): File {
        val dir = File(root, name)
        check(dir.isDirectory && dir.name == name && !name.startsWith('.') && dir.canonicalFile == File(root.canonicalFile, name)) {
            "存档路径无效"
        }
        return dir
    }

    @Synchronized
    fun delete(name: String) {
        val dir = archive(name)
        val entries = dir.listFiles() ?: error("无法读取存档")
        check(entries.all { it.isFile && it.name in files }) { "目录包含其他文件，请手动删除" }
        check(entries.all { it.delete() } && dir.delete()) { "无法删除存档" }
    }

    @Synchronized
    fun create(context: Context): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss_SSS", Locale.US).format(Date()) + "_v2"
        val destination = File(root, stamp)
        val pending = File(root, ".pending-${UUID.randomUUID()}")
        val dbName = "backup-${UUID.randomUUID()}.db"
        val dbFile = context.getDatabasePath(dbName)
        check(pending.mkdirs()) { "无法创建备份目录，请检查存储权限" }
        try {
            val live = AppDataManager.get()
            val prefs = context.getSharedPreferences("Hawk2", Context.MODE_PRIVATE)
            val settings = prefs.strings()
            val snapshot = AppDataManager.createSnapshot(dbName)
            try {
                // 仅在本地复制记录期间持有事务，慢速外部存储不阻塞下载进度写入。
                snapshot.runInTransaction {
                    val target = snapshot.openHelper.writableDatabase
                    live.runInTransaction {
                        val source = live.openHelper.readableDatabase
                        copyRecords(source.version, target) { source.query(it) }
                    }
                }
            } finally {
                snapshot.close()
            }
            check(settings == prefs.all) { "配置正在更新，请稍后重试" }
            openChecked(dbFile).close()
            val hashes = mutableMapOf("sqlite" to dbFile.copyChecked(File(pending, "sqlite")))
            val hawk = File(pending, "hawk")
            hawk.writeMap(settings)
            hashes["hawk"] = hawk.sha256()
            val wallpaper = File(context.filesDir, "wp")
            if (wallpaper.exists()) hashes["wp"] = wallpaper.copyChecked(File(pending, "wp"))
            File(pending, "manifest.json").writeMap(hashes)
            check(!destination.exists() && pending.renameTo(destination)) { "无法保存完整存档" }
            return stamp
        } finally {
            context.deleteDatabase(dbName)
            files.forEach { File(pending, it).delete() }
            pending.delete()
        }
    }

    @Synchronized
    fun restore(context: Context, name: String) {
        val source = archive(name)
        val stage = File(context.filesDir, ".restore-${UUID.randomUUID()}")
        check(stage.mkdir()) { "无法创建恢复临时目录" }
        try {
            // 校验和导入使用同一份私有副本，不在校验后再次读取外部存储。
            val hashes = mutableMapOf<String, String>()
            for (part in files) {
                val file = File(source, part)
                if (!file.exists() && (part == "wp" || part == "manifest.json")) continue
                check(file.canonicalFile == File(source.canonicalFile, part)) { "存档路径无效" }
                val hash = file.copyChecked(File(stage, part))
                if (part != "manifest.json") hashes[part] = hash
            }
            val manifest = File(stage, "manifest.json")
            if (manifest.exists() || name.endsWith("_v2")) {
                check(manifest.isFile && manifest.readMap() == hashes) { "存档不完整或校验失败" }
            }
            val settings = File(stage, "hawk").readMap()
            openChecked(File(stage, "sqlite")).use { db ->
                applyRestore(context, stage, settings, db)
            }
        } finally {
            // 若设备连回滚都无法写入，保留原配置副本供恢复，不把它作为新存档公开。
            if (!File(stage, "wp.old").exists() && !File(stage, "hawk.old").exists()) stage.deleteRecursively()
        }
    }

    private fun applyRestore(context: Context, stage: File, settings: Map<String, String>, source: SQLiteDatabase) {
        val prefs = context.getSharedPreferences("Hawk2", Context.MODE_PRIVATE)
        val previous = prefs.strings()
        for ((key, value) in settings) {
            val oldType = previous[key]?.substringBefore('@') ?: continue
            if (oldType.endsWith("#0V")) check(value.startsWith("$oldType@")) { "存档配置类型不兼容" }
        }
        val oldSettings = File(stage, "hawk.old")
        val wallpaper = File(context.filesDir, "wp")
        val oldWallpaper = File(stage, "wp.old")
        val incoming = File(stage, "wp")
        var changedSettings = false
        var changedWallpaper = false
        val live = AppDataManager.get()
        try {
            oldSettings.writeMap(previous)
            live.runInTransaction {
                val target = live.openHelper.writableDatabase
                target.query("SELECT 1 FROM vod_download WHERE status IN (0,1,2) LIMIT 1").use {
                    check(!it.moveToFirst()) { "请先暂停所有下载，再恢复存档" }
                }
                copyRecords(source.version, target) { source.rawQuery(it, null) }
                check(prefs.all == previous) { "配置正在更新，请稍后重试" }
                if (incoming.exists()) {
                    if (wallpaper.exists()) check(wallpaper.renameTo(oldWallpaper)) { "无法保留原壁纸" }
                    changedWallpaper = true
                    check(incoming.renameTo(wallpaper)) { "无法恢复壁纸" }
                }
                // commit 返回 false 时内存里的值也可能已经改变，必须一并撤回。
                changedSettings = true
                check(prefs.replace(settings)) { "无法写入配置" }
                check(settings.keys.all { Hawk.get<Any>(it) != null }) { "配置损坏或无法在本机解密" }
            }
        } catch (failure: Throwable) {
            val prefsOk = !changedSettings || runCatching { prefs.replace(previous) }.getOrDefault(false)
            val wpOk = !changedWallpaper || runCatching {
                if (oldWallpaper.exists()) oldWallpaper.renameTo(wallpaper) else !wallpaper.exists() || wallpaper.delete()
            }.getOrDefault(false)
            if (!prefsOk || !wpOk) throw IllegalStateException("配置回滚失败，已保留原配置副本", failure)
            oldSettings.delete()
            throw failure
        }
        oldSettings.delete()
        oldWallpaper.delete()
    }

    private fun openChecked(file: File): SQLiteDatabase {
        val db = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            val live = AppDataManager.get().openHelper.readableDatabase
            check(db.version in 1..live.version && db.isDatabaseIntegrityOk) { "数据库损坏或版本不兼容" }
            db.rawQuery("SELECT 1 FROM sqlite_master WHERE type IN ('view','trigger') LIMIT 1", null).use {
                check(!it.moveToFirst()) { "备份数据库结构异常" }
            }
            for ((table, since) in schema) {
                if (db.version < since) continue
                val query = "PRAGMA table_info(`$table`)"
                val expected = live.query(query).columns()
                check(expected.isNotEmpty() && db.rawQuery(query, null).columns() == expected) { "备份数据表不兼容：$table" }
            }
            return db
        } catch (failure: Throwable) {
            db.close()
            throw failure
        }
    }

    private fun Cursor.columns() = use {
        buildList {
            while (it.moveToNext()) add(listOf(it.getString(1), it.getString(2), it.getString(3), it.getString(5)))
        }
    }

    private fun copyRecords(version: Int, target: SupportSQLiteDatabase, query: (String) -> Cursor) {
        for ((table, since) in userTables) {
            if (version < since) continue
            target.execSQL("DELETE FROM `$table`")
            query("SELECT * FROM `$table`").use { rows ->
                val fields = rows.columnNames.indices
                val params = fields.joinToString { "?" }
                target.compileStatement("INSERT INTO `$table` VALUES ($params)").use { insert ->
                    while (rows.moveToNext()) {
                        for (i in fields) when (rows.getType(i)) {
                            Cursor.FIELD_TYPE_NULL -> insert.bindNull(i + 1)
                            Cursor.FIELD_TYPE_STRING -> insert.bindString(i + 1, rows.getString(i))
                            Cursor.FIELD_TYPE_INTEGER -> insert.bindLong(i + 1, rows.getLong(i))
                            else -> error("存档字段类型异常")
                        }
                        insert.executeInsert()
                    }
                }
            }
        }
    }

    private fun SharedPreferences.strings() = all.mapValues { (_, value) -> value as String }

    private fun SharedPreferences.replace(values: Map<String, String>): Boolean {
        val editor = edit().clear()
        for ((key, value) in values) editor.putString(key, value)
        return editor.commit()
    }

    private fun File.writeMap(values: Map<String, String>) {
        outputStream().use {
            it.write(JSONObject(values).toString().toByteArray())
            it.fd.sync()
        }
        check(readMap() == values) { "配置写入不完整" }
    }

    private fun File.readMap(): Map<String, String> {
        check(length() in 1..(32L * 1024 * 1024)) { "存档配置大小异常" }
        val values = mutableMapOf<String, String>()
        JsonReader(InputStreamReader(inputStream(), Charsets.UTF_8.newDecoder())).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                val key = reader.nextName()
                check(key.isNotBlank() && key !in values && reader.peek() == JsonToken.STRING) { "存档配置格式错误" }
                val value = reader.nextString()
                if (name == "hawk") {
                    val type = value.substringBefore('@', "")
                    check(hawkType.matches(type) && type.length + 1 < value.length) { "存档配置无效" }
                }
                values[key] = value
            }
            reader.endObject()
            check(values.isNotEmpty() && reader.peek() == JsonToken.END_DOCUMENT) { "存档配置不完整" }
        }
        return values
    }

    private fun File.copyChecked(dest: File): String {
        val size = length()
        check(isFile && size > 0 && size < dest.parentFile!!.usableSpace) { "文件无效或空间不足：$name" }
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(inputStream(), digest).use { input ->
            dest.outputStream().use { output ->
                check(input.copyTo(output) == size) { "文件复制不完整：$name" }
                output.fd.sync()
            }
        }
        val hash = dest.sha256()
        check(dest.length() == size && hash == Base64.encodeToString(digest.digest(), Base64.NO_WRAP)) { "文件写入失败：$name" }
        if (dest.name == "wp") {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(dest.path, options)
            check(options.outWidth > 0 && options.outHeight > 0) { "存档壁纸损坏" }
        }
        return hash
    }

    private fun File.sha256(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(inputStream(), digest).use { input ->
            val buffer = ByteArray(8192)
            while (input.read(buffer) != -1) Unit
        }
        return Base64.encodeToString(digest.digest(), Base64.NO_WRAP)
    }
}
