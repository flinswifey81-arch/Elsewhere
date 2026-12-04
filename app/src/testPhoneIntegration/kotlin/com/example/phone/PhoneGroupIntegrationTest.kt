package com.example.phone

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.EngineDefaultsEntity
import com.example.data.model.ManualCharacterFields
import com.example.data.model.ManualPersonaFields
import com.example.di.DefaultAppContainer
import com.example.domain.provider.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [34])
class PhoneGroupIntegrationTest {
    @Test fun oneSelectedSpeakerGetsGroupOnlyContextAndHistoricalReplayCannotSeeTheFuture() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = DefaultAppContainer(context)
        val persona = app.personaRepository.createManualPersona(ManualPersonaFields(name = "Ray"))
        val other = app.personaRepository.createManualPersona(ManualPersonaFields(name = "Ray"))
        val characters = listOf("Sky", "Ash", "Fern").map {
            app.characterRepository.createManualCharacter(ManualCharacterFields(name = it))
        }
        val chat = app.chatRepository.createGroupChat("Radio check", listOf(persona, other), characters)
        val otherChat = app.chatRepository.createGroupChat("Another story", listOf(persona), characters)
        app.chatRepository.saveEngineDefaults(EngineDefaultsEntity(selectedModelId = "mock/text"))
        val phone = requireNotNull(app.storyPhone)
        val owner = StoryPhoneActions.Target(chat, persona)
        val (sky, ash, fern) = characters.map { "character:$it" }
        phone.prepareText(owner, sky, "private", "ONE_TO_ONE_ONLY", 1L)
        val group = phone.saveGroup(owner, null, "The Crew", setOf(sky, fern))
        val first = phone.saveGroupText(owner, group, "OLD_GROUP_LINE", emptyList())
        phone.saveGroup(owner, group, "The Crew", setOf(sky, ash, fern))
        val sent = mutableListOf<List<RoleplayMessage>>()
        var response = "Here for the antenna.\n[[NEXT_TEXT]]\nAlso I have snacks."
        val provider = object : ModelProvider {
            override suspend fun getModels() = emptyList<OpenRouterModel>()
            override suspend fun getEndpoints(modelId: String) = emptyList<ProviderEndpoint>()
            override fun cachedContextLength(modelId: String): Int = 16_000
            override fun streamResponse(messages: List<RoleplayMessage>, options: GenerationOptions) =
                flowOf(StreamEvent.Content(response), StreamEvent.Done(null)).also { sent += messages }
        }
        val engine = PhoneReplyEngine(app.chatRepository, provider, phone)
        val preview = engine.inspect(owner, phone.previewGroupText(owner, group, ash, "Is the antenna ready?", emptyList()))
        assertTrue(preview.messages.none { "OLD_GROUP_LINE" in it.content || "ONE_TO_ONE_ONLY" in it.content })
        assertEquals(0, sent.size)
        val source = phone.saveGroupText(owner, group, "Is the antenna ready?", emptyList())
        val pending = phone.prepareGroupReply(owner, group, ash, source, useLiveStoryContext = true)
        val prepared = engine.inspect(owner, pending.input)
        assertEquals(preview.messages.map { it.content }, prepared.messages.map { it.content })
        val answer = engine.generateGroup(pending)
        assertEquals(1, sent.size)
        assertEquals(prepared.messages, sent.single())
        val saved = phone.groupPage(owner, group).messages
        assertEquals(listOf(ash, ash), saved.filter { it.sourceId == source }.map { it.senderId })
        assertEquals("mock/text", phone.groupDetails(owner, group, answer)?.requestedModel)
        assertEquals(setOf(ash, sky, fern), saved.first { it.message.id == source }.recipients)
        assertEquals(setOf(sky, fern), saved.first { it.message.id == first }.recipients)
        assertEquals(2, phone.groupNotifications(owner).size)
        assertTrue(phone.groups(owner.copy(personaId = other)).isEmpty())
        assertTrue(phone.groups(owner.copy(chatId = otherChat)).isEmpty())

        phone.saveGroupText(owner, group, "FUTURE_GROUP_LINE", emptyList())
        val historical = phone.prepareGroupReply(owner, group, null, answer)
        assertTrue(engine.inspect(owner, historical.input).messages.none { "FUTURE_GROUP_LINE" in it.content })
        response = "Antenna checked."
        assertEquals(answer, engine.generateGroup(historical))
        assertEquals(2, sent.size)
        assertEquals("Antenna checked.", phone.groupMessage(owner, group, answer)?.message?.text)
        assertTrue(phone.groupPage(owner, group).messages.any { it.message.text == "Also I have snacks." })
    }
}
