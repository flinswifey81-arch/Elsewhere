package com.example.phone

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.model.*
import com.example.domain.memory.StoryActorKind
import com.example.domain.memory.StoryActorRef
import com.example.domain.provider.*
import com.example.domain.repository.ChatRepository
import com.example.domain.repository.StoryMemoryRepository
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneTextStoryIntegrationTest {
    @Test fun recipientKnowsWorkAndRelationshipButNotOtherPrivateOrFutureStoryContext() = runBlocking<Unit> {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        val sent = mutableListOf<Pair<List<RoleplayMessage>, GenerationOptions>>()
        val provider = object : ModelProvider {
            override suspend fun getModels() = emptyList<OpenRouterModel>()
            override suspend fun getEndpoints(modelId: String) = emptyList<ProviderEndpoint>()
            override fun cachedContextLength(modelId: String): Int = 16_000
            override fun streamResponse(messages: List<RoleplayMessage>, options: GenerationOptions) =
                flowOf(StreamEvent.Content("Yes. I'll be here until five."), StreamEvent.Done(
                    GenerationMetadataEntity(messageId = "fixture", promptTokens = 44, completionTokens = 12, reportedCost = 0.0)
                )).also { sent.add(messages to options) }
        }
        try {
            fun persona(id: String, label: String) = PersonaEntity(id, label, label, emptyList(), 1,
                null, null, null, null, null, null, "{\"note\":\"PERSONA_PRIVATE_DONT_SEND\"}", null)
            fun char(id: String, label: String) = CharacterEntity(
                characterId = id, displayName = label, characterName = label, aliases = emptyList(), importSchemaVersion = 1,
                identityJson = "{\"name\":\"$label\"}", appearanceJson = null,
                personalityJson = "{\"summary\":\"Methodical and direct.\"}", voiceJson = "{\"tone\":\"Dry humor\"}",
                behaviorJson = null, backstoryJson = "{\"summary\":\"Grew up near the station.\"}", knowledgeJson = null,
                worldContextJson = null, writingRulesJson = null, examplesJson = null,
                authorNotesJson = "{\"note\":\"AUTHOR_PRIVATE_DONT_SEND\"}", extensionFieldsJson = null)
            val player = persona("fixture-player", "Morgan")
            val lead = char("fixture-contact", "Ari")
            val other = char("fixture-other", "Sam")
            db.personaDao().insertPersona(player)
            db.characterDao().insertCharacter(lead)
            db.characterDao().insertCharacter(other)
            val chatId = "phone-context-main"
            val unrelated = "phone-context-unrelated"
            for (id in listOf(chatId, unrelated)) {
                db.chatDao().insertChat(ChatEntity(id, id, ChatType.SOLO))
                db.chatDao().insertChatPersonaParticipant(ChatPersonaParticipantEntity(id, player.personaId))
                db.chatDao().insertChatParticipant(ChatParticipantEntity(id, lead.characterId))
            }
            val chats = ChatRepository(db.chatDao(), db.messageDao())
            chats.insertChatSettings(ChatSettingsEntity(chatId, selectedModelId = "fixture/chat",
                useGlobalEngineDefaults = false))
            chats.insertChatSettings(ChatSettingsEntity(unrelated, selectedModelId = "fixture/chat",
                useGlobalEngineDefaults = false))
            suspend fun story(id: String, order: Long, actor: String, content: String,
                              type: SpeakerType = SpeakerType.CHARACTER, group: String = id, primary: Boolean = true,
                              owner: String = chatId) {
                db.messageDao().insertMessage(MessageEntity(
                    messageId = id, chatId = owner, speakerType = type, speakerId = actor,
                    speakerDisplayNameSnapshot = if (actor == lead.characterId) "Ari" else "Morgan",
                    orderIndex = order, content = content, variantGroupId = group, isPrimaryVariant = primary
                ))
            }
            story("ask", 100L, player.personaId, "\"Where are you going?\"", SpeakerType.PERSONA)
            story("work", 110L, lead.characterId, "\"I'm leaving for work at the station.\"")
            story("alternate", 110L, lead.characterId, "\"UNSELECTED_ALT_SECRET\"", group = "work", primary = false)
            story("outsider", 120L, other.characterId, "\"OTHER_CONTACT_SECRET\"")
            story("other-story", 120L, lead.characterId, "\"UNRELATED_STORY_SECRET\"", owner = unrelated)
            val memories = StoryMemoryRepository(db)
            val relationship = memories.saveRelationshipChange(
                chatId, StoryActorRef(StoryActorKind.CHARACTER, lead.characterId),
                StoryActorRef(StoryActorKind.PERSONA, player.personaId), "Ari and Morgan are married."
            )
            memories.setCharacterKnowledge(chatId, relationship.memory.memoryId, setOf(lead.characterId))
            val promise = memories.savePromise(chatId,
                StoryActorRef(StoryActorKind.CHARACTER, lead.characterId), StoryActorRef(StoryActorKind.PERSONA, player.personaId),
                "Ari promised to call on the break.")
            memories.setCharacterKnowledge(chatId, promise.memory.memoryId, setOf(lead.characterId))
            memories.saveManual(chatId, "STORYTELLER_ONLY_SECRET")

            val main = StoryPhoneActions.Target(chatId, player.personaId)
            val contact = "character:${lead.characterId}"
            StoryPhoneActions(db, app).use { phone ->
                val engine = PhoneReplyEngine(chats, provider, phone)
                val draft = "Did you make it to the station? Remember to call."
                val viewed = engine.inspectDraft(main, contact, draft)
                val system = viewed.messages.first().content
                assertTrue("Relevant shared action/speech should carry into Texting", system.contains("leaving for work at the station"))
                assertTrue(system.contains("Morgan"))
                assertTrue(system.contains("married"))
                assertTrue(system.contains("promised to call"))
                assertTrue(system.contains("not a Story scene"))
                listOf("PRIVATE_DONT_SEND", "UNSELECTED_ALT_SECRET", "OTHER_CONTACT_SECRET",
                    "UNRELATED_STORY_SECRET", "STORYTELLER_ONLY_SECRET").forEach { assertFalse(it, system.contains(it)) }
                assertTrue(sent.isEmpty())
                assertTrue(phone.messages(main, contact).isEmpty())
                val saved = phone.prepareText(main, contact, "text-one", draft, 1000)
                val reply = engine.reply(saved)
                assertEquals(1, sent.size)
                val outgoing = viewed.messages.last()
                assertEquals("inspected-unsent-draft", outgoing.sourceMessageId)
                // Saving the draft assigns its real ID; all request content and earlier IDs must still agree.
                assertEquals(viewed.messages.dropLast(1) + outgoing.copy(sourceMessageId = "text-one"), sent.single().first)
                assertEquals(viewed.options, sent.single().second)
                assertEquals(44, phone.textGenerationDetails(main, contact, reply)?.promptTokens)

                story("future", 140L, lead.characterId, "\"FUTURE_STORY_SECRET, I got back home.\"")
                val historical = engine.inspectHistorical(main, contact, reply)
                assertFalse(historical.messages.any { "FUTURE_STORY_SECRET" in it.content })
                assertTrue(historical.scope.any { it.contains("Historical") })
                val regen = phone.prepareRegeneration(main, contact, reply)
                assertEquals(reply, engine.reply(regen))
                assertEquals(2, sent.size)
                assertEquals(historical.messages, sent.last().first)
                assertEquals(2, phone.messages(main, contact).size)

                val otherPreview = engine.inspectDraft(main.copy(chatId = unrelated), contact, "What time?")
                assertTrue(otherPreview.messages.none { "married" in it.content || "promised to call" in it.content })
                chats.establishContextReset(chatId, requestedBoundary = 200L)
                val reset = engine.inspectDraft(main, contact, "Are you still at the station?")
                assertTrue(reset.messages.none { "leaving for work" in it.content || "promised to call" in it.content ||
                    "FUTURE_STORY_SECRET" in it.content })
                assertEquals(2, sent.size)
            }
        } finally { db.close() }
    }
}
