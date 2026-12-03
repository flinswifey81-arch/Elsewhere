package com.example

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.model.ChatEntity
import com.example.data.model.ChatType
import com.example.data.model.MessageEntity
import com.example.data.model.SpeakerType
import com.example.domain.repository.ChatRepository
import com.example.domain.repository.StoryMemoryRepository
import com.example.ui.screens.StoryMemoriesScreen
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** UI uses a separate, disposable Room database; no provider requests. */
@RunWith(RobolectricTestRunner::class)
class StoryMemoriesScreenTest {
    @get:Rule val composeRule = createComposeRule()
    private lateinit var database: AppDatabase
    private lateinit var repository: StoryMemoryRepository
    private lateinit var chats: ChatRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries().build()
        repository = StoryMemoryRepository(database)
        chats = ChatRepository(database.chatDao(), database.messageDao())
        runBlocking {
            database.chatDao().insertChat(
                ChatEntity(chatId = "ui-story", displayName = "UI Story", chatType = ChatType.SOLO)
            )
        }
    }

    @After fun tearDown() = database.close()

    @Test
    fun manualMemoryCanBeSavedPinnedAndHiddenWithoutAProviderCall() {
        composeRule.setContent {
            MaterialTheme {
                StoryMemoriesScreen("ui-story", repository, chats, onNavigateBack = {})
            }
        }
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodesWithTag("story_memories_list").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Save new Story Memory").performClick()
        composeRule.replaceResourceText("What should Elsewhere remember?", "The fictional silver compass belongs to Mara.")
        composeRule.onNodeWithText("Save").performClick()
        composeRule.waitUntil(10_000) {
            runBlocking { database.storyMemoryDao().forChat("ui-story").size == 1 }
        }
        // The editor and the newly saved memory can both contain the same
        // sentence while Compose is finishing the save animation. Finding
        // two instances is valid; verify the persisted row separately.
        assertTrue(
            composeRule.onAllNodesWithText("The fictional silver compass belongs to Mara.")
                .fetchSemanticsNodes().isNotEmpty()
        )
        // Waiting for the Room value alone does not guarantee that the
        // previous UI action has cleared its temporary working state.
        composeRule.waitUntil(10_000) {
            runCatching { composeRule.onNodeWithText("Pin").assertIsEnabled() }.isSuccess
        }
        val memoryId = runBlocking { database.storyMemoryDao().forChat("ui-story").single().memoryId }
        composeRule.onNodeWithTag("story_memory_pin_$memoryId")
            .performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitUntil(10_000) {
            runBlocking { database.storyMemoryDao().forChat("ui-story").single().pinned }
        }
        // Verify that Room's update was observed and recomposed, not just
        // committed. Otherwise an older enabled control can absorb a tap
        // while the preceding action is still finishing.
        composeRule.waitUntil(30_000) {
            runCatching {
                composeRule.onNodeWithText("Unpin").assertIsEnabled()
                composeRule.onNodeWithText("Hide").assertIsEnabled()
            }.isSuccess
        }
        composeRule.onNodeWithTag("story_memory_visibility_$memoryId")
            .performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitUntil(10_000) {
            runBlocking { database.storyMemoryDao().forChat("ui-story").single().hidden }
        }
        val stored = runBlocking { database.storyMemoryDao().forChat("ui-story").single() }
        assertTrue(stored.pinned && stored.hidden)
        assertEquals("STORYTELLER_ONLY", stored.visibility)
    }

    @Test
    fun CampaignMemoryRequiresExplicitConfirmationAndCanBeRevokedWithoutDeletingSource() {
        val campaignRepository = com.example.domain.repository.CampaignRepository(database)
        val worldRepository = com.example.domain.repository.WorldRepository(database)
        val saved = runBlocking {
            val world = worldRepository.createWorld("Test World")
            val campaign = campaignRepository.createCampaign(world.worldId, "My Playthrough")
            campaignRepository.addChapter(campaign.campaignId, "ui-story", "Opening")
            repository.saveManual("ui-story", "The silver compass belongs to Mara.")
        }
        composeRule.setContent {
            MaterialTheme {
                StoryMemoriesScreen(
                    "ui-story", repository, chats, onNavigateBack = {},
                    campaignRepository = campaignRepository
                )
            }
        }
        composeRule.waitUntil(20_000) {
            composeRule.onAllNodesWithTag("campaign_memory_share_" + saved.memoryId)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("campaign_memory_share_" + saved.memoryId)
            .performScrollTo().assertIsEnabled().performClick()
        composeRule.onNodeWithTag("confirm_campaign_memory_share")
            .assertIsEnabled().performClick()
        composeRule.waitUntil(20_000) {
            runBlocking { database.campaignDao().getAllMemoryShares().size == 1 }
        }
        composeRule.waitUntil(20_000) {
            runCatching {
                composeRule.onNodeWithText("Stop Campaign sharing").assertIsEnabled()
            }.isSuccess
        }
        composeRule.onNodeWithTag("campaign_memory_share_" + saved.memoryId)
            .performScrollTo().performClick()
        composeRule.onNodeWithTag("confirm_campaign_memory_unshare")
            .assertIsEnabled().performClick()
        composeRule.waitUntil(20_000) {
            runBlocking { database.campaignDao().getAllMemoryShares().isEmpty() }
        }
        assertEquals("The silver compass belongs to Mara.", runBlocking {
            database.storyMemoryDao().get(saved.memoryId)?.content
        })
        assertTrue(runBlocking { database.chatDao().getChatById("ui-story") != null })
    }

    @Test
    fun restoreAfterWackRequiresAnExplicitConfirmationAndRestoresOnlyOneMemory() {
        runBlocking {
            database.chatDao().insertChat(
                ChatEntity(chatId = "ui-story", displayName = "UI Story", chatType = ChatType.SOLO,
                    contextResetOrderIndex = 100L)
            )
            val old = MessageEntity(
                messageId = "old", chatId = "ui-story",
                speakerType = SpeakerType.CHARACTER, speakerId = "rowan",
                speakerDisplayNameSnapshot = "Rowan",
                content = "A hidden letter.", orderIndex = 17L
            )
            val other = old.copy(messageId = "other", orderIndex = 20L, content = "A lost key.",
                variantGroupId = "other")
            database.messageDao().insertMessage(old)
            database.messageDao().insertMessage(other)
            repository.saveFromMessage("ui-story", "old")
            repository.saveFromMessage("ui-story", "other")
        }
        composeRule.setContent {
            MaterialTheme {
                StoryMemoriesScreen("ui-story", repository, chats, onNavigateBack = {})
            }
        }
        val firstMemoryId = runBlocking {
            database.storyMemoryDao().forChat("ui-story").first().memoryId
        }
        // Robolectric's paused Compose test clock does not guarantee that a raw
        // waitUntil semantics poll advances pending LaunchedEffect / Room emissions.
        // First flush the real UI startup work; the following wait still fails if
        // the list is genuinely missing.
        composeRule.waitForIdle()
        // LazyColumn composes offscreen memory cards only when reached.
        // Room/Robolectric initialization can be delayed on parallel CI
        // runners. Wait for the actual list to appear, not a fixed sleep.
        // A missing or broken list still fails this assertion after 45 s.
        composeRule.waitUntil(45_000) {
            composeRule.onAllNodesWithTag("story_memories_list")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("story_memories_list").performScrollToIndex(1)
        composeRule.waitUntil(30_000) {
            composeRule.onAllNodesWithTag("restore_memory_$firstMemoryId")
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(runBlocking { database.storyMemoryDao().getAllReturns().isEmpty() })
        // The relationship controls make the top of this LazyColumn taller.
        // The restore action may be composed but off-screen; a touch click
        // must not be injected until it is actually visible to the player.
        composeRule.onNodeWithTag("restore_memory_$firstMemoryId", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("story_memory_restore_dialog", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Restore this one memory", useUnmergedTree = true).assertExists()
        assertTrue(runBlocking { database.storyMemoryDao().getAllReturns().isEmpty() })
        composeRule.onNodeWithText("Restore this one memory", useUnmergedTree = true).performClick()
        composeRule.waitUntil(10_000) {
            runBlocking { database.storyMemoryDao().getAllReturns().size == 1 }
        }
        assertEquals(1, runBlocking { database.storyMemoryDao().getAllReturns().size })
        assertEquals(2, runBlocking { database.storyMemoryDao().forChat("ui-story").size })
    }

    @Test
    fun recordRelationshipChangeShowsHistoryAndSupersedesOnlyByPlayerAction() {
        runBlocking {
            database.characterDao().insertCharacter(
                com.example.data.model.CharacterEntity(
                    characterId = "rowan", displayName = "Rowan", characterName = "Rowan",
                    aliases = emptyList(), importSchemaVersion = 1,
                    identityJson = null, appearanceJson = null, personalityJson = null,
                    voiceJson = null, behaviorJson = null, backstoryJson = null,
                    knowledgeJson = null, worldContextJson = null, writingRulesJson = null,
                    examplesJson = null, authorNotesJson = null, extensionFieldsJson = null
                )
            )
            database.personaDao().insertPersona(
                com.example.data.model.PersonaEntity(
                    personaId = "mara", displayName = "Mara", personaName = "Mara",
                    aliases = emptyList(), importSchemaVersion = 1,
                    identityJson = null, appearanceJson = null, personalityJson = null,
                    roleplayProfileJson = null, backgroundJson = null, worldContextJson = null,
                    privateNotesJson = null, extensionFieldsJson = null
                )
            )
            database.chatDao().insertChatParticipant(
                com.example.data.model.ChatParticipantEntity(chatId = "ui-story", characterId = "rowan")
            )
            database.chatDao().insertChatPersonaParticipant(
                com.example.data.model.ChatPersonaParticipantEntity(chatId = "ui-story", personaId = "mara")
            )
        }
        composeRule.setContent {
            MaterialTheme {
                StoryMemoriesScreen("ui-story", repository, chats, onNavigateBack = {})
            }
        }
        // The button exists before the participant lookup completes but is
        // disabled until both actors are loaded. Merely finding the node
        // allowed a silent click on the disabled control in CI.
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("story_memories_list")
            .performScrollToNode(hasTestTag("record_relationship_change"))
        composeRule.waitUntil(45_000) {
            runCatching {
                composeRule.onNodeWithTag("record_relationship_change")
                    .assertIsEnabled()
            }.isSuccess
        }
        composeRule.onNodeWithTag("record_relationship_change")
            .performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(15_000) {
            runCatching {
                composeRule.onNodeWithTag("relationship_state_dialog").assertExists()
                composeRule.onNodeWithTag("relationship_state_input").assertIsEnabled()
            }.isSuccess
        }
        composeRule.onNodeWithText("From: Mara (Persona)").assertExists()
        composeRule.onNodeWithText("To: Rowan (Character)").assertExists()
        composeRule.replaceResourceText("How has this relationship changed?", "Mara distrusts Rowan after the betrayal.",
            "relationship_state_input")
        composeRule.onNodeWithText("Save relationship state").performClick()
        composeRule.waitUntil(15_000) {
            runBlocking {
                repository.getRelationshipHistory("ui-story").size == 1
            }
        }
        val first = runBlocking { repository.getRelationshipHistory("ui-story").single() }
        assertEquals("ACTIVE", first.memory.lifecycle)
        assertEquals("STORYTELLER_ONLY", first.memory.visibility)
        composeRule.onNodeWithText("Relationship: Mara (Persona) → Rowan (Character)").assertExists()
        composeRule.waitUntil(15_000) {
            runCatching {
                composeRule.onNodeWithTag("relationship_change_${first.memory.memoryId}")
                    .assertIsEnabled()
            }.isSuccess
        }
        composeRule.onNodeWithTag("relationship_change_${first.memory.memoryId}")
            .performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(15_000) {
            runCatching {
                composeRule.onNodeWithTag("relationship_state_dialog").assertExists()
                composeRule.onNodeWithTag("relationship_state_input").assertIsEnabled()
            }.isSuccess
        }
        composeRule.replaceResourceText("How has this relationship changed?", "Rowan apologized, and Mara forgives him.",
            "relationship_state_input")
        composeRule.onNodeWithText("Save relationship state").performClick()
        composeRule.waitUntil(15_000) {
            runBlocking {
                repository.getRelationshipHistory("ui-story").let {
                    it.size == 2 && it.first().memory.lifecycle == "SUPERSEDED" &&
                        it.last().memory.lifecycle == "ACTIVE"
                }
            }
        }
        val history = runBlocking { repository.getRelationshipHistory("ui-story") }
        assertEquals("Mara distrusts Rowan after the betrayal.", history.first().memory.content)
        assertEquals("Rowan apologized, and Mara forgives him.", history.last().memory.content)
        assertTrue(runBlocking {
            repository.getCharacterKnowers("ui-story", history.last().memory.memoryId).isEmpty()
        })
    }

    @Test
    fun playerRecordsAndClosesSpecificPromiseFromStoryMemoriesScreen() {
        runBlocking {
            database.characterDao().insertCharacter(
                com.example.data.model.CharacterEntity(
                    characterId = "rowan", displayName = "Rowan", characterName = "Rowan",
                    aliases = emptyList(), importSchemaVersion = 1,
                    identityJson = null, appearanceJson = null, personalityJson = null,
                    voiceJson = null, behaviorJson = null, backstoryJson = null,
                    knowledgeJson = null, worldContextJson = null, writingRulesJson = null,
                    examplesJson = null, authorNotesJson = null, extensionFieldsJson = null
                )
            )
            database.personaDao().insertPersona(
                com.example.data.model.PersonaEntity(
                    personaId = "mara", displayName = "Mara", personaName = "Mara",
                    aliases = emptyList(), importSchemaVersion = 1,
                    identityJson = null, appearanceJson = null, personalityJson = null,
                    roleplayProfileJson = null, backgroundJson = null,
                    worldContextJson = null, privateNotesJson = null, extensionFieldsJson = null
                )
            )
            database.chatDao().insertChatParticipant(
                com.example.data.model.ChatParticipantEntity(
                    chatId = "ui-story", characterId = "rowan"
                )
            )
            database.chatDao().insertChatPersonaParticipant(
                com.example.data.model.ChatPersonaParticipantEntity(
                    chatId = "ui-story", personaId = "mara"
                )
            )
        }
        composeRule.setContent {
            MaterialTheme {
                StoryMemoriesScreen("ui-story", repository, chats, onNavigateBack = {})
            }
        }
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodes(hasTestTag("record_story_promise") and isEnabled())
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("record_story_promise").assertIsEnabled().performClick()
        composeRule.onNodeWithText("From: Mara (Persona)").assertExists()
        composeRule.onNodeWithText("To: Rowan (Character)").assertExists()
        composeRule.replaceResourceText("What was promised?", "Mara promises Rowan the silver key.")
        composeRule.onNodeWithText("Save promise").performClick()
        composeRule.waitUntil(15_000) {
            runBlocking { repository.getPromiseHistory("ui-story").size == 1 }
        }
        val first = runBlocking { repository.getPromiseHistory("ui-story").single() }
        assertEquals("ACTIVE", first.memory.lifecycle)
        composeRule.onNodeWithTag("close_promise_${first.memory.memoryId}", useUnmergedTree = true)
            .performScrollTo().performClick()
        composeRule.onNodeWithTag("record_promise_outcome_dialog", useUnmergedTree = true)
            .assertExists()
        composeRule.replaceResourceText("What happened?", "Mara gave Rowan the silver key.")
        composeRule.onNodeWithText("Save outcome").performClick()
        composeRule.waitUntil(15_000) {
            runBlocking { repository.getPromiseHistory("ui-story").size == 2 }
        }
        val history = runBlocking { repository.getPromiseHistory("ui-story") }
        assertEquals("SUPERSEDED", history.first().memory.lifecycle)
        assertEquals("RESOLVED", history.last().memory.lifecycle)
        assertEquals("KEPT", history.last().memory.promiseOutcome)
        assertEquals(first.memory.memoryId, history.last().memory.previousStateMemoryId)
        assertEquals("STORYTELLER_ONLY", history.last().memory.visibility)
    }

    @Test
    fun characterPerspectiveDialogRecordsPlayerOnlySubjectiveState() {
        runBlocking {
            database.characterDao().insertCharacter(
                com.example.data.model.CharacterEntity(
                    characterId = "rowan", displayName = "Rowan", characterName = "Rowan",
                    aliases = emptyList(), importSchemaVersion = 1,
                    identityJson = null, appearanceJson = null, personalityJson = null,
                    voiceJson = null, behaviorJson = null, backstoryJson = null,
                    knowledgeJson = null, worldContextJson = null, writingRulesJson = null,
                    examplesJson = null, authorNotesJson = null, extensionFieldsJson = null
                )
            )
            database.chatDao().insertChatParticipant(
                com.example.data.model.ChatParticipantEntity(
                    chatId = "ui-story", characterId = "rowan"
                )
            )
        }
        val memory = runBlocking {
            repository.saveManual("ui-story", "The silver key is in the old watch.")
        }
        composeRule.setContent {
            MaterialTheme {
                StoryMemoriesScreen("ui-story", repository, chats, onNavigateBack = {})
            }
        }
        // Flush initial Compose LaunchedEffect and Room emissions before the
        // timed semantics assertion. On paused Robolectric clocks, waitUntil()
        // can poll before the collecting coroutine gets an execution turn.
        // An unavailable list still fails: we do NOT skip its assertion.
        assertEquals(1, runBlocking {
            database.storyMemoryDao().forChat("ui-story").size
        })
        composeRule.waitForIdle()
        composeRule.waitUntil(45_000) {
            composeRule.onAllNodesWithTag("story_memories_list")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("story_memories_list").performScrollToIndex(1)
        composeRule.waitUntil(30_000) {
            composeRule.onAllNodesWithTag("story_memory_perspectives_${memory.memoryId}")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("story_memory_perspectives_${memory.memoryId}")
            .performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("story_memory_perspective_dialog").assertExists()
        composeRule.onNodeWithText("Character: Rowan").assertExists()
        composeRule.onNodeWithText("State: knows").performClick()
        composeRule.onNodeWithText("suspects").performClick()
        composeRule.onNodeWithText("Save perspective").performClick()
        composeRule.waitUntil(15_000) {
            runBlocking {
                repository.getCurrentCharacterPerspectives("ui-story", memory.memoryId)
                    .singleOrNull()?.stance == "SUSPECTS"
            }
        }
        // Recording a perspective must not grant character access by itself.
        assertTrue(runBlocking {
            repository.getCharacterKnowers("ui-story", memory.memoryId).isEmpty()
        })
    }

    @Test
    fun candidateScanShowsUnapprovedSourceAndRequiresApproveOrReject() {
        runBlocking {
            database.messageDao().insertMessage(MessageEntity(
                messageId = "review-message",
                chatId = "ui-story",
                speakerType = SpeakerType.CHARACTER,
                speakerId = "rowan",
                speakerDisplayNameSnapshot = "Rowan",
                content = "I promise to carry the lantern back to the tower.",
                orderIndex = 2L
            ))
        }
        composeRule.setContent {
            MaterialTheme {
                StoryMemoriesScreen("ui-story", repository, chats, onNavigateBack = {})
            }
        }
        // The scan control lives in the list header, which is composed only
        // after the initial Room Flow emission changes loading to false.
        // On Robolectric the first waitUntil poll may not advance a pending
        // LaunchedEffect; flush Compose startup before observing the real list.
        // Keep the full UI assertion: this must fail if loading never finishes.
        composeRule.waitForIdle()
        composeRule.waitUntil(45_000) {
            composeRule.onAllNodesWithTag("story_memories_list")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("scan_story_candidates")
            .performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitUntil(15_000) {
            runBlocking {
                database.storyMemoryDao().forChat("ui-story")
                    .singleOrNull()?.review == "PENDING_REVIEW"
            }
        }
        val proposal = runBlocking { database.storyMemoryDao().forChat("ui-story").single() }
        // Committing to Room does not mean the LazyColumn has collected or
        // composed its newly inserted child. Wait for UI observation, then
        // scroll to index 1 before requesting the child's semantics.
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodesWithText("1 proposed memories need your review.")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("story_memories_list").performScrollToIndex(1)
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodesWithTag("review_story_candidate_${proposal.memoryId}")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("review_story_candidate_${proposal.memoryId}")
            .performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("story_candidate_review_dialog").assertExists()
        composeRule.waitUntil(15_000) {
            runCatching {
                composeRule.onNodeWithTag("approve_story_candidate").assertIsEnabled()
            }.isSuccess
        }
        composeRule.onNodeWithText("Source: Rowan", substring = true).assertExists()
        composeRule.onNodeWithTag("approve_story_candidate").performClick()
        composeRule.waitUntil(15_000) {
            runBlocking {
                database.storyMemoryDao().forChat("ui-story")
                    .singleOrNull()?.review == "APPROVED"
            }
        }
        assertEquals("MESSAGE", runBlocking {
            database.storyMemoryDao().forChat("ui-story").single().originKind
        })
    }

    @Test
    fun knowledgeGrantRequiresExplicitCheckboxAndPersistsToSelectedCharacter() {
        runBlocking {
            database.characterDao().insertCharacter(
                com.example.data.model.CharacterEntity(
                    characterId = "rowan", displayName = "Rowan", characterName = "Rowan",
                    aliases = emptyList(), importSchemaVersion = 1,
                    identityJson = null, appearanceJson = null, personalityJson = null,
                    voiceJson = null, behaviorJson = null, backstoryJson = null,
                    knowledgeJson = null, worldContextJson = null, writingRulesJson = null,
                    examplesJson = null, authorNotesJson = null, extensionFieldsJson = null
                )
            )
            database.chatDao().insertChatParticipant(
                com.example.data.model.ChatParticipantEntity(chatId = "ui-story", characterId = "rowan")
            )
            repository.saveManual("ui-story", "Rowan must remember the silver compass.")
        }
        composeRule.setContent {
            MaterialTheme {
                StoryMemoriesScreen("ui-story", repository, chats, onNavigateBack = {})
            }
        }
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodesWithText("Who knows this?").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(runBlocking {
            database.storyMemoryDao().forChat("ui-story").single().visibility == "STORYTELLER_ONLY"
        })
        composeRule.onNodeWithText("Who knows this?").performScrollTo()
            .assertIsDisplayed().performClick()
        // The Character list is loaded in a separate LaunchedEffect. Wait
        // for the dialog's actual checkbox instead of racing its UI state.
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodesWithTag("memory_knowledge_rowan")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("memory_knowledge_rowan")
            .assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Save knowledge").performClick()
        composeRule.waitUntil(10_000) {
            runBlocking { database.storyMemoryDao().forChat("ui-story").single().visibility == "CHARACTER_ONLY" }
        }
        assertEquals(
            setOf("rowan"),
            runBlocking {
                val memory = database.storyMemoryDao().forChat("ui-story").single()
                repository.getCharacterKnowers("ui-story", memory.memoryId)
            }
        )
    }
}
