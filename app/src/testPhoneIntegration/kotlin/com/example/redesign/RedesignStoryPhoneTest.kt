package com.example.redesign

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import com.example.ui.screens.ChatDetailScreen
import androidx.compose.ui.test.junit4.createComposeRule
import com.github.takahirom.roborazzi.captureRoboImage
import com.example.data.model.EngineDefaultsEntity
import com.example.data.model.ManualCharacterFields
import com.example.data.model.ManualPersonaFields
import com.example.di.AppContainer
import com.example.di.DefaultAppContainer
import com.example.domain.provider.*
import com.example.phone.StoryPhoneActions
import com.example.ui.navigation.ElsewhereApp
import com.example.ui.theme.AppTheme
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w393dp-h851dp", manifest = Config.NONE)
class RedesignStoryPhoneTest {
    @get:Rule val compose = createComposeRule()

    @Test fun storyMenuOpensRealPhoneAndTextingUsesChatOverrideWithoutPouringInTheScene() {
        val app = DefaultAppContainer(RuntimeEnvironment.getApplication())
        val sent = java.util.concurrent.CopyOnWriteArrayList<Pair<List<RoleplayMessage>, GenerationOptions>>()
        val finishText = kotlinx.coroutines.CompletableDeferred<Unit>()
        val container = object : AppContainer by app {
            override val modelProvider: ModelProvider = object : ModelProvider {
                override suspend fun getModels() = emptyList<OpenRouterModel>()
                override suspend fun getEndpoints(modelId: String) = emptyList<ProviderEndpoint>()
                override fun streamResponse(messages: List<RoleplayMessage>, options: GenerationOptions): kotlinx.coroutines.flow.Flow<StreamEvent> {
                    sent.add(messages to options)
                    val response = if (options.modelId == "fake/pulse")
                        "```json\n" + """{"posts":[{"accountId":"board","eventId":"workshop","kind":"reaction","text":"I’ll come to the workshop."}]}""" + "\n```"
                    else "*A moment passes before the reply arrives*\n\nMeet me in the garage."
                    return kotlinx.coroutines.flow.flow {
                        if (options.modelId != "fake/pulse") finishText.await()
                        emit(StreamEvent.Content(response))
                        emit(StreamEvent.Done(null))
                    }
                }
            }
        }
        val lead = runBlocking {
            val world = app.worldRepository.createWorld("Two timelines")
            val campaign = app.campaignRepository.createCampaign(world.worldId, "Night shifts")
            val character = app.characterRepository.createManualCharacter(ManualCharacterFields(
                name = "Alex", howToText = "Only short messages. Use garage-slang-canary.",
            ))
            val picture = java.io.File.createTempFile("phone-profile-", ".png", RuntimeEnvironment.getApplication().cacheDir)
            val pixels = android.graphics.Bitmap.createBitmap(12, 12, android.graphics.Bitmap.Config.ARGB_8888)
            pixels.eraseColor(android.graphics.Color.MAGENTA)
            try {
                picture.outputStream().use { pixels.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                checkNotNull(app.profileImageRepository).replaceImage(
                    com.example.domain.repository.ProfileImageKind.CHARACTER, character, android.net.Uri.fromFile(picture))
            } finally { pixels.recycle(); picture.delete() }
            val persona = app.personaRepository.createManualPersona(ManualPersonaFields(name = "Rin"))
            val chat = app.chatRepository.createSoloChat("Workshop story", persona, character, "Alex", "Secret opening scene.")
            app.campaignRepository.addChapter(campaign.campaignId, chat, "Test episode")
            app.chatRepository.saveEngineDefaults(EngineDefaultsEntity(selectedModelId = "fake/global"))
            val settings = checkNotNull(app.chatRepository.getChatSettings(chat))
            app.chatRepository.insertChatSettings(settings.copy(useGlobalEngineDefaults = false, selectedModelId = "fake/override"))
            checkNotNull(app.pulseModelSettings).saveModel("fake/pulse")
            val phone = checkNotNull(app.storyPhone)
            val finalPost = "Last bulletin: the full final sentence must be visible above the bottom edge."
            val filler = (1..9).joinToString(",") { index ->
                val body = if (index == 9) finalPost else "Garage bulletin $index. " + "Workshop details are still being posted. ".repeat(6)
                """{"id":"post-$index","accountId":"board","kind":"ambient","text":"$body"}"""
            }
            val pack = """{"format":"elsewhere.world-pulse.feed-pack","version":1,"name":"Workshop Demo","platforms":[{"id":"board","name":"Community Board","style":"forum"}],"accounts":[{"id":"board","platformId":"board","handle":"board","displayName":"Board Regular","role":"Mechanic"}],"starterState":{"publicEvents":[{"id":"workshop","visibility":"public","summary":"A workshop was announced."}],"posts":[$filler]}}"""
            phone.importReviewedPack(phone.previewFeedPack(StoryPhoneActions.Target(chat, persona), pack.toByteArray()), true)
            character
        }
        compose.setContent { AppTheme { ElsewhereApp(container = container) } }
        awaitTag("home_continue_story")
        compose.onNodeWithTag("home_continue_story").performClick()
        compose.waitUntil(10000) {
            compose.onAllNodesWithContentDescription("Chat navigation and actions").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Chat navigation and actions").performClick()
        compose.onNodeWithTag("open_persona_phone").performClick()
        awaitTag("phone_texting")
        compose.onNodeWithTag("phone_launcher_dock").assertIsDisplayed()
        compose.onNodeWithTag("phone_launcher_clock").assertIsDisplayed()
        compose.onNodeWithTag("phone_recent_widget").assertDoesNotExist()
        compose.onNodeWithText("Inside this playthrough").assertDoesNotExist()
        compose.onNodeWithTag("phone_gallery").assertIsDisplayed().performClick()
        awaitTag("phone_gallery_page")
        compose.onNodeWithText("Gallery").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back on the phone").performClick()
        compose.onNodeWithTag("phone_directory").assertIsDisplayed().performClick()
        compose.onNodeWithText("Contacts").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back on the phone").performClick()
        compose.onNodeWithTag("phone_music").assertIsDisplayed().performClick()
        awaitTag("phone_music_page")
        compose.onNodeWithContentDescription("Back on the phone").performClick()
        compose.onNodeWithTag("phone_music").assertIsDisplayed()
        assertEquals("Opening Music must not invoke a story model", 0, sent.size)
        compose.onNodeWithTag("phone_world_pulse").performClick()
        awaitTag("phone_pulse_feeds")
        assertEquals(0, sent.size)
        awaitTag("pulse_refresh")
        compose.onNodeWithTag("pulse_refresh").performClick()
        awaitTag("pulse_refresh_editor")
        compose.waitUntil(10000) {
            compose.onAllNodesWithText("One request to fake/pulse.", substring = true).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodes(hasTestTag("pulse_event_workshop") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        val workshop = compose.onNodeWithTag("pulse_event_workshop")
        workshop.performScrollTo().assertIsDisplayed().assertIsOff().performClick().assertIsOn()
        compose.waitUntil(10000) {
            compose.onAllNodes(hasTestTag("pulse_generate") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("pulse_generate").performClick()
        awaitTag("pulse_publish")
        compose.onNodeWithTag("pulse_publish").performClick()
        compose.waitUntil(10000) {
            compose.onAllNodesWithText("I’ll come to the workshop.").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals("fake/pulse", sent.single().second.modelId)
        assertFalse(sent.single().first.any { "Secret opening scene." in it.content })
        val feed = compose.onNodeWithTag("phone_pulse_feeds")
        val last = "Last bulletin: the full final sentence must be visible above the bottom edge."
        compose.onNodeWithTag("bottom_nav_library").assertDoesNotExist()
        feed.performTouchInput { swipeUp() }
        feed.performScrollToNode(hasText(last))
        val lastBounds = compose.onNodeWithText(last, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val feedBounds = feed.getUnclippedBoundsInRoot()
        assertTrue("The entire last post body must fit in the feed viewport", lastBounds.bottom <= feedBounds.bottom)
        assertTrue(lastBounds.top >= feedBounds.top)

        compose.onNodeWithContentDescription("Back on the phone").performClick()
        compose.onNodeWithTag("phone_texting").performClick()
        compose.onNodeWithText("Messages").assertIsDisplayed()
        compose.onNodeWithTag("phone_contact_details_character:$lead").performClick()
        awaitTag("phone_contact_editor")
        compose.onNodeWithTag("phone_contact_alias").performTextInput("Garage Buddy")
        compose.onNodeWithTag("phone_contact_pin").performClick()
        compose.onNodeWithTag("phone_contact_save").performClick()
        compose.waitUntil(10000) {
            compose.onAllNodesWithText("Pinned").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText("Garage Buddy").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Pinned").assertIsDisplayed()
        compose.onNodeWithText("Garage Buddy").assertIsDisplayed()
        compose.onNodeWithTag("phone_contact_character:$lead").performClick()
        compose.onNodeWithTag("phone_header_portrait").assertIsDisplayed()
        compose.waitUntil(10000) {
            compose.onAllNodes(hasTestTag("phone_text_composer") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("phone_text_composer").performTextInput("Where are you?")
        compose.onNodeWithText("Send").performClick()
        awaitTag("phone_typing_bubble")
        compose.onNodeWithContentDescription("Garage Buddy is replying").assertIsDisplayed()
        compose.onNodeWithText("Meet me in the garage.").assertDoesNotExist()
        finishText.complete(Unit)
        compose.waitUntil(10000) { compose.onAllNodesWithText("Meet me in the garage.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("phone_typing_bubble").assertDoesNotExist()
        assertEquals(listOf("fake/pulse", "fake/override"), sent.map { it.second.modelId })
        val (messages, options) = sent.last()
        assertEquals("fake/override", options.modelId)
        assertEquals("Where are you?", messages.last().content)
        val instructions = messages.first().content
        assertTrue(instructions.contains("How to text (this contact only)"))
        assertTrue(instructions.contains("garage-slang-canary"))
        assertFalse("Contact nickname must not change the model context", messages.any { "Garage Buddy" in it.content })
        assertTrue(instructions.indexOf("garage-slang-canary") < instructions.indexOf("Contact, Persona and authored relationship"))
        assertFalse(messages.any { "Secret opening scene." in it.content })
        compose.onNodeWithText("A moment passes before", substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Phone home").performClick()
        awaitTag("phone_recent_widget")
        compose.onNodeWithTag("phone_recent_widget").assertIsDisplayed()
        compose.onRoot().captureRoboImage(filePath = "build/outputs/roborazzi/ui-review/redesign_phone_launcher_immersion.png")
        compose.onNodeWithTag("phone_recent_widget").performClick()
        awaitTag("phone_text_composer")
        compose.waitUntil(10000) {
            compose.onAllNodesWithText("Meet me in the garage.").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals("Opening the widget must not make any model request", 2, sent.size)
        compose.onNodeWithTag("phone_return_story").performClick()
        compose.onNodeWithTag("persona_phone").assertDoesNotExist()
        compose.onNodeWithText("Meet me in the garage.").assertDoesNotExist()
    }

    @Test fun growingStoryDraftStaysBelowHeaderAndMovesAboveKeyboard() {
        val app = DefaultAppContainer(RuntimeEnvironment.getApplication())
        val chat = runBlocking {
            val character = app.characterRepository.createManualCharacter(ManualCharacterFields(name = "Alex"))
            val persona = app.personaRepository.createManualPersona(ManualPersonaFields(name = "Rin"))
            app.chatRepository.createSoloChat("Keyboard test", persona, character, "Alex", "All safe.")
        }
        val simulatedKeyboard = mutableStateOf(0.dp)
        compose.setContent {
            AppTheme {
                ChatDetailScreen(chat, app, {}, {}, onNavigateToPhone = {},
                    keyboardInsets = WindowInsets(bottom = simulatedKeyboard.value))
            }
        }
        awaitTag("story_text_composer")
        val field = compose.onNodeWithTag("story_text_composer")
        val back = compose.onNodeWithContentDescription("Back")
        val header = back.getUnclippedBoundsInRoot()
        val withoutIme = field.getUnclippedBoundsInRoot()
        compose.runOnIdle { simulatedKeyboard.value = 315.dp }
        field.performTextInput((1..12).joinToString("\n") { "Draft line $it." })
        val withIme = field.getUnclippedBoundsInRoot()
        assertEquals("The header must not pan off screen", header, back.getUnclippedBoundsInRoot())
        assertTrue("The growing composer fits below the header", withIme.top >= header.bottom)
        assertTrue("The composer is above the keyboard clearance", withIme.bottom <= withoutIme.bottom - 310.dp)
        field.assertIsDisplayed()
        compose.onNodeWithContentDescription("Send").assertIsDisplayed()
        compose.runOnIdle { simulatedKeyboard.value = 0.dp }
        assertEquals(withoutIme.bottom, field.getUnclippedBoundsInRoot().bottom)
    }

    @Test fun standaloneStoryCanSendRetryAndKeepATextWithoutAWorldOrCampaign() {
        val environment = RuntimeEnvironment.getApplication()
        environment.getSharedPreferences("elsewhere_reply_notifications", android.content.Context.MODE_PRIVATE)
            .edit().putBoolean("permission_asked", true).commit()
        val app = DefaultAppContainer(environment)
        val sent = java.util.concurrent.CopyOnWriteArrayList<List<RoleplayMessage>>()
        val container = object : AppContainer by app {
            override val modelProvider: ModelProvider = object : ModelProvider {
                override suspend fun getModels() = emptyList<OpenRouterModel>()
                override fun cachedContextLength(modelId: String): Int = 100_000
                override suspend fun getEndpoints(modelId: String) = emptyList<ProviderEndpoint>()
                override fun streamResponse(messages: List<RoleplayMessage>, options: GenerationOptions): kotlinx.coroutines.flow.Flow<StreamEvent> {
                    sent.add(messages)
                    assertEquals("fake/story", options.modelId)
                    if (sent.size <= 2) assertTrue(options.maxTokens!! > 450)
                    return if (sent.size == 1) flowOf(StreamEvent.Error(IllegalStateException("API key not configured")))
                    else flowOf(StreamEvent.Content("At the station."), StreamEvent.Done(
                        com.example.data.model.GenerationMetadataEntity(
                            messageId = "fixture", resolvedModelId = "fake/resolved", provider = "Fake Host", totalTokens = 24
                        )
                    ))
                }
            }
        }
        val (lead, target) = runBlocking {
            val character = app.characterRepository.createManualCharacter(
                ManualCharacterFields(name = "Casey", personality = "Curious and always brief.")
            )
            val persona = app.personaRepository.createManualPersona(ManualPersonaFields(name = "Val"))
            val chat = app.chatRepository.createSoloChat("No World here", persona, character, "Casey", "Private Story opening")
            app.chatRepository.saveEngineDefaults(EngineDefaultsEntity(selectedModelId = "fake/story"))
            val target = StoryPhoneActions.Target(chat, persona)
            val phone = checkNotNull(app.storyPhone)
            val pack = """{"format":"elsewhere.world-pulse.feed-pack","version":1,"name":"Station Board","platforms":[{"id":"board","name":"Station Posts","style":"forum"}],"accounts":[{"id":"station","platformId":"board","handle":"station","displayName":"Station Crew","role":"Reporter"}],"starterState":{"publicEvents":[],"posts":[{"id":"bulletin","accountId":"station","kind":"ambient","text":"The station is open tonight."}]}}"""
            phone.importReviewedPack(phone.previewFeedPack(target, pack.toByteArray()), true)
            character to target
        }
        compose.setContent { AppTheme { ElsewhereApp(container = container) } }
        awaitTag("home_continue_story")
        compose.onNodeWithTag("home_continue_story").performClick()
        compose.waitUntil(10000) {
            compose.onAllNodesWithContentDescription("Chat navigation and actions").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Chat navigation and actions").performClick()
        compose.onNodeWithTag("open_persona_phone").performClick()
        awaitTag("phone_texting")
        compose.onNodeWithTag("phone_launcher").assertExists()
        compose.onNodeWithTag("phone_settings").performClick()
        compose.onNodeWithText("Wallpaper").assertExists()
        compose.onNodeWithText("Night garden").performClick()
        compose.onNodeWithContentDescription("Phone home").performClick()
        compose.onNodeWithTag("phone_world_pulse").assertExists()
        compose.onNodeWithTag("phone_world_pulse").performClick()
        awaitTag("phone_pulse_feeds")
        compose.waitUntil(10000) {
            compose.onAllNodesWithText("The station is open tonight.").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("pulse_new_post").performClick()
        compose.onNodeWithTag("open_long_text_Public text").performClick()
        awaitTag("long_text_body")
        compose.onNodeWithTag("long_text_body").performTextInput("Anyone near the station?")
        compose.onNodeWithTag("long_text_done").performClick()
        compose.onNodeWithText("Publish post").performClick()
        compose.waitUntil(10000) {
            compose.onAllNodesWithText("Anyone near the station?").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(sent.isEmpty())
        val personaPost = runBlocking { checkNotNull(app.storyPhone).feed(target).single()
            .channels.single().posts.first { it.text == "Anyone near the station?" } }
        val addToStory = "pulse_add_to_story_${personaPost.id}"
        compose.waitUntil(15_000) {
            runCatching {
                compose.onNodeWithTag("phone_pulse_feeds").performScrollToNode(hasTestTag(addToStory))
                compose.onNodeWithTag(addToStory).assertIsDisplayed().assertIsEnabled()
            }.isSuccess
        }
        compose.onNodeWithTag(addToStory).performClick()
        compose.onNodeWithText("Save to Story").performClick()
        compose.waitUntil(10000) {
            compose.onAllNodesWithText("Saved to this Story's memory.").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(sent.isEmpty())
        compose.onNodeWithContentDescription("Back on the phone").performClick()
        compose.onNodeWithTag("phone_texting").performClick()
        compose.onNodeWithTag("phone_contact_character:$lead").performClick()
        compose.waitUntil(10000) {
            compose.onAllNodes(hasTestTag("phone_text_composer") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("phone_text_composer").performTextInput("Where are you now?")
        compose.onNodeWithText("Send").performClick()
        compose.waitUntil(10000) { compose.onAllNodesWithText("Retry reply", substring = true).fetchSemanticsNodes().size >= 2 }
        compose.onNodeWithText("Check your OpenRouter API key", substring = true).assertExists()
        compose.onNodeWithText("Retry reply").performClick()
        compose.waitUntil(10000) { compose.onAllNodesWithText("At the station.").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(2, sent.size)
        assertTrue(sent.all { request -> request.last().content == "Where are you now?" &&
            request.none { message -> "Private Story opening" in message.content }
        })
        assertTrue(sent.first().first().content.contains("Curious and always brief."))
        // This recorded retry has no historical profile snapshot. Never import today's
        // profile or Story evidence into an older pending exchange by assumption.
        assertFalse(sent.last().first().content.contains("Curious and always brief."))
        val saved = runBlocking { checkNotNull(app.storyPhone).messages(target, "character:$lead") }
        assertEquals(listOf("Where are you now?", "At the station."), saved.map { it.text })
        compose.onNodeWithText("At the station.").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Generation Details").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Generation Details").performClick()
        compose.waitUntil(10000) {
            compose.onAllNodesWithText("Resolved model: fake/resolved").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Provider: Fake Host").assertExists()
        compose.onNodeWithText("Total tokens: 24").assertExists()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("At the station.").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Add to Story").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Add to Story").performClick()
        compose.onNodeWithText("Only Val and Casey are included.", substring = true).assertExists()
        compose.onNodeWithTag("phone_save_reviewed_text").performClick()
        compose.waitUntil(10000) {
            compose.onAllNodesWithText("Added to Story for Val and Casey.").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals("Saving is local and costs no model request", 2, sent.size)

        compose.onNodeWithTag("phone_return_story").performClick()
        compose.waitUntil(10000) {
            compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText("Private Story opening").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("At the station.").assertDoesNotExist()
        assertEquals("Returning from the Phone never sends a request", 2, sent.size)
        compose.onNodeWithTag("story_phone_shortcut").assertExists()
        compose.onNodeWithTag("bottom_nav_library").assertDoesNotExist()
    }

    @Test fun textsBeyondTheOldHistoryLimitKeepWorkingMenusAndGenerationDetails() {
        val context = RuntimeEnvironment.getApplication()
        val app = DefaultAppContainer(context)
        val sent = java.util.concurrent.CopyOnWriteArrayList<List<RoleplayMessage>>()
        val container = object : AppContainer by app {
            override val modelProvider = object : ModelProvider {
                override suspend fun getModels() = emptyList<OpenRouterModel>()
                override suspend fun getEndpoints(modelId: String) = emptyList<ProviderEndpoint>()
                override fun streamResponse(messages: List<RoleplayMessage>, options: GenerationOptions): kotlinx.coroutines.flow.Flow<StreamEvent> {
                    sent.add(messages)
                    return flowOf(StreamEvent.Content("Archive reply regenerated."), StreamEvent.Done(
                        com.example.data.model.GenerationMetadataEntity(messageId = "fixture", resolvedModelId = "fake/new", totalTokens = 7)
                    ))
                }
            }
        }
        val (lead, target) = runBlocking {
            val character = app.characterRepository.createManualCharacter(ManualCharacterFields(name = "Lee"))
            val persona = app.personaRepository.createManualPersona(ManualPersonaFields(name = "Max"))
            val chat = app.chatRepository.createSoloChat("History test", persona, character, "Lee", "Private scene.")
            val target = StoryPhoneActions.Target(chat, persona)
            val phone = checkNotNull(app.storyPhone)
            val pending = phone.prepareText(target, "character:$character", "old-out", "Original archived question", 1)
            phone.storeContactReply(pending, "old-in", "Original archived reply", 2,
                com.example.phonelab.systems.PhoneGenerationDetails(resolvedModel = "fake/archived", totalTokens = 33))
            com.example.phonelab.systems.PhoneStore(context).use { store ->
                (1..121).forEach {
                    store.saveContactReply(pending.thread, "recent-$it", 1, "More recent message $it", it + 2L)
                }
            }
            character to target
        }
        compose.setContent { AppTheme { ElsewhereApp(container) } }
        awaitTag("home_continue_story")
        compose.onNodeWithTag("home_continue_story").performClick()
        awaitTag("story_phone_shortcut")
        compose.onNodeWithTag("story_phone_shortcut").performClick()
        awaitTag("phone_texting")
        compose.onNodeWithTag("phone_texting").performClick()
        awaitTag("phone_contact_character:$lead")
        compose.onNodeWithTag("phone_contact_character:$lead").performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasTestTag("phone_text_composer") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        val list = compose.onNodeWithTag("phone_messages")
        val older = "phone_load_older_texts"
        val historic = "phone_text_message_old-in"
        repeat(3) {
            list.performScrollToNode(hasTestTag(older))
            compose.onNodeWithTag(older).assertIsEnabled().performClick()
            compose.waitUntil(15_000) {
                runCatching {
                    list.performScrollToNode(hasTestTag(if (it == 2) historic else older))
                    if (it < 2) compose.onNodeWithTag(older).assertIsEnabled()
                }.isSuccess
            }
        }
        fun menu() {
            list.performScrollToNode(hasTestTag(historic))
            compose.onNodeWithTag(historic).performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Copy").fetchSemanticsNodes().isNotEmpty() }
        }
        menu()
        listOf("Copy", "Edit", "Regenerate", "Continue", "Generation Details", "Add to Story", "Delete").forEach {
            compose.onNodeWithText(it).assertExists()
        }
        compose.onNodeWithText("Generation Details").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Resolved model: fake/archived").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Total tokens: 33").assertExists()
        compose.onNodeWithText("Done").performClick()
        menu()
        compose.onNodeWithText("Copy").performClick()
        compose.onNodeWithText("Text copied.").assertExists()
        menu()
        compose.onNodeWithText("Regenerate").performClick()
        compose.waitUntil(15_000) { runBlocking {
            checkNotNull(app.storyPhone).message(target, "character:$lead", "old-in")?.text == "Archive reply regenerated."
        } }
        assertEquals("Original archived question", sent.single().last().content)
        assertTrue(sent.single().none { it.content.contains("More recent message") || it.content.contains("Private scene.") })
        menu()
        compose.onNodeWithText("Continue").performClick()
        compose.waitUntil(15_000) { runBlocking {
            checkNotNull(app.storyPhone).message(target, "character:$lead", "old-in")?.text ==
                "Archive reply regenerated.\nArchive reply regenerated."
        } }
        assertTrue(sent.last().last().content.startsWith("[APP DIRECTION]"))
        assertTrue(sent.last().none { it.content.contains("More recent message") })
        menu()
        compose.onNodeWithText("Edit").performClick()
        compose.onNodeWithTag("open_long_text_Text").performClick()
        compose.onNodeWithTag("long_text_body").performTextReplacement("Edited old reply.")
        compose.onNodeWithTag("long_text_done").performClick()
        compose.onNodeWithTag("phone_text_confirm_edit").performClick()
        compose.waitUntil(15_000) { runBlocking {
            checkNotNull(app.storyPhone).message(target, "character:$lead", "old-in")?.text == "Edited old reply."
        } }
        menu()
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithTag("phone_text_confirm_delete").performClick()
        compose.waitUntil(15_000) { runBlocking {
            checkNotNull(app.storyPhone).message(target, "character:$lead", "old-in") == null
        } }
        list.performScrollToNode(hasTestTag("phone_text_message_old-out"))
        compose.onNodeWithTag("phone_text_message_old-out").assertExists()
        assertEquals(2, sent.size)
    }

    private fun awaitTag(tag: String) {
        compose.waitUntil(10000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }
}
