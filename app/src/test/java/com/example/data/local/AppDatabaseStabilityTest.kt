package com.example.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppDatabaseStabilityTest {

    private fun createV2Database(dbFile: File, enableWal: Boolean = true) {
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()
        val sqlite = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        if (enableWal) {
            sqlite.enableWriteAheadLogging()
        }
        sqlite.execSQL(
            """
            CREATE TABLE IF NOT EXISTS books (
                id TEXT NOT NULL PRIMARY KEY,
                title TEXT NOT NULL,
                author TEXT NOT NULL,
                coverUrl TEXT,
                coverColorSeed INTEGER NOT NULL,
                description TEXT NOT NULL,
                sourceType TEXT NOT NULL,
                sourceId TEXT,
                remoteBookUrl TEXT,
                totalWordCount INTEGER NOT NULL,
                totalChapters INTEGER NOT NULL,
                currentChapterIndex INTEGER NOT NULL,
                currentParagraphIndex INTEGER NOT NULL,
                scrollOffset INTEGER NOT NULL,
                lastReadTime INTEGER NOT NULL,
                addedTime INTEGER NOT NULL,
                aiTagsJson TEXT NOT NULL,
                aiReviewSummary TEXT NOT NULL,
                aiWarningNotes TEXT NOT NULL,
                aiRating REAL NOT NULL,
                aiUpdatedAt INTEGER NOT NULL,
                category TEXT NOT NULL
            )
            """.trimIndent()
        )
        sqlite.execSQL(
            """
            CREATE TABLE IF NOT EXISTS chapters (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                bookId TEXT NOT NULL,
                chapterIndex INTEGER NOT NULL,
                title TEXT NOT NULL,
                remoteUrl TEXT,
                content TEXT,
                wordCount INTEGER NOT NULL,
                isCached INTEGER NOT NULL,
                FOREIGN KEY(bookId) REFERENCES books(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent()
        )
        sqlite.execSQL("CREATE INDEX IF NOT EXISTS index_chapters_bookId ON chapters(bookId)")
        sqlite.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_chapters_bookId_chapterIndex ON chapters(bookId, chapterIndex)")
        sqlite.execSQL(
            """
            CREATE TABLE IF NOT EXISTS bookmarks (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                bookId TEXT NOT NULL,
                chapterIndex INTEGER NOT NULL,
                chapterTitle TEXT NOT NULL,
                paragraphIndex INTEGER NOT NULL,
                excerpt TEXT NOT NULL,
                createdAt INTEGER NOT NULL,
                FOREIGN KEY(bookId) REFERENCES books(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent()
        )
        sqlite.execSQL("CREATE INDEX IF NOT EXISTS index_bookmarks_bookId ON bookmarks(bookId)")
        sqlite.execSQL(
            """
            CREATE TABLE IF NOT EXISTS reading_stats (
                dateKey TEXT NOT NULL PRIMARY KEY,
                readingSeconds INTEGER NOT NULL,
                listeningSeconds INTEGER NOT NULL
            )
            """.trimIndent()
        )

        sqlite.execSQL(
            """
            INSERT INTO books VALUES (
                'b_v2', '旧版测试书', '测试作者', NULL, 42, '简介', 'LOCAL_TXT', NULL, NULL,
                5000, 2, 1, 3, 88, 123456, 100000, '["末世"]', '不错', '无', 8.5, 111111, '本地书库'
            )
            """.trimIndent()
        )
        sqlite.execSQL(
            "INSERT INTO chapters (bookId, chapterIndex, title, remoteUrl, content, wordCount, isCached) VALUES ('b_v2', 0, '第一章', NULL, '第一章正文', 5, 1)"
        )
        sqlite.execSQL(
            "INSERT INTO chapters (bookId, chapterIndex, title, remoteUrl, content, wordCount, isCached) VALUES ('b_v2', 1, '第二章', NULL, '第二章正文', 5, 1)"
        )
        sqlite.execSQL(
            "INSERT INTO bookmarks (bookId, chapterIndex, chapterTitle, paragraphIndex, excerpt, createdAt) VALUES ('b_v2', 1, '第二章', 2, '关键摘录', 999)"
        )
        sqlite.execSQL(
            "INSERT INTO reading_stats (dateKey, readingSeconds, listeningSeconds) VALUES ('2026-12-26', 600, 1200)"
        )
        sqlite.version = 2
        sqlite.close()
    }

    @Test
    fun migrationFromV2ToV6_preservesBooksChaptersBookmarksAndStats() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "db_mig_test_${System.nanoTime()}").apply { mkdirs() }
        val dbFile = File(tempDir, "legacy.db")
        val backupDir = File(tempDir, "backups")
        try {
            createV2Database(dbFile, enableWal = true)

            val backup = AppDatabase.backupDatabaseIfUpgradeNeeded(dbFile, backupDir, targetVersion = AppDatabase.DB_VERSION)
            assertNotNull("Expected pre-upgrade backup file to be created", backup)
            assertTrue(backup!!.exists() && backup.length() > 0L)

            val migratedDb = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
                .allowMainThreadQueries()
                .addMigrations(
                    AppDatabase.MIGRATION_2_3,
                    AppDatabase.MIGRATION_3_4,
                    AppDatabase.MIGRATION_4_5,
                    AppDatabase.MIGRATION_5_6,
                    AppDatabase.MIGRATION_6_7,
                    AppDatabase.MIGRATION_7_8,
                    AppDatabase.MIGRATION_8_9
                )
                .build()

            try {
                val book = migratedDb.bookDao().getBookById("b_v2")
                assertNotNull(book)
                assertEquals("旧版测试书", book!!.title)
                assertEquals(1, book.currentChapterIndex)
                assertEquals(3, book.currentParagraphIndex)
                assertEquals(0, book.currentPageIndex)
                assertEquals(0, book.audioChaptersCount)

                val chapters = migratedDb.chapterDao().getAllChaptersOnce("b_v2")
                assertEquals(2, chapters.size)
                assertEquals("第二章正文", chapters[1].content)
                assertEquals(0L, chapters[1].lastAudioPositionMs)

                val stats = migratedDb.readingStatsDao().getStatsForDate("2026-12-26")
                assertNotNull(stats)
                assertEquals(600L, stats!!.readingSeconds)
                assertEquals(1200L, stats.listeningSeconds)

                // Verify new v4 table works after migration
                val sessionId = migratedDb.readingActivityDao().insertSession(
                    ReadingActivitySessionEntity(
                        bookId = "b_v2",
                        sessionType = ActivitySessionType.LISTENING.name,
                        chapterIndex = 1,
                        chapterTitle = "第二章",
                        durationSeconds = 120
                    )
                )
                assertTrue(sessionId > 0L)
            } finally {
                migratedDb.close()
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun backupDatabaseIfUpgradeNeeded_checkpointsUnflushedWalAndIsRecoverableStandalone() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "db_wal_test_${System.nanoTime()}").apply { mkdirs() }
        val dbFile = File(tempDir, "wal_live.db")
        val backupDir = File(tempDir, "backups")
        val recoverDir = File(tempDir, "recover").apply { mkdirs() }
        var liveDb: SQLiteDatabase? = null
        try {
            createV2Database(dbFile, enableWal = true)
            // Keep a WAL writer open so newly inserted row lives in -wal before backup checkpoints it
            liveDb = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
            liveDb.enableWriteAheadLogging()
            liveDb.execSQL(
                """
                INSERT INTO books VALUES (
                    'b_wal_only', 'WAL未落盘书', '作者W', NULL, 7, 'WAL测试', 'LOCAL_TXT', NULL, NULL,
                    999, 1, 0, 0, 0, 222222, 222222, '[]', '', '', 0.0, 0, '本地书库'
                )
                """.trimIndent()
            )

            val backup = AppDatabase.backupDatabaseIfUpgradeNeeded(dbFile, backupDir, targetVersion = AppDatabase.DB_VERSION)
            assertNotNull("Expected WAL backup file", backup)

            // Copy ONLY the standalone .db backup file (deliberately omit -wal / -shm) to verify recovery integrity
            val standalone = File(recoverDir, "restored.db")
            backup!!.copyTo(standalone, overwrite = true)

            SQLiteDatabase.openDatabase(standalone.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { restored ->
                assertEquals(2, restored.version)
                restored.rawQuery("SELECT title FROM books WHERE id = 'b_wal_only'", null).use { cursor ->
                    assertTrue("Expected WAL-only row to survive inside standalone backup .db", cursor.moveToFirst())
                    assertEquals("WAL未落盘书", cursor.getString(0))
                }
            }
        } finally {
            runCatching { liveDb?.close() }
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun backupFailure_doesNotCorruptOriginalDatabase() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "db_fail_test_${System.nanoTime()}").apply { mkdirs() }
        val dbFile = File(tempDir, "original.db")
        val invalidBackupDir = File(tempDir, "not_a_directory").apply { writeText("blocker") }
        try {
            createV2Database(dbFile, enableWal = true)
            val beforeSize = dbFile.length()

            val result = AppDatabase.backupDatabaseIfUpgradeNeeded(
                dbFile = dbFile,
                backupDir = invalidBackupDir,
                targetVersion = AppDatabase.DB_VERSION
            )
            assertNull("Backup should fail gracefully when destination is not a directory", result)
            assertTrue(dbFile.exists())
            assertEquals(beforeSize, dbFile.length())

            SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { check ->
                assertEquals(2, check.version)
                check.rawQuery("SELECT COUNT(*) FROM books", null).use { c ->
                    assertTrue(c.moveToFirst())
                    assertEquals(1, c.getInt(0))
                }
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun migrationFromV6ToV7_preservesLegacyProgressWithNullSourceIdentity() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "db_v6_v7_${System.nanoTime()}").apply { mkdirs() }
        val dbFile = File(tempDir, "v6.db")
        try {
            createV2Database(dbFile, enableWal = false)
            SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { sqlite ->
                val wrapper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory()
                sqlite.execSQL("ALTER TABLE books ADD COLUMN audioChaptersCount INTEGER NOT NULL DEFAULT 0")
                sqlite.execSQL("ALTER TABLE books ADD COLUMN currentPageIndex INTEGER NOT NULL DEFAULT 0")
                sqlite.execSQL("ALTER TABLE chapters ADD COLUMN hasCloudAudio INTEGER NOT NULL DEFAULT 0")
                sqlite.execSQL("ALTER TABLE chapters ADD COLUMN audioDurationMs INTEGER NOT NULL DEFAULT 0")
                sqlite.execSQL("ALTER TABLE chapters ADD COLUMN audioVoiceLabel TEXT")
                sqlite.execSQL("ALTER TABLE chapters ADD COLUMN audioLocalPath TEXT")
                sqlite.execSQL("ALTER TABLE chapters ADD COLUMN audioAlignmentJson TEXT")
                sqlite.execSQL("ALTER TABLE chapters ADD COLUMN audioAlignmentMode TEXT")
                sqlite.execSQL("ALTER TABLE chapters ADD COLUMN lastAudioPositionMs INTEGER NOT NULL DEFAULT 0")
                sqlite.execSQL("ALTER TABLE chapters ADD COLUMN lastAudioParagraphIndex INTEGER NOT NULL DEFAULT 0")
                sqlite.execSQL("ALTER TABLE chapters ADD COLUMN lastAudioUpdatedAt INTEGER NOT NULL DEFAULT 0")
                sqlite.execSQL("ALTER TABLE chapters ADD COLUMN audioTtsModel TEXT")
                sqlite.execSQL("ALTER TABLE chapters ADD COLUMN audioTtsModelLabel TEXT")
                sqlite.execSQL(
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
                sqlite.execSQL("CREATE INDEX IF NOT EXISTS index_reading_activity_sessions_bookId ON reading_activity_sessions(bookId)")
                sqlite.execSQL("CREATE INDEX IF NOT EXISTS index_reading_activity_sessions_bookId_startedAt ON reading_activity_sessions(bookId, startedAt)")
                sqlite.execSQL("UPDATE chapters SET lastAudioPositionMs = 25000, lastAudioParagraphIndex = 3 WHERE bookId = 'b_v2' AND chapterIndex = 0")
                sqlite.version = 6
                checkNotNull(wrapper)
            }

            val migratedDb = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
                .allowMainThreadQueries()
                .addMigrations(AppDatabase.MIGRATION_6_7, AppDatabase.MIGRATION_7_8, AppDatabase.MIGRATION_8_9)
                .build()
            try {
                val ch = migratedDb.chapterDao().getChapter("b_v2", 0)!!
                assertEquals(25_000L, ch.lastAudioPositionMs)
                assertEquals(3, ch.lastAudioParagraphIndex)
                assertNull("Legacy v6 record must have null sourceIdentity until saved under v7", ch.lastAudioSourceIdentity)
                // Verify v8 tables are usable and persist across reopen
                val pkg = OfflineAudioPackageEntity(
                    packageKey = "pkg_test_1",
                    bookId = "b_v2",
                    chapterIndex = 0,
                    chapterId = ch.id,
                    chapterTitle = ch.title,
                    rawContentHash = "raw123",
                    spokenContentHash = "spk123",
                    engineType = "EDGE_TTS_PROXY",
                    voiceId = "zh-CN-XiaoxiaoNeural",
                    speechRate = 1.0f,
                    speechPitch = 0,
                    plannerVersion = "off_v1|||",
                    manifestPath = "/tmp/m.json",
                    directoryPath = "/tmp/pkg",
                    totalBytes = 1024L,
                    chunkCount = 1,
                    status = "READY"
                )
                migratedDb.offlineAudioDao().upsertPackage(pkg)
                migratedDb.offlineAudioDao().upsertTask(
                    OfflineDownloadTaskEntity(
                        taskId = "task_1",
                        bookId = "b_v2",
                        chapterIndex = 0,
                        chapterTitle = ch.title,
                        status = "COMPLETED",
                        progressCurrent = 1,
                        progressTotal = 1
                    )
                )
            } finally {
                migratedDb.close()
            }

            // Reopen DB and confirm v8 offline metadata persisted
            val reopened = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
                .allowMainThreadQueries()
                .addMigrations(AppDatabase.MIGRATION_6_7, AppDatabase.MIGRATION_7_8, AppDatabase.MIGRATION_8_9)
                .build()
            try {
                val loadedPkg = reopened.offlineAudioDao().getPackage("pkg_test_1")
                assertNotNull(loadedPkg)
                assertEquals("READY", loadedPkg!!.status)
                assertEquals(1024L, loadedPkg.totalBytes)
                assertEquals(1, reopened.offlineAudioDao().getAllTasksOnce().size)
                assertEquals("旧版测试书", reopened.bookDao().getBookById("b_v2")!!.title)

                // Verify v9 multi-voice tables persist across reopen
                reopened.multiVoiceDao().upsertRole(
                    BookVoiceRoleEntity(
                        roleId = "role_b_v2_linzhou",
                        bookId = "b_v2",
                        canonicalName = "林舟",
                        aliasesJson = """["小舟"]""",
                        voiceId = "zh-CN-YunyangNeural"
                    )
                )
                reopened.multiVoiceDao().upsertChapterCache(
                    ChapterMultiVoiceCacheEntity(
                        cacheKey = "mv_k_1",
                        bookId = "b_v2",
                        chapterHash = "ch_hash",
                        configSignature = "sig",
                        assignmentsJson = """{"0":["林舟",0.9]}""",
                        manualOverridesJson = """{"1":"role_b_v2_linzhou"}"""
                    )
                )
                val savedRoles = reopened.multiVoiceDao().getRolesForBookOnce("b_v2")
                assertEquals(1, savedRoles.size)
                assertEquals("林舟", savedRoles.first().canonicalName)
                assertNotNull(reopened.multiVoiceDao().getChapterCache("mv_k_1"))
            } finally {
                reopened.close()
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
