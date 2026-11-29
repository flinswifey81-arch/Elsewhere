package com.example.phone

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.model.*
import com.example.domain.repository.CampaignRepository
import com.example.domain.repository.WorldRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class PhoneTextIdentityTest {
    private lateinit var db: AppDatabase
    private lateinit var identity: PhoneTextIdentity

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        identity = PhoneTextIdentity(db)
    }

    @After fun tearDown() = db.close()

    @Test fun exactActiveLeadAndPersonaUseAuthoredVoiceAndStrictlyPairedRelationships() = runBlocking {
        db.personaDao().insertPersona(player())
        db.personaDao().insertPersona(player().copy(personaId = "same-name"))
        db.characterDao().insertCharacter(card())
        db.characterDao().insertCharacter(card().copy(characterId = "other", voiceJson = "\"other contact voice\""))
        story("chat")
        db.chatDao().insertChatParticipant(ChatParticipantEntity("chat", "lead"))
        db.chatDao().insertChatParticipant(ChatParticipantEntity("chat", "other", isActive = false))

        val result = identity.forContact("chat", "persona", "character:lead", false).joinToString("\n")
        for (expected in listOf("Same Name", "brief and wry", "Be kind to Rae", "fixes engines", "cautious mentor",
            "trusted colleague", "reserved but direct", "ship mechanic")) assertTrue(expected, expected in result)
        for (excluded in listOf("private-author-test", "private-persona-test", "unshared-biography-test", "nested-hidden-test", "omniscient-test",
            "other personal secret", "other relationship", "other contact voice"))
            assertFalse(excluded, excluded in result)

        assertTrue(identity.forContact("chat", "same-name", "character:lead", false).isEmpty())
        assertTrue(identity.forContact("chat", "persona", "character:other", false).isEmpty())
        assertTrue(identity.forContact("chat", "persona", "character:lead", true).isEmpty())
    }

    @Test fun authoredNpcUsesOnlyTheMatchingPersonaAndOnlyAnEligibleEarlierChapter() = runBlocking {
        db.personaDao().insertPersona(player())
        val world = WorldRepository(db).createWorld("World")
        val campaigns = CampaignRepository(db)
        val first = campaigns.createCampaign(world.worldId, "First")
        val other = campaigns.createCampaign(world.worldId, "Unrelated")
        for (id in listOf("early", "later", "sibling")) story(id)
        campaigns.addChapter(first.campaignId, "early", "Early")
        campaigns.addChapter(first.campaignId, "later", "Later")
        campaigns.addChapter(other.campaignId, "sibling", "Sibling")
        db.npcDao().insertDossier(NpcDossierEntity(npcId = "npc1", chatId = "early", displayName = "Same Name",
            personality = "Plain-spoken", role = "lead docker",
            personaRelationshipsJson = """{"persona":"workshop partner","same-name":"other Persona-only"}""",
            relationshipToPersona = "unscoped lore", authorNotes = "author-only", secrets = "hidden cargo",
            characterKnowledgeJson = """{"lead":"not for this contact"}"""))
        val result = identity.forContact("later", "persona", "npc:npc1", false).joinToString("\n")
        assertTrue("Plain-spoken" in result && "workshop partner" in result && "lead docker" in result)
        for (excluded in listOf("other Persona-only", "unscoped lore", "author-only", "hidden cargo", "not for this contact"))
            assertFalse(excluded, excluded in result)
        assertTrue(identity.forContact("sibling", "persona", "npc:npc1", false).isEmpty())
    }

    @Test fun scenarioUsesExactChatBoundHashAndDoesNotPullPeersOrSharedSecrets() = runBlocking {
        db.personaDao().insertPersona(player())
        db.characterDao().insertCharacter(card())
        val scenario = ScenarioDefinition(title = "Test Scene", premise = "Get a reply", npcs = listOf(
            ScenarioNpc(npcId = "local", name = "Same Name", personality = "Warm", instructions = "Never send more than two sentences.",
                relationships = """{"persona":"trusted neighbor","another":"other NPC knowledge"}""", sourceCharacterId = "lead"),
            ScenarioNpc(npcId = "peer", name = "Same Name", personality = "Peer voice"),
        ))
        story("scenario", ChatType.SCENARIO)
        db.scenarioDao().insertSession(ScenarioSessionEntity("scenario", "template", ScenarioCodec.encode(scenario)))
        val contactId = "scenario:" + MessageDigest.getInstance("SHA-256").digest("scenario\u0000local".toByteArray())
            .joinToString("") { "%02x".format(it) }
        val result = identity.forContact("scenario", "persona", contactId, false).joinToString("\n")
        for (expected in listOf("Warm", "Never send more than two sentences.", "trusted neighbor", "brief and wry"))
            assertTrue(expected, expected in result)
        for (excluded in listOf("Peer voice", "other NPC knowledge", "private-author-test", "cautious mentor"))
            assertFalse(excluded, excluded in result)
        assertTrue(identity.forContact("scenario", "persona", "scenario:local", false).isEmpty())
    }

    private suspend fun story(id: String, type: ChatType = ChatType.SOLO) {
        db.chatDao().insertChat(ChatEntity(id, id, type))
        db.chatDao().insertChatPersonaParticipant(ChatPersonaParticipantEntity(id, "persona"))
    }

    private fun player() = PersonaEntity(
        personaId = "persona", displayName = "Rae", personaName = "Rae", aliases = emptyList(), importSchemaVersion = 1,
        identityJson = """{"occupation":"ship mechanic"}""", appearanceJson = null, personalityJson = "\"reserved but direct\"",
        roleplayProfileJson = """{"character_relationships":{"lead":"trusted colleague","other":"other relationship"}}""",
        backgroundJson = """{"history":"unshared-biography-test"}""", worldContextJson = null, privateNotesJson = "\"private-persona-test\"", extensionFieldsJson = null,
    )

    private fun card(): CharacterEntity = CharacterEntity(
        characterId = "lead", displayName = "Same Name", characterName = "Same Name", aliases = emptyList(), importSchemaVersion = 1,
        identityJson = """{"occupation":"fixes engines","private_notes":"nested-hidden-test"}""", appearanceJson = null,
        personalityJson = "\"dry humor\"", voiceJson = """{"tone":"brief and wry"}""", behaviorJson = null, backstoryJson = null,
        knowledgeJson = """{"relationships":{"persona":"cautious mentor","same-name":"other personal secret"},"general":"omniscient-test"}""",
        worldContextJson = null, writingRulesJson = """{"system_instructions":"Be kind to {user}"}""", examplesJson = null,
        authorNotesJson = "\"private-author-test\"", extensionFieldsJson = null,
    )
}
