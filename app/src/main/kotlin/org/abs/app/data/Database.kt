package org.abs.app.data

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow

/** Cached server responses, scoped per connection so accounts never mix. */
@Entity(tableName = "cache", primaryKeys = ["scope", "key"])
data class CacheRow(val scope: String, val key: String, val json: String, val updatedAt: Long)

@Entity(tableName = "progress", primaryKeys = ["scope", "key"])
data class ProgressRow(val scope: String, val key: String, val json: String, val lastUpdate: Long, val dirty: Boolean)

/** Offline listening sessions waiting to be reported. */
@Entity(tableName = "pending_session")
data class PendingSessionRow(@PrimaryKey val id: String, val scope: String, val json: String)

@Entity(tableName = "history")
data class HistoryRow(@PrimaryKey(autoGenerate = true) val id: Long = 0, val scope: String, val key: String, val event: String, val position: Double, val at: Long)

@Entity(tableName = "log")
data class LogRow(@PrimaryKey(autoGenerate = true) val id: Long = 0, val level: String, val tag: String, val message: String, val at: Long)

@Entity(tableName = "download", primaryKeys = ["scope", "key"])
data class DownloadRow(val scope: String, val key: String, val state: String, val json: String, val doneBytes: Long, val totalBytes: Long, val addedAt: Long)

@Dao
interface AbsDao {
    @Upsert suspend fun putCache(row: CacheRow)
    @Query("SELECT json FROM cache WHERE scope=:scope AND `key`=:key") suspend fun cache(scope: String, key: String): String?
    @Query("SELECT json FROM cache WHERE scope=:scope AND `key` LIKE 'item:%' AND json LIKE '%' || :q || '%' LIMIT 50") suspend fun searchCachedItems(scope: String, q: String): List<String>

    @Upsert suspend fun putProgress(row: ProgressRow)
    @Query("SELECT * FROM progress WHERE scope=:scope AND `key`=:key") suspend fun progress(scope: String, key: String): ProgressRow?
    @Query("SELECT * FROM progress WHERE scope=:scope") fun progressFlow(scope: String): Flow<List<ProgressRow>>
    @Query("SELECT * FROM progress WHERE scope=:scope AND dirty=1") suspend fun dirtyProgress(scope: String): List<ProgressRow>
    @Query("DELETE FROM progress WHERE scope=:scope AND `key`=:key") suspend fun deleteProgress(scope: String, key: String)

    @Upsert suspend fun putPending(row: PendingSessionRow)
    @Query("SELECT * FROM pending_session WHERE scope=:scope") suspend fun pending(scope: String): List<PendingSessionRow>
    @Query("DELETE FROM pending_session WHERE id=:id") suspend fun deletePending(id: String)

    @Insert suspend fun addHistory(row: HistoryRow)
    @Query("SELECT * FROM history WHERE scope=:scope AND `key`=:key ORDER BY at DESC LIMIT 200") suspend fun history(scope: String, key: String): List<HistoryRow>

    @Insert suspend fun addLog(row: LogRow)
    @Query("SELECT * FROM log ORDER BY id DESC LIMIT 1000") fun logs(): Flow<List<LogRow>>
    @Query("DELETE FROM log WHERE id <= (SELECT MAX(id) FROM log) - 1000") suspend fun trimLogs()
    @Query("DELETE FROM log") suspend fun clearLogs()

    @Upsert suspend fun putDownload(row: DownloadRow)
    @Query("SELECT * FROM download WHERE scope=:scope AND `key`=:key") suspend fun download(scope: String, key: String): DownloadRow?
    @Query("SELECT * FROM download ORDER BY addedAt") fun downloads(): Flow<List<DownloadRow>>
    @Query("SELECT * FROM download WHERE scope=:scope ORDER BY addedAt") suspend fun downloadsFor(scope: String): List<DownloadRow>
    @Query("DELETE FROM download WHERE scope=:scope AND `key`=:key") suspend fun deleteDownload(scope: String, key: String)
}

@Database(entities = [CacheRow::class, ProgressRow::class, PendingSessionRow::class, HistoryRow::class, LogRow::class, DownloadRow::class], version = 1, exportSchema = true)
abstract class AbsDatabase : RoomDatabase() {
    abstract fun dao(): AbsDao
    companion object {
        fun open(context: Context) = Room.databaseBuilder(context, AbsDatabase::class.java, "abs.db").build()
    }
}
