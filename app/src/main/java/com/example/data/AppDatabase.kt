package com.example.data

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.model.*

const val APP_DATABASE_VERSION = 29

@Database(
    entities = [
        CharacterEntity::class,
        PersonaEntity::class,
        ChatEntity::class,
        ChatParticipantEntity::class,
        ChatPersonaParticipantEntity::class,
        MessageEntity::class,
        MessageSearchFtsEntity::class,
        RelationshipEntity::class,
        ChatSettingsEntity::class,
        GenerationMetadataEntity::class,
        RoleplayMemoryEntity::class,
        StoryMemoryEntity::class,
        StoryMemoryActorEntity::class,
        StoryMemoryReturnEntity::class,
        StoryMemoryKnowledgeChangeEntity::class,
        StoryMemoryPerspectiveEntity::class,
        ConversationSummaryEntity::class,
        LorebookEntity::class,
        LorebookEntryEntity::class,
        ChatLorebookAttachmentEntity::class,
        ChatLorebookEntryOverlayEntity::class,
        CoopRoomEntity::class,
        CoopParticipantEntity::class,
        CoopPersonaOwnershipEntity::class,
        CoopEventEntity::class,
        CoopMessageTombstoneEntity::class,
        MessageAttachmentEntity::class,
        NpcDossierEntity::class,
        NpcBankSettingsEntity::class,
        NpcDossierUpdateEntity::class,
        ScenarioEntity::class,
        ScenarioSessionEntity::class,
        EngineDefaultsEntity::class,
        NpcLibraryBankEntity::class,
        NpcLibraryEntryEntity::class,
        WorldEntity::class,
        WorldMembershipEntity::class,
        WorldCastEntity::class,
        WorldContinuityEventEntity::class,
        CampaignEntity::class,
        CampaignChapterEntity::class,
        CampaignJournalEntryEntity::class,
        CampaignContinuityItemEntity::class,
        CampaignMemoryShareEntity::class,
        IdentityCollectionEntity::class,
        IdentityCollectionCharacterEntity::class,
        IdentityCollectionPersonaEntity::class,
        CombinedImportReceipt::class
    ],
    version = APP_DATABASE_VERSION,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun characterDao(): CharacterDao
    abstract fun personaDao(): PersonaDao
    abstract fun chatDao(): ChatDao
    abstract fun messageDao(): MessageDao
    abstract fun memoryDao(): MemoryDao
    abstract fun storyMemoryDao(): StoryMemoryDao
    abstract fun lorebookDao(): LorebookDao
    abstract fun coopDao(): CoopDao
    abstract fun messageAttachmentDao(): MessageAttachmentDao
    abstract fun npcDao(): NpcDao
    abstract fun scenarioDao(): ScenarioDao
    abstract fun backupDao(): BackupDao
    abstract fun worldDao(): WorldDao
    abstract fun campaignDao(): CampaignDao

    abstract fun identityCollectionDao(): IdentityCollectionDao
    abstract fun combinedImportReceiptDao(): CombinedImportReceiptDao

    companion object {
        /** Durable witness for coordinated combined import file promotion. */
        val MIGRATION_28_29 = object : Migration(28, 29) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE combined_import_receipts (id TEXT NOT NULL PRIMARY KEY)")
            }
        }

        /** Local Library organization only: neither profiles nor stories are rewritten. */
        val MIGRATION_27_28 = object : Migration(27, 28) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE identity_collections (collectionId TEXT NOT NULL PRIMARY KEY, label TEXT NOT NULL)")
                db.execSQL("""
                    CREATE TABLE identity_collection_characters (
                        collectionId TEXT NOT NULL, characterId TEXT NOT NULL,
                        PRIMARY KEY(collectionId, characterId),
                        FOREIGN KEY(collectionId) REFERENCES identity_collections(collectionId) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(characterId) REFERENCES characters(characterId) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX index_identity_collection_characters_characterId ON identity_collection_characters(characterId)")
                db.execSQL("""
                    CREATE TABLE identity_collection_personas (
                        collectionId TEXT NOT NULL, personaId TEXT NOT NULL,
                        PRIMARY KEY(collectionId, personaId),
                        FOREIGN KEY(collectionId) REFERENCES identity_collections(collectionId) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(personaId) REFERENCES personas(personaId) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX index_identity_collection_personas_personaId ON identity_collection_personas(personaId)")
            }
        }

        /** Add the Solo cast preference without changing existing chats or their Spotlight. */
        val MIGRATION_26_27 = object : Migration(26, 27) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_settings ADD COLUMN naturalSoloCast INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * Stage 2 local historical search index. Additive only: the existing
         * messages/variants stay untouched. Existing messages are indexed once
         * during migration; Room owns the content-sync triggers afterwards.
         * External-content FTS avoids duplicating the transcript itself.
         */
        val MIGRATION_25_26 = object : Migration(25, 26) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE VIRTUAL TABLE IF NOT EXISTS `messages_search_fts`
                    USING FTS4(`content` TEXT, content=`messages`, tokenize=unicode61)
                """.trimIndent())
                db.execSQL(
                    "INSERT INTO `messages_search_fts`(`messages_search_fts`) VALUES('rebuild')"
                )
            }
        }

        /** Explicit Campaign memory pointers; no existing Story Memory is copied or rewritten. */
        val MIGRATION_24_25 = object : Migration(24, 25) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS campaign_memory_shares (
                        campaignId TEXT NOT NULL,
                        sourceMemoryId TEXT NOT NULL,
                        sourceChapterId TEXT NOT NULL,
                        sourceContentSha256 TEXT NOT NULL,
                        approvedAt INTEGER NOT NULL,
                        PRIMARY KEY(campaignId, sourceMemoryId),
                        FOREIGN KEY(campaignId) REFERENCES campaigns(campaignId)
                            ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(sourceMemoryId) REFERENCES story_memories(memoryId)
                            ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(sourceChapterId) REFERENCES campaign_chapters(chapterId)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_campaign_memory_shares_sourceMemoryId ON campaign_memory_shares(sourceMemoryId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_campaign_memory_shares_sourceChapterId ON campaign_memory_shares(sourceChapterId)")
            }
        }

        /** Stage 5: additive arcs / promises / threads; no chat mutation. */
        val MIGRATION_23_24 = object : Migration(23, 24) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS campaign_continuity_items (
                        itemId TEXT NOT NULL PRIMARY KEY,
                        campaignId TEXT NOT NULL,
                        itemType TEXT NOT NULL,
                        title TEXT NOT NULL,
                        details TEXT NOT NULL,
                        status TEXT NOT NULL,
                        resolution TEXT NOT NULL,
                        openedChapterId TEXT,
                        closedChapterId TEXT,
                        sourceJournalEntryId TEXT,
                        createdAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL,
                        FOREIGN KEY(campaignId) REFERENCES campaigns(campaignId)
                            ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(openedChapterId) REFERENCES campaign_chapters(chapterId)
                            ON UPDATE NO ACTION ON DELETE SET NULL,
                        FOREIGN KEY(closedChapterId) REFERENCES campaign_chapters(chapterId)
                            ON UPDATE NO ACTION ON DELETE SET NULL,
                        FOREIGN KEY(sourceJournalEntryId) REFERENCES campaign_journal_entries(journalEntryId)
                            ON UPDATE NO ACTION ON DELETE SET NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_campaign_continuity_items_campaignId ON campaign_continuity_items(campaignId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_campaign_continuity_items_openedChapterId ON campaign_continuity_items(openedChapterId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_campaign_continuity_items_closedChapterId ON campaign_continuity_items(closedChapterId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_campaign_continuity_items_sourceJournalEntryId ON campaign_continuity_items(sourceJournalEntryId)")
            }
        }

        /** Additive private journal/checkpoint storage. No existing story rows are rewritten. */
        val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS campaign_journal_entries (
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
                        updatedAt INTEGER NOT NULL,
                        FOREIGN KEY(campaignId) REFERENCES campaigns(campaignId)
                            ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(chapterId) REFERENCES campaign_chapters(chapterId)
                            ON UPDATE NO ACTION ON DELETE SET NULL,
                        FOREIGN KEY(sourceMessageId) REFERENCES messages(messageId)
                            ON UPDATE NO ACTION ON DELETE SET NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_campaign_journal_entries_campaignId ON campaign_journal_entries(campaignId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_campaign_journal_entries_chapterId ON campaign_journal_entries(chapterId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_campaign_journal_entries_sourceMessageId ON campaign_journal_entries(sourceMessageId)")
            }
        }

        /** Private Campaign records and chapter links; never rewrite existing chats. */
        val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS campaigns (
                        campaignId TEXT NOT NULL PRIMARY KEY,
                        worldId TEXT NOT NULL,
                        title TEXT NOT NULL,
                        summary TEXT NOT NULL,
                        createdAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL,
                        FOREIGN KEY(worldId) REFERENCES worlds(worldId)
                            ON UPDATE NO ACTION ON DELETE RESTRICT
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_campaigns_worldId ON campaigns(worldId)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS campaign_chapters (
                        chapterId TEXT NOT NULL PRIMARY KEY,
                        campaignId TEXT NOT NULL,
                        chatId TEXT NOT NULL,
                        ordinal INTEGER NOT NULL,
                        title TEXT NOT NULL,
                        recap TEXT NOT NULL,
                        state TEXT NOT NULL,
                        createdAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL,
                        FOREIGN KEY(campaignId) REFERENCES campaigns(campaignId)
                            ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(chatId) REFERENCES chats(chatId)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_campaign_chapters_campaignId ON campaign_chapters(campaignId)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_campaign_chapters_chatId ON campaign_chapters(chatId)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_campaign_chapters_campaignId_ordinal ON campaign_chapters(campaignId, ordinal)")
            }
        }

        /**
         * Append-only per-Character fictional perspectives. Existing KNOWS
         * permissions remain unchanged, and old chats acquire no invented states.
         */
        val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS story_memory_perspectives (
                        memoryId TEXT NOT NULL,
                        characterId TEXT NOT NULL,
                        revision INTEGER NOT NULL,
                        stance TEXT NOT NULL,
                        contentSha256 TEXT NOT NULL,
                        note TEXT,
                        latestMessageOrderIndex INTEGER,
                        wackBoundaryOrderIndex INTEGER,
                        recordedAtEpochMillis INTEGER NOT NULL,
                        PRIMARY KEY(memoryId, characterId, revision),
                        FOREIGN KEY(memoryId) REFERENCES story_memories(memoryId)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_story_memory_perspectives_characterId " +
                        "ON story_memory_perspectives(characterId)"
                )
            }
        }

        /**
         * Append-only explicit knowledge assignments. Existing KNOWS rows
         * retain their exact current behavior; no historic state is invented.
         */
        val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS story_memory_knowledge_changes (
                        memoryId TEXT NOT NULL,
                        revision INTEGER NOT NULL,
                        characterId TEXT NOT NULL,
                        change TEXT NOT NULL,
                        latestMessageOrderIndex INTEGER,
                        wackBoundaryOrderIndex INTEGER,
                        recordedAtEpochMillis INTEGER NOT NULL,
                        PRIMARY KEY(memoryId, revision, characterId),
                        FOREIGN KEY(memoryId) REFERENCES story_memories(memoryId)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_story_memory_knowledge_changes_characterId " +
                        "ON story_memory_knowledge_changes(characterId)"
                )
            }
        }

        /** Append-only memory-state metadata. Existing memories keep NULL lineage. */
        val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE story_memories ADD COLUMN previousStateMemoryId TEXT")
                db.execSQL("ALTER TABLE story_memories ADD COLUMN promiseOutcome TEXT")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_story_memories_previousStateMemoryId " +
                        "ON story_memories(previousStateMemoryId)"
                )
            }
        }

        /** Additive index for bounded selected-turn chronology; preserves all variants. */
        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_messages_chatId_isPrimaryVariant_orderIndex " +
                        "ON messages(chatId, isPrimaryVariant, orderIndex)"
                )
            }
        }

        /** Additive performance-only index. No table rebuilds or record rewrites. */
        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_messages_chatId_variantGroupId " +
                        "ON messages(chatId, variantGroupId)"
                )
            }
        }

        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Additive only. Never mutate old roleplay_memories or summaries.
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS story_memories (
                        memoryId TEXT NOT NULL PRIMARY KEY,
                        chatId TEXT NOT NULL,
                        ownerId TEXT NOT NULL,
                        scope TEXT NOT NULL,
                        branchId TEXT,
                        content TEXT NOT NULL,
                        claim TEXT NOT NULL,
                        visibility TEXT NOT NULL,
                        review TEXT NOT NULL,
                        lifecycle TEXT NOT NULL,
                        hidden INTEGER NOT NULL,
                        pinned INTEGER NOT NULL,
                        originKind TEXT NOT NULL,
                        sourceMessageId TEXT,
                        sourceVariantGroupId TEXT,
                        sourceOrderIndex INTEGER NOT NULL,
                        sourceSpeakerType TEXT,
                        sourceSpeakerId TEXT,
                        sourceCreatedAtEpochMillis INTEGER,
                        sourceSha256 TEXT,
                        believedByKind TEXT,
                        believedById TEXT,
                        createdAtEpochMillis INTEGER NOT NULL,
                        updatedAtEpochMillis INTEGER NOT NULL,
                        userEditedAt INTEGER,
                        FOREIGN KEY(chatId) REFERENCES chats(chatId) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_story_memories_chatId ON story_memories(chatId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_story_memories_sourceMessageId ON story_memories(sourceMessageId)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS story_memory_actors (
                        memoryId TEXT NOT NULL,
                        actorKind TEXT NOT NULL,
                        actorId TEXT NOT NULL,
                        relation TEXT NOT NULL,
                        PRIMARY KEY(memoryId, actorKind, actorId, relation),
                        FOREIGN KEY(memoryId) REFERENCES story_memories(memoryId) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS story_memory_returns (
                        memoryId TEXT NOT NULL,
                        resetBoundaryOrderIndex INTEGER NOT NULL,
                        chatId TEXT NOT NULL,
                        branchId TEXT,
                        approvedAtOrderIndex INTEGER NOT NULL,
                        initiatedByUser INTEGER NOT NULL,
                        PRIMARY KEY(memoryId, resetBoundaryOrderIndex),
                        FOREIGN KEY(memoryId) REFERENCES story_memories(memoryId) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
            }
        }

        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE worlds ADD COLUMN linksJson TEXT NOT NULL DEFAULT '{\"cast_roles\":[],\"relationships\":[]}'")
                db.execSQL("ALTER TABLE worlds ADD COLUMN defaultLorebookIdsJson TEXT NOT NULL DEFAULT '[]'")
            }
        }

        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Additive Worlds tables. Legacy chats and all user content remain untouched.
                db.execSQL("CREATE TABLE IF NOT EXISTS worlds (worldId TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, description TEXT NOT NULL, settingSummary TEXT NOT NULL, worldRules TEXT NOT NULL, genreTagsJson TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS world_memberships (worldId TEXT NOT NULL, resourceType TEXT NOT NULL, resourceId TEXT NOT NULL, createdAt INTEGER NOT NULL, PRIMARY KEY(worldId, resourceType, resourceId), FOREIGN KEY(worldId) REFERENCES worlds(worldId) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_world_memberships_worldId ON world_memberships(worldId)")
                db.execSQL("CREATE TABLE IF NOT EXISTS world_cast (worldCharacterId TEXT NOT NULL PRIMARY KEY, worldId TEXT NOT NULL, name TEXT NOT NULL, aliasesJson TEXT NOT NULL, identity TEXT NOT NULL, appearance TEXT NOT NULL, personality TEXT NOT NULL, voice TEXT NOT NULL, backstory TEXT NOT NULL, motivations TEXT NOT NULL, knowledgeLimits TEXT NOT NULL, role TEXT NOT NULL, provenanceKind TEXT NOT NULL, provenanceId TEXT, lockedFieldsJson TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, FOREIGN KEY(worldId) REFERENCES worlds(worldId) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_world_cast_worldId ON world_cast(worldId)")
                db.execSQL("CREATE TABLE IF NOT EXISTS world_continuity_events (eventId TEXT NOT NULL PRIMARY KEY, worldId TEXT NOT NULL, title TEXT NOT NULL, facts TEXT NOT NULL, status TEXT NOT NULL, sourceChatId TEXT, relatedCastIdsJson TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, FOREIGN KEY(worldId) REFERENCES worlds(worldId) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_world_continuity_events_worldId ON world_continuity_events(worldId)")
            }
        }

        // Production/Test database version 13 already owns the NPC scene-mode column.
        // Worlds must not reuse that schema number for unrelated tables.
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE npc_dossiers ADD COLUMN sceneMode TEXT NOT NULL DEFAULT 'AUTO'")
            }
        }

        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_settings ADD COLUMN coLeadRebalanceTurnsRemaining INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_settings ADD COLUMN coLeadEnsembleEnabled INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_settings ADD COLUMN useGlobalEngineDefaults INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE TABLE IF NOT EXISTS engine_defaults (defaultsId TEXT NOT NULL PRIMARY KEY, selectedModelId TEXT, providerRoutingMode TEXT NOT NULL, providerEndpoint TEXT, temperature REAL, topP REAL, responseLengthProfile TEXT NOT NULL, customMin INTEGER, customTargetMax INTEGER, customHardMax INTEGER)")
                db.execSQL("CREATE TABLE IF NOT EXISTS npc_library_banks (bankId TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS npc_library_entries (libraryNpcId TEXT NOT NULL PRIMARY KEY, bankId TEXT NOT NULL, displayName TEXT NOT NULL, aliasesJson TEXT NOT NULL, role TEXT NOT NULL, appearance TEXT NOT NULL, personality TEXT NOT NULL, relationshipToPersona TEXT NOT NULL, personaRelationshipsJson TEXT NOT NULL, characterKnowledgeJson TEXT NOT NULL, goals TEXT NOT NULL, secrets TEXT NOT NULL, authorNotes TEXT NOT NULL, keepInScene INTEGER NOT NULL, extensionFieldsJson TEXT, sortPosition INTEGER NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_npc_library_entries_bankId ON npc_library_entries(bankId)")
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS scenarios (scenarioId TEXT NOT NULL PRIMARY KEY, definitionJson TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS scenario_sessions (chatId TEXT NOT NULL PRIMARY KEY, scenarioId TEXT NOT NULL, definitionJson TEXT NOT NULL, FOREIGN KEY(chatId) REFERENCES chats(chatId) ON UPDATE NO ACTION ON DELETE CASCADE)")
            }
        }

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Modify messages table
                db.execSQL("ALTER TABLE messages ADD COLUMN variantGroupId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE messages ADD COLUMN isPrimaryVariant INTEGER NOT NULL DEFAULT 1")
                db.execSQL("UPDATE messages SET variantGroupId = messageId")
                
                // Create chat_settings table
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS chat_settings (
                        chatId TEXT NOT NULL PRIMARY KEY,
                        selectedModelId TEXT,
                        providerRoutingMode TEXT NOT NULL,
                        providerEndpoint TEXT,
                        temperature REAL,
                        topP REAL,
                        responseLengthProfile TEXT NOT NULL,
                        customMin INTEGER,
                        customTargetMax INTEGER,
                        customHardMax INTEGER,
                        draftMessage TEXT
                    )
                """.trimIndent())
                
                // Create generation_metadata table
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS generation_metadata (
                        messageId TEXT NOT NULL PRIMARY KEY,
                        requestedModelId TEXT,
                        resolvedModelId TEXT,
                        promptTokens INTEGER,
                        completionTokens INTEGER,
                        totalTokens INTEGER,
                        reasoningTokens INTEGER,
                        cachedTokens INTEGER,
                        reportedCost REAL,
                        finishReason TEXT,
                        provider TEXT,
                        generationTimeMs INTEGER
                    )
                """.trimIndent())
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS roleplay_memories (
                        memoryId TEXT NOT NULL PRIMARY KEY,
                        chatId TEXT NOT NULL,
                        characterId TEXT NOT NULL,
                        category TEXT NOT NULL,
                        content TEXT NOT NULL,
                        sourceMessageId TEXT,
                        createdAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_roleplay_memories_chatId ON roleplay_memories(chatId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_roleplay_memories_characterId ON roleplay_memories(characterId)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS conversation_summaries (
                        chatId TEXT NOT NULL PRIMARY KEY,
                        summary TEXT NOT NULL,
                        summarizedThroughOrderIndex INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS lorebooks (
                        lorebookId TEXT NOT NULL PRIMARY KEY,
                        schemaVersion INTEGER NOT NULL,
                        name TEXT NOT NULL,
                        description TEXT NOT NULL,
                        enabled INTEGER NOT NULL,
                        scopeType TEXT NOT NULL,
                        storyId TEXT,
                        createdAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS lorebook_entries (
                        entryId TEXT NOT NULL PRIMARY KEY,
                        lorebookId TEXT NOT NULL,
                        title TEXT NOT NULL,
                        enabled INTEGER NOT NULL,
                        activationMode TEXT NOT NULL,
                        keys TEXT NOT NULL,
                        secondaryKeys TEXT NOT NULL,
                        matchMode TEXT NOT NULL,
                        caseSensitive INTEGER NOT NULL,
                        wholeWords INTEGER NOT NULL,
                        canonContent TEXT NOT NULL,
                        canonLocked INTEGER NOT NULL,
                        currentContent TEXT NOT NULL,
                        priority INTEGER NOT NULL,
                        position TEXT NOT NULL,
                        tags TEXT NOT NULL,
                        notes TEXT NOT NULL,
                        createdAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_lorebook_entries_lorebookId ON lorebook_entries(lorebookId)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS chat_lorebook_attachments (
                        chatId TEXT NOT NULL,
                        lorebookId TEXT NOT NULL,
                        isEnabled INTEGER NOT NULL,
                        sortPosition INTEGER NOT NULL,
                        attachedAt INTEGER NOT NULL,
                        PRIMARY KEY(chatId, lorebookId)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_chat_lorebook_attachments_lorebookId ON chat_lorebook_attachments(lorebookId)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS chat_lorebook_entry_overlays (
                        chatId TEXT NOT NULL,
                        entryId TEXT NOT NULL,
                        hasCurrentOverride INTEGER NOT NULL,
                        currentContent TEXT NOT NULL,
                        manualActive INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL,
                        PRIMARY KEY(chatId, entryId)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_chat_lorebook_entry_overlays_entryId ON chat_lorebook_entry_overlays(entryId)")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN responsibleParticipantId TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN responsibleDeviceId TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN coOpEventId TEXT")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_messages_coOpEventId ON messages(coOpEventId)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS coop_rooms (
                        roomId TEXT NOT NULL PRIMARY KEY,
                        chatId TEXT NOT NULL,
                        localRole TEXT NOT NULL,
                        hostParticipantId TEXT NOT NULL,
                        localParticipantId TEXT NOT NULL,
                        payerMode TEXT NOT NULL,
                        selectedPayerParticipantId TEXT,
                        hostAddress TEXT,
                        hostPort INTEGER NOT NULL,
                        hostPublicKey TEXT NOT NULL,
                        hostKeyFingerprint TEXT NOT NULL,
                        pairingSalt TEXT NOT NULL,
                        pairingCodeHash TEXT NOT NULL,
                        connectionState TEXT NOT NULL,
                        orderBase INTEGER NOT NULL,
                        nextHostSequence INTEGER NOT NULL,
                        lastAppliedSequence INTEGER NOT NULL,
                        activeGenerationRequestId TEXT,
                        createdAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_coop_rooms_chatId ON coop_rooms(chatId)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS coop_participants (
                        participantId TEXT NOT NULL PRIMARY KEY,
                        roomId TEXT NOT NULL,
                        deviceId TEXT NOT NULL,
                        displayName TEXT NOT NULL,
                        isHost INTEGER NOT NULL,
                        isConnected INTEGER NOT NULL,
                        joinedAt INTEGER NOT NULL,
                        lastSeenAt INTEGER NOT NULL,
                        sortPosition INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_coop_participants_roomId ON coop_participants(roomId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_coop_participants_deviceId ON coop_participants(deviceId)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS coop_persona_ownership (
                        roomId TEXT NOT NULL,
                        personaId TEXT NOT NULL,
                        participantId TEXT NOT NULL,
                        personaDisplayNameSnapshot TEXT NOT NULL,
                        isActive INTEGER NOT NULL,
                        sortPosition INTEGER NOT NULL,
                        PRIMARY KEY(roomId, personaId)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_coop_persona_ownership_participantId ON coop_persona_ownership(participantId)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS coop_events (
                        eventId TEXT NOT NULL PRIMARY KEY,
                        roomId TEXT NOT NULL,
                        sequence INTEGER NOT NULL,
                        clientEventId TEXT NOT NULL,
                        originParticipantId TEXT NOT NULL,
                        eventType TEXT NOT NULL,
                        payloadJson TEXT NOT NULL,
                        createdAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_coop_events_roomId_sequence ON coop_events(roomId, sequence)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_coop_events_roomId_clientEventId ON coop_events(roomId, clientEventId)")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE generation_metadata ADD COLUMN isPartial INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE generation_metadata ADD COLUMN wasUserStopped INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE chat_settings ADD COLUMN narratorEnabled INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE chat_settings ADD COLUMN narratorInstructions TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE coop_participants ADD COLUMN identityPublicKey TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE coop_events ADD COLUMN originPayloadJson TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE coop_events ADD COLUMN originSignature TEXT NOT NULL DEFAULT ''")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS message_attachments (
                        attachmentId TEXT NOT NULL PRIMARY KEY,
                        chatId TEXT NOT NULL,
                        messageId TEXT,
                        relativePath TEXT NOT NULL,
                        mimeType TEXT NOT NULL,
                        byteSize INTEGER NOT NULL,
                        pixelWidth INTEGER NOT NULL,
                        pixelHeight INTEGER NOT NULL,
                        sha256 TEXT NOT NULL,
                        sortPosition INTEGER NOT NULL,
                        createdAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_message_attachments_chatId ON message_attachments(chatId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_message_attachments_messageId ON message_attachments(messageId)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS npc_dossiers (
                        npcId TEXT NOT NULL PRIMARY KEY,
                        chatId TEXT NOT NULL,
                        displayName TEXT NOT NULL,
                        aliasesJson TEXT NOT NULL,
                        role TEXT NOT NULL,
                        appearance TEXT NOT NULL,
                        personality TEXT NOT NULL,
                        relationshipToPersona TEXT NOT NULL,
                        personaRelationshipsJson TEXT NOT NULL,
                        characterKnowledgeJson TEXT NOT NULL,
                        goals TEXT NOT NULL,
                        secrets TEXT NOT NULL,
                        authorNotes TEXT NOT NULL,
                        keepInScene INTEGER NOT NULL,
                        isManualBase INTEGER NOT NULL,
                        extensionFieldsJson TEXT,
                        createdAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_npc_dossiers_chatId ON npc_dossiers(chatId)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS npc_bank_settings (
                        chatId TEXT NOT NULL PRIMARY KEY,
                        isEnabled INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS npc_dossier_updates (
                        updateId TEXT NOT NULL PRIMARY KEY,
                        chatId TEXT NOT NULL,
                        npcId TEXT NOT NULL,
                        sourceMessageId TEXT NOT NULL,
                        variantGroupId TEXT NOT NULL,
                        sourceOrderIndex INTEGER NOT NULL,
                        sourceRevision INTEGER NOT NULL,
                        fieldName TEXT NOT NULL,
                        oldValue TEXT,
                        newValue TEXT NOT NULL,
                        isApplied INTEGER NOT NULL,
                        createdAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_npc_dossier_updates_chatId ON npc_dossier_updates(chatId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_npc_dossier_updates_npcId ON npc_dossier_updates(npcId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_npc_dossier_updates_sourceMessageId ON npc_dossier_updates(sourceMessageId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_npc_dossier_updates_variantGroupId ON npc_dossier_updates(variantGroupId)")
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_npc_dossier_updates_sourceMessageId_sourceRevision_npcId_fieldName " +
                        "ON npc_dossier_updates(sourceMessageId, sourceRevision, npcId, fieldName)"
                )
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chats ADD COLUMN contextResetOrderIndex INTEGER")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS coop_message_tombstones (
                        roomId TEXT NOT NULL,
                        messageId TEXT NOT NULL,
                        deletedSequence INTEGER NOT NULL,
                        deletedAt INTEGER NOT NULL,
                        PRIMARY KEY(roomId, messageId)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_coop_message_tombstones_messageId " +
                        "ON coop_message_tombstones(messageId)"
                )
                // Version 7 already persisted the ordered co-op event log. Reconstruct deletion
                // history so a peer cannot resurrect a message ID that was deleted before this
                // durable tombstone table existed.
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO coop_message_tombstones
                        (roomId, messageId, deletedSequence, deletedAt)
                    SELECT
                        roomId,
                        json_extract(payloadJson, '$.messageId'),
                        MAX(sequence),
                        MAX(createdAt)
                    FROM coop_events
                    WHERE eventType = 'MESSAGE_DELETE'
                        AND json_valid(payloadJson) = 1
                        AND typeof(json_extract(payloadJson, '$.messageId')) = 'text'
                        AND length(json_extract(payloadJson, '$.messageId')) BETWEEN 1 AND 200
                    GROUP BY roomId, json_extract(payloadJson, '$.messageId')
                    """.trimIndent()
                )
            }
        }
    }
}
