package com.filelocker.data

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow

object EventType {
    const val CREATED = "CREATED"
    const val MODIFIED = "MODIFIED"
    const val DELETED = "DELETED"
    const val BASELINE = "BASELINE" // file already existed when the folder was first scanned
}

@Entity
data class Folder(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val path: String,
    val enabled: Boolean = true,
    val privileged: Boolean = true,   // true: access through Shizuku, false: app's own permissions
    val backup: Boolean = true,
    val baselineDone: Boolean = false,
    val lastScan: Long = 0,
    val lastError: String? = null,
)

/** Latest known state of every file/dir under a folder (the snapshot we diff against). */
@Entity(indices = [Index(value = ["folderId", "rel"], unique = true)])
data class FileState(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val folderId: Long,
    val rel: String,
    val isDir: Boolean,
    val size: Long,
    val mtime: Long,
    val hash: String? = null,
    val backupFile: String? = null,
)

@Entity(indices = [Index("folderId"), Index("time")])
data class ChangeEvent(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val folderId: Long,
    val rel: String,
    val type: String,
    val time: Long,
    val isDir: Boolean,
    val size: Long,
    val hash: String? = null,
    val backupFile: String? = null, // for DELETED: the last backed-up version
    val note: String? = null,
)

data class FolderCount(val folderId: Long, val c: Int)

@Dao
abstract class TrackDao {
    @Insert abstract suspend fun insertFolder(f: Folder): Long
    @Update abstract suspend fun updateFolder(f: Folder)
    @Query("SELECT * FROM Folder ORDER BY id") abstract fun folders(): Flow<List<Folder>>
    @Query("SELECT * FROM Folder WHERE enabled = 1") abstract suspend fun enabledFolders(): List<Folder>
    @Query("SELECT * FROM Folder WHERE id = :id") abstract suspend fun folder(id: Long): Folder?

    @Query("SELECT * FROM FileState WHERE folderId = :id") abstract suspend fun states(id: Long): List<FileState>
    @Query("SELECT * FROM FileState WHERE folderId = :id AND rel = :rel") abstract suspend fun state(id: Long, rel: String): FileState?
    @Insert(onConflict = OnConflictStrategy.REPLACE) abstract suspend fun upsertStates(l: List<FileState>)
    @Query("DELETE FROM FileState WHERE id IN (:ids)") abstract suspend fun deleteStates(ids: List<Long>)
    @Insert abstract suspend fun insertEvents(l: List<ChangeEvent>)

    @Query("SELECT * FROM ChangeEvent WHERE (:folderId = 0 OR folderId = :folderId) ORDER BY time DESC, id DESC LIMIT 2000")
    abstract fun events(folderId: Long): Flow<List<ChangeEvent>>

    @Query("SELECT folderId, COUNT(*) AS c FROM ChangeEvent GROUP BY folderId")
    abstract fun counts(): Flow<List<FolderCount>>

    @Query("DELETE FROM Folder WHERE id = :id") abstract suspend fun deleteFolderRow(id: Long)
    @Query("DELETE FROM FileState WHERE folderId = :id") abstract suspend fun deleteFolderStates(id: Long)
    @Query("DELETE FROM ChangeEvent WHERE folderId = :id") abstract suspend fun deleteFolderEvents(id: Long)

    @Transaction
    open suspend fun commitScan(folder: Folder, upserts: List<FileState>, deleteIds: List<Long>, events: List<ChangeEvent>) {
        upserts.chunked(300).forEach { upsertStates(it) }
        deleteIds.chunked(500).forEach { deleteStates(it) }
        events.chunked(300).forEach { insertEvents(it) }
        updateFolder(folder)
    }

    @Query("DELETE FROM ChangeEvent WHERE id = :id") abstract suspend fun deleteEvent(id: Long)
    @Query("SELECT COUNT(*) FROM ChangeEvent WHERE folderId = :f AND backupFile = :name")
    abstract suspend fun eventRefs(f: Long, name: String): Int
    @Query("UPDATE FileState SET backupFile = NULL, hash = NULL WHERE folderId = :f AND backupFile = :name")
    abstract suspend fun clearStateBackup(f: Long, name: String)

    @Query("UPDATE ChangeEvent SET note = CASE WHEN backupFile IS NOT NULL THEN 'NOTE_CLEARED' ELSE note END, backupFile = NULL WHERE folderId = :f")
    abstract suspend fun clearEventBackups(f: Long)
    @Query("UPDATE FileState SET backupFile = NULL, hash = NULL WHERE folderId = :f")
    abstract suspend fun clearStateBackups(f: Long)
    @Query("UPDATE ChangeEvent SET note = CASE WHEN backupFile IS NOT NULL THEN 'NOTE_CLEARED' ELSE note END, backupFile = NULL")
    abstract suspend fun clearAllEventBackups()
    @Query("UPDATE FileState SET backupFile = NULL, hash = NULL")
    abstract suspend fun clearAllStateBackups()

    @Transaction
    open suspend fun clearBackupRefs(folderId: Long?) {
        if (folderId == null) { clearAllEventBackups(); clearAllStateBackups() }
        else { clearEventBackups(folderId); clearStateBackups(folderId) }
    }

    @Transaction
    open suspend fun commitRt(upserts: List<FileState>, deleteIds: List<Long>, events: List<ChangeEvent>) {
        if (upserts.isNotEmpty()) upsertStates(upserts)
        if (deleteIds.isNotEmpty()) deleteStates(deleteIds)
        if (events.isNotEmpty()) insertEvents(events)
    }

    @Transaction
    open suspend fun deleteFolder(id: Long) {
        deleteFolderEvents(id); deleteFolderStates(id); deleteFolderRow(id)
    }
}

@Database(entities = [Folder::class, FileState::class, ChangeEvent::class], version = 1, exportSchema = false)
abstract class Db : RoomDatabase() {
    abstract fun dao(): TrackDao

    companion object {
        @Volatile private var inst: Db? = null
        fun get(ctx: Context): Db = inst ?: synchronized(this) {
            inst ?: Room.databaseBuilder(ctx.applicationContext, Db::class.java, "filelocker.db")
                .build().also { inst = it }
        }
    }
}
