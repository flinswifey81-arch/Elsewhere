package com.example.domain.backup

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.BuildConfig
import com.example.R
import com.example.data.APP_DATABASE_VERSION
import com.example.data.AppDatabase
import com.example.data.model.*
import com.example.domain.repository.AppearanceRepository
import com.example.domain.repository.AppearanceSettings
import com.example.domain.repository.AppDataMaintenanceCoordinator
import com.example.domain.repository.ColorPalette
import com.example.domain.repository.MessageAttachmentRepository
import com.example.domain.repository.MessageRepository
import com.example.domain.repository.ProfileImageKind
import com.example.domain.repository.ProfileImageRepository
import com.example.domain.repository.StaleAppDataMutationException
import com.example.domain.repository.ThemeMode
import com.example.domain.story.StoryResponse
import com.example.domain.story.StoryResponseCodec
import com.example.domain.story.StorySegment
import com.example.domain.story.StorySegmentType
import com.example.domain.coop.CoopCodec
import com.example.domain.coop.CoopMessagePayload
import com.example.domain.coop.CoopParticipantDto
import com.example.phone.CharacterPhotoBank
import com.example.phone.LocalAudioTrack
import com.example.phone.LocalMusicPlaylist
import com.example.phone.PhoneGalleryStore
import com.example.phone.PhoneMusicConfig
import com.example.phone.PhoneMusicStore
import com.example.phone.StoryPhoneActions
import com.example.phone.phoneMusicHash
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
class BackupRepositoryTest {
    private lateinit var context: Context
    private val databases = mutableListOf<AppDatabase>()
    private val scopes = mutableListOf<CoroutineScope>()
    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        cleanPrivateBackupFiles()
    }

    @After
    fun tearDown() {
        databases.forEach(AppDatabase::close)
        scopes.forEach(CoroutineScope::cancel)
        cleanPrivateBackupFiles()
    }

    @Test
    fun encryptedBackupRestoresTypedCollectionMembershipsWithoutChangingProfileIdentity() = runBlocking {
        val source = environment()
        val shared = "same-profile-id"
        source.database.characterDao().insertCharacter(character(shared, "Alex"))
        source.database.characterDao().insertCharacter(character("other", "Alex"))
        source.database.personaDao().insertPersona(PersonaEntity(
            personaId = shared, displayName = "Alex · Player", personaName = "Alex", aliases = emptyList(),
            importSchemaVersion = 1, identityJson = null, appearanceJson = null, personalityJson = null,
            roleplayProfileJson = null, backgroundJson = null, worldContextJson = null, privateNotesJson = null,
            extensionFieldsJson = null
        ))
        val repository = com.example.domain.repository.IdentityCollectionRepository(source.database)
        repository.save(null, "After Hours", CollectionIdentityKind.CHARACTER, setOf(shared), emptySet())
        val id = repository.observe().first().single().collection.collectionId
        repository.save(id, "After Hours", CollectionIdentityKind.PERSONA, setOf(shared), emptySet())
        repository.save(null, "Studio", CollectionIdentityKind.CHARACTER, setOf(shared, "other"), emptySet())
        source.database.characterDao().insertCharacter(character(shared, "Alex · Garage"))
        val expected = repository.observe().first()
        assertEquals(2, expected.count { it.contains(CollectionIdentityKind.CHARACTER, shared) })
        assertEquals(1, expected.count { it.contains(CollectionIdentityKind.PERSONA, shared) })

        val encrypted = ByteArrayOutputStream()
        source.repository.exportEncrypted(encrypted, PASSPHRASE.toCharArray())
        val target = environment()
        target.repository.restoreEncrypted(ByteArrayInputStream(encrypted.toByteArray()), PASSPHRASE.toCharArray())
        val restored = com.example.domain.repository.IdentityCollectionRepository(target.database)
        assertEquals(expected, restored.observe().first())
        restored.delete(id)
        assertEquals("Alex · Garage", target.database.characterDao().getCharacterById(shared)?.displayName)
        assertEquals("Alex", target.database.personaDao().getPersonaById(shared)?.personaName)
        target.database.characterDao().deleteCharacterById(shared)
        assertEquals(listOf("other"), restored.observe().first().single().characters.map { it.characterId })
        assertNotNull(target.database.personaDao().getPersonaById(shared))
    }

    @Test
    fun encryptedBackupPreservesChatWorldAndCampaignCoversIndependently() = runBlocking {
        val from=environment()
        val world=com.example.domain.repository.WorldRepository(from.database).createWorld("Cover test")
        val campaign=com.example.domain.repository.CampaignRepository(from.database).createCampaign(world.worldId,"Timeline")
        val chat=ChatEntity(chatId="cover-story",displayName="Cover story",chatType=ChatType.SOLO)
        from.database.chatDao().insertChat(chat)
        val png=File(context.cacheDir,"cover-fixture.png")
        android.graphics.Bitmap.createBitmap(36,24,android.graphics.Bitmap.Config.ARGB_8888).let { bitmap ->
            bitmap.eraseColor(android.graphics.Color.BLUE)
            png.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
            bitmap.recycle()
        }
        val owners=listOf(ProfileImageKind.CHAT_COVER to chat.chatId,ProfileImageKind.WORLD_COVER to world.worldId,
            ProfileImageKind.CAMPAIGN_COVER to campaign.campaignId)
        try {
            val expected=owners.associateWith { (kind,id) ->
                from.profileImages.replaceImage(kind,id,android.net.Uri.fromFile(png)).readBytes()
            }
            val encrypted=ByteArrayOutputStream()
            val preview=from.repository.exportEncrypted(encrypted,PASSPHRASE.toCharArray())
            assertEquals(3,preview.profileImages)
            owners.forEach { (kind,id) -> from.profileImages.removeImage(kind,id) }
            val target=environment()
            target.repository.restoreEncrypted(ByteArrayInputStream(encrypted.toByteArray()),PASSPHRASE.toCharArray())
            owners.forEach { (kind,id) ->
                assertArrayEquals(expected.getValue(kind to id),target.profileImages.resolveImage(kind,id)!!.readBytes())
            }
            target.profileImages.removeImage(ProfileImageKind.CHAT_COVER,chat.chatId)
            assertTrue(target.profileImages.resolveImage(ProfileImageKind.WORLD_COVER,world.worldId)!!.isFile)
            assertTrue(target.profileImages.resolveImage(ProfileImageKind.CAMPAIGN_COVER,campaign.campaignId)!!.isFile)
            assertNotNull(target.database.chatDao().getChatById(chat.chatId))
        } finally { png.delete() }
    }

    @Test
    fun encryptedBackupKeepsReusableNpcAndChatCoverWithTheSameRawIdSeparate() = runBlocking {
        val source = environment()
        val id = "shared-image-owner-id"
        source.database.chatDao().insertChat(ChatEntity(chatId = id, displayName = "Night city", chatType = ChatType.SOLO))
        val bank = NpcLibraryBankEntity(bankId = "fixture-bank", name = "Night city cast")
        source.database.npcDao().insertLibraryBank(bank)
        source.database.npcDao().insertLibraryEntries(
            listOf(NpcLibraryEntryEntity(libraryNpcId = id, bankId = bank.bankId, displayName = "Archivist"))
        )
        val originals = mapOf(ProfileImageKind.CHAT_COVER to Color.BLUE, ProfileImageKind.NPC_LIBRARY to Color.YELLOW)
            .mapValues { (kind, color) ->
                val file = File(context.cacheDir, "distinct-${kind.name}.png")
                try {
                    file.writeBytes(pngBytes(color))
                    source.profileImages.replaceImage(kind, id, android.net.Uri.fromFile(file)).readBytes()
                } finally {
                    file.delete()
                }
            }
        val encrypted = ByteArrayOutputStream()
        assertEquals(2, source.repository.exportEncrypted(encrypted, PASSPHRASE.toCharArray()).profileImages)
        originals.keys.forEach { source.profileImages.removeImage(it, id) }
        val target = environment()
        target.repository.restoreEncrypted(ByteArrayInputStream(encrypted.toByteArray()), PASSPHRASE.toCharArray())
        originals.forEach { (kind, bytes) ->
            assertArrayEquals(bytes, target.profileImages.resolveImage(kind, id)!!.readBytes())
        }
    }

    @Test
    fun encryptedBackupRoundTripsStoryMemoryActorKnowledgeAndExplicitWackReturn() = runBlocking {
        val source = environment()
        val chat = ChatEntity(chatId = "story-v16", displayName = "Memory Archive", chatType = ChatType.SOLO)
        source.database.chatDao().insertChat(chat)
        val record = StoryMemoryEntity(
            memoryId = "story-1", chatId = chat.chatId, ownerId = chat.chatId,
            content = "The chapel bell conceals a letter.",
            claim = "SECRET", visibility = "STORYTELLER_ONLY",
            originKind = "MANUAL", sourceOrderIndex = 17L,
            createdAtEpochMillis = 1_700L, updatedAtEpochMillis = 1_800L,
            pinned = true
        )
        source.database.storyMemoryDao().insert(record)
        source.database.storyMemoryDao().insertActor(
            StoryMemoryActorEntity(record.memoryId, "CHARACTER", "rowan", "MENTIONED")
        )
        source.database.storyMemoryDao().insertReturn(
            StoryMemoryReturnEntity(
                memoryId = record.memoryId,
                resetBoundaryOrderIndex = 25L,
                chatId = chat.chatId,
                branchId = null,
                approvedAtOrderIndex = 26L,
                initiatedByUser = true
            )
        )
        val encrypted = ByteArrayOutputStream()
        source.repository.exportEncrypted(encrypted, PASSPHRASE.toCharArray())
        val target = environment()
        target.repository.restoreEncrypted(ByteArrayInputStream(encrypted.toByteArray()), PASSPHRASE.toCharArray())
        assertEquals(source.database.storyMemoryDao().getAll(), target.database.storyMemoryDao().getAll())
        assertEquals(source.database.storyMemoryDao().getAllActors(), target.database.storyMemoryDao().getAllActors())
        assertEquals(source.database.storyMemoryDao().getAllReturns(), target.database.storyMemoryDao().getAllReturns())
        assertEquals("Memory Archive", target.database.chatDao().getChatById(chat.chatId)?.displayName)
    }

    @Test
    fun encryptedBackupPreservesIndependentCampaignChaptersAndRestoresOverExistingCampaigns() = runBlocking {
        val source = environment()
        val worldRepo = com.example.domain.repository.WorldRepository(source.database)
        val campaignRepo = com.example.domain.repository.CampaignRepository(source.database)
        val world = worldRepo.createWorld("Shared setting")
        val first = campaignRepo.createCampaign(world.worldId, "First playthrough")
        val second = campaignRepo.createCampaign(world.worldId, "Second playthrough")
        source.database.chatDao().insertChat(ChatEntity(
            chatId = "campaign-chat-a", displayName = "Journey A", chatType = ChatType.SOLO
        ))
        source.database.chatDao().insertChat(ChatEntity(
            chatId = "campaign-chat-b", displayName = "Journey B", chatType = ChatType.GROUP
        ))
        val chapterA = campaignRepo.addChapter(first.campaignId, "campaign-chat-a", "First chapter")
        campaignRepo.addChapter(second.campaignId, "campaign-chat-b", "Separate chapter")
        campaignRepo.updateChapter(first.campaignId, chapterA.chapterId, "Revised chapter",
            "Private story recap only for A.", true)
        source.database.messageDao().insertMessage(MessageEntity(
            messageId = "campaign-message-a", chatId = "campaign-chat-a",
            speakerType = SpeakerType.CHARACTER, speakerId = "npc-a",
            speakerDisplayNameSnapshot = "NPC", content = "An existing narrative turn.",
            orderIndex = 1L
        ))
        val checkpoint = campaignRepo.saveCheckpoint(
            first.campaignId, chapterA.chapterId, "Retain selected branch", "A private checkpoint."
        )
        val note = campaignRepo.addJournalNote(
            second.campaignId, "A different timeline", "Only Campaign B should see this."
        )
        assertEquals("campaign-message-a", checkpoint.sourceMessageId)
        val arc = campaignRepo.addContinuityItem(
            first.campaignId, "ARC", "Chapter arc",
            "Only Campaign A had this arc.", chapterA.chapterId, checkpoint.journalEntryId
        )
        val promise = campaignRepo.addContinuityItem(
            second.campaignId, "PROMISE", "Return a letter",
            "Only Campaign B has this unresolved obligation."
        )
        val completedArc = campaignRepo.updateContinuityItem(
            first.campaignId, arc.itemId, arc.title, arc.details,
            "COMPLETE", "The arc ended in the first chapter.", chapterA.chapterId
        )
        assertEquals("COMPLETE", completedArc.status)
        assertEquals("OPEN", promise.status)
        val sourceMemory = com.example.domain.repository.StoryMemoryRepository(source.database)
            .saveManual("campaign-chat-a", "A private silver compass promise.")
        val share = campaignRepo.shareStoryMemoryWithCampaign(
            first.campaignId, "campaign-chat-a", sourceMemory.memoryId
        )
        assertEquals(sourceMemory.memoryId, share.sourceMemoryId)
        val bytes = ByteArrayOutputStream()
        val preview = source.repository.exportEncrypted(bytes, PASSPHRASE.toCharArray())
        assertEquals(2, preview.campaigns)
        assertEquals(2, preview.campaignJournalEntries)
        assertEquals(2, preview.campaignContinuityItems)
        assertEquals(1, preview.campaignMemoryShares)

        val target = environment()
        val targetWorld = com.example.domain.repository.WorldRepository(target.database).createWorld("Pre-restore")
        val targetCampaign = com.example.domain.repository.CampaignRepository(target.database)
            .createCampaign(targetWorld.worldId, "Old campaign")
        assertNotNull(target.database.campaignDao().getCampaign(targetCampaign.campaignId))

        target.repository.restoreEncrypted(ByteArrayInputStream(bytes.toByteArray()), PASSPHRASE.toCharArray())
        assertEquals(source.database.campaignDao().getAllCampaigns(),
            target.database.campaignDao().getAllCampaigns())
        assertEquals(source.database.campaignDao().getAllChapters(),
            target.database.campaignDao().getAllChapters())
        assertEquals(source.database.campaignDao().getAllJournalEntries(),
            target.database.campaignDao().getAllJournalEntries())
        assertEquals(source.database.campaignDao().getAllContinuityItems(),
            target.database.campaignDao().getAllContinuityItems())
        assertEquals(source.database.campaignDao().getAllMemoryShares(),
            target.database.campaignDao().getAllMemoryShares())
        assertEquals("A private silver compass promise.",
            target.database.storyMemoryDao().get(sourceMemory.memoryId)?.content)
        assertEquals(1, target.database.campaignDao().continuityItems(first.campaignId).size)
        assertEquals(1, target.database.campaignDao().continuityItems(second.campaignId).size)
        assertEquals("COMPLETE",
            target.database.campaignDao().getContinuityItem(arc.itemId)?.status)
        assertEquals("OPEN",
            target.database.campaignDao().getContinuityItem(promise.itemId)?.status)
        assertEquals(1, target.database.campaignDao().journal(first.campaignId).size)
        assertEquals(1, target.database.campaignDao().journal(second.campaignId).size)
        assertEquals("A private checkpoint.",
            target.database.campaignDao().getJournalEntry(checkpoint.journalEntryId)?.body)
        assertEquals("Only Campaign B should see this.",
            target.database.campaignDao().getJournalEntry(note.journalEntryId)?.body)
        assertEquals("Private story recap only for A.",
            target.database.campaignDao().chapters(first.campaignId).single().recap)
        assertTrue(target.database.campaignDao().chapters(second.campaignId)
            .none { it.chatId == "campaign-chat-a" })
        assertNotNull(target.database.messageDao().getMessageById("campaign-message-a"))
        assertTrue(target.database.campaignDao().forWorld(targetWorld.worldId).isEmpty())
    }

    @Test
    fun encryptedBackupPreservesPendingAndRejectedMessageCandidatesWithoutApprovingThem() = runBlocking {
        val source = environment()
        val chatId = "review-backup"
        source.database.chatDao().insertChat(
            ChatEntity(chatId = chatId, displayName = "Review archive", chatType = ChatType.SOLO)
        )
        source.database.messageDao().insertMessage(MessageEntity(
            messageId = "discovery-source", chatId = chatId,
            speakerType = SpeakerType.CHARACTER, speakerId = "rowan",
            speakerDisplayNameSnapshot = "Rowan",
            content = "We discovered the ancient map behind the portrait.",
            orderIndex = 1L
        ))
        source.database.messageDao().insertMessage(MessageEntity(
            messageId = "promise-source", chatId = chatId,
            speakerType = SpeakerType.PERSONA, speakerId = "mara",
            speakerDisplayNameSnapshot = "Mara",
            content = "I promise to return the sapphire pendant.",
            orderIndex = 2L
        ))
        val memory = com.example.domain.repository.StoryMemoryRepository(source.database)
        assertEquals(2, memory.scanRecentCandidateMessages(chatId).newCandidates)
        val proposal = source.database.storyMemoryDao().forChat(chatId).first {
            it.sourceMessageId == "promise-source"
        }
        memory.reviewCandidate(chatId, proposal.memoryId, approve = false)
        val originals = source.database.storyMemoryDao().forChat(chatId)
        assertEquals(setOf("PENDING_REVIEW", "REJECTED"), originals.map { it.review }.toSet())

        val encrypted = ByteArrayOutputStream()
        source.repository.exportEncrypted(encrypted, PASSPHRASE.toCharArray())
        val target = environment()
        target.repository.restoreEncrypted(
            ByteArrayInputStream(encrypted.toByteArray()), PASSPHRASE.toCharArray()
        )
        assertEquals(source.database.storyMemoryDao().getAll(),
            target.database.storyMemoryDao().getAll())
        assertEquals(setOf("PENDING_REVIEW", "REJECTED"),
            target.database.storyMemoryDao().forChat(chatId).map { it.review }.toSet())
        val targetStory = com.example.domain.repository.StoryMemoryRepository(target.database)
        assertEquals(0, targetStory.scanRecentCandidateMessages(chatId).newCandidates)
        assertTrue(targetStory.retrieveForGeneration(
            chatId,
            com.example.domain.memory.StoryActorRef(
                com.example.domain.memory.StoryActorKind.NARRATOR, "narrator:$chatId"
            ),
            sceneText = "ancient map sapphire pendant"
        ).selected.isEmpty())
    }

    @Test
    fun encryptedBackupPreservesLinkedPromiseOutcomeAndNoImplicitKnowledge() = runBlocking {
        val source = environment()
        val chatId = "promise-backup"
        source.database.characterDao().insertCharacter(character("rowan", "Rowan"))
        source.database.personaDao().insertPersona(
            PersonaEntity(
                personaId = "mara", displayName = "Mara", personaName = "Mara",
                aliases = emptyList(), importSchemaVersion = 1,
                identityJson = null, appearanceJson = null, personalityJson = null,
                roleplayProfileJson = null, backgroundJson = null,
                worldContextJson = null, privateNotesJson = null, extensionFieldsJson = null
            )
        )
        source.database.chatDao().insertChat(
            ChatEntity(chatId = chatId, displayName = "Promise archive", chatType = ChatType.SOLO)
        )
        source.database.chatDao().insertChatParticipant(
            ChatParticipantEntity(chatId = chatId, characterId = "rowan")
        )
        source.database.chatDao().insertChatPersonaParticipant(
            ChatPersonaParticipantEntity(chatId = chatId, personaId = "mara")
        )
        val from = com.example.domain.memory.StoryActorRef(
            com.example.domain.memory.StoryActorKind.PERSONA, "mara"
        )
        val to = com.example.domain.memory.StoryActorRef(
            com.example.domain.memory.StoryActorKind.CHARACTER, "rowan"
        )
        val story = com.example.domain.repository.StoryMemoryRepository(source.database)
        val original = story.savePromise(
            chatId, from, to, "Mara promises Rowan the silver key."
        )
        val resolution = story.closePromise(
            chatId, original.memory.memoryId,
            com.example.domain.repository.StoryPromiseOutcome.KEPT,
            "Mara delivered the key personally."
        )
        assertEquals(original.memory.memoryId, resolution.memory.previousStateMemoryId)
        val encrypted = ByteArrayOutputStream()
        source.repository.exportEncrypted(encrypted, PASSPHRASE.toCharArray())
        val target = environment()
        target.repository.restoreEncrypted(
            ByteArrayInputStream(encrypted.toByteArray()), PASSPHRASE.toCharArray()
        )
        assertEquals(source.database.storyMemoryDao().getAll(),
            target.database.storyMemoryDao().getAll())
        assertEquals(source.database.storyMemoryDao().getAllActors(),
            target.database.storyMemoryDao().getAllActors())
        val restored = com.example.domain.repository.StoryMemoryRepository(target.database)
        val history = restored.getPromiseHistory(chatId)
        assertEquals(2, history.size)
        assertEquals(listOf("SUPERSEDED", "RESOLVED"), history.map { it.memory.lifecycle })
        assertEquals("KEPT", history.last().memory.promiseOutcome)
        assertEquals(history.first().memory.memoryId, history.last().memory.previousStateMemoryId)
        assertEquals(from, history.last().from)
        assertEquals(to, history.last().to)
        assertTrue(restored.getCharacterKnowers(chatId, history.last().memory.memoryId).isEmpty())
    }

    @Test
    fun encryptedBackupPreservesTypedRelationshipHistoryAndSupersededState() = runBlocking {
        val source = environment()
        val chatId = "relationship-backup"
        source.database.characterDao().insertCharacter(character("rowan", "Rowan"))
        source.database.personaDao().insertPersona(
            PersonaEntity(
                personaId = "mara", displayName = "Mara", personaName = "Mara",
                aliases = emptyList(), importSchemaVersion = 1,
                identityJson = null, appearanceJson = null, personalityJson = null,
                roleplayProfileJson = null, backgroundJson = null,
                worldContextJson = null, privateNotesJson = null,
                extensionFieldsJson = null
            )
        )
        source.database.chatDao().insertChat(
            ChatEntity(chatId = chatId, displayName = "Relationship history", chatType = ChatType.SOLO)
        )
        source.database.chatDao().insertChatParticipant(
            ChatParticipantEntity(chatId = chatId, characterId = "rowan")
        )
        source.database.chatDao().insertChatPersonaParticipant(
            ChatPersonaParticipantEntity(chatId = chatId, personaId = "mara")
        )
        val story = com.example.domain.repository.StoryMemoryRepository(source.database)
        val from = com.example.domain.memory.StoryActorRef(
            com.example.domain.memory.StoryActorKind.PERSONA, "mara"
        )
        val to = com.example.domain.memory.StoryActorRef(
            com.example.domain.memory.StoryActorKind.CHARACTER, "rowan"
        )
        val first = story.saveRelationshipChange(
            chatId, from, to, "Mara distrusts Rowan after their argument."
        )
        story.setCharacterKnowledge(chatId, first.memory.memoryId, setOf("rowan"))
        story.setCharacterKnowledge(chatId, first.memory.memoryId, emptySet())
        assertEquals(2, source.database.storyMemoryDao().getAllKnowledgeChanges().size)
        story.recordCharacterPerspective(
            chatId, first.memory.memoryId, "rowan",
            com.example.domain.memory.StoryCharacterPerspective.SUSPECTS,
            "The apology may be a trap."
        )
        story.recordCharacterPerspective(
            chatId, first.memory.memoryId, "rowan",
            com.example.domain.memory.StoryCharacterPerspective.BELIEVES,
            "Rowan considers forgiveness plausible."
        )
        story.saveRelationshipChange(
            chatId, from, to, "Rowan made amends; Mara forgives him.",
            supersedeMemoryId = first.memory.memoryId
        )

        val encrypted = ByteArrayOutputStream()
        source.repository.exportEncrypted(encrypted, PASSPHRASE.toCharArray())
        val target = environment()
        target.repository.restoreEncrypted(
            ByteArrayInputStream(encrypted.toByteArray()), PASSPHRASE.toCharArray()
        )
        assertEquals(source.database.storyMemoryDao().getAll(),
            target.database.storyMemoryDao().getAll())
        assertEquals(source.database.storyMemoryDao().getAllActors(),
            target.database.storyMemoryDao().getAllActors())
        assertEquals(source.database.storyMemoryDao().getAllKnowledgeChanges(),
            target.database.storyMemoryDao().getAllKnowledgeChanges())
        assertEquals(source.database.storyMemoryDao().getAllPerspectives(),
            target.database.storyMemoryDao().getAllPerspectives())
        val restored = com.example.domain.repository.StoryMemoryRepository(target.database)
            .getRelationshipHistory(chatId)
        assertEquals(2, restored.size)
        assertEquals(listOf("SUPERSEDED", "ACTIVE"),
            restored.map { it.memory.lifecycle })
        assertEquals(listOf(from, from), restored.map { it.from })
        assertEquals(listOf(to, to), restored.map { it.to })
        assertEquals("Mara distrusts Rowan after their argument.",
            restored.first().memory.content)
        assertEquals("Rowan made amends; Mara forgives him.",
            restored.last().memory.content)
    }

    @Test
    fun historicalPayloadWithoutV16MemoryListsDecodesToEmptyCollections() {
        val json = BackupArchiveIO(moshi, BuildConfig.APPLICATION_ID).payloadToJson(completePayload())
        val historical = listOf("storyMemories", "storyMemoryActors", "storyMemoryReturns")
            .fold(json) { current, field ->
                current.replace(Regex(""",\s*"$field"\s*:\s*\[\]"""), "")
            }
        assertNotEquals(json, historical)
        val decoded = requireNotNull(moshi.adapter(BackupPayload::class.java).fromJson(historical))
        assertTrue(decoded.storyMemories.isEmpty())
        assertTrue(decoded.storyMemoryActors.isEmpty())
        assertTrue(decoded.storyMemoryReturns.isEmpty())
        assertEquals(completePayload().chats, decoded.chats)
    }

    /**
     * A synthetic v15-format encrypted archive, with v16 collections ABSENT
     * (not present as empty lists), must restore through the real v16 archive
     * validator and database replacement path. This is not a device-derived
     * production backup and does not satisfy the release's real-data QA gate.
     */
    @Test
    fun encryptedV15ShapeRestoresLegacyHistoryVariantsMemoryAndWackIntoV16() = runBlocking {
        val source = environment()
        val oldCharacter = character("historical-character", "Old Character")
        source.database.characterDao().insertCharacter(oldCharacter)
        val chat = ChatEntity(
            chatId = "historical-chat", displayName = "Old Story",
            chatType = ChatType.SOLO, contextResetOrderIndex = 15L
        )
        source.database.chatDao().insertChat(chat)
        val selected = MessageEntity(
            messageId = "historical-selected", chatId = chat.chatId,
            speakerType = SpeakerType.CHARACTER, speakerId = oldCharacter.characterId,
            speakerDisplayNameSnapshot = "Old Character",
            content = "I promised to bring the map.", orderIndex = 30L,
            variantGroupId = "historical-fork", isPrimaryVariant = true
        )
        val alternate = selected.copy(
            messageId = "historical-alternate",
            content = "I promised to bring the lantern.",
            isPrimaryVariant = false
        )
        source.database.messageDao().insertMessage(selected)
        source.database.messageDao().insertMessage(alternate)
        val originalMemory = RoleplayMemoryEntity(
            memoryId = "historical-memory", chatId = chat.chatId,
            characterId = oldCharacter.characterId,
            category = MemoryCategory.PROMISE,
            content = "Bring the map back to the chapel.",
            sourceMessageId = selected.messageId
        )
        source.database.backupDao().insertRoleplayMemories(listOf(originalMemory))
        source.database.backupDao().insertConversationSummaries(listOf(
            ConversationSummaryEntity(chat.chatId, "They crossed the ruined bridge.", 30L)
        ))

        val historicalPayload = source.readPayload()
        val archive = BackupArchiveIO(moshi, BuildConfig.APPLICATION_ID)
        val currentJson = archive.payloadToJson(historicalPayload)
        val historicalJson = listOf(
            "storyMemories", "storyMemoryActors", "storyMemoryReturns"
        ).fold(currentJson) { json, field ->
            json.replace(Regex(""",\s*"$field"\s*:\s*\[\]"""), "")
        }
        assertNotEquals(currentJson, historicalJson)
        assertFalse(historicalJson.contains("storyMemories"))
        val manifest = BackupManifest(
            formatVersion = BackupArchiveIO.FORMAT_VERSION,
            applicationId = BuildConfig.APPLICATION_ID,
            appVersionCode = 1L,
            appVersionName = "simulated-v15",
            databaseVersion = 15,
            createdAt = 1_000L,
            payloadSha256 = BackupArchiveIO.sha256(
                ByteArrayInputStream(historicalJson.toByteArray(Charsets.UTF_8))
            ),
            files = emptyList(),
            excludedCategories = emptyList(),
            coopRestoreMode = "OFFLINE_NON_RESUMABLE_HISTORY"
        )
        val plain = ByteArrayOutputStream()
        archive.writePlainZip(
            BackupSnapshot(
                manifest = manifest, payload = historicalPayload,
                payloadJson = historicalJson, binaries = emptyList(),
                stagingDirectory = context.cacheDir
            ), plain
        )
        val encrypted = ByteArrayOutputStream()
        BackupCrypto.encrypt(
            ByteArrayInputStream(plain.toByteArray()), encrypted,
            PASSPHRASE.toCharArray()
        )

        val target = environment()
        val bytes = encrypted.toByteArray()
        val inspection = target.repository.inspectEncryptedForRestore(
            ByteArrayInputStream(bytes), PASSPHRASE.toCharArray()
        )
        assertEquals(15, inspection.preview.databaseVersion)
        val result = target.repository.restoreEncrypted(
            ByteArrayInputStream(bytes), PASSPHRASE.toCharArray(),
            expectedEncryptedSha256 = inspection.encryptedSha256
        )
        val restored = target.readPayload()
        assertEquals(2, result.restoredMessages)
        assertEquals(historicalPayload.chats, restored.chats)
        assertEquals(historicalPayload.messages.toSet(), restored.messages.toSet())
        assertEquals(historicalPayload.roleplayMemories, restored.roleplayMemories)
        assertEquals(historicalPayload.conversationSummaries, restored.conversationSummaries)
        assertEquals(1, restored.messages.count { it.isPrimaryVariant })
        assertEquals(15L, target.database.chatDao().getChatById(chat.chatId)?.contextResetOrderIndex)
        assertTrue(target.database.storyMemoryDao().getAll().isEmpty())
        assertTrue(target.database.storyMemoryDao().getAllActors().isEmpty())
        assertTrue(target.database.storyMemoryDao().getAllReturns().isEmpty())
    }

    @Test
    fun staleWorldChatLinkDoesNotBlockEncryptedBackup() = runBlocking {
        val source = environment()
        val chat = ChatEntity(chatId = "removed-world-chat", displayName = "Disposable", chatType = ChatType.SOLO)
        source.database.chatDao().insertChat(chat)
        val worlds = com.example.domain.repository.WorldRepository(source.database)
        val world = worlds.createWorld("Persistent World")
        worlds.attach(world.worldId, WorldResourceType.CHAT, chat.chatId)
        source.database.chatDao().deleteChat(chat)

        val backup = ByteArrayOutputStream()
        source.repository.exportEncrypted(backup, PASSPHRASE.toCharArray())
        val target = environment()
        target.repository.restoreEncrypted(ByteArrayInputStream(backup.toByteArray()), PASSPHRASE.toCharArray())
        assertEquals("Persistent World", target.database.worldDao().getWorlds().single().title)
        assertTrue(target.database.worldDao().getAllMemberships().isEmpty())
    }

    @Test
    fun encryptedBackupRestoresWorldMembershipCastAndAcceptedContinuity() = runBlocking {
        val source = environment()
        val chat = ChatEntity(chatId = "world-chat", displayName = "World main story", chatType = ChatType.SOLO)
        source.database.chatDao().insertChat(chat)
        val worlds = com.example.domain.repository.WorldRepository(source.database)
        val world = worlds.createWorld("Law & Disorder: Mondstadt")
        worlds.attach(world.worldId, WorldResourceType.CHAT, chat.chatId)
        worlds.createCastMember(world.worldId, "Varka", "Police Commissioner")
        val event = worlds.draftEvent(world.worldId, "Meeting", "Piper meets her Alphas.")
        worlds.acceptEvent(world.worldId, event.eventId)

        val encrypted = ByteArrayOutputStream()
        source.repository.exportEncrypted(encrypted, PASSPHRASE.toCharArray())
        val target = environment()
        target.repository.restoreEncrypted(ByteArrayInputStream(encrypted.toByteArray()), PASSPHRASE.toCharArray())

        assertEquals(source.database.worldDao().getWorlds(), target.database.worldDao().getWorlds())
        assertEquals(source.database.worldDao().getAllMemberships(), target.database.worldDao().getAllMemberships())
        assertEquals(source.database.worldDao().getAllCast(), target.database.worldDao().getAllCast())
        assertEquals(source.database.worldDao().getAllEvents(), target.database.worldDao().getAllEvents())
        assertEquals("ACCEPTED", target.database.worldDao().getAllEvents().single().status)
        assertEquals("World main story", target.database.chatDao().getChatById(chat.chatId)?.displayName)
    }

    @Test
    fun scenarioBackupRestoresDefinitionsSnapshotsNarratorMemoryAndArtwork() = runBlocking {
        val source = environment()
        source.database.personaDao().insertPersona(completePayload().personas.first())
        val scenarios = com.example.domain.repository.ScenarioRepository(source.database)
        val definition = ScenarioDefinition(title = "Court", premise = "A royal invitation", npcs = listOf(ScenarioNpc(name = "Steward")))
        scenarios.save("scenario-1", definition)
        val chatId = scenarios.start("scenario-1", PERSONA_ID)
        source.database.memoryDao().insertMemory(RoleplayMemoryEntity(chatId = chatId, characterId = "narrator:$chatId", category = MemoryCategory.EVENT, content = "The gate is closed"))
        val artwork = pngBytes(Color.BLUE)
        writeAvatar(ProfileImageKind.SCENARIO, "scenario-1", artwork)
        val encrypted = ByteArrayOutputStream()
        source.repository.exportEncrypted(encrypted, PASSPHRASE.toCharArray())
        val target = environment()
        target.repository.restoreEncrypted(ByteArrayInputStream(encrypted.toByteArray()), PASSPHRASE.toCharArray())
        assertEquals(source.database.scenarioDao().getAll(), target.database.scenarioDao().getAll())
        assertEquals(source.database.scenarioDao().sessions(), target.database.scenarioDao().sessions())
        assertEquals(source.database.backupDao().getRoleplayMemories(), target.database.backupDao().getRoleplayMemories())
        assertArrayEquals(artwork, target.profileImages.resolveImage(ProfileImageKind.SCENARIO, "scenario-1")!!.readBytes())
    }

    @Test
    fun olderBackupsWithoutWorldCollectionsStillDecode() {
        val json = BackupArchiveIO(moshi, BuildConfig.APPLICATION_ID).payloadToJson(completePayload())
        val oldJson = listOf("worlds", "worldMemberships", "worldCast", "worldContinuityEvents")
            .fold(json) { current, field ->
                current.replace(Regex(",\\s*\"" + field + "\"\\s*:\\s*\\[\\]"), "")
            }
        assertNotEquals(json, oldJson)
        val decoded = requireNotNull(moshi.adapter(BackupPayload::class.java).fromJson(oldJson))
        assertTrue(decoded.worlds.isEmpty())
        assertTrue(decoded.worldMemberships.isEmpty())
        assertTrue(decoded.worldCast.isEmpty())
        assertTrue(decoded.worldContinuityEvents.isEmpty())
        assertEquals(completePayload().chats, decoded.chats)
    }

    @Test
    fun payloadFromBeforeScenarioModeDefaultsScenarioCollectionsToEmpty() {
        val currentJson = BackupArchiveIO(moshi, BuildConfig.APPLICATION_ID)
            .payloadToJson(completePayload())
        val legacyJson = currentJson.replace(
            Regex(",\\s*\"scenarios\"\\s*:\\s*\\[\\]\\s*,\\s*\"scenarioSessions\"\\s*:\\s*\\[\\]"),
            ""
        )
        assertNotEquals(currentJson, legacyJson)

        val decoded = requireNotNull(moshi.adapter(BackupPayload::class.java).fromJson(legacyJson))

        assertTrue(decoded.scenarios.isEmpty())
        assertTrue(decoded.scenarioSessions.isEmpty())
        assertEquals(completePayload().chats, decoded.chats)
        assertEquals(completePayload().personas, decoded.personas)
    }

    @Test
    fun payloadFromBeforeUsabilityPassDefaultsEngineAndNpcLibraryCollectionsToEmpty() {
        val payload = completePayload().copy(engineDefaults = emptyList(), npcLibraryBanks = emptyList(), npcLibraryEntries = emptyList())
        val currentJson = BackupArchiveIO(moshi, BuildConfig.APPLICATION_ID).payloadToJson(payload)
        val legacyJson = currentJson
            .replace(Regex(",\\s*\"engineDefaults\"\\s*:\\s*\\[\\]"), "")
            .replace(Regex(",\\s*\"npcLibraryBanks\"\\s*:\\s*\\[\\]"), "")
            .replace(Regex(",\\s*\"npcLibraryEntries\"\\s*:\\s*\\[\\]"), "")
            .replace(Regex(",\\s*\"useGlobalEngineDefaults\"\\s*:\\s*false"), "")
        val decoded = requireNotNull(moshi.adapter(BackupPayload::class.java).fromJson(legacyJson))
        assertTrue(decoded.engineDefaults.isEmpty())
        assertTrue(decoded.npcLibraryBanks.isEmpty())
        assertTrue(decoded.npcLibraryEntries.isEmpty())
        assertFalse(decoded.chatSettings.single().useGlobalEngineDefaults)
        assertEquals(payload.chats, decoded.chats)
    }

    @Test
    fun encryptedBackupPreservesNarratedEnsembleEnvelope() = runBlocking {
        val source = environment()
        val storyContent = StoryResponseCodec.encode(
            StoryResponse(
                segments = listOf(
                    StorySegment(StorySegmentType.NARRATION, "The lamps dim."),
                    StorySegment(
                        StorySegmentType.CHARACTER,
                        "*He glances at the door.* \"Stay close.\"",
                        CHARACTER_ID,
                        "Archive Character"
                    ),
                    StorySegment(StorySegmentType.NPC, "\"Too late.\"", "npc-1", "The Steward")
                )
            )
        )
        val payload = completePayload().let { original ->
            original.copy(
                messages = original.messages.map { message ->
                    if (message.messageId == CHARACTER_MESSAGE_ID) message.copy(content = storyContent) else message
                },
                messageAttachments = emptyList()
            )
        }
        source.insert(payload)
        source.appearance.replaceSettings(payload.appearance.toDomain())
        val encrypted = ByteArrayOutputStream()
        source.repository.exportEncrypted(encrypted, PASSPHRASE.toCharArray())

        val target = environment()
        target.repository.restoreEncrypted(
            ByteArrayInputStream(encrypted.toByteArray()),
            PASSPHRASE.toCharArray()
        )

        val restored = target.database.messageDao().getMessageById(CHARACTER_MESSAGE_ID)
        assertEquals(storyContent, restored?.content)
        assertEquals(3, StoryResponseCodec.decode(requireNotNull(restored).content)?.segments?.size)
    }

    @Test
    fun encryptedRoundTripPreservesEveryDurableCategoryAndSanitizesDeviceSecrets() = runBlocking {
        val source = environment()
        val originalPayload = completePayload()
        source.insert(originalPayload)
        source.appearance.replaceSettings(originalPayload.appearance.toDomain())

        val attachmentBytes = pngBytes(Color.RED)
        val attachmentFile = File(context.filesDir, originalPayload.messageAttachments.single().relativePath)
        attachmentFile.parentFile!!.mkdirs()
        attachmentFile.writeBytes(attachmentBytes)
        val characterAvatarBytes = pngBytes(Color.BLUE)
        val personaAvatarBytes = pngBytes(Color.GREEN)
        val npcPortraitBytes = pngBytes(Color.MAGENTA)
        writeAvatar(ProfileImageKind.CHARACTER, CHARACTER_ID, characterAvatarBytes)
        writeAvatar(ProfileImageKind.PERSONA, PERSONA_ID, personaAvatarBytes)
        writeAvatar(ProfileImageKind.NPC, "npc", npcPortraitBytes)
        val libraryNpcId = originalPayload.npcLibraryEntries.single().libraryNpcId
        val libraryPortraitBytes = pngBytes(Color.YELLOW)
        writeAvatar(ProfileImageKind.NPC_LIBRARY, libraryNpcId, libraryPortraitBytes)

        val encrypted = ByteArrayOutputStream()
        val preview = source.repository.exportEncrypted(encrypted, PASSPHRASE.toCharArray())
        assertEquals(1, preview.characters)
        assertEquals(1, preview.personas)
        assertEquals(1, preview.chats)
        assertEquals(2, preview.messages)
        assertEquals(1, preview.messageAttachments)
        assertEquals(4, preview.profileImages)
        assertTrue(preview.includesDrafts)
        assertTrue(preview.includesCoopHistory)

        File(context.filesDir, "message_attachments").deleteRecursively()
        File(context.filesDir, "profile_images").deleteRecursively()
        val target = environment()
        val inspected = target.repository.inspectEncrypted(
            ByteArrayInputStream(encrypted.toByteArray()),
            PASSPHRASE.toCharArray()
        )
        assertEquals(preview.copy(createdAt = inspected.createdAt), inspected)

        val result = target.repository.restoreEncrypted(
            ByteArrayInputStream(encrypted.toByteArray()),
            PASSPHRASE.toCharArray()
        )
        assertEquals(1, result.restoredChats)
        assertEquals(2, result.restoredMessages)
        assertEquals(5, result.restoredFiles)
        assertTrue(result.safetyBackupAvailable)

        val restored = target.readPayload()
        assertEquals(originalPayload.characters, restored.characters)
        assertEquals(originalPayload.personas, restored.personas)
        assertEquals(originalPayload.chats, restored.chats)
        assertEquals(originalPayload.chatParticipants, restored.chatParticipants)
        assertEquals(originalPayload.chatPersonaParticipants, restored.chatPersonaParticipants)
        assertEquals(
            originalPayload.messages.map { it.copy(responsibleDeviceId = null) },
            restored.messages
        )
        assertEquals(originalPayload.relationships, restored.relationships)
        assertEquals(originalPayload.chatSettings, restored.chatSettings)
        assertEquals(originalPayload.generationMetadata, restored.generationMetadata)
        assertEquals(originalPayload.roleplayMemories, restored.roleplayMemories)
        assertEquals(originalPayload.conversationSummaries, restored.conversationSummaries)
        assertEquals(originalPayload.lorebooks, restored.lorebooks)
        assertEquals(originalPayload.lorebookEntries, restored.lorebookEntries)
        assertEquals(originalPayload.chatLorebookAttachments, restored.chatLorebookAttachments)
        assertEquals(originalPayload.chatLorebookEntryOverlays, restored.chatLorebookEntryOverlays)
        assertEquals(originalPayload.coopPersonaOwnerships, restored.coopPersonaOwnerships)
        assertEquals(originalPayload.coopMessageTombstones, restored.coopMessageTombstones)
        assertEquals(originalPayload.npcDossiers, restored.npcDossiers)
        assertEquals(originalPayload.npcBankSettings, restored.npcBankSettings)
        assertEquals(originalPayload.npcDossierUpdates, restored.npcDossierUpdates)
        assertEquals(originalPayload.engineDefaults, restored.engineDefaults)
        assertEquals(originalPayload.npcLibraryBanks, restored.npcLibraryBanks)
        assertEquals(originalPayload.npcLibraryEntries, restored.npcLibraryEntries)
        assertEquals(originalPayload.appearance, restored.appearance)

        val restoredRoom = restored.coopRooms.single()
        assertEquals(CoopConnectionState.DISCONNECTED, restoredRoom.connectionState)
        assertEquals(null, restoredRoom.hostAddress)
        assertEquals(0, restoredRoom.hostPort)
        assertEquals("", restoredRoom.hostPublicKey)
        assertEquals("", restoredRoom.hostKeyFingerprint)
        assertEquals("", restoredRoom.pairingSalt)
        assertEquals("", restoredRoom.pairingCodeHash)
        assertEquals(null, restoredRoom.activeGenerationRequestId)
        val restoredParticipant = restored.coopParticipants.single()
        assertEquals("", restoredParticipant.deviceId)
        assertEquals("", restoredParticipant.identityPublicKey)
        assertFalse(restoredParticipant.isConnected)
        val restoredEvent = restored.coopEvents.single { it.eventType == CoopEventType.MESSAGE_UPSERT }
        assertEquals("", restoredEvent.originPayloadJson)
        assertEquals("", restoredEvent.originSignature)
        assertEquals(null, CoopCodec(moshi).messageFromJson(restoredEvent.payloadJson).responsibleDeviceId)
        val restoredParticipantEvent = restored.coopEvents.single {
            it.eventType == CoopEventType.PARTICIPANT_UPSERT
        }
        val restoredParticipantPayload = CoopCodec(moshi).participantFromJson(restoredParticipantEvent.payloadJson)
        assertEquals("", restoredParticipantPayload.deviceId)
        assertEquals("", restoredParticipantPayload.identityPublicKey)
        assertFalse(restoredParticipantPayload.isConnected)

        val restoredAttachment = restored.messageAttachments.single()
        assertNotEquals(originalPayload.messageAttachments.single().relativePath, restoredAttachment.relativePath)
        assertArrayEquals(attachmentBytes, target.attachments.resolveFile(restoredAttachment)!!.readBytes())
        assertArrayEquals(npcPortraitBytes,
            target.profileImages.resolveImage(ProfileImageKind.NPC, "npc")!!.readBytes())
        assertArrayEquals(libraryPortraitBytes,
            target.profileImages.resolveImage(ProfileImageKind.NPC_LIBRARY, libraryNpcId)!!.readBytes())
        assertArrayEquals(
            characterAvatarBytes,
            target.profileImages.resolveImage(ProfileImageKind.CHARACTER, CHARACTER_ID)!!.readBytes()
        )
        assertArrayEquals(
            personaAvatarBytes,
            target.profileImages.resolveImage(ProfileImageKind.PERSONA, PERSONA_ID)!!.readBytes()
        )
        assertEquals(ThemeMode.DARK, target.appearance.appearanceSettings.first().themeMode)
        assertEquals(ColorPalette.FOREST_GREEN, target.appearance.appearanceSettings.first().colorPalette)

        // A restored master needs to remain usable when added to a new episode.
        val newChat = com.example.domain.repository.ChatRepository(target.database.chatDao())
            .createSoloChat("Next episode", PERSONA_ID, CHARACTER_ID)
        val npcRepository = com.example.domain.repository.NpcRepository(
            target.database, moshi, AppDataMaintenanceCoordinator.Global, target.profileImages
        )
        assertEquals(1, npcRepository.addLibraryNpcsToChat(
            newChat, restored.npcLibraryBanks.single().bankId
        ))
        val addedNpc = npcRepository.getProjectedDossiers(newChat).single()
        assertArrayEquals(libraryPortraitBytes,
            target.profileImages.resolveImage(ProfileImageKind.NPC, addedNpc.npcId)!!.readBytes())
    }

    @Test
    fun wrongPassphraseAndCiphertextCorruptionFailBeforeRestore() = runBlocking {
        val source = environment()
        val encrypted = ByteArrayOutputStream()
        source.repository.exportEncrypted(encrypted, PASSPHRASE.toCharArray())
        val bytes = encrypted.toByteArray()

        val wrongPassword = runCatching {
            source.repository.inspectEncrypted(ByteArrayInputStream(bytes), "incorrect-password".toCharArray())
        }.exceptionOrNull()
        assertTrue(wrongPassword is BackupValidationException)

        val corrupted = bytes.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 0x01).toByte() }
        val corruptResult = runCatching {
            source.repository.inspectEncrypted(ByteArrayInputStream(corrupted), PASSPHRASE.toCharArray())
        }.exceptionOrNull()
        assertTrue(corruptResult is BackupValidationException)
    }

    @Test
    fun missingAttachmentMakesExportFailInsteadOfCreatingIncompleteBackup() = runBlocking {
        val source = environment()
        val payload = completePayload()
        source.insert(payload)

        val failure = runCatching {
            source.repository.exportEncrypted(ByteArrayOutputStream(), PASSPHRASE.toCharArray())
        }.exceptionOrNull()

        assertTrue(failure is BackupValidationException)
        assertTrue(failure!!.message!!.contains("missing"))
    }

    @Test
    fun attachmentDimensionsMustMatchTheStagedImage() = runBlocking {
        val source = environment()
        val payload = completePayload().let { original ->
            original.copy(
                messageAttachments = original.messageAttachments.map { it.copy(pixelWidth = 2) }
            )
        }
        source.insert(payload)
        File(context.filesDir, payload.messageAttachments.single().relativePath).apply {
            parentFile!!.mkdirs()
            writeBytes(pngBytes(Color.RED))
        }

        val failure = runCatching {
            source.repository.exportEncrypted(ByteArrayOutputStream(), PASSPHRASE.toCharArray())
        }.exceptionOrNull()

        assertTrue(failure is BackupValidationException)
        assertTrue(failure!!.message!!.contains("metadata"))
    }

    @Test
    fun androidSystemBackupRulesExcludeEveryPrivateStorageDomain() {
        val expectedDomains = setOf(
            "file",
            "database",
            "sharedpref",
            "device_file",
            "device_database",
            "device_sharedpref"
        )
        assertEquals(expectedDomains, excludedRootDomains(R.xml.backup_rules))
        assertEquals(expectedDomains, excludedRootDomains(R.xml.data_extraction_rules))
    }

    @Test
    fun interruptedRestoreAfterDatabaseReplacementAutomaticallyRecoversExactPreviousData() = runBlocking {
        assertExactRecoveryAt(RestoreStage.AFTER_DATABASE_REPLACED)
    }

    @Test
    fun interruptedRestoreAfterProfileReplacementAutomaticallyRecoversExactPreviousData() = runBlocking {
        assertExactRecoveryAt(RestoreStage.AFTER_PROFILE_IMAGES_REPLACED)
    }

    @Test
    fun restoreRejectsAValidBackupThatChangedAfterInspection() = runBlocking {
        val source = environment()
        val payload = completePayload()
        source.insert(payload)
        File(context.filesDir, payload.messageAttachments.single().relativePath).apply {
            parentFile!!.mkdirs()
            writeBytes(pngBytes(Color.RED))
        }
        val reviewed = ByteArrayOutputStream()
        source.repository.exportEncrypted(reviewed, PASSPHRASE.toCharArray())
        val inspection = source.repository.inspectEncryptedForRestore(
            ByteArrayInputStream(reviewed.toByteArray()),
            PASSPHRASE.toCharArray()
        )

        source.database.backupDao().insertCharacters(listOf(character("added-later", "Changed archive")))
        val changed = ByteArrayOutputStream()
        source.repository.exportEncrypted(changed, PASSPHRASE.toCharArray())
        val target = environment()
        target.database.backupDao().insertCharacters(listOf(character("untouched", "Untouched")))

        val failure = runCatching {
            target.repository.restoreEncrypted(
                ByteArrayInputStream(changed.toByteArray()),
                PASSPHRASE.toCharArray(),
                expectedEncryptedSha256 = inspection.encryptedSha256
            )
        }.exceptionOrNull()

        assertTrue(failure is BackupValidationException)
        assertTrue(failure!!.message!!.contains("changed"))
        assertEquals(listOf("untouched"), target.database.backupDao().getCharacters().map { it.characterId })
        assertFalse(target.repository.hasSafetyBackup())
    }

    private suspend fun assertExactRecoveryAt(failureStage: RestoreStage) {
        val source = environment()
        val sourcePayload = completePayload(deviceMarker = "source-device")
        source.insert(sourcePayload)
        File(context.filesDir, sourcePayload.messageAttachments.single().relativePath).apply {
            parentFile!!.mkdirs()
            writeBytes(pngBytes(Color.RED))
        }
        writeAvatar(ProfileImageKind.CHARACTER, CHARACTER_ID, pngBytes(Color.BLUE))
        writeAvatar(ProfileImageKind.PERSONA, PERSONA_ID, pngBytes(Color.GREEN))
        val encrypted = ByteArrayOutputStream()
        source.repository.exportEncrypted(encrypted, PASSPHRASE.toCharArray())

        val target = environment(faultInjector = { stage ->
            if (stage == failureStage) error("simulated interruption")
        })
        val previousAttachmentBytes = pngBytes(Color.MAGENTA)
        val previousPayload = completePayload(deviceMarker = "private-before-restore").let { payload ->
            payload.copy(
                characters = listOf(character(id = CHARACTER_ID, name = "Before restore")),
                messageAttachments = payload.messageAttachments.map {
                    it.copy(
                        byteSize = previousAttachmentBytes.size.toLong(),
                        sha256 = sha256Lower(previousAttachmentBytes)
                    )
                }
            )
        }
        target.insert(previousPayload)
        File(context.filesDir, previousPayload.messageAttachments.single().relativePath).apply {
            parentFile!!.mkdirs()
            writeBytes(previousAttachmentBytes)
        }
        val previousCharacterAvatar = pngBytes(Color.CYAN)
        val previousPersonaAvatar = pngBytes(Color.YELLOW)
        writeAvatar(ProfileImageKind.CHARACTER, CHARACTER_ID, previousCharacterAvatar)
        writeAvatar(ProfileImageKind.PERSONA, PERSONA_ID, previousPersonaAvatar)

        val failure = runCatching {
            target.repository.restoreEncrypted(
                ByteArrayInputStream(encrypted.toByteArray()),
                PASSPHRASE.toCharArray()
            )
        }.exceptionOrNull()

        assertTrue(failure is BackupValidationException)
        assertTrue(failure!!.message, failure.message!!.contains("recovered"))
        val recovered = target.readPayload()
        assertEquals("Before restore", recovered.characters.single().displayName)
        assertEquals("private-before-restore", recovered.messages.first().responsibleDeviceId)
        assertEquals("private-before-restore", recovered.coopParticipants.single().deviceId)
        assertEquals("private-before-restore-key", recovered.coopParticipants.single().identityPublicKey)
        val recoveredMessagePayload = CoopCodec(moshi).messageFromJson(
            recovered.coopEvents.single { it.eventType == CoopEventType.MESSAGE_UPSERT }.payloadJson
        )
        assertEquals("private-before-restore", recoveredMessagePayload.responsibleDeviceId)
        val recoveredAttachment = recovered.messageAttachments.single()
        assertEquals(previousPayload.messageAttachments.single().relativePath, recoveredAttachment.relativePath)
        assertArrayEquals(previousAttachmentBytes, target.attachments.resolveFile(recoveredAttachment)!!.readBytes())
        assertArrayEquals(
            previousCharacterAvatar,
            target.profileImages.resolveImage(ProfileImageKind.CHARACTER, CHARACTER_ID)!!.readBytes()
        )
        assertArrayEquals(
            previousPersonaAvatar,
            target.profileImages.resolveImage(ProfileImageKind.PERSONA, PERSONA_ID)!!.readBytes()
        )
        assertTrue(target.repository.hasSafetyBackup())
        assertFalse(target.repository.hasInterruptedRestore())
    }

    @Test
    fun archiveRejectsFutureVersionsAndTraversalEntries() {
        val archive = BackupArchiveIO(moshi, BuildConfig.APPLICATION_ID)
        val manifest = BackupManifest(
            formatVersion = BackupArchiveIO.FORMAT_VERSION,
            applicationId = BuildConfig.APPLICATION_ID,
            appVersionCode = 1,
            appVersionName = "test",
            databaseVersion = APP_DATABASE_VERSION,
            createdAt = 1,
            payloadSha256 = "0".repeat(64),
            files = emptyList(),
            excludedCategories = emptyList(),
            coopRestoreMode = "OFFLINE_NON_RESUMABLE_HISTORY"
        )
        assertTrue(runCatching { archive.validateManifest(manifest.copy(formatVersion = 2)) }.exceptionOrNull() is BackupValidationException)
        assertTrue(
            runCatching { archive.validateManifest(manifest.copy(databaseVersion = APP_DATABASE_VERSION + 1)) }
                .exceptionOrNull() is BackupValidationException
        )

        val malicious = ByteArrayOutputStream().also { output ->
            ZipOutputStream(output).use { zip ->
                zip.putNextEntry(ZipEntry("../escape"))
                zip.write(byteArrayOf(1))
                zip.closeEntry()
            }
        }.toByteArray()
        val workspace = File(context.cacheDir, "backup-traversal-${System.nanoTime()}")
        try {
            val failure = runCatching {
                archive.readPlainZip(ByteArrayInputStream(malicious), workspace)
            }.exceptionOrNull()
            assertTrue(failure is BackupValidationException)
            assertFalse(File(context.cacheDir, "escape").exists())
        } finally {
            workspace.deleteRecursively()
        }
    }

    @Test
    fun releaseAndSandboxBackupPoliciesAcceptOnlyTheirMigrationSources() {
        val legacyId = "com.aistudio.elsewhere.abwzy"
        val productionId = "$legacyId.v15"
        val testingId = "$productionId.test"
        val productionArchive = BackupArchiveIO(moshi, setOf(productionId, legacyId))
        val testingArchive = BackupArchiveIO(moshi, setOf(testingId, productionId))
        val manifest = BackupManifest(
            formatVersion = BackupArchiveIO.FORMAT_VERSION,
            applicationId = productionId,
            appVersionCode = 1,
            appVersionName = "test",
            databaseVersion = APP_DATABASE_VERSION,
            createdAt = 1,
            payloadSha256 = "0".repeat(64),
            files = emptyList(),
            excludedCategories = emptyList(),
            coopRestoreMode = "OFFLINE_NON_RESUMABLE_HISTORY"
        )

        testingArchive.validateManifest(manifest)
        productionArchive.validateManifest(manifest)

        val legacyManifest = manifest.copy(applicationId = legacyId)
        productionArchive.validateManifest(legacyManifest)
        assertTrue(
            runCatching { testingArchive.validateManifest(legacyManifest) }
                .exceptionOrNull() is BackupValidationException
        )

        val testingManifest = manifest.copy(applicationId = testingId)
        testingArchive.validateManifest(testingManifest)
        assertTrue(
            runCatching { productionArchive.validateManifest(testingManifest) }
                .exceptionOrNull() is BackupValidationException
        )
    }

    @Test
    fun snapshotBlocksConcurrentRepositoryWriteUntilImmutableFilesAreStaged() = runBlocking {
        val snapshotReached = CountDownLatch(1)
        val allowSnapshot = CountDownLatch(1)
        val source = environment(
            snapshotHook = {
                snapshotReached.countDown()
                check(allowSnapshot.await(5, TimeUnit.SECONDS)) { "Snapshot test gate timed out" }
            }
        )
        source.insert(completePayload().copy(messageAttachments = emptyList()))
        val output = ByteArrayOutputStream()
        val export = async(Dispatchers.IO) {
            source.repository.exportEncrypted(output, PASSPHRASE.toCharArray())
        }
        assertTrue(snapshotReached.await(5, TimeUnit.SECONDS))

        val lateMessage = MessageEntity(
            messageId = "late-during-snapshot",
            chatId = CHAT_ID,
            speakerType = SpeakerType.SYSTEM,
            speakerId = "system",
            speakerDisplayNameSnapshot = "System",
            content = "Written after the immutable snapshot boundary.",
            orderIndex = 99_999L
        )
        val lateWrite = async(Dispatchers.IO) {
            MessageRepository(source.database.messageDao()).insertMessage(lateMessage)
        }
        delay(150)
        assertFalse(lateWrite.isCompleted)

        allowSnapshot.countDown()
        export.await()
        lateWrite.await()
        assertNotNull(source.database.messageDao().getMessageById(lateMessage.messageId))

        val restored = environment()
        restored.repository.restoreEncrypted(
            ByteArrayInputStream(output.toByteArray()),
            PASSPHRASE.toCharArray()
        )
        assertEquals(null, restored.database.messageDao().getMessageById(lateMessage.messageId))
    }

    @Test
    fun restoreRejectsMutationsQueuedAgainstTheReplacedDataSet() = runBlocking {
        val source = environment()
        source.insert(completePayload().copy(messageAttachments = emptyList()))
        val encrypted = ByteArrayOutputStream()
        source.repository.exportEncrypted(encrypted, PASSPHRASE.toCharArray())

        val restoreReached = CountDownLatch(1)
        val allowRestore = CountDownLatch(1)
        val target = environment(
            faultInjector = { stage ->
                if (stage == RestoreStage.AFTER_SAFETY_BACKUP) {
                    restoreReached.countDown()
                    check(allowRestore.await(5, TimeUnit.SECONDS)) { "Restore test gate timed out" }
                }
            }
        )
        val preRestoreRevision = AppDataMaintenanceCoordinator.Global.captureRevision()
        val restore = async(Dispatchers.IO) {
            target.repository.restoreEncrypted(
                ByteArrayInputStream(encrypted.toByteArray()),
                PASSPHRASE.toCharArray()
            )
        }
        assertTrue(restoreReached.await(5, TimeUnit.SECONDS))

        val postRestoreMessage = MessageEntity(
            messageId = "queued-during-restore",
            chatId = CHAT_ID,
            speakerType = SpeakerType.SYSTEM,
            speakerId = "system",
            speakerDisplayNameSnapshot = "System",
            content = "This write must land after restore, not be silently erased.",
            orderIndex = 100_000L
        )
        val queuedWrite = async(Dispatchers.IO) {
            runCatching {
                MessageRepository(target.database.messageDao()).insertMessage(postRestoreMessage)
            }.exceptionOrNull()
        }
        val queuedAppearanceWrite = async(Dispatchers.IO) {
            runCatching { target.appearance.updateFontSize(20f) }.exceptionOrNull()
        }
        val queuedAttachmentMaintenance = async(Dispatchers.IO) {
            runCatching { target.attachments.reconcileOrphanFiles() }.exceptionOrNull()
        }
        val queuedAvatarMutation = async(Dispatchers.IO) {
            runCatching {
                target.profileImages.removeImage(ProfileImageKind.CHARACTER, CHARACTER_ID)
            }.exceptionOrNull()
        }
        delay(150)
        assertFalse(queuedWrite.isCompleted)
        assertFalse(queuedAppearanceWrite.isCompleted)
        assertFalse(queuedAttachmentMaintenance.isCompleted)
        assertFalse(queuedAvatarMutation.isCompleted)

        allowRestore.countDown()
        restore.await()
        listOf(
            queuedWrite.await(),
            queuedAppearanceWrite.await(),
            queuedAttachmentMaintenance.await(),
            queuedAvatarMutation.await()
        ).forEach { failure ->
            assertTrue(failure is StaleAppDataMutationException)
        }
        assertEquals(null, target.database.messageDao().getMessageById(postRestoreMessage.messageId))
        assertEquals(16f, target.appearance.appearanceSettings.first().fontSize)

        val staleGenerationFailure = runCatching {
            AppDataMaintenanceCoordinator.Global.withMutation(preRestoreRevision) {
                target.database.messageDao().insertMessage(postRestoreMessage)
            }
        }.exceptionOrNull()
        assertTrue(staleGenerationFailure is StaleAppDataMutationException)

        MessageRepository(target.database.messageDao()).insertMessage(postRestoreMessage)
        assertEquals(postRestoreMessage, target.database.messageDao().getMessageById(postRestoreMessage.messageId))
    }

    @Test
    fun encryptedPhoneBackupRestoresTextPulseAndWallpaperAndRollsThemBackTogetherOnFailure() = runBlocking<Unit> {
        val source = environment(phoneBackup = true)
        source.insert(completePayload().copy(messageAttachments = emptyList()))
        val target = com.example.phone.StoryPhoneActions.Target(CHAT_ID, PERSONA_ID)
        val contact = "character:$CHARACTER_ID"
        val store = com.example.phone.PhoneAppearanceStore(context)
        val model = com.example.phone.PulseModelSettings(context)
        val contacts = com.example.phone.PhoneContactPreferencesStore(context)
        val checkIns = com.example.phone.ProactivePhoneSettings(context)
        val organizer = com.example.phone.PhoneOrganizerStore(context)
        val organizerScope = com.example.phone.PhoneOrganizerScope(CHAT_ID, PERSONA_ID)
        val notifications = com.example.phone.PhoneNotificationState(context)
        val savedOptions = com.example.phone.PhoneNotificationOptions(lockOnOpen = true)
        val fixtureJpeg = File.createTempFile("phone-test-wallpaper", ".jpg", context.cacheDir)
        try {
            Bitmap.createBitmap(12, 10, Bitmap.Config.ARGB_8888).also { bitmap ->
                bitmap.eraseColor(Color.BLUE)
                fixtureJpeg.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
                bitmap.recycle()
            }
            val revision = store.importPhoto(PERSONA_ID, android.net.Uri.fromFile(fixtureJpeg))
            val photo = store.file(PERSONA_ID)!!.readBytes()
            store.save(PERSONA_ID, store.read(PERSONA_ID).copy(
                mode = com.example.phone.PhoneMode.LIGHT, accent = 0xFFAA5500, pulseEnabled = false
            ))
            model.saveModel("test/pulse")
            organizer.saveNote(organizerScope, com.example.phone.PhonePersonaNote(title = "Private notebook", body = "Only owner."))
            organizer.saveEvent(organizerScope, com.example.phone.PhoneCalendarEvent(title = "Anniversary",
                date = java.time.LocalDate.of(1925, 11, 16)))
            notifications.options(target, savedOptions)
            val pack = """{"format":"elsewhere.world-pulse.feed-pack","version":1,"name":"Backup Feed","platforms":[{"id":"board","name":"The Board","style":"forum"}],"accounts":[{"id":"member","platformId":"board","handle":"member","displayName":"Member","role":"Reporter"}],"starterState":{"publicEvents":[],"posts":[{"id":"news","accountId":"member","kind":"ambient","text":"Archive story bulletin."}]}}"""
            val npc = com.example.data.model.NpcDossierEntity(npcId = "backup-group-npc", chatId = CHAT_ID, displayName = "Teri")
            source.database.npcDao().insertDossier(npc)
            var groupId = ""
            val archivedContact = com.example.phone.StoryPhoneActions(source.database, context).use { phone ->
                val pending = phone.prepareText(target, contact, "fixture-out", "Secret fixture phone text.", 100)
                phone.storeContactReply(pending, "fixture-in", "Synthetic reply.", 101,
                    com.example.phonelab.systems.PhoneGenerationDetails(requestedModel = "test/story", promptTokens = 16))
                groupId = phone.saveGroup(target, null, "Backup circle", setOf(contact, "npc:${npc.npcId}"))
                phone.saveGroupText(target, groupId, "Only the circle.", emptyList())
                phone.addTextToStory(target, contact, "fixture-in", "An explicitly reviewed memory.")
                val approvedPack = phone.importReviewedPack(phone.previewFeedPack(target, pack.toByteArray()), true)
                val feedId = checkNotNull(approvedPack.starterId)
                phone.replyAsPersona(target, feedId, "board", "news", "Thanks for the bulletin.")
                assertTrue(phone.togglePulseLike(target, feedId, "board", "news"))
                phone.setPulseFollowing(target, feedId, "board", "member", true)
                val position = checkNotNull(phone.messagePosition(target, contact, "fixture-in"))
                contacts.update(target, contact) { it.copy(alias = "Workshop friend", pinned = true).markRead(position) }
            }
            // An older thread can be dormant after cast changes. It is still transported with its exact key.
            val dormant = com.example.phonelab.systems.ThreadKey(
                com.example.phonelab.systems.PhoneScope("deleted-world","deleted-campaign",PERSONA_ID),
                "npc:dormant-contact"
            )
            com.example.phonelab.systems.PhoneStore(context).use { phone ->
                phone.registerContact(dormant, com.example.phonelab.systems.ContactRole.NPC, "Dormant")
                phone.savePersonaText(dormant, "prior", 1, "Dormant history", 102)
            }
            val encrypted = ByteArrayOutputStream()
            checkIns.configure(target, contact, enabled = true)
            val preview = source.repository.exportEncrypted(encrypted, PASSPHRASE.toCharArray())
            assertTrue(preview.includesPhone)
            assertTrue(checkIns.enabled().isNotEmpty())
            val bytes = encrypted.toByteArray()
            val before = environment(phoneBackup = true, faultInjector = {
                if (it == RestoreStage.AFTER_PROFILE_IMAGES_REPLACED) error("Injected failure after Phone changed")
            })
            before.insert(completePayload().copy(messageAttachments = emptyList()))
            val oldLook = store.read(PERSONA_ID).copy(photoRevision = null, mode = com.example.phone.PhoneMode.DARK)
            store.save(PERSONA_ID, oldLook)
            model.saveModel("test/prior-pulse")
            notifications.options(target, com.example.phone.PhoneNotificationOptions())
            val previousNotes = organizer.read(organizerScope).notes
            organizer.deleteNote(organizerScope, previousNotes.single().id)
            val priorContact = contacts.update(target, contact) {
                it.copy(alias = "Prior nickname", pinned = false, readThrough = null)
            }
            com.example.phone.StoryPhoneActions(before.database, context).use { phone ->
                phone.prepareText(target, contact, "before-restore", "Kept on rollback.", 200)
                val failure = runCatching {
                    before.repository.restoreEncrypted(ByteArrayInputStream(bytes), PASSPHRASE.toCharArray())
                }.exceptionOrNull()
                assertTrue(failure?.message.orEmpty().contains("previous local data was recovered"))
                assertEquals("Kept on rollback.", phone.messages(target, contact).last().text)
                assertEquals(oldLook, store.read(PERSONA_ID))
                assertEquals("test/prior-pulse", model.getModel())
                assertEquals(priorContact, contacts.read(target, contact))
                assertFalse(notifications.options(target).lockOnOpen)
                assertTrue(organizer.read(organizerScope).notes.isEmpty())
                assertTrue(checkIns.enabled().isEmpty())

                val stale = phone.retryText(target, contact, "before-restore")
                val fresh = environment(phoneBackup = true)
                checkIns.configure(target, contact, enabled = true)
                fresh.repository.restoreEncrypted(ByteArrayInputStream(bytes), PASSPHRASE.toCharArray())
                assertTrue(checkIns.enabled().isEmpty())
                com.example.phone.StoryPhoneActions(fresh.database, context).use { restored ->
                    assertEquals(listOf("Secret fixture phone text.", "Synthetic reply."), restored.messages(target, contact).map { it.text })
                    assertEquals(listOf("An explicitly reviewed memory."), restored.sceneContext(target, contact).participantMemory)
                    assertEquals("Only the circle.", restored.groupPage(target, groupId).messages.single().message.text)
                    assertEquals("Private notebook", organizer.read(organizerScope).notes.single().title)
                    assertEquals("Anniversary", organizer.read(organizerScope).events.single().title)
                    assertEquals(savedOptions, notifications.options(target))
                    assertEquals(16, restored.textGenerationDetails(target, contact, "fixture-in")?.promptTokens)
                    val restoredChannel = restored.feed(target).single().channels.single()
                    val bulletin = restoredChannel.posts.single()
                    assertEquals("news", bulletin.id)
                    assertEquals("Archive story bulletin.", bulletin.text)
                    assertEquals("Thanks for the bulletin.", bulletin.replies.single().text)
                    assertTrue(bulletin.liked)
                    assertTrue(restoredChannel.accounts.single().following)
                    assertEquals("test/pulse", model.getModel())
                    val restoredContact = contacts.read(target, contact)
                    assertEquals(archivedContact, restoredContact)
                    assertEquals(restored.messagePosition(target, contact, "fixture-in"), restoredContact.readThrough)
                    assertFalse(restoredContact.unread(restored.inbox(target).contacts.first { it.id == contact }))
                    assertEquals("", contacts.read(target.copy(chatId = "separate-story"), contact).alias)
                    assertEquals(revision, store.read(PERSONA_ID).photoRevision)
                    assertEquals(com.example.phone.PhoneMode.LIGHT, store.read(PERSONA_ID).mode)
                    assertFalse(store.read(PERSONA_ID).pulseEnabled)
                    assertArrayEquals(photo, store.file(PERSONA_ID)!!.readBytes())
                    assertTrue(runCatching {
                        restored.storeContactReply(stale, "stale-reply", "Cannot write after restore.", 201)
                    }.exceptionOrNull() is StaleAppDataMutationException)
                }
            }
            com.example.phonelab.systems.PhoneStore(context).use { phone ->
                assertEquals("Dormant history", phone.history(dormant, 1, 10).single().text)
            }
        } finally { fixtureJpeg.delete() }
    }

    // The archived bytes must be real JPEGs with decoded dimensions and MIME.
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test
    fun phoneMediaRoundTripsOpaqueOwnersAlbumsAndTrackIdsWithoutExportingAudioPermissions() = runBlocking<Unit> {
        val from = environment(phoneBackup = true)
        from.insert(completePayload().copy(messageAttachments = emptyList()))
        val owner = StoryPhoneActions.Target(CHAT_ID, PERSONA_ID)
        val sibling = owner.copy(personaId = "other-persona")
        val gallery = PhoneGalleryStore(context)
        val bank = CharacterPhotoBank(context)
        val music = PhoneMusicStore(context)
        val jpeg = File.createTempFile("portable-phone", ".jpg", context.cacheDir)
        try {
            Bitmap.createBitmap(12, 10, Bitmap.Config.ARGB_8888).also { bitmap ->
                bitmap.eraseColor(Color.GREEN)
                jpeg.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
                bitmap.recycle()
            }
            val bytes = jpeg.readBytes()
            val otherBytes = ByteArrayOutputStream().also { output ->
                Bitmap.createBitmap(8, 7, Bitmap.Config.ARGB_8888).also { bitmap ->
                    bitmap.eraseColor(Color.BLUE)
                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, output))
                    bitmap.recycle()
                }
            }.toByteArray()
            val storyScope = "story-only:" + phoneMusicHash(CHAT_ID)
            val phoneKey = com.example.phonelab.systems.ThreadKey(
                com.example.phonelab.systems.PhoneScope(storyScope, storyScope, PERSONA_ID), "character:$CHARACTER_ID")
            com.example.phonelab.systems.PhoneStore(context).use { phone ->
                phone.registerContact(phoneKey, com.example.phonelab.systems.ContactRole.LEAD, "Lead")
                phone.savePersonaText(phoneKey, "multi-image", 1, "Trip", 22, photos = listOf(otherBytes, bytes))
            }
            val appearance = com.example.phone.PhoneContactMediaStore(context)
            val contact = "character:$CHARACTER_ID"
            appearance.setJpeg(owner, contact, com.example.phone.PhoneContactMediaStore.Kind.PORTRAIT, bytes)
            appearance.setJpeg(owner, contact, com.example.phone.PhoneContactMediaStore.Kind.WALLPAPER, otherBytes)
            val id = gallery.saveCopy(owner, bytes, "Trip")
            val siblingId = gallery.saveCopy(sibling, bytes, "Other phone")
            val first = gallery.createAlbum(owner, "Travel")
            val second = gallery.createAlbum(owner, "Memories")
            gallery.renameAlbum(owner, second, "Best memories")
            gallery.setMembership(owner, id, first, true)
            gallery.setMembership(owner, id, second, true)
            gallery.favorite(owner, id, true)
            val expectedGallery = gallery.snapshot(owner)
            val entry = bank.add(CHARACTER_ID, android.net.Uri.fromFile(jpeg))
            bank.rename(CHARACTER_ID, entry.id, "Garage photo")
            val bankBytes = checkNotNull(bank.read(CHARACTER_ID, entry.id))
            val one = LocalAudioTrack(phoneMusicHash("one"), "content://fixture/document/one?token=DO_NOT_EXPORT", "One", "Artist", "Album", 41)
            val two = LocalAudioTrack(phoneMusicHash("two"), "content://fixture/document/two", "Two")
            val list = LocalMusicPlaylist("playlist-id", "Road Trip", listOf(two.id, one.id))
            val actualMusic = PhoneMusicConfig(tracks = listOf(one, two), playlists = listOf(list))
            music.write(CHAT_ID, actualMusic)
            val encrypted = ByteArrayOutputStream().also { from.repository.exportEncrypted(it, PASSPHRASE.toCharArray()) }.toByteArray()
            val plain = ByteArrayOutputStream().also { out ->
                BackupCrypto.decrypt(ByteArrayInputStream(encrypted), out, PASSPHRASE.toCharArray())
            }
            java.util.zip.ZipInputStream(ByteArrayInputStream(plain.toByteArray())).use { zip ->
                while (true) {
                    val item = zip.nextEntry ?: error("No phone state in the backup")
                    if (item.name == PhoneBackupSection.STATE_PATH) {
                        assertFalse(zip.readBytes().decodeToString().contains("content://fixture"))
                        break
                    }
                }
            }
            val validationStage = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "media-review").toFile()
            try {
                val archiveIO = BackupArchiveIO(moshi, setOf(BuildConfig.APPLICATION_ID))
                val validated = archiveIO.readPlainZip(ByteArrayInputStream(plain.toByteArray()), validationStage)
                val section = PhoneBackupSection(context)
                section.validateFiles(validated)
                val firstImage = validated.manifest.files.first { it.kind == BackupFileKind.PHONE_GALLERY_PHOTO }
                assertTrue(runCatching {
                    section.validateFiles(validated.copy(manifest = validated.manifest.copy(
                        files = validated.manifest.files - firstImage
                    )))
                }.exceptionOrNull()?.message.orEmpty().contains("missing or duplicated"))
                val stateFile = validated.extractedFiles.getValue(PhoneBackupSection.STATE_PATH)
                val state = org.json.JSONObject(stateFile.readText())
                val photos = state.getJSONObject("media").getJSONArray("photos")
                photos.put(photos.getJSONObject(0))
                stateFile.writeText(state.toString())
                assertTrue(runCatching {
                    section.validateFiles(validated)
                }.exceptionOrNull()?.message.orEmpty().contains("missing or duplicated"))
            } finally {
                validationStage.deleteRecursively()
            }

            val failure = environment(phoneBackup = true, faultInjector = {
                if (it == RestoreStage.AFTER_PROFILE_IMAGES_REPLACED) error("Synthetic interruption after media adoption")
            })
            failure.insert(completePayload().copy(messageAttachments = emptyList()))
            gallery.favorite(owner, id, false)
            bank.rename(CHARACTER_ID, entry.id, "Rollback label")
            appearance.reset(owner, contact, com.example.phone.PhoneContactMediaStore.Kind.PORTRAIT)
            val rollbackError = runCatching {
                failure.repository.restoreEncrypted(ByteArrayInputStream(encrypted), PASSPHRASE.toCharArray())
            }.exceptionOrNull()
            assertTrue(rollbackError?.message.orEmpty().contains("previous local data was recovered"))
            assertFalse(gallery.snapshot(owner).photos.single().favorite)
            assertNull(appearance.portrait(owner, contact))
            assertArrayEquals(otherBytes, appearance.wallpaper(owner, contact)?.readBytes())
            assertEquals("Rollback label", bank.entries(CHARACTER_ID).single().label)
            assertEquals(actualMusic, music.read(CHAT_ID))

            val cancelled = environment(phoneBackup = true, faultInjector = {
                if (it == RestoreStage.AFTER_PROFILE_IMAGES_REPLACED) {
                    throw kotlinx.coroutines.CancellationException("Synthetic restore cancellation")
                }
            })
            cancelled.insert(completePayload().copy(messageAttachments = emptyList()))
            assertTrue(runCatching {
                cancelled.repository.restoreEncrypted(ByteArrayInputStream(encrypted), PASSPHRASE.toCharArray())
            }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
            assertFalse(cancelled.repository.hasInterruptedRestore())
            assertFalse(gallery.snapshot(owner).photos.single().favorite)
            assertEquals("Rollback label", bank.entries(CHARACTER_ID).single().label)
            assertEquals(actualMusic, music.read(CHAT_ID))

            gallery.remove(owner, id)
            bank.remove(CHARACTER_ID, entry.id)
            val to = environment(phoneBackup = true)
            val oldMusicRevision = AppDataMaintenanceCoordinator.Global.captureRevision()
            to.repository.restoreEncrypted(ByteArrayInputStream(encrypted), PASSPHRASE.toCharArray())
            assertEquals(expectedGallery, gallery.snapshot(owner))
            assertArrayEquals(bytes, appearance.portrait(owner, contact)?.readBytes())
            assertArrayEquals(otherBytes, appearance.wallpaper(owner, contact)?.readBytes())
            assertNull(appearance.portrait(sibling, contact))
            com.example.phonelab.systems.PhoneStore(context).use { phone ->
                val attachments = phone.readPhotos(phoneKey, 1, "multi-image")
                assertEquals(listOf(0, 1), attachments.map { it.position })
                assertArrayEquals(otherBytes, attachments[0].jpeg)
                assertArrayEquals(bytes, attachments[1].jpeg)
            }
            assertArrayEquals(bytes, gallery.read(owner, id))
            assertArrayEquals(bytes, gallery.read(sibling, siblingId))
            assertEquals(null, gallery.read(sibling, id))
            assertEquals(listOf(entry.copy(label = "Garage photo")), bank.entries(CHARACTER_ID))
            assertArrayEquals(bankBytes, bank.read(CHARACTER_ID, entry.id))
            assertTrue(bank.entries("another-character").isEmpty())
            val returned = music.read(CHAT_ID)
            assertEquals(actualMusic.copy(tracks = listOf(one.copy(uri = ""), two.copy(uri = ""))), returned)
            assertEquals(listOf(two.id, one.id), returned.queue(list.id).map { it.id })
            assertTrue(runCatching { music.write(CHAT_ID, actualMusic, oldMusicRevision) }
                .exceptionOrNull() is StaleAppDataMutationException)
            assertEquals(returned, music.read(CHAT_ID))
            val relinked = returned.relinkTrack(one.id, "content://fixture/document/new-audio")
            music.write(CHAT_ID, relinked)
            assertEquals(listOf(two.id, one.id), music.read(CHAT_ID).queue(list.id).map { it.id })
            assertEquals("content://fixture/document/new-audio", music.read(CHAT_ID).tracks.first().uri)
        } finally { jpeg.delete() }
    }

    @Test
    fun versionOnePhoneStateKeepsLocalContactPreferences() = runBlocking<Unit> {
        val payload = completePayload().copy(messageAttachments = emptyList())
        val target = com.example.phone.StoryPhoneActions.Target(CHAT_ID, PERSONA_ID)
        val contact = "character:$CHARACTER_ID"
        val contacts = com.example.phone.PhoneContactPreferencesStore(context)
        val saved = contacts.update(target, contact) { it.copy(alias = "Local nickname", pinned = true) }
        val workspace = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "phone-v1").toFile()
        try {
            val section = PhoneBackupSection(context)
            val source = section.snapshot(payload, workspace).single()
            val legacy = org.json.JSONObject(source.file.readText()).apply {
                put("version", 1)
                remove("contactPreferences")
                remove("media")
                remove("contactMedia")
                remove("groups")
                remove("organizer")
                remove("notifications")
                remove("pulseControls")
            }
            source.file.writeText(legacy.toString())
            val state = source.manifest.copy(byteSize = source.file.length(), sha256 = BackupArchiveIO.sha256(source.file))
            val manifest = BackupManifest(
                formatVersion = BackupArchiveIO.FORMAT_VERSION,
                applicationId = BuildConfig.APPLICATION_ID,
                appVersionCode = 1,
                appVersionName = "legacy",
                databaseVersion = APP_DATABASE_VERSION,
                createdAt = 1,
                payloadSha256 = "",
                files = listOf(state),
                excludedCategories = emptyList(),
                coopRestoreMode = "OFFLINE_NON_RESUMABLE_HISTORY",
            )
            val validated = ValidatedBackup(manifest, payload, mapOf(state.entryName to source.file), workspace)
            section.validateManifest(payload, manifest)
            section.validateFiles(validated)
            val music = PhoneMusicStore(context)
            val local = PhoneMusicConfig(visible = false)
            music.write(CHAT_ID, local)
            section.apply(validated, allowDeviceSources = false, replacedCharacterIds = emptySet())
            assertEquals(saved, contacts.read(target, contact))
            assertEquals(local, music.read(CHAT_ID))
        } finally {
            workspace.deleteRecursively()
        }
    }

    private fun environment(
        faultInjector: (RestoreStage) -> Unit = {},
        snapshotHook: suspend () -> Unit = {},
        phoneBackup: Boolean = false
    ): Environment {
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
            .also(databases::add)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also(scopes::add)
        val dataStoreFile = File(context.filesDir, "datastore/backup-test-${System.nanoTime()}.preferences_pb")
        val appearance = AppearanceRepository.forDataStore(
            PreferenceDataStoreFactory.create(scope = scope, produceFile = { dataStoreFile })
        )
        val attachments = MessageAttachmentRepository(context, database)
        val profileImages = ProfileImageRepository(context)
        return Environment(
            database = database,
            appearance = appearance,
            attachments = attachments,
            profileImages = profileImages,
            repository = BackupRepository(
                context,
                database,
                appearance,
                attachments,
                profileImages,
                moshi,
                faultInjector = faultInjector,
                dataCoordinator = AppDataMaintenanceCoordinator.Global,
                snapshotHook = snapshotHook,
                includePhoneInSnapshot = phoneBackup
            )
        )
    }

    private suspend fun Environment.insert(payload: BackupPayload) {
        val dao = database.backupDao()
        dao.insertCharacters(payload.characters)
        dao.insertPersonas(payload.personas)
        dao.insertChats(payload.chats)
        dao.insertChatParticipants(payload.chatParticipants)
        dao.insertChatPersonaParticipants(payload.chatPersonaParticipants)
        dao.insertMessages(payload.messages)
        dao.insertRelationships(payload.relationships)
        dao.insertChatSettings(payload.chatSettings)
        dao.insertGenerationMetadata(payload.generationMetadata)
        dao.insertRoleplayMemories(payload.roleplayMemories)
        dao.insertConversationSummaries(payload.conversationSummaries)
        dao.insertLorebooks(payload.lorebooks)
        dao.insertLorebookEntries(payload.lorebookEntries)
        dao.insertChatLorebookAttachments(payload.chatLorebookAttachments)
        dao.insertChatLorebookEntryOverlays(payload.chatLorebookEntryOverlays)
        dao.insertCoopRooms(payload.coopRooms)
        dao.insertCoopParticipants(payload.coopParticipants)
        dao.insertCoopPersonaOwnerships(payload.coopPersonaOwnerships)
        dao.insertCoopEvents(payload.coopEvents)
        dao.insertCoopMessageTombstones(payload.coopMessageTombstones)
        dao.insertMessageAttachments(payload.messageAttachments)
        dao.insertNpcDossiers(payload.npcDossiers)
        dao.insertNpcBankSettings(payload.npcBankSettings)
        dao.insertNpcDossierUpdates(payload.npcDossierUpdates)
        dao.insertEngineDefaults(payload.engineDefaults)
        dao.insertNpcLibraryBanks(payload.npcLibraryBanks)
        dao.insertNpcLibraryEntries(payload.npcLibraryEntries)
    }

    private suspend fun Environment.readPayload(): BackupPayload {
        val dao = database.backupDao()
        val settings = appearance.appearanceSettings.first()
        return BackupPayload(
            characters = dao.getCharacters(),
            personas = dao.getPersonas(),
            chats = dao.getChats(),
            chatParticipants = dao.getChatParticipants(),
            chatPersonaParticipants = dao.getChatPersonaParticipants(),
            messages = dao.getMessages(),
            relationships = dao.getRelationships(),
            chatSettings = dao.getChatSettings(),
            generationMetadata = dao.getGenerationMetadata(),
            roleplayMemories = dao.getRoleplayMemories(),
            conversationSummaries = dao.getConversationSummaries(),
            lorebooks = dao.getLorebooks(),
            lorebookEntries = dao.getLorebookEntries(),
            chatLorebookAttachments = dao.getChatLorebookAttachments(),
            chatLorebookEntryOverlays = dao.getChatLorebookEntryOverlays(),
            coopRooms = dao.getCoopRooms(),
            coopParticipants = dao.getCoopParticipants(),
            coopPersonaOwnerships = dao.getCoopPersonaOwnerships(),
            coopEvents = dao.getCoopEvents(),
            coopMessageTombstones = dao.getCoopMessageTombstones(),
            messageAttachments = dao.getMessageAttachments(),
            npcDossiers = dao.getNpcDossiers(),
            npcBankSettings = dao.getNpcBankSettings(),
            npcDossierUpdates = dao.getNpcDossierUpdates(),
            engineDefaults = dao.getEngineDefaults(),
            npcLibraryBanks = dao.getNpcLibraryBanks(),
            npcLibraryEntries = dao.getNpcLibraryEntries(),
            appearance = BackupAppearanceSettings(
                settings.themeMode.name,
                settings.fontSize,
                settings.colorPalette.storageId,
                settings.legacyAccentOverride
            )
        )
    }

    private fun completePayload(deviceMarker: String = "must-not-leave-device"): BackupPayload {
        val attachmentBytes = pngBytes(Color.RED)
        val personaMessage = MessageEntity(
            messageId = PERSONA_MESSAGE_ID,
            chatId = CHAT_ID,
            speakerType = SpeakerType.PERSONA,
            speakerId = PERSONA_ID,
            speakerDisplayNameSnapshot = "Persona",
            content = "Hello",
            createdAt = 30,
            editedAt = 31,
            orderIndex = 1,
            variantGroupId = "persona-variant",
            responsibleParticipantId = PARTICIPANT_ID,
            responsibleDeviceId = deviceMarker,
            coOpEventId = EVENT_ID
        )
        val participant = CoopParticipantEntity(
            PARTICIPANT_ID,
            ROOM_ID,
            deviceMarker,
            "$deviceMarker-key",
            "Host",
            true,
            true,
            63,
            64,
            0
        )
        val codec = CoopCodec(moshi)
        return BackupPayload(
            characters = listOf(character(CHARACTER_ID, "Archive Character")),
            personas = listOf(
                PersonaEntity(
                    personaId = PERSONA_ID,
                    displayName = "Archive Persona",
                    personaName = "Persona",
                    aliases = listOf("P"),
                    importSchemaVersion = 1,
                    identityJson = "{\"pronouns\":\"she/her\"}",
                    appearanceJson = "{\"hair\":\"dark\"}",
                    personalityJson = "{\"summary\":\"steady\"}",
                    roleplayProfileJson = "{\"boundaries\":[\"one\"]}",
                    backgroundJson = "{\"summary\":\"history\"}",
                    worldContextJson = "{\"setting_name\":\"Elsewhere\"}",
                    privateNotesJson = "{\"private\":true}",
                    extensionFieldsJson = "{\"future\":1}",
                    createdAt = 10,
                    updatedAt = 11
                )
            ),
            chats = listOf(ChatEntity(CHAT_ID, "Durable chat", ChatType.GROUP, 20, 21, 1)),
            chatParticipants = listOf(ChatParticipantEntity(CHAT_ID, CHARACTER_ID, 22, true, 0)),
            chatPersonaParticipants = listOf(ChatPersonaParticipantEntity(CHAT_ID, PERSONA_ID, 23, true, 0)),
            messages = listOf(
                personaMessage,
                MessageEntity(
                    messageId = CHARACTER_MESSAGE_ID,
                    chatId = CHAT_ID,
                    speakerType = SpeakerType.CHARACTER,
                    speakerId = CHARACTER_ID,
                    speakerDisplayNameSnapshot = "Archive Character",
                    content = "Response",
                    createdAt = 32,
                    orderIndex = 2,
                    variantGroupId = "character-variant",
                    isPrimaryVariant = false
                )
            ),
            relationships = listOf(
                RelationshipEntity("relationship", CHARACTER_ID, CHARACTER_ID, "Self", "ally", "dynamic", "active", CHAT_ID)
            ),
            chatSettings = listOf(
                ChatSettingsEntity(
                    chatId = CHAT_ID,
                    selectedModelId = "provider/model",
                    providerRoutingMode = ProviderRoutingMode.LOCK,
                    providerEndpoint = "endpoint",
                    temperature = 0.7f,
                    topP = 0.9f,
                    responseLengthProfile = ResponseLengthProfile.CUSTOM,
                    customMin = 100,
                    customTargetMax = 200,
                    customHardMax = 300,
                    draftMessage = "unsent draft",
                    narratorEnabled = true,
                    narratorInstructions = "Narrate carefully"
                )
            ),
            generationMetadata = listOf(
                GenerationMetadataEntity(
                    messageId = CHARACTER_MESSAGE_ID,
                    requestedModelId = "requested",
                    resolvedModelId = "resolved",
                    promptTokens = 10,
                    completionTokens = 20,
                    totalTokens = 30,
                    reasoningTokens = 2,
                    cachedTokens = 3,
                    reportedCost = 0.01,
                    finishReason = "stop",
                    provider = "provider",
                    generationTimeMs = 400,
                    isPartial = true,
                    wasUserStopped = true
                )
            ),
            roleplayMemories = listOf(
                RoleplayMemoryEntity("memory", CHAT_ID, CHARACTER_ID, MemoryCategory.PROMISE, "A promise", PERSONA_MESSAGE_ID, 40, 41)
            ),
            conversationSummaries = listOf(ConversationSummaryEntity(CHAT_ID, "Summary", 2, 42)),
            lorebooks = listOf(LorebookEntity("lorebook", 1, "Lore", "Description", true, "story", CHAT_ID, 50, 51)),
            lorebookEntries = listOf(
                LorebookEntryEntity(
                    entryId = "lore-entry",
                    lorebookId = "lorebook",
                    title = "Entry",
                    keys = listOf("key"),
                    secondaryKeys = listOf("secondary"),
                    canonContent = "Canon",
                    currentContent = "Current",
                    tags = listOf("tag"),
                    notes = "notes",
                    createdAt = 52,
                    updatedAt = 53
                )
            ),
            chatLorebookAttachments = listOf(ChatLorebookAttachmentEntity(CHAT_ID, "lorebook", true, 0, 54)),
            chatLorebookEntryOverlays = listOf(
                ChatLorebookEntryOverlayEntity(CHAT_ID, "lore-entry", true, "Override", true, 55)
            ),
            coopRooms = listOf(
                CoopRoomEntity(
                    roomId = ROOM_ID,
                    chatId = CHAT_ID,
                    localRole = CoopRole.HOST,
                    hostParticipantId = PARTICIPANT_ID,
                    localParticipantId = PARTICIPANT_ID,
                    payerMode = CoopPayerMode.HOST,
                    selectedPayerParticipantId = PARTICIPANT_ID,
                    hostAddress = "192.0.2.1",
                    hostPort = 42424,
                    hostPublicKey = "public-key",
                    hostKeyFingerprint = "fingerprint",
                    pairingSalt = "pairing-salt",
                    pairingCodeHash = "pairing-hash",
                    connectionState = CoopConnectionState.CONNECTED,
                    orderBase = 60,
                    nextHostSequence = 3,
                    lastAppliedSequence = 2,
                    activeGenerationRequestId = "active-request",
                    createdAt = 61,
                    updatedAt = 62
                )
            ),
            coopParticipants = listOf(participant),
            coopPersonaOwnerships = listOf(
                CoopPersonaOwnershipEntity(ROOM_ID, PERSONA_ID, PARTICIPANT_ID, "Persona", true, 0)
            ),
            coopEvents = listOf(
                CoopEventEntity(
                    EVENT_ID,
                    ROOM_ID,
                    1,
                    "client-event",
                    PARTICIPANT_ID,
                    CoopEventType.MESSAGE_UPSERT,
                    codec.messageToJson(CoopMessagePayload.from(personaMessage)),
                    "$deviceMarker-signed-payload",
                    "$deviceMarker-signature",
                    65
                ),
                CoopEventEntity(
                    PARTICIPANT_EVENT_ID,
                    ROOM_ID,
                    2,
                    "participant-client-event",
                    PARTICIPANT_ID,
                    CoopEventType.PARTICIPANT_UPSERT,
                    codec.participantToJson(CoopParticipantDto.from(participant)),
                    "$deviceMarker-participant-payload",
                    "$deviceMarker-participant-signature",
                    66
                )
            ),
            coopMessageTombstones = listOf(CoopMessageTombstoneEntity(ROOM_ID, "deleted-message", 3, 67)),
            messageAttachments = listOf(
                MessageAttachmentEntity(
                    ATTACHMENT_ID,
                    CHAT_ID,
                    PERSONA_MESSAGE_ID,
                    "message_attachments/original.png",
                    "image/png",
                    attachmentBytes.size.toLong(),
                    1,
                    1,
                    sha256Lower(attachmentBytes),
                    0,
                    70
                )
            ),
            npcDossiers = listOf(
                NpcDossierEntity(
                    "npc",
                    CHAT_ID,
                    "NPC",
                    "[\"Alias\"]",
                    "role",
                    "appearance",
                    "personality",
                    "relationship",
                    "{\"$PERSONA_ID\":\"trusted\"}",
                    "{\"$CHARACTER_ID\":\"known\"}",
                    "goals",
                    "secret continuity",
                    "local author notes",
                    true,
                    true,
                    "{\"future\":true}",
                    71,
                    72
                )
            ),
            npcBankSettings = listOf(NpcBankSettingsEntity(CHAT_ID, true)),
            npcDossierUpdates = listOf(
                NpcDossierUpdateEntity(
                    "npc-update",
                    CHAT_ID,
                    "npc",
                    CHARACTER_MESSAGE_ID,
                    "character-variant",
                    2,
                    1,
                    "goals",
                    "old",
                    "new",
                    true,
                    73
                )
            ),
            engineDefaults = listOf(
                EngineDefaultsEntity(selectedModelId = "default/model", temperature = 0.55f)
            ),
            npcLibraryBanks = listOf(
                NpcLibraryBankEntity("library-bank", "Reusable cast", 74, 75)
            ),
            npcLibraryEntries = listOf(
                NpcLibraryEntryEntity(
                    libraryNpcId = "library-npc", bankId = "library-bank", displayName = "Library NPC",
                    role = "advisor", secrets = "private continuity", authorNotes = "private notes", sortPosition = 0,
                    createdAt = 76, updatedAt = 77
                )
            ),
            appearance = BackupAppearanceSettings(ThemeMode.DARK.name, 19f, ColorPalette.FOREST_GREEN.storageId)
        )
    }

    private fun character(id: String, name: String) = CharacterEntity(
        characterId = id,
        displayName = name,
        characterName = name,
        aliases = listOf("Alias"),
        importSchemaVersion = 1,
        identityJson = "{\"role\":\"test\"}",
        appearanceJson = "{\"summary\":\"appearance\"}",
        personalityJson = "{\"summary\":\"personality\"}",
        voiceJson = "{\"cadence\":\"measured\"}",
        behaviorJson = "{\"general\":\"steady\"}",
        backstoryJson = "{\"summary\":\"history\"}",
        knowledgeJson = "{\"facts\":[\"one\"]}",
        worldContextJson = "{\"setting_name\":\"Elsewhere\"}",
        writingRulesJson = "{\"pov\":\"third\"}",
        examplesJson = "{\"dialogue_examples\":[\"Hello\"]}",
        authorNotesJson = "{\"private\":true}",
        extensionFieldsJson = "{\"future\":true}",
        createdAt = 1,
        updatedAt = 2
    )

    private fun writeAvatar(kind: ProfileImageKind, profileId: String, bytes: ByteArray) {
        val file = File(
            context.filesDir,
            "profile_images/${kind.directoryName}/${ProfileImageRepository.storageKey(kind, profileId)}.png"
        )
        file.parentFile!!.mkdirs()
        file.writeBytes(bytes)
    }

    private fun pngBytes(color: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        bitmap.recycle()
        return output.toByteArray()
    }

    private fun excludedRootDomains(resourceId: Int): Set<String> {
        val parser = context.resources.getXml(resourceId)
        val domains = mutableSetOf<String>()
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            if (
                parser.eventType == XmlPullParser.START_TAG && parser.name == "exclude" &&
                parser.getAttributeValue(null, "path") == "."
            ) {
                parser.getAttributeValue(null, "domain")?.let(domains::add)
            }
            parser.next()
        }
        parser.close()
        return domains
    }

    private fun BackupAppearanceSettings.toDomain() = AppearanceSettings(
        ThemeMode.valueOf(themeMode),
        fontSize,
        requireNotNull(ColorPalette.fromStorage(colorPalette)),
        legacyAccentOverride
    )

    private fun sha256Lower(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private fun cleanPrivateBackupFiles() {
        context.deleteDatabase("elsewhere-phone-lab-private.db")
        listOf("phone-pulse", "phone-wallpapers", "character-photo-bank", "persona-phone-gallery-v1.db",
            "persona-phone-gallery-v1.db-wal", "persona-phone-gallery-v1.db-shm").forEach {
            File(context.noBackupFilesDir, it).deleteRecursively()
        }
        listOf("persona_phone_appearance", "world_pulse_model", "persona_phone_contact_preferences_v1",
            "phone_proactive_opt_in", "phone_music_files_v1").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        listOf("restore_safety", "message_attachments", "profile_images").forEach {
            File(context.filesDir, it).deleteRecursively()
        }
        context.filesDir.listFiles()
            ?.filter { it.name.startsWith(".profile-images-before-") }
            ?.forEach(File::deleteRecursively)
    }

    private data class Environment(
        val database: AppDatabase,
        val appearance: AppearanceRepository,
        val attachments: MessageAttachmentRepository,
        val profileImages: ProfileImageRepository,
        val repository: BackupRepository
    )

    companion object {
        private const val PASSPHRASE = "correct horse battery staple"
        private const val CHARACTER_ID = "character"
        private const val PERSONA_ID = "persona"
        private const val CHAT_ID = "chat"
        private const val PERSONA_MESSAGE_ID = "persona-message"
        private const val CHARACTER_MESSAGE_ID = "character-message"
        private const val ROOM_ID = "room"
        private const val PARTICIPANT_ID = "participant"
        private const val EVENT_ID = "event"
        private const val PARTICIPANT_EVENT_ID = "participant-event"
        private const val ATTACHMENT_ID = "attachment"
    }
}
