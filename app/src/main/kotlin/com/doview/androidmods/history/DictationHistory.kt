package com.doview.androidmods.history

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.withTransaction
import dev.patrickgold.florisboard.dictate.audio.AudioEncode
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
@Entity(indices = [Index(value = ["legacyId"], unique = true), Index(value = ["pinned", "createdAt", "id"])])
data class HistoryEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    val createdAt: Long = System.currentTimeMillis(),
    val pinned: Boolean = false,
    val audio: String? = null,
    val failed: Boolean = false,
    val legacyId: Long? = null,
)

@Fts4(contentEntity = HistoryEntry::class, tokenizer = "unicode61")
@Entity
data class HistorySearch(val text: String)

@Dao
interface HistoryDao {
    @Query("SELECT * FROM HistoryEntry ORDER BY pinned DESC, createdAt DESC, id DESC")
    fun page(): PagingSource<Int, HistoryEntry>

    @Query("""
        SELECT h.* FROM HistoryEntry h JOIN HistorySearch s ON h.id = s.rowid
        WHERE HistorySearch MATCH :query ORDER BY h.pinned DESC, h.createdAt DESC, h.id DESC
    """)
    fun search(query: String): PagingSource<Int, HistoryEntry>

    @Query("SELECT * FROM HistoryEntry WHERE id > :after ORDER BY id LIMIT 64")
    suspend fun exportPage(after: Long): List<HistoryEntry>

    @Query("SELECT * FROM HistoryEntry WHERE id = :id")
    suspend fun get(id: Long): HistoryEntry?

    @Query("SELECT text FROM HistoryEntry WHERE failed = 0 AND trim(text) != '' ORDER BY id DESC LIMIT :limit")
    suspend fun recentTexts(limit: Int): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun add(entry: HistoryEntry): Long

    @Query("UPDATE HistoryEntry SET pinned = :pinned WHERE id = :id")
    suspend fun pin(id: Long, pinned: Boolean)

    @Query("DELETE FROM HistoryEntry WHERE id = :id")
    suspend fun delete(id: Long)
}

@Database(entities = [HistoryEntry::class, HistorySearch::class], version = 1, exportSchema = true)
abstract class HistoryDatabase : RoomDatabase() {
    abstract fun entries(): HistoryDao
}

class DictationHistory(private val context: Context) {
    private val db by lazy {
        Room.databaseBuilder(context, HistoryDatabase::class.java, "mods-dictation-history.db").build()
    }
    private val migration = Mutex()
    private val audioDir = File(context.filesDir, "mods-history-audio")
    private val legacyDir = File(context.filesDir, "dictate_history")

    suspend fun prepare() = withContext(Dispatchers.IO) {
        migration.withLock {
            val state = context.getSharedPreferences("mods-history", Context.MODE_PRIVATE)
            if (state.getBoolean("imported", false)) return@withLock
            val legacyDb = context.getDatabasePath("dictate_history")
            if (legacyDb.isFile) {
                SQLiteDatabase.openDatabase(legacyDb.path, null, SQLiteDatabase.OPEN_READONLY).use { old ->
                    db.withTransaction {
                        old.rawQuery(
                            "SELECT _id, text, createdAt, pinned, audioPath, failed FROM dictate_history ORDER BY _id",
                            null,
                        ).use { rows ->
                            while (rows.moveToNext()) {
                                val file = rows.getString(4)?.let(::File)?.canonicalFile
                                val audio = file?.takeIf { it.parentFile == legacyDir.canonicalFile && it.isFile }
                                    ?.let { "legacy/${it.name}" }
                                db.entries().add(HistoryEntry(
                                    text = rows.getString(1),
                                    createdAt = rows.getLong(2),
                                    pinned = rows.getInt(3) != 0,
                                    audio = audio,
                                    failed = rows.getInt(5) != 0,
                                    legacyId = rows.getLong(0),
                                ))
                            }
                        }
                    }
                }
            }
            check(state.edit().putBoolean("imported", true).commit())
        }
    }

    fun entries(query: String) = Pager(PagingConfig(pageSize = 35, maxSize = 145)) {
        val terms = SEARCH_WORD.findAll(query.take(256)).map { "\"${it.value}*\"" }.toList()
        if (terms.isEmpty()) db.entries().page() else db.entries().search(terms.joinToString(" "))
    }.flow

    internal suspend fun recentTexts(limit: Int): List<String> {
        prepare()
        return db.entries().recentTexts(limit)
    }

    data class Saved(val id: Long, val audioSaved: Boolean)

    suspend fun save(text: String, source: File?, failed: Boolean = false): Saved = withContext(Dispatchers.IO) {
        val audio = source?.let { retain(it) }
        val id = try {
            db.entries().add(HistoryEntry(text = text, audio = audio, failed = failed))
        } catch (failure: Exception) {
            audioFile(audio)?.delete()
            throw failure
        }
        Saved(id, source == null || audio != null)
    }

    private suspend fun retain(source: File): String? {
        val stem = UUID.randomUUID().toString()
        var temporary: File? = null
        return try {
            check(audioDir.isDirectory || audioDir.mkdirs())
            val scratch = File(context.cacheDir, "$stem.m4a")
            temporary = scratch
            val encoded = if (source.extension == "wav" && source.length() <= 12 * 1024 * 1024) {
                AudioEncode.toM4a(source, scratch)
            } else null
            val original = encoded ?: source
            val name = "$stem.${original.extension.ifBlank { "wav" }}"
            val pending = File(audioDir, "$name.partial")
            try {
                original.copyTo(pending)
                check(pending.renameTo(File(audioDir, name)))
            } finally {
                pending.delete()
            }
            "new/$name"
        } catch (_: java.io.IOException) {
            null
        } catch (_: IllegalStateException) {
            null
        } finally {
            temporary?.delete()
        }
    }

    fun audioFile(ref: String?): File? {
        if (ref == null) return null
        val dir = when (ref.substringBefore('/')) {
            "new" -> audioDir
            "legacy" -> legacyDir
            else -> return null
        }
        return File(dir, ref.substringAfter('/')).canonicalFile
            .takeIf { it.parentFile == dir.canonicalFile && it.isFile }
    }

    suspend fun pin(entry: HistoryEntry) = db.entries().pin(entry.id, !entry.pinned)

    suspend fun delete(entry: HistoryEntry) = withContext(Dispatchers.IO) {
        db.entries().delete(entry.id)
        audioFile(entry.audio)?.delete()
    }

    suspend fun storageBytes(): Long = withContext(Dispatchers.IO) {
        listOf(audioDir, legacyDir).sumOf { dir -> dir.listFiles()?.filter { it.isFile }?.sumOf(File::length) ?: 0L }
    }

    suspend fun export(destination: Uri, includeAudio: Boolean) = withContext(Dispatchers.IO) {
        val stream = context.contentResolver.openOutputStream(destination, "wt") ?: error("Cannot write the file")
        ZipOutputStream(stream.buffered()).use { zip ->
            var cursor = 0L
            while (true) {
                val page = db.entries().exportPage(cursor)
                if (page.isEmpty()) break
                page.forEach { entry ->
                    val audio = if (includeAudio) audioFile(entry.audio) else null
                    val exportedName = audio?.let { "audio/${entry.id}.${it.extension}" }
                    zip.putNextEntry(ZipEntry("transcripts/${entry.id}.json"))
                    zip.write(Json.encodeToString(entry.copy(audio = exportedName, legacyId = null)).encodeToByteArray())
                    zip.closeEntry()
                    if (audio != null && exportedName != null) {
                        zip.putNextEntry(ZipEntry(exportedName))
                        audio.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                    cursor = entry.id
                }
            }
        }
    }

    private companion object {
        val SEARCH_WORD = Regex("[\\p{L}\\p{N}\\p{M}]+")
    }
}
