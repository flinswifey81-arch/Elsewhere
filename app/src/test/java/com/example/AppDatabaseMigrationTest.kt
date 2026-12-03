package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AppDatabaseMigrationTest {
    private val databaseName = "migration-test.db"
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(databaseName)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(databaseName)
    }

    @Test
    fun migrationFrom27To28OpensExistingRoomDatabaseAndKeepsStory() = runBlocking {
        // v28 differs from v27 only by three empty tables. Recreate the v27 layout,
        // then reopen through Room so its generated schema validator runs.
        val room = Room.databaseBuilder(context, AppDatabase::class.java, databaseName).build()
        val chat = com.example.data.model.ChatEntity(
            chatId = "keep", displayName = "Existing story", chatType = com.example.data.model.ChatType.SOLO
        )
        try {
            room.chatDao().insertChat(chat)
            val db = room.openHelper.writableDatabase
            db.execSQL("DROP TABLE combined_import_receipts")
            db.execSQL("DROP TABLE identity_collection_characters")
            db.execSQL("DROP TABLE identity_collection_personas")
            db.execSQL("DROP TABLE identity_collections")
            db.version = 27
        } finally { room.close() }
        val upgraded = Room.databaseBuilder(context, AppDatabase::class.java, databaseName)
            .addMigrations(AppDatabase.MIGRATION_27_28, AppDatabase.MIGRATION_28_29).build()
        try {
            assertEquals(29, upgraded.openHelper.writableDatabase.version)
            assertEquals(chat, upgraded.chatDao().getChatById(chat.chatId))
            assertTrue(upgraded.identityCollectionDao().collections().isEmpty())
            assertTrue(upgraded.identityCollectionDao().characters().isEmpty())
            assertTrue(upgraded.identityCollectionDao().personas().isEmpty())
        } finally { upgraded.close() }
    }

    @Test
    fun migrationFrom28To29KeepsExistingStoryAndCreatesOnlyAnEmptyImportReceiptTable() = runBlocking {
        val chat = com.example.data.model.ChatEntity(
            chatId = "preserved-v28", displayName = "Test 1036 Story", chatType = com.example.data.model.ChatType.SOLO
        )
        val room = Room.databaseBuilder(context, AppDatabase::class.java, databaseName).build()
        try {
            room.chatDao().insertChat(chat)
            room.openHelper.writableDatabase.apply {
                execSQL("DROP TABLE combined_import_receipts")
                version = 28
            }
        } finally { room.close() }
        val upgraded = Room.databaseBuilder(context, AppDatabase::class.java, databaseName)
            .addMigrations(AppDatabase.MIGRATION_28_29).build()
        try {
            assertEquals(29, upgraded.openHelper.writableDatabase.version)
            assertEquals(chat, upgraded.chatDao().getChatById(chat.chatId))
            upgraded.openHelper.writableDatabase.query("SELECT COUNT(*) FROM combined_import_receipts").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
        } finally { upgraded.close() }
    }

    @Test
    fun migrationFrom26To27KeepsExistingSettingsAndDefaultsToSpotlight() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(26) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE chat_settings (chatId TEXT NOT NULL PRIMARY KEY, draftMessage TEXT, narratorEnabled INTEGER NOT NULL)")
                        db.execSQL("INSERT INTO chat_settings VALUES ('old', 'my draft', 1)")
                    }
                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int
                    ) = Unit
                }).build()
        )
        try {
            val db = helper.writableDatabase
            AppDatabase.MIGRATION_26_27.migrate(db)
            db.query("SELECT draftMessage, narratorEnabled, naturalSoloCast FROM chat_settings WHERE chatId='old'").use {
                assertTrue(it.moveToFirst())
                assertEquals("my draft", it.getString(0))
                assertEquals(1, it.getInt(1))
                assertEquals(0, it.getInt(2))
            }
        } finally { helper.close() }
    }

    @Test
    fun migrationFrom25To26BuildsReadOnlyFullTextIndexWithoutChangingTranscript() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(25) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("""
                            CREATE TABLE messages (
                                messageId TEXT NOT NULL PRIMARY KEY,
                                chatId TEXT NOT NULL,
                                content TEXT NOT NULL,
                                orderIndex INTEGER NOT NULL,
                                isPrimaryVariant INTEGER NOT NULL
                            )
                        """.trimIndent())
                        db.execSQL("""
                            INSERT INTO messages VALUES
                            ('old', 'main', 'The hidden silver key was discovered.', 4, 1),
                            ('alternate', 'main', 'A discarded alternate silver key.', 5, 0),
                            ('private', 'other', 'Private silver key.', 6, 1)
                        """.trimIndent())
                    }
                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int, newVersion: Int
                    ) = Unit
                }).build()
        )
        try {
            val db = helper.writableDatabase
            AppDatabase.MIGRATION_25_26.migrate(db)
            db.query("""
                SELECT m.messageId FROM messages AS m
                JOIN messages_search_fts AS f ON m.rowid = f.rowid
                WHERE messages_search_fts MATCH '"silver key"'
                  AND m.chatId='main' AND m.isPrimaryVariant=1
            """.trimIndent()).use {
                assertTrue(it.moveToFirst())
                assertEquals("old", it.getString(0))
                assertTrue(!it.moveToNext())
            }
            db.query("SELECT COUNT(*) FROM messages").use {
                assertTrue(it.moveToFirst())
                assertEquals(3, it.getInt(0))
            }
            db.query("SELECT content FROM messages WHERE messageId='old'").use {
                assertTrue(it.moveToFirst())
                assertEquals("The hidden silver key was discovered.", it.getString(0))
            }
        } finally { helper.close() }
    }

    @Test
    fun migrationFrom24To25PreservesExistingCampaignsAndChatLocalStoryMemory() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(24) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("""
                            CREATE TABLE campaigns (
                                campaignId TEXT NOT NULL PRIMARY KEY, worldId TEXT NOT NULL,
                                title TEXT NOT NULL
                            )
                        """.trimIndent())
                        db.execSQL("""
                            CREATE TABLE campaign_chapters (
                                chapterId TEXT NOT NULL PRIMARY KEY, campaignId TEXT NOT NULL,
                                chatId TEXT NOT NULL, title TEXT NOT NULL
                            )
                        """.trimIndent())
                        db.execSQL("""
                            CREATE TABLE story_memories (
                                memoryId TEXT NOT NULL PRIMARY KEY, chatId TEXT NOT NULL,
                                content TEXT NOT NULL
                            )
                        """.trimIndent())
                        db.execSQL("INSERT INTO campaigns VALUES ('original-campaign', 'world', 'Keep')")
                        db.execSQL("INSERT INTO campaign_chapters VALUES ('original-chapter', 'original-campaign', 'original-chat', 'Keep chapter')")
                        db.execSQL("INSERT INTO story_memories VALUES ('memory-original', 'original-chat', 'Keep chat-only secret')")
                    }
                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int
                    ) = Unit
                })
                .build()
        )
        try {
            val db = helper.writableDatabase
            AppDatabase.MIGRATION_24_25.migrate(db)
            db.query("SELECT content FROM story_memories WHERE memoryId='memory-original'")
                .use { c ->
                    assertTrue(c.moveToFirst())
                    assertEquals("Keep chat-only secret", c.getString(0))
                }
            db.query("SELECT title FROM campaigns WHERE campaignId='original-campaign'")
                .use { c ->
                    assertTrue(c.moveToFirst())
                    assertEquals("Keep", c.getString(0))
                }
            db.query("SELECT * FROM campaign_memory_shares").use { c ->
                assertEquals(0, c.count)
            }
            db.query("PRAGMA index_list('campaign_memory_shares')").use { c ->
                assertTrue(c.count >= 3)
            }
        } finally {
            helper.close()
        }
    }

    @Test
    fun migrationFrom23To24AddsThreadTableWithoutChangingExistingPrivateJournal() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(23) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("""
                            CREATE TABLE campaigns (
                                campaignId TEXT NOT NULL PRIMARY KEY,
                                worldId TEXT NOT NULL,
                                title TEXT NOT NULL,
                                summary TEXT NOT NULL,
                                createdAt INTEGER NOT NULL,
                                updatedAt INTEGER NOT NULL
                            )
                        """.trimIndent())
                        db.execSQL("""
                            CREATE TABLE campaign_chapters (
                                chapterId TEXT NOT NULL PRIMARY KEY,
                                campaignId TEXT NOT NULL,
                                chatId TEXT NOT NULL,
                                ordinal INTEGER NOT NULL,
                                title TEXT NOT NULL,
                                recap TEXT NOT NULL,
                                state TEXT NOT NULL,
                                createdAt INTEGER NOT NULL,
                                updatedAt INTEGER NOT NULL
                            )
                        """.trimIndent())
                        db.execSQL("""
                            CREATE TABLE campaign_journal_entries (
                                journalEntryId TEXT NOT NULL PRIMARY KEY,
                                campaignId TEXT NOT NULL,
                                chapterId TEXT,
                                sourceChatId TEXT,
                                sourceMessageId TEXT,
                                sourceVariantGroupId TEXT,
                                sourceOrderIndex INTEGER,
                                sourceContentSha256 TEXT,
                                entryType TEXT NOT NULL,
                                title TEXT NOT NULL,
                                body TEXT NOT NULL,
                                createdAt INTEGER NOT NULL,
                                updatedAt INTEGER NOT NULL
                            )
                        """.trimIndent())
                        db.execSQL("""
                            INSERT INTO campaigns VALUES
                            ('campaign-retain', 'world-retain', 'Existing Campaign', '', 10, 11)
                        """.trimIndent())
                        db.execSQL("""
                            INSERT INTO campaign_chapters VALUES
                            ('chapter-retain', 'campaign-retain', 'chat-retain', 1,
                            'Existing Chapter', 'Keep private recap', 'ACTIVE', 12, 13)
                        """.trimIndent())
                        db.execSQL("""
                            INSERT INTO campaign_journal_entries VALUES
                            ('journal-retain', 'campaign-retain', 'chapter-retain', NULL,
                            NULL, NULL, NULL, NULL, 'JOURNAL', 'Private note',
                            'Private content must survive', 14, 15)
                        """.trimIndent())
                    }
                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int, newVersion: Int
                    ) = Unit
                })
                .build()
        )
        try {
            val db = helper.writableDatabase
            AppDatabase.MIGRATION_23_24.migrate(db)
            db.query("SELECT body FROM campaign_journal_entries WHERE journalEntryId='journal-retain'")
                .use { c ->
                    assertTrue(c.moveToFirst())
                    assertEquals("Private content must survive", c.getString(0))
                }
            db.query("SELECT recap FROM campaign_chapters WHERE chapterId='chapter-retain'")
                .use { c ->
                    assertTrue(c.moveToFirst())
                    assertEquals("Keep private recap", c.getString(0))
                }
            db.query("SELECT title FROM campaigns WHERE campaignId='campaign-retain'")
                .use { c ->
                    assertTrue(c.moveToFirst())
                    assertEquals("Existing Campaign", c.getString(0))
                }
            db.query("SELECT * FROM campaign_continuity_items").use { c ->
                assertEquals(0, c.count)
            }
            db.query("PRAGMA index_list('campaign_continuity_items')").use { c ->
                assertTrue(c.count >= 4)
            }
        } finally {
            helper.close()
        }
    }

    @Test
    fun migrationFrom22To23AddsJournalWithoutChangingExistingCampaignAndChapterRows() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(22) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("""
                            CREATE TABLE worlds (
                                worldId TEXT NOT NULL PRIMARY KEY,
                                title TEXT NOT NULL
                            )
                        """.trimIndent())
                        db.execSQL("""
                            CREATE TABLE campaigns (
                                campaignId TEXT NOT NULL PRIMARY KEY,
                                worldId TEXT NOT NULL,
                                title TEXT NOT NULL,
                                summary TEXT NOT NULL,
                                createdAt INTEGER NOT NULL,
                                updatedAt INTEGER NOT NULL
                            )
                        """.trimIndent())
                        db.execSQL("""
                            CREATE TABLE campaign_chapters (
                                chapterId TEXT NOT NULL PRIMARY KEY,
                                campaignId TEXT NOT NULL,
                                chatId TEXT NOT NULL,
                                ordinal INTEGER NOT NULL,
                                title TEXT NOT NULL,
                                recap TEXT NOT NULL,
                                state TEXT NOT NULL,
                                createdAt INTEGER NOT NULL,
                                updatedAt INTEGER NOT NULL
                            )
                        """.trimIndent())
                        db.execSQL("INSERT INTO worlds VALUES ('world-keep', 'Unchanged World')")
                        db.execSQL("INSERT INTO campaigns VALUES ('campaign-keep', 'world-keep', 'Unchanged Campaign', '', 10, 11)")
                        db.execSQL("INSERT INTO campaign_chapters VALUES ('chapter-keep', 'campaign-keep', 'chat-keep', 1, 'Keep Chapter', 'Preserve recap', 'COMPLETE', 12, 13)")
                    }
                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int, newVersion: Int
                    ) = Unit
                })
                .build()
        )
        try {
            val database = helper.writableDatabase
            AppDatabase.MIGRATION_22_23.migrate(database)
            database.query(
                "SELECT title, summary FROM campaigns WHERE campaignId='campaign-keep'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Unchanged Campaign", cursor.getString(0))
                assertEquals("", cursor.getString(1))
            }
            database.query(
                "SELECT recap, state FROM campaign_chapters WHERE chapterId='chapter-keep'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Preserve recap", cursor.getString(0))
                assertEquals("COMPLETE", cursor.getString(1))
            }
            database.query("SELECT * FROM campaign_journal_entries").use { cursor ->
                assertEquals(0, cursor.count)
            }
            database.query("PRAGMA index_list('campaign_journal_entries')").use { cursor ->
                assertTrue(cursor.count >= 3)
            }
        } finally {
            helper.close()
        }
    }

    @Test
    fun migrationFrom1To2PreservesExistingMessagesAndInitializesVariants() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE messages (
                                messageId TEXT NOT NULL PRIMARY KEY,
                                chatId TEXT NOT NULL,
                                speakerType TEXT NOT NULL,
                                speakerId TEXT NOT NULL,
                                speakerDisplayNameSnapshot TEXT NOT NULL,
                                content TEXT NOT NULL,
                                createdAt INTEGER NOT NULL,
                                editedAt INTEGER,
                                orderIndex INTEGER NOT NULL
                            )
                            """.trimIndent()
                        )
                    }

                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int
                    ) = Unit
                })
                .build()
        )

        try {
            val database = helper.writableDatabase
            database.execSQL(
                """
                INSERT INTO messages (
                    messageId, chatId, speakerType, speakerId, speakerDisplayNameSnapshot,
                    content, createdAt, editedAt, orderIndex
                ) VALUES ('message-1', 'chat-1', 'PERSONA', 'persona-1', 'Persona', 'Hello', 1, NULL, 1)
                """.trimIndent()
            )

            AppDatabase.MIGRATION_1_2.migrate(database)

            database.query(
                "SELECT content, variantGroupId, isPrimaryVariant FROM messages WHERE messageId = 'message-1'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Hello", cursor.getString(0))
                assertEquals("message-1", cursor.getString(1))
                assertEquals(1, cursor.getInt(2))
            }

            database.query(
                "SELECT name FROM sqlite_master WHERE type = 'table' AND name IN ('chat_settings', 'generation_metadata')"
            ).use { cursor ->
                assertEquals(2, cursor.count)
            }
        } finally {
            helper.close()
        }
    }

    @Test
    fun migrationFrom2To3AddsLocalMemoryTables() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(2) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int
                    ) = Unit
                })
                .build()
        )

        try {
            val database = helper.writableDatabase
            AppDatabase.MIGRATION_2_3.migrate(database)

            database.query(
                "SELECT name FROM sqlite_master WHERE type = 'table' AND name IN ('roleplay_memories', 'conversation_summaries')"
            ).use { cursor ->
                assertEquals(2, cursor.count)
            }
            database.query(
                "SELECT name FROM sqlite_master WHERE type = 'index' AND name IN ('index_roleplay_memories_chatId', 'index_roleplay_memories_characterId')"
            ).use { cursor ->
                assertEquals(2, cursor.count)
            }
        } finally {
            helper.close()
        }
    }

    @Test
    fun migrationFrom3To18ValidatesAgainstRoomAndPreservesExistingChatData() = runBlocking {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(3) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        createVersion3Schema(db)
                    }

                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int
                    ) = Unit
                })
                .build()
        )

        helper.writableDatabase.apply {
            execSQL("INSERT INTO chats (chatId, displayName, chatType, createdAt, updatedAt) VALUES ('chat-keep', 'Keep Me', 'SOLO', 1, 2)")
            execSQL(
                "INSERT INTO messages (messageId, chatId, speakerType, speakerId, speakerDisplayNameSnapshot, content, createdAt, editedAt, orderIndex, variantGroupId, isPrimaryVariant) " +
                    "VALUES ('message-keep', 'chat-keep', 'PERSONA', 'persona-keep', 'Keeper', 'Preserve this', 3, NULL, 1, 'message-keep', 1)"
            )
        }
        helper.close()

        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, databaseName)
            .addMigrations(
                AppDatabase.MIGRATION_1_2,
                AppDatabase.MIGRATION_2_3,
                AppDatabase.MIGRATION_3_4,
                AppDatabase.MIGRATION_4_5,
                AppDatabase.MIGRATION_5_6,
                AppDatabase.MIGRATION_6_7,
                AppDatabase.MIGRATION_7_8,
                AppDatabase.MIGRATION_8_9,
                AppDatabase.MIGRATION_9_10,
                AppDatabase.MIGRATION_10_11,
                AppDatabase.MIGRATION_11_12,
                AppDatabase.MIGRATION_12_13,
                AppDatabase.MIGRATION_13_14,
                AppDatabase.MIGRATION_14_15,
                AppDatabase.MIGRATION_15_16,
                AppDatabase.MIGRATION_16_17,
                AppDatabase.MIGRATION_17_18,
                AppDatabase.MIGRATION_18_19,
                AppDatabase.MIGRATION_19_20,
                AppDatabase.MIGRATION_20_21,
                AppDatabase.MIGRATION_21_22,
                AppDatabase.MIGRATION_22_23,
                AppDatabase.MIGRATION_23_24,
                AppDatabase.MIGRATION_24_25,
                AppDatabase.MIGRATION_25_26,
                AppDatabase.MIGRATION_26_27,
                AppDatabase.MIGRATION_27_28,
                AppDatabase.MIGRATION_28_29
            )
            .allowMainThreadQueries()
            .build()
        try {
            // Opening through Room executes every migration through 22 and validates the resulting schema.
            migrated.openHelper.writableDatabase
            assertEquals("Keep Me", migrated.chatDao().getChatById("chat-keep")?.displayName)
            assertEquals("Preserve this", migrated.messageDao().getMessagesForChatOnce("chat-keep").single().content)
            assertTrue(migrated.lorebookDao().getLorebooksOnce().isEmpty())
            assertTrue(migrated.scenarioDao().getAll().isEmpty())
            assertTrue(migrated.scenarioDao().sessions().isEmpty())
            assertTrue(migrated.coopDao().getRoomForChat("chat-keep") == null)
            val preserved = migrated.messageDao().getMessagesForChatOnce("chat-keep").single()
            assertTrue(preserved.responsibleParticipantId == null)
            assertTrue(preserved.responsibleDeviceId == null)
            assertTrue(preserved.coOpEventId == null)
            assertTrue(migrated.messageAttachmentDao().getForChat("chat-keep").isEmpty())
            assertTrue(migrated.npcDao().getDossiers("chat-keep").isEmpty())
            assertTrue(migrated.npcDao().getLibraryBanks().isEmpty())
            assertTrue(migrated.worldDao().getWorlds().isEmpty())
            assertTrue(migrated.campaignDao().getAllCampaigns().isEmpty())
            assertTrue(migrated.campaignDao().getAllJournalEntries().isEmpty())
            assertTrue(migrated.chatDao().getChatById("chat-keep")?.contextResetOrderIndex == null)
        } finally {
            migrated.close()
        }
    }

    @Test
    fun migrationFrom13To14AddsEmptyWorldTablesWithoutChangingExistingChats() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(13) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE chats (chatId TEXT NOT NULL PRIMARY KEY, displayName TEXT NOT NULL)")
                    }
                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                }).build()
        )
        try {
            helper.writableDatabase.apply {
                execSQL("INSERT INTO chats (chatId, displayName) VALUES ('existing', 'Preserve')")
                AppDatabase.MIGRATION_13_14.migrate(this)
                query("SELECT displayName FROM chats WHERE chatId = 'existing'").use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("Preserve", cursor.getString(0))
                }
                query("SELECT name FROM sqlite_master WHERE type = 'table' AND name IN ('worlds', 'world_memberships', 'world_cast', 'world_continuity_events')").use { cursor ->
                    assertEquals(4, cursor.count)
                }
                query("SELECT name FROM sqlite_master WHERE type = 'index' AND name IN ('index_world_memberships_worldId', 'index_world_cast_worldId', 'index_world_continuity_events_worldId')").use { cursor ->
                    assertEquals(3, cursor.count)
                }
            }
        } finally {
            helper.close()
        }
    }

    @Test
    fun migrationFrom14To15AddsWorldLinksWithoutLosingWorldMetadata() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(14) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE worlds (worldId TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, description TEXT NOT NULL, settingSummary TEXT NOT NULL, worldRules TEXT NOT NULL, genreTagsJson TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)")
                    }
                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                }).build()
        )
        try {
            helper.writableDatabase.apply {
                execSQL("INSERT INTO worlds VALUES ('world-old', 'Old Mondstadt', '', 'A city', '', '[]', 1, 2)")
                AppDatabase.MIGRATION_14_15.migrate(this)
                query("SELECT title, linksJson, defaultLorebookIdsJson FROM worlds WHERE worldId = 'world-old'").use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("Old Mondstadt", cursor.getString(0))
                    assertTrue(cursor.getString(1).contains("relationships"))
                    assertEquals("[]", cursor.getString(2))
                }
            }
        } finally {
            helper.close()
        }
    }

    @Test
    fun migrationFrom12To13PreservesExistingNpcAndAddsSceneModeDefault() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(12) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE npc_dossiers (npcId TEXT NOT NULL PRIMARY KEY, " +
                                "chatId TEXT NOT NULL, displayName TEXT NOT NULL)"
                        )
                    }
                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int, newVersion: Int
                    ) = Unit
                }).build()
        )
        try {
            helper.writableDatabase.apply {
                execSQL("INSERT INTO npc_dossiers (npcId, chatId, displayName) " +
                    "VALUES ('npc-keep', 'chat-keep', 'The Porter')")
                AppDatabase.MIGRATION_12_13.migrate(this)
                query("SELECT displayName, sceneMode FROM npc_dossiers WHERE npcId = 'npc-keep'")
                    .use { cursor ->
                        assertTrue(cursor.moveToFirst())
                        assertEquals("The Porter", cursor.getString(0))
                        assertEquals("AUTO", cursor.getString(1))
                    }
            }
        } finally {
            helper.close()
        }
    }

    @Test
    fun migrationFrom11To12PreservesGuidanceAndStartsRebalanceInactive() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(11) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE chat_settings (chatId TEXT NOT NULL PRIMARY KEY, coLeadEnsembleEnabled INTEGER NOT NULL DEFAULT 0, narratorEnabled INTEGER NOT NULL DEFAULT 0)")
                    }
                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                }).build()
        )
        try {
            helper.writableDatabase.apply {
                execSQL("INSERT INTO chat_settings (chatId, coLeadEnsembleEnabled, narratorEnabled) VALUES ('chat-keep', 1, 1)")
                AppDatabase.MIGRATION_11_12.migrate(this)
                query("SELECT coLeadEnsembleEnabled, narratorEnabled, coLeadRebalanceTurnsRemaining FROM chat_settings WHERE chatId = 'chat-keep'").use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(1, cursor.getInt(0))
                    assertEquals(1, cursor.getInt(1))
                    assertEquals(0, cursor.getInt(2))
                }
            }
        } finally {
            helper.close()
        }
    }

    @Test
    fun migrationFrom10To11PreservesExistingChatSettingsAndDefaultsCoLeadsOff() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(10) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE chat_settings (chatId TEXT NOT NULL PRIMARY KEY, " +
                                "narratorEnabled INTEGER NOT NULL DEFAULT 0, " +
                                "narratorInstructions TEXT NOT NULL DEFAULT '')"
                        )
                    }
                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int, newVersion: Int
                    ) = Unit
                }).build()
        )
        try {
            helper.writableDatabase.apply {
                execSQL(
                    "INSERT INTO chat_settings (chatId, narratorEnabled, narratorInstructions) " +
                        "VALUES ('chat-keep', 1, 'Existing guidance')"
                )
                AppDatabase.MIGRATION_10_11.migrate(this)
                query(
                    "SELECT narratorEnabled, narratorInstructions, coLeadEnsembleEnabled " +
                        "FROM chat_settings WHERE chatId = 'chat-keep'"
                ).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(1, cursor.getInt(0))
                    assertEquals("Existing guidance", cursor.getString(1))
                    assertEquals(0, cursor.getInt(2))
                }
            }
        } finally {
            helper.close()
        }
    }

    @Test
    fun migrationFrom9To10PreservesPerChatSettingsAndCreatesReusableDefaultsAndNpcLibrary() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(9) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE chat_settings (chatId TEXT NOT NULL PRIMARY KEY, selectedModelId TEXT, providerRoutingMode TEXT NOT NULL, providerEndpoint TEXT, temperature REAL, topP REAL, responseLengthProfile TEXT NOT NULL, customMin INTEGER, customTargetMax INTEGER, customHardMax INTEGER, draftMessage TEXT, narratorEnabled INTEGER NOT NULL DEFAULT 0, narratorInstructions TEXT NOT NULL DEFAULT '')")
                    }
                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                }).build()
        )
        try {
            val db = helper.writableDatabase
            db.execSQL("INSERT INTO chat_settings (chatId, selectedModelId, providerRoutingMode, responseLengthProfile, narratorEnabled, narratorInstructions) VALUES ('old-chat', 'old-model', 'LOCK', 'LONG', 1, 'keep')")
            AppDatabase.MIGRATION_9_10.migrate(db)
            db.query("SELECT selectedModelId, useGlobalEngineDefaults, narratorInstructions FROM chat_settings WHERE chatId='old-chat'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("old-model", cursor.getString(0))
                assertEquals(0, cursor.getInt(1))
                assertEquals("keep", cursor.getString(2))
            }
            db.query("SELECT name FROM sqlite_master WHERE type='table' AND name IN ('engine_defaults','npc_library_banks','npc_library_entries')").use { assertEquals(3, it.count) }
        } finally { helper.close() }
    }

    @Test
    fun migrationFrom8To9PreservesExistingChatAndCreatesScenarioTables() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(8) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE chats (" +
                                "chatId TEXT NOT NULL PRIMARY KEY, displayName TEXT NOT NULL, " +
                                "chatType TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, " +
                                "contextResetOrderIndex INTEGER)"
                        )
                    }

                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int
                    ) = Unit
                })
                .build()
        )

        try {
            val database = helper.writableDatabase
            database.execSQL(
                "INSERT INTO chats (chatId, displayName, chatType, createdAt, updatedAt) " +
                    "VALUES ('chat-keep', 'Keep Me', 'SOLO', 1, 2)"
            )

            AppDatabase.MIGRATION_8_9.migrate(database)

            database.query("SELECT displayName FROM chats WHERE chatId = 'chat-keep'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Keep Me", cursor.getString(0))
            }
            database.query(
                "SELECT name FROM sqlite_master WHERE type = 'table' AND " +
                    "name IN ('scenarios', 'scenario_sessions')"
            ).use { cursor ->
                assertEquals(2, cursor.count)
            }
        } finally {
            helper.close()
        }
    }

    @Test
    fun migrationFrom6To7PreservesChatAndAddsEmptyContextResetBoundary() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(6) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE chats (" +
                                "chatId TEXT NOT NULL PRIMARY KEY, displayName TEXT NOT NULL, " +
                                "chatType TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)"
                        )
                    }

                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int
                    ) = Unit
                })
                .build()
        )

        try {
            val database = helper.writableDatabase
            database.execSQL(
                "INSERT INTO chats (chatId, displayName, chatType, createdAt, updatedAt) " +
                    "VALUES ('chat-keep', 'Keep Me', 'SOLO', 1, 2)"
            )

            AppDatabase.MIGRATION_6_7.migrate(database)

            database.query(
                "SELECT displayName, contextResetOrderIndex FROM chats WHERE chatId = 'chat-keep'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Keep Me", cursor.getString(0))
                assertTrue(cursor.isNull(1))
            }
        } finally {
            helper.close()
        }
    }

    @Test
    fun migrationFrom7To8AddsDurableCoopDeletionTombstones() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(7) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int
                    ) = Unit
                })
                .build()
        )

        try {
            val database = helper.writableDatabase
            database.execSQL(
                """
                CREATE TABLE coop_events (
                    eventId TEXT NOT NULL PRIMARY KEY,
                    roomId TEXT NOT NULL,
                    sequence INTEGER NOT NULL,
                    clientEventId TEXT NOT NULL,
                    originParticipantId TEXT NOT NULL,
                    eventType TEXT NOT NULL,
                    payloadJson TEXT NOT NULL,
                    createdAt INTEGER NOT NULL,
                    originPayloadJson TEXT NOT NULL DEFAULT ''
                )
                """.trimIndent()
            )
            database.execSQL(
                "INSERT INTO coop_events " +
                    "(eventId, roomId, sequence, clientEventId, originParticipantId, eventType, payloadJson, createdAt) " +
                    "VALUES ('delete-event', 'room', 7, 'delete-client', 'host', 'MESSAGE_DELETE', " +
                    "'{\"messageId\":\"deleted-before-upgrade\"}', 8)"
            )
            AppDatabase.MIGRATION_7_8.migrate(database)
            database.execSQL(
                "INSERT INTO coop_message_tombstones " +
                    "(roomId, messageId, deletedSequence, deletedAt) VALUES ('room', 'message', 9, 10)"
            )
            database.query(
                "SELECT deletedSequence, deletedAt FROM coop_message_tombstones " +
                    "WHERE roomId = 'room' AND messageId = 'message'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(9L, cursor.getLong(0))
                assertEquals(10L, cursor.getLong(1))
            }
            database.query(
                "SELECT deletedSequence, deletedAt FROM coop_message_tombstones " +
                    "WHERE roomId = 'room' AND messageId = 'deleted-before-upgrade'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(7L, cursor.getLong(0))
                assertEquals(8L, cursor.getLong(1))
            }
        } finally {
            helper.close()
        }
    }

    @Test
    fun migrationFrom15To16AddsEmptyMemoryTablesWithoutLosingExistingRows() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(15) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE chats (chatId TEXT NOT NULL PRIMARY KEY, displayName TEXT NOT NULL)")
                        db.execSQL("CREATE TABLE roleplay_memories (memoryId TEXT NOT NULL PRIMARY KEY, chatId TEXT NOT NULL, content TEXT NOT NULL)")
                        db.execSQL("CREATE TABLE conversation_summaries (chatId TEXT NOT NULL PRIMARY KEY, summary TEXT NOT NULL)")
                    }
                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                }).build()
        )
        try {
            val db = helper.writableDatabase
            db.execSQL("INSERT INTO chats VALUES ('chat-keep', 'Never Delete')")
            db.execSQL("INSERT INTO roleplay_memories VALUES ('legacy-memory', 'chat-keep', 'Existing Promise')")
            db.execSQL("INSERT INTO conversation_summaries VALUES ('chat-keep', 'Existing Summary')")
            AppDatabase.MIGRATION_15_16.migrate(db)
            db.query("SELECT displayName FROM chats WHERE chatId = 'chat-keep'").use {
                assertTrue(it.moveToFirst())
                assertEquals("Never Delete", it.getString(0))
            }
            db.query("SELECT content FROM roleplay_memories WHERE memoryId = 'legacy-memory'").use {
                assertTrue(it.moveToFirst())
                assertEquals("Existing Promise", it.getString(0))
            }
            db.query("SELECT summary FROM conversation_summaries WHERE chatId = 'chat-keep'").use {
                assertTrue(it.moveToFirst())
                assertEquals("Existing Summary", it.getString(0))
            }
            db.query("SELECT COUNT(*) FROM story_memories").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
            db.query("SELECT COUNT(*) FROM story_memory_actors").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
            db.query("SELECT COUNT(*) FROM story_memory_returns").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
            db.execSQL("""
                INSERT INTO story_memories (memoryId, chatId, ownerId, scope, content,
                  claim, visibility, review, lifecycle, hidden, pinned, originKind,
                  sourceOrderIndex, createdAtEpochMillis, updatedAtEpochMillis)
                VALUES ('memory-new', 'chat-keep', 'chat-keep', 'CHAT', 'Silver compass',
                  'PROMISE', 'STORYTELLER_ONLY', 'APPROVED', 'ACTIVE', 0, 0,
                  'MANUAL', 18, 100, 100)
            """.trimIndent())
            db.execSQL("INSERT INTO story_memory_actors VALUES ('memory-new', 'CHARACTER', 'rowan', 'MENTIONED')")
            db.execSQL("INSERT INTO story_memory_returns VALUES ('memory-new', 19, 'chat-keep', NULL, 20, 1)")
            db.query("SELECT COUNT(*) FROM story_memory_returns").use {
                assertTrue(it.moveToFirst())
                assertEquals(1, it.getInt(0))
            }
        } finally {
            helper.close()
        }
    }

    @Test
    fun migrationFrom16To17KeepsEveryVariantAndIndexesChatScopedLookups() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(16) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("""
                            CREATE TABLE messages (
                                messageId TEXT NOT NULL PRIMARY KEY,
                                chatId TEXT NOT NULL,
                                variantGroupId TEXT NOT NULL,
                                isPrimaryVariant INTEGER NOT NULL,
                                content TEXT NOT NULL
                            )
                        """.trimIndent())
                        db.execSQL("""
                            CREATE TABLE roleplay_memories (
                                memoryId TEXT NOT NULL PRIMARY KEY,
                                chatId TEXT NOT NULL,
                                content TEXT NOT NULL
                            )
                        """.trimIndent())
                    }
                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int
                    ) = Unit
                }).build()
        )
        try {
            val db = helper.writableDatabase
            db.execSQL("INSERT INTO messages VALUES ('m1', 'chat-A', 'v1', 1, 'Primary text')")
            db.execSQL("INSERT INTO messages VALUES ('m2', 'chat-A', 'v1', 0, 'Alternate text')")
            db.execSQL("INSERT INTO messages VALUES ('m3', 'chat-B', 'v1', 1, 'Other chat secret')")
            db.execSQL("INSERT INTO roleplay_memories VALUES ('mem1', 'chat-A', 'Saved canon')")

            AppDatabase.MIGRATION_16_17.migrate(db)

            db.query("SELECT messageId, content, isPrimaryVariant FROM messages WHERE chatId = 'chat-A' ORDER BY messageId").use {
                assertEquals(2, it.count)
                assertTrue(it.moveToFirst())
                assertEquals("m1", it.getString(0))
                assertEquals("Primary text", it.getString(1))
                assertEquals(1, it.getInt(2))
                assertTrue(it.moveToNext())
                assertEquals("m2", it.getString(0))
                assertEquals("Alternate text", it.getString(1))
                assertEquals(0, it.getInt(2))
            }
            db.query("SELECT content FROM roleplay_memories WHERE memoryId = 'mem1'").use {
                assertTrue(it.moveToFirst())
                assertEquals("Saved canon", it.getString(0))
            }
            db.query("SELECT name FROM sqlite_master WHERE type = 'index' AND name = 'index_messages_chatId_variantGroupId'").use {
                assertTrue(it.moveToFirst())
            }
            db.query("EXPLAIN QUERY PLAN SELECT * FROM messages WHERE chatId = 'chat-A' AND variantGroupId IN ('v1')").use {
                assertTrue(it.moveToFirst())
                val details = buildList {
                    do { add(it.getString(3)) } while (it.moveToNext())
                }.joinToString(" ")
                assertTrue("Expected SQLite to use the variant provenance index: $details",
                    details.contains("index_messages_chatId_variantGroupId"))
            }
        } finally {
            helper.close()
        }
    }

    @Test
    fun migrationFrom17To18IndexesSelectedChronologyAndPreservesVariants() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(17) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("""
                            CREATE TABLE messages (
                                messageId TEXT NOT NULL PRIMARY KEY,
                                chatId TEXT NOT NULL,
                                isPrimaryVariant INTEGER NOT NULL,
                                orderIndex INTEGER NOT NULL,
                                content TEXT NOT NULL
                            )
                        """.trimIndent())
                    }
                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int, newVersion: Int
                    ) = Unit
                }).build()
        )
        try {
            val db = helper.writableDatabase
            db.execSQL("INSERT INTO messages VALUES ('first', 'chat-a', 1, 10, 'First canon')")
            db.execSQL("INSERT INTO messages VALUES ('alt', 'chat-a', 0, 10, 'Rejected alternate')")
            db.execSQL("INSERT INTO messages VALUES ('latest', 'chat-a', 1, 20, 'Selected latest')")
            db.execSQL("INSERT INTO messages VALUES ('other', 'chat-b', 1, 30, 'Other private story')")
            AppDatabase.MIGRATION_17_18.migrate(db)
            db.query("SELECT COUNT(*) FROM messages").use {
                assertTrue(it.moveToFirst())
                assertEquals(4, it.getInt(0))
            }
            db.query("SELECT messageId FROM messages WHERE chatId='chat-a' AND isPrimaryVariant=1 ORDER BY orderIndex DESC LIMIT 2").use {
                assertTrue(it.moveToFirst())
                assertEquals("latest", it.getString(0))
                assertTrue(it.moveToNext())
                assertEquals("first", it.getString(0))
            }
            db.query("SELECT isPrimaryVariant, content FROM messages WHERE messageId='alt'").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
                assertEquals("Rejected alternate", it.getString(1))
            }
            db.query("EXPLAIN QUERY PLAN SELECT * FROM messages WHERE chatId='chat-a' AND isPrimaryVariant=1 ORDER BY orderIndex DESC LIMIT 25").use {
                assertTrue(it.moveToFirst())
                val plan = buildList {
                    do { add(it.getString(3)) } while (it.moveToNext())
                }.joinToString(" ")
                assertTrue("Selected-turn query should use its covering index: $plan",
                    plan.contains("index_messages_chatId_isPrimaryVariant_orderIndex"))
            }
        } finally {
            helper.close()
        }
    }

    @Test
    fun migrationFrom18To19PreservesStoryMemoriesAndAddsNullableLineage() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(18) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("""
                            CREATE TABLE story_memories (
                                memoryId TEXT NOT NULL PRIMARY KEY,
                                chatId TEXT NOT NULL,
                                content TEXT NOT NULL
                            )
                        """.trimIndent())
                    }
                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int, newVersion: Int
                    ) = Unit
                }).build()
        )
        try {
            val db = helper.writableDatabase
            db.execSQL("INSERT INTO story_memories VALUES ('original', 'story-a', 'Old promise')")
            AppDatabase.MIGRATION_18_19.migrate(db)
            db.query("SELECT chatId, content, previousStateMemoryId, promiseOutcome FROM story_memories WHERE memoryId = 'original'").use {
                assertTrue(it.moveToFirst())
                assertEquals("story-a", it.getString(0))
                assertEquals("Old promise", it.getString(1))
                assertTrue(it.isNull(2))
                assertTrue(it.isNull(3))
            }
            db.execSQL("INSERT INTO story_memories (memoryId, chatId, content, previousStateMemoryId, promiseOutcome) VALUES ('outcome', 'story-a', 'Promise kept', 'original', 'KEPT')")
            db.query("SELECT content, previousStateMemoryId, promiseOutcome FROM story_memories WHERE memoryId = 'outcome'").use {
                assertTrue(it.moveToFirst())
                assertEquals("Promise kept", it.getString(0))
                assertEquals("original", it.getString(1))
                assertEquals("KEPT", it.getString(2))
            }
            db.query("SELECT name FROM sqlite_master WHERE type='index' AND name='index_story_memories_previousStateMemoryId'").use {
                assertTrue(it.moveToFirst())
            }
        } finally {
            helper.close()
        }
    }

    @Test
    fun migrationFrom19To20AddsKnowledgeHistoryWithoutChangingExistingMemories() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(19) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("""
                            CREATE TABLE story_memories (
                                memoryId TEXT NOT NULL PRIMARY KEY,
                                chatId TEXT NOT NULL,
                                content TEXT NOT NULL
                            )
                        """.trimIndent())
                    }
                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int, newVersion: Int
                    ) = Unit
                }).build()
        )
        try {
            val db = helper.writableDatabase
            db.execSQL("INSERT INTO story_memories VALUES ('old-memory', 'chat-a', 'Keep old canon')")
            AppDatabase.MIGRATION_19_20.migrate(db)
            db.query("SELECT content FROM story_memories WHERE memoryId='old-memory'").use {
                assertTrue(it.moveToFirst())
                assertEquals("Keep old canon", it.getString(0))
            }
            db.query("SELECT COUNT(*) FROM story_memory_knowledge_changes").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
            db.execSQL("""
                INSERT INTO story_memory_knowledge_changes
                (memoryId, revision, characterId, change, latestMessageOrderIndex,
                    wackBoundaryOrderIndex, recordedAtEpochMillis)
                VALUES ('old-memory', 1, 'rowan', 'GRANTED', 18, NULL, 200)
            """.trimIndent())
            db.query("SELECT revision, characterId, change FROM story_memory_knowledge_changes").use {
                assertTrue(it.moveToFirst())
                assertEquals(1L, it.getLong(0))
                assertEquals("rowan", it.getString(1))
                assertEquals("GRANTED", it.getString(2))
            }
            db.query("SELECT name FROM sqlite_master WHERE type='index' AND name='index_story_memory_knowledge_changes_characterId'").use {
                assertTrue(it.moveToFirst())
            }
        } finally {
            helper.close()
        }
    }

    @Test
    fun migrationFrom20To21PreservesMemoriesAndDoesNotInventCharacterPerspectives() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(20) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("""
                            CREATE TABLE story_memories (
                                memoryId TEXT NOT NULL PRIMARY KEY,
                                chatId TEXT NOT NULL,
                                content TEXT NOT NULL
                            )
                        """.trimIndent())
                    }
                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int, newVersion: Int
                    ) = Unit
                }).build()
        )
        try {
            val db = helper.writableDatabase
            db.execSQL("INSERT INTO story_memories VALUES ('old-memory', 'chat-a', 'Original text')")
            AppDatabase.MIGRATION_20_21.migrate(db)
            db.query("SELECT content FROM story_memories WHERE memoryId='old-memory'").use {
                assertTrue(it.moveToFirst())
                assertEquals("Original text", it.getString(0))
            }
            db.query("SELECT COUNT(*) FROM story_memory_perspectives").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
            db.execSQL("""
                INSERT INTO story_memory_perspectives
                (memoryId, characterId, revision, stance, contentSha256, note,
                    latestMessageOrderIndex, wackBoundaryOrderIndex, recordedAtEpochMillis)
                VALUES ('old-memory', 'rowan', 1, 'SUSPECTS',
                    '0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef',
                    NULL, 35, NULL, 1000)
            """.trimIndent())
            db.query("SELECT stance, revision FROM story_memory_perspectives WHERE memoryId='old-memory'").use {
                assertTrue(it.moveToFirst())
                assertEquals("SUSPECTS", it.getString(0))
                assertEquals(1L, it.getLong(1))
            }
            db.query("SELECT name FROM sqlite_master WHERE type='index' AND name='index_story_memory_perspectives_characterId'").use {
                assertTrue(it.moveToFirst())
            }
        } finally {
            helper.close()
        }
    }

    private fun createVersion3Schema(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        listOf(
            "CREATE TABLE IF NOT EXISTS `characters` (`characterId` TEXT NOT NULL, `displayName` TEXT NOT NULL, `characterName` TEXT NOT NULL, `aliases` TEXT NOT NULL, `importSchemaVersion` INTEGER NOT NULL, `identityJson` TEXT, `appearanceJson` TEXT, `personalityJson` TEXT, `voiceJson` TEXT, `behaviorJson` TEXT, `backstoryJson` TEXT, `knowledgeJson` TEXT, `worldContextJson` TEXT, `writingRulesJson` TEXT, `examplesJson` TEXT, `authorNotesJson` TEXT, `extensionFieldsJson` TEXT, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `isArchived` INTEGER NOT NULL, PRIMARY KEY(`characterId`))",
            "CREATE TABLE IF NOT EXISTS `personas` (`personaId` TEXT NOT NULL, `displayName` TEXT NOT NULL, `personaName` TEXT NOT NULL, `aliases` TEXT NOT NULL, `importSchemaVersion` INTEGER NOT NULL, `identityJson` TEXT, `appearanceJson` TEXT, `personalityJson` TEXT, `roleplayProfileJson` TEXT, `backgroundJson` TEXT, `worldContextJson` TEXT, `privateNotesJson` TEXT, `extensionFieldsJson` TEXT, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `isArchived` INTEGER NOT NULL, PRIMARY KEY(`personaId`))",
            "CREATE TABLE IF NOT EXISTS `chats` (`chatId` TEXT NOT NULL, `displayName` TEXT NOT NULL, `chatType` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`chatId`))",
            "CREATE TABLE IF NOT EXISTS `chat_participants` (`chatId` TEXT NOT NULL, `characterId` TEXT NOT NULL, `joinedAt` INTEGER NOT NULL, `isActive` INTEGER NOT NULL, `sortPosition` INTEGER NOT NULL, PRIMARY KEY(`chatId`, `characterId`))",
            "CREATE TABLE IF NOT EXISTS `chat_persona_participants` (`chatId` TEXT NOT NULL, `personaId` TEXT NOT NULL, `joinedAt` INTEGER NOT NULL, `isActive` INTEGER NOT NULL, `sortPosition` INTEGER NOT NULL, PRIMARY KEY(`chatId`, `personaId`))",
            "CREATE TABLE IF NOT EXISTS `messages` (`messageId` TEXT NOT NULL, `chatId` TEXT NOT NULL, `speakerType` TEXT NOT NULL, `speakerId` TEXT NOT NULL, `speakerDisplayNameSnapshot` TEXT NOT NULL, `content` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `editedAt` INTEGER, `orderIndex` INTEGER NOT NULL, `variantGroupId` TEXT NOT NULL, `isPrimaryVariant` INTEGER NOT NULL, PRIMARY KEY(`messageId`))",
            "CREATE TABLE IF NOT EXISTS `relationships` (`relationshipId` TEXT NOT NULL, `sourceCharacterId` TEXT NOT NULL, `targetCharacterId` TEXT NOT NULL, `targetNameSnapshot` TEXT NOT NULL, `relationshipType` TEXT NOT NULL, `dynamic` TEXT NOT NULL, `status` TEXT NOT NULL, `scopeChatId` TEXT, PRIMARY KEY(`relationshipId`))",
            "CREATE TABLE IF NOT EXISTS `chat_settings` (`chatId` TEXT NOT NULL, `selectedModelId` TEXT, `providerRoutingMode` TEXT NOT NULL, `providerEndpoint` TEXT, `temperature` REAL, `topP` REAL, `responseLengthProfile` TEXT NOT NULL, `customMin` INTEGER, `customTargetMax` INTEGER, `customHardMax` INTEGER, `draftMessage` TEXT, PRIMARY KEY(`chatId`))",
            "CREATE TABLE IF NOT EXISTS `generation_metadata` (`messageId` TEXT NOT NULL, `requestedModelId` TEXT, `resolvedModelId` TEXT, `promptTokens` INTEGER, `completionTokens` INTEGER, `totalTokens` INTEGER, `reasoningTokens` INTEGER, `cachedTokens` INTEGER, `reportedCost` REAL, `finishReason` TEXT, `provider` TEXT, `generationTimeMs` INTEGER, PRIMARY KEY(`messageId`))",
            "CREATE TABLE IF NOT EXISTS `roleplay_memories` (`memoryId` TEXT NOT NULL, `chatId` TEXT NOT NULL, `characterId` TEXT NOT NULL, `category` TEXT NOT NULL, `content` TEXT NOT NULL, `sourceMessageId` TEXT, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`memoryId`))",
            "CREATE INDEX IF NOT EXISTS `index_roleplay_memories_chatId` ON `roleplay_memories` (`chatId`)",
            "CREATE INDEX IF NOT EXISTS `index_roleplay_memories_characterId` ON `roleplay_memories` (`characterId`)",
            "CREATE TABLE IF NOT EXISTS `conversation_summaries` (`chatId` TEXT NOT NULL, `summary` TEXT NOT NULL, `summarizedThroughOrderIndex` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`chatId`))"
        ).forEach(db::execSQL)
    }
}
