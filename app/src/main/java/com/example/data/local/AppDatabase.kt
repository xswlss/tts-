package com.example.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Database(
    entities = [
        BookEntity::class,
        BookGroupEntity::class,
        ChapterEntity::class,
        BookmarkEntity::class,
        ReadingStatsEntity::class,
        ReadingActivitySessionEntity::class,
        OfflineAudioPackageEntity::class,
        OfflineDownloadTaskEntity::class,
        BookVoiceRoleEntity::class,
        ChapterMultiVoiceCacheEntity::class
    ],
    version = AppDatabase.DB_VERSION,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun bookDao(): BookDao
    abstract fun bookGroupDao(): BookGroupDao
    abstract fun chapterDao(): ChapterDao
    abstract fun bookmarkDao(): BookmarkDao
    abstract fun readingStatsDao(): ReadingStatsDao
    abstract fun readingActivityDao(): ReadingActivityDao
    abstract fun offlineAudioDao(): OfflineAudioDao
    abstract fun multiVoiceDao(): MultiVoiceDao

    companion object {
        const val DB_NAME = "ai_free_audiobook.db"
        const val DB_VERSION = 11
        private const val MAX_DB_BACKUPS = 3

        @Volatile
        private var INSTANCE: AppDatabase? = null

        private fun addColumnIfMissing(
            db: SupportSQLiteDatabase,
            table: String,
            column: String,
            columnDef: String
        ) {
            val existing = hashSetOf<String>()
            db.query("PRAGMA table_info($table)").use { cursor ->
                val nameIdx = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    if (nameIdx >= 0) {
                        existing.add(cursor.getString(nameIdx))
                    }
                }
            }
            if (column !in existing) {
                db.execSQL("ALTER TABLE $table ADD COLUMN $column $columnDef")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfMissing(db, "books", "audioChaptersCount", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "chapters", "hasCloudAudio", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "chapters", "audioDurationMs", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "chapters", "audioVoiceLabel", "TEXT")
                addColumnIfMissing(db, "chapters", "audioLocalPath", "TEXT")
                addColumnIfMissing(db, "chapters", "audioAlignmentJson", "TEXT")
                addColumnIfMissing(db, "chapters", "audioAlignmentMode", "TEXT")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfMissing(db, "books", "currentPageIndex", "INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS reading_activity_sessions (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        bookId TEXT NOT NULL,
                        sessionType TEXT NOT NULL,
                        chapterIndex INTEGER NOT NULL,
                        chapterTitle TEXT NOT NULL,
                        startPage INTEGER NOT NULL,
                        endPage INTEGER NOT NULL,
                        paragraphIndex INTEGER NOT NULL,
                        startedAt INTEGER NOT NULL,
                        endedAt INTEGER NOT NULL,
                        durationSeconds INTEGER NOT NULL,
                        exitedBook INTEGER NOT NULL,
                        FOREIGN KEY(bookId) REFERENCES books(id) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_reading_activity_sessions_bookId ON reading_activity_sessions(bookId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_reading_activity_sessions_bookId_startedAt ON reading_activity_sessions(bookId, startedAt)")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfMissing(db, "chapters", "lastAudioPositionMs", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "chapters", "lastAudioParagraphIndex", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "chapters", "lastAudioUpdatedAt", "INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfMissing(db, "chapters", "audioTtsModel", "TEXT")
                addColumnIfMissing(db, "chapters", "audioTtsModelLabel", "TEXT")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfMissing(db, "chapters", "lastAudioSourceIdentity", "TEXT")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS offline_audio_packages (
                        packageKey TEXT NOT NULL PRIMARY KEY,
                        bookId TEXT NOT NULL,
                        chapterIndex INTEGER NOT NULL,
                        chapterId INTEGER NOT NULL,
                        chapterTitle TEXT NOT NULL,
                        rawContentHash TEXT NOT NULL,
                        spokenContentHash TEXT NOT NULL,
                        engineType TEXT NOT NULL,
                        voiceId TEXT NOT NULL,
                        speechRate REAL NOT NULL,
                        speechPitch INTEGER NOT NULL,
                        plannerVersion TEXT NOT NULL,
                        manifestPath TEXT NOT NULL,
                        directoryPath TEXT NOT NULL,
                        totalBytes INTEGER NOT NULL,
                        chunkCount INTEGER NOT NULL,
                        status TEXT NOT NULL,
                        createdAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_offline_audio_packages_bookId ON offline_audio_packages(bookId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_offline_audio_packages_bookId_chapterIndex ON offline_audio_packages(bookId, chapterIndex)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_offline_audio_packages_bookId_rawContentHash_spokenContentHash ON offline_audio_packages(bookId, rawContentHash, spokenContentHash)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS offline_download_tasks (
                        taskId TEXT NOT NULL PRIMARY KEY,
                        bookId TEXT NOT NULL,
                        chapterIndex INTEGER NOT NULL,
                        chapterId INTEGER NOT NULL,
                        chapterTitle TEXT NOT NULL,
                        scopeType TEXT NOT NULL,
                        status TEXT NOT NULL,
                        wifiOnly INTEGER NOT NULL,
                        progressCurrent INTEGER NOT NULL,
                        progressTotal INTEGER NOT NULL,
                        errorMessage TEXT,
                        retryCount INTEGER NOT NULL,
                        configSignature TEXT NOT NULL,
                        createdAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_offline_download_tasks_bookId ON offline_download_tasks(bookId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_offline_download_tasks_bookId_chapterIndex ON offline_download_tasks(bookId, chapterIndex)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_offline_download_tasks_status ON offline_download_tasks(status)")
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS book_voice_roles (
                        roleId TEXT NOT NULL PRIMARY KEY,
                        bookId TEXT NOT NULL,
                        canonicalName TEXT NOT NULL,
                        aliasesJson TEXT NOT NULL,
                        voiceId TEXT NOT NULL,
                        speechRateDelta INTEGER NOT NULL,
                        pitchDelta INTEGER NOT NULL,
                        isNarrator INTEGER NOT NULL,
                        isUnknownDialogue INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_book_voice_roles_bookId ON book_voice_roles(bookId)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS chapter_multi_voice_cache (
                        cacheKey TEXT NOT NULL PRIMARY KEY,
                        bookId TEXT NOT NULL,
                        chapterHash TEXT NOT NULL,
                        configSignature TEXT NOT NULL,
                        assignmentsJson TEXT NOT NULL,
                        manualOverridesJson TEXT NOT NULL,
                        updatedAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_chapter_multi_voice_cache_bookId ON chapter_multi_voice_cache(bookId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_chapter_multi_voice_cache_bookId_chapterHash ON chapter_multi_voice_cache(bookId, chapterHash)")
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Rebuild book_voice_roles with composite PRIMARY KEY(bookId, roleId) preserving all existing rows
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS book_voice_roles_v10 (
                        roleId TEXT NOT NULL,
                        bookId TEXT NOT NULL,
                        canonicalName TEXT NOT NULL,
                        aliasesJson TEXT NOT NULL,
                        voiceId TEXT NOT NULL,
                        speechRateDelta INTEGER NOT NULL,
                        pitchDelta INTEGER NOT NULL,
                        isNarrator INTEGER NOT NULL,
                        isUnknownDialogue INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL,
                        PRIMARY KEY(bookId, roleId)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT OR REPLACE INTO book_voice_roles_v10 (
                        roleId, bookId, canonicalName, aliasesJson, voiceId,
                        speechRateDelta, pitchDelta, isNarrator, isUnknownDialogue, updatedAt
                    )
                    SELECT roleId, bookId, canonicalName, aliasesJson, voiceId,
                           speechRateDelta, pitchDelta, isNarrator, isUnknownDialogue, updatedAt
                    FROM book_voice_roles
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE book_voice_roles")
                db.execSQL("ALTER TABLE book_voice_roles_v10 RENAME TO book_voice_roles")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_book_voice_roles_bookId ON book_voice_roles(bookId)")

                addColumnIfMissing(db, "offline_audio_packages", "prosodySignature", "TEXT NOT NULL DEFAULT ''")
                addColumnIfMissing(db, "offline_audio_packages", "multiVoiceSignature", "TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS book_groups (
                        id TEXT NOT NULL PRIMARY KEY,
                        name TEXT NOT NULL,
                        sortOrder INTEGER NOT NULL,
                        createdAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                addColumnIfMissing(db, "books", "groupId", "TEXT")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_books_groupId ON books(groupId)")
            }
        }

        internal fun backupDatabaseIfUpgradeNeeded(
            dbFile: File,
            backupDir: File,
            targetVersion: Int = DB_VERSION
        ): File? {
            if (!dbFile.exists() || dbFile.length() <= 0L) return null
            val existingVersion = runCatching {
                SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { sqlite ->
                    sqlite.version
                }
            }.getOrDefault(0)
            if (existingVersion <= 0 || existingVersion >= targetVersion) return null

            // Attempt WAL checkpoint so unflushed frames are folded into the primary .db snapshot.
            // Wrapped safely so a locked/read-only DB never aborts startup or damages the source DB.
            runCatching {
                SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { sqlite ->
                    sqlite.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { cursor ->
                        if (cursor.moveToFirst()) {
                            // Consume row to guarantee checkpoint execution
                        }
                    }
                }
            }

            if (backupDir.exists() && !backupDir.isDirectory) return null
            return runCatching {
                if (!backupDir.exists() && !backupDir.mkdirs()) return@runCatching null
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val dest = File(backupDir, "ai_free_audiobook_v${existingVersion}_to_v${targetVersion}_$stamp.db")
                val tmp = File(backupDir, "${dest.name}.tmp")
                try {
                    dbFile.copyTo(tmp, overwrite = true)
                    if (tmp.length() != dbFile.length()) {
                        tmp.delete()
                        return@runCatching null
                    }
                    if (!tmp.renameTo(dest)) {
                        tmp.copyTo(dest, overwrite = true)
                        tmp.delete()
                    }
                } catch (t: Throwable) {
                    tmp.delete()
                    throw t
                }
                listOf("-wal", "-shm").forEach { suffix ->
                    val sidecar = File(dbFile.parentFile, dbFile.name + suffix)
                    if (sidecar.exists() && sidecar.length() > 0L) {
                        val sideTmp = File(backupDir, "${dest.name}${suffix}.tmp")
                        runCatching {
                            sidecar.copyTo(sideTmp, overwrite = true)
                            val sideDest = File(backupDir, dest.name + suffix)
                            if (!sideTmp.renameTo(sideDest)) {
                                sideTmp.copyTo(sideDest, overwrite = true)
                                sideTmp.delete()
                            }
                        }.onFailure { sideTmp.delete() }
                    }
                }
                pruneOldBackups(backupDir, MAX_DB_BACKUPS)
                dest
            }.getOrNull()
        }

        private fun pruneOldBackups(backupDir: File, keepCount: Int) {
            val dbBackups = backupDir.listFiles { f -> f.isFile && f.name.endsWith(".db") }
                ?.sortedByDescending { it.lastModified() }
                ?: return
            dbBackups.drop(keepCount).forEach { old ->
                old.delete()
                File(backupDir, old.name + "-wal").delete()
                File(backupDir, old.name + "-shm").delete()
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: run {
                    val appCtx = context.applicationContext
                    backupDatabaseIfUpgradeNeeded(
                        dbFile = appCtx.getDatabasePath(DB_NAME),
                        backupDir = File(appCtx.filesDir, "db_backups"),
                        targetVersion = DB_VERSION
                    )
                    Room.databaseBuilder(
                        appCtx,
                        AppDatabase::class.java,
                        DB_NAME
                    )
                        .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11)
                        .build()
                        .also { INSTANCE = it }
                }
            }
        }
    }
}
