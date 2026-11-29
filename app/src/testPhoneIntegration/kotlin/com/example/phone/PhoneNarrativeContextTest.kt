package com.example.phone

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.model.*
import com.example.domain.memory.StoryActorKind
import com.example.domain.memory.StoryActorRef
import com.example.domain.memory.StoryMemoryClaim
import com.example.domain.repository.CampaignRepository
import com.example.domain.repository.StoryMemoryRepository
import com.example.domain.story.StoryResponse
import com.example.domain.story.StoryResponseCodec
import com.example.domain.story.StorySegment
import com.example.domain.story.StorySegmentType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PhoneNarrativeContextTest {
    private lateinit var db: AppDatabase
    private val player = StoryActorRef(StoryActorKind.PERSONA, "player")
    private val contact = StoryActorRef(StoryActorKind.CHARACTER, "lead")

    @Before fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    }

    @After fun cleanup() { db.close() }

    @Test fun exactCharacterCanRecallLeavingForWorkButNotHiddenNarrationOrVariants() = runBlocking<Unit> {
        seed("story")
        add("story", "user", SpeakerType.PERSONA, "player", 1,
            "\"See you after work.\"\n*I privately consider my other plans.*\n\"Unspoken hidden map.\"")
        add("story", "own", SpeakerType.CHARACTER, "lead", 2,
            "*I put on my coat and leave for work at the station.*", group = "own-group")
        add("story", "displaced", SpeakerType.CHARACTER, "lead", 2,
            "\"The discarded variant is not true.\"", group = "own-group", primary = false)
        add("story", "narration", SpeakerType.NARRATOR, "narrator", 3,
            StoryResponseCodec.encode(StoryResponse(segments = listOf(
                StorySegment(StorySegmentType.NARRATION, "\"Hidden narrator secret.\""),
                StorySegment(StorySegmentType.NPC, "\"A different contact’s plans.\"", "different-npc", "Lead")
            ))))
        add("story", "ambiguous-first", SpeakerType.CHARACTER, "lead", 4, "\"Wrong variant A.\"", group = "ambiguous")
        add("story", "ambiguous-second", SpeakerType.CHARACTER, "lead", 4, "\"Wrong variant B.\"", group = "ambiguous")
        add("story", "unattributed", SpeakerType.CHARACTER, "lead", 5, "\"Audience is no longer proven.\"")
        val reader = PhoneNarrativeContext(db)
        val bits = reader.retrieve("story", "player", "character:lead", "Are you still at work?")
        val gathered = bits.sharedTurns.joinToString(" | ")
        assertTrue(gathered.contains("leave for work at the station"))
        assertTrue(gathered.contains("See you after work"))
        assertFalse(gathered.contains("hidden", ignoreCase = true))
        assertFalse(gathered.contains("discarded"))
        assertFalse(gathered.contains("Wrong variant"))
        assertFalse(gathered.contains("Audience"))
        val replay = reader.retrieve("story", "player", "character:lead", "Are you at work?", historical = true)
        assertTrue(replay.sharedTurns.isEmpty() && replay.memories.isEmpty() && replay.world.isEmpty() && replay.lore.isEmpty())
        db.chatDao().establishContextReset("story", 5)
        assertTrue(reader.retrieve("story", "player", "character:lead", "At work?").sharedTurns.isEmpty())
    }

    @Test fun perCharacterKnowledgeUsesExistingAuthoringAndNeverCrossesPersona() = runBlocking<Unit> {
        seed("story")
        val memories = StoryMemoryRepository(db)
        val relation = memories.saveRelationshipChange("story", contact, player, "We agreed to meet after shift.")
        val promise = memories.savePromise("story", contact, player, "I promised to bring the station key.")
        val secret = memories.saveManual("story", "Secret station mechanism.", StoryMemoryClaim.SECRET)
        val noGrant = memories.saveManual("story", "Private station note.")
        listOf(relation.memory, promise.memory, secret).forEach {
            memories.setCharacterKnowledge("story", it.memoryId, setOf("lead"))
        }
        val reader = PhoneNarrativeContext(db)
        val known = reader.retrieve("story", "player", "character:lead", "Station after shift").memories.joinToString()
        assertTrue(known.contains("relationship") && known.contains("meet after shift"))
        assertTrue(known.contains("promise") && known.contains("station key"))
        assertFalse(known.contains(secret.content))
        assertFalse(known.contains(noGrant.content))
        assertTrue(reader.retrieve("story", "player", "character:stranger", "Station").memories.isEmpty())

        db.personaDao().insertPersona(persona("other"))
        db.chatDao().insertChatPersonaParticipant(ChatPersonaParticipantEntity("story", "other"))
        add("story", "other-user", SpeakerType.PERSONA, "other", 101, "\"Are you at the station?\"")
        add("story", "other-reply", SpeakerType.CHARACTER, "lead", 102, "\"I am visiting your private apartment.\"")
        assertTrue(reader.retrieve("story", "player", "character:lead", "Station").memories.isEmpty())
        assertTrue(reader.retrieve("story", "player", "character:lead", "Apartment").sharedTurns.isEmpty())
        assertTrue(reader.retrieve("story", "other", "character:lead", "Station").memories.isEmpty())
    }

    @Test fun onlyApprovedPublicCampaignMemoryAndOptedInWorldLoreReachLaterChapter() = runBlocking<Unit> {
        seed("source")
        seed("later")
        seed("sibling")
        val world = WorldEntity(worldId = "world", title = "World", settingSummary = "The station has a clock tower.",
            worldRules = "The hidden station key controls the sleeper agents.", genreTagsJson = """["phone-public"]""")
        db.worldDao().insertWorld(world)
        val repo = CampaignRepository(db)
        val story = repo.createCampaign("world", "Same timeline")
        val alternate = repo.createCampaign("world", "Alternate timeline")
        repo.addChapter(story.campaignId, "source", "Before")
        repo.addChapter(story.campaignId, "later", "Current")
        repo.addChapter(alternate.campaignId, "sibling", "Alternative")

        val memory = StoryMemoryEntity(memoryId = "public", chatId = "source", ownerId = "source",
            content = "The station gate opens at six.", visibility = "PUBLIC", claim = "EVENT", sourceOrderIndex = 5)
        db.storyMemoryDao().insert(memory)
        db.storyMemoryDao().insert(memory.copy(memoryId = "unshared", content = "The station hates umbrellas."))
        repo.shareStoryMemoryWithCampaign(story.campaignId, "source", "public")
        val lore = db.lorebookDao()
        lore.insertLorebook(LorebookEntity(lorebookId = "lore", name = "Local guide"))
        lore.upsertAttachment(ChatLorebookAttachmentEntity(chatId = "later", lorebookId = "lore"))
        lore.insertEntry(LorebookEntryEntity(entryId = "safe", lorebookId = "lore", title = "Public station guide",
            activationMode = "keyword", keys = listOf("station"), currentContent = "Buy station tickets upstairs.",
            notes = "Private guide annotation.", tags = listOf("phone-public")))
        lore.insertEntry(LorebookEntryEntity(entryId = "private", lorebookId = "lore", title = "Not public",
            activationMode = "always", currentContent = "Do not send the station dossier."))

        val reader = PhoneNarrativeContext(db)
        val later = reader.retrieve("later", "player", "character:lead", "At the station?")
        assertTrue(later.memories.any { "Earlier approved Campaign recollection: event" in it && "opens at six" in it })
        assertFalse(later.memories.any { "umbrellas" in it })
        assertTrue(later.world.single().contains("clock tower"))
        assertFalse(later.world.any { "sleeper agents" in it })
        assertTrue(later.lore.single().contains("tickets upstairs"))
        assertFalse(later.lore.any { "annotation" in it || "dossier" in it })
        assertTrue(reader.retrieve("sibling", "player", "character:lead", "Station").memories.isEmpty())
    }

    private suspend fun seed(chat: String) {
        db.characterDao().insertCharacter(CharacterEntity("lead", "Lead", "Lead", emptyList(), 1,
            null, null, null, null, null, null, null, null, null, null, null, null))
        db.personaDao().insertPersona(persona("player"))
        db.chatDao().insertChat(ChatEntity(chatId = chat, displayName = "Story", chatType = ChatType.SOLO))
        db.chatDao().insertChatParticipant(ChatParticipantEntity(chat, "lead"))
        db.chatDao().insertChatPersonaParticipant(ChatPersonaParticipantEntity(chat, "player"))
    }

    private fun persona(id: String) = PersonaEntity(id, "Same Name", "Same Name", emptyList(), 1,
        null, null, null, null, null, null, null, null)

    private suspend fun add(chat: String, id: String, type: SpeakerType, speaker: String, order: Long,
                            body: String, group: String = id, primary: Boolean = true) {
        db.messageDao().insertMessage(MessageEntity(messageId = id, chatId = chat, speakerType = type,
            speakerId = speaker, speakerDisplayNameSnapshot = "Lead", content = body, orderIndex = order,
            variantGroupId = group, isPrimaryVariant = primary))
    }
}
