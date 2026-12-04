package com.example.phone

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.EngineDefaultsEntity
import com.example.data.model.ManualCharacterFields
import com.example.data.model.ManualPersonaFields
import com.example.di.DefaultAppContainer
import com.example.domain.provider.*
import com.example.phonelab.systems.Speaker
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [34])
class ProactivePhoneTest {
    @Test fun dueRequiresIdleTimeDailyCapAndNoUnansweredCheckIn() {
        val start = 40 * ProactivePhoneSettings.DAY_MS
        val idle = ProactivePhoneSettings.IDLE_MS
        val day = ProactivePhoneSettings.DAY_MS
        val rule = ProactivePhoneSettings.Rule(StoryPhoneActions.Target("one", "persona"), "character:lead", start)
        assertFalse(rule.due(start + idle - 1, null, null))
        assertTrue(rule.due(start + idle, null, null))
        assertFalse(rule.due(start + idle, start + 10, "newer"))
        val sent = rule.copy(lastAttempt = start + idle, lastInitiated = "opener")
        assertFalse(sent.due(start + idle + day - 1, start + idle, "a-new-reply"))
        assertFalse(sent.due(start + idle + day, start + idle, "opener"))
        assertTrue(sent.due(start + idle + day, start + idle, "a-new-reply"))
    }

    @Test fun automaticOptInAndManualNudgeUseExactThreadAndPersistNoSyntheticPersonaMessage() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = DefaultAppContainer(context)
        val character = app.characterRepository.createManualCharacter(ManualCharacterFields(
            name = "Ari", howToText = "Often splits an afterthought into a second text. ARI_VOICE_CANARY"))
        val persona = app.personaRepository.createManualPersona(ManualPersonaFields(name = "Morgan"))
        val chat = app.chatRepository.createSoloChat("Check-ins", persona, character, "Ari", "")
        val another = app.chatRepository.createSoloChat("No check-ins", persona, character, "Ari", "")
        app.chatRepository.saveEngineDefaults(EngineDefaultsEntity(selectedModelId = "mock/text"))
        val target = StoryPhoneActions.Target(chat, persona)
        val other = StoryPhoneActions.Target(another, persona)
        val contact = "character:$character"
        val phone = requireNotNull(app.storyPhone)
        val requests = mutableListOf<List<RoleplayMessage>>()
        val provider = object : ModelProvider {
            override suspend fun getModels() = emptyList<OpenRouterModel>()
            override suspend fun getEndpoints(modelId: String) = emptyList<ProviderEndpoint>()
            override fun cachedContextLength(modelId: String) = 16_000
            override fun streamResponse(messages: List<RoleplayMessage>, options: GenerationOptions) =
                flowOf(StreamEvent.Content(
                    if (messages.last().content.startsWith("[APP DIRECTION]")) "Let me know when you're free."
                    else "You home?\n[[NEXT_TEXT]]\nI'll put the kettle on."
                ), StreamEvent.Done(null)).also { requests += messages }
        }
        val engine = PhoneReplyEngine(app.chatRepository, provider, phone)
        assertNull(phone.prepareInitiatedText(target, contact, automatic = false))
        assertTrue(requests.isEmpty())
        phone.configureProactive(target, contact, true)
        try {
            assertNull(phone.prepareInitiatedText(other, contact, automatic = false))
            assertNull(phone.prepareInitiatedText(target, contact, automatic = true))
            val nudge = requireNotNull(phone.prepareInitiatedText(target, contact, automatic = false))
            val id = engine.reply(nudge)
            assertEquals(1, requests.size)
            assertTrue(requests.single().first().content.contains("ARI_VOICE_CANARY"))
            assertTrue(requests.single().last().content.contains("not a Persona message"))
            assertEquals(listOf("You home?", "I'll put the kettle on."), phone.messages(target, contact).map { it.text })
            assertTrue(phone.messages(target, contact).all { it.speaker == Speaker.CONTACT })
            assertTrue(phone.canRegenerateText(target, contact, id))
            assertTrue(phone.canRegenerateText(target, contact, "$id-2"))
            val replay = engine.inspectHistorical(target, contact, "$id-2", continuation = true)
            assertTrue(replay.messages.first().content.contains("You home?"))
            assertTrue(replay.messages.first().content.contains("I'll put the kettle on."))
            assertTrue(replay.messages.last().content.contains("not a Persona message"))
            assertEquals(1, requests.size) // Inspection alone never generates.
            val now = System.currentTimeMillis() + 2 * ProactivePhoneSettings.DAY_MS
            assertNull(phone.prepareInitiatedText(target, contact, automatic = true, now = now))
            val fresh = engine.inspectDraft(target, contact, "I’m here")
            assertTrue(fresh.messages.first().content.contains("You home?"))
            assertFalse(fresh.messages.any { it.content.contains("[APP EVENT") })
            val outgoing = phone.prepareText(target, contact, "checkin-reply-user", "I’m here", System.currentTimeMillis())
            assertNull(phone.prepareInitiatedText(target, contact, automatic = true, now = now))
            engine.reply(outgoing)
            assertEquals(2, requests.size)
            val future = requireNotNull(phone.prepareInitiatedText(target, contact, automatic = true, now = now))
            phone.configureProactive(target, contact, false)
            assertThrows(IllegalStateException::class.java) { runBlocking { engine.reply(future) } }
            assertEquals(2, requests.size)

            // Explicit historical replay is independent of automatic check-in consent.
            val beforeReplay = phone.messages(target, contact)
            val inspected = engine.inspectHistorical(target, contact, "$id-2", continuation = true)
            assertEquals("$id-2", engine.reply(phone.prepareRegeneration(target, contact, "$id-2", continuation = true)))
            assertEquals(3, requests.size)
            assertEquals(inspected.messages, requests.last())
            assertTrue(requests.last().none { it.content.contains("I’m here") })
            val afterReplay = phone.messages(target, contact)
            assertEquals(beforeReplay.map { it.id }, afterReplay.map { it.id })
            assertEquals(beforeReplay.filterNot { it.id == "$id-2" }, afterReplay.filterNot { it.id == "$id-2" })
            assertEquals("I'll put the kettle on.\nLet me know when you're free.",
                afterReplay.single { it.id == "$id-2" }.text)
        } finally { phone.configureProactive(target, contact, false) }
    }
}
