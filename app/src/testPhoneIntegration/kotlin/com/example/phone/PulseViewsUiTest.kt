package com.example.phone

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.data.model.ManualCharacterFields
import com.example.data.model.ManualPersonaFields
import com.example.di.DefaultAppContainer
import com.example.domain.provider.*
import com.example.phonelab.PulseGeneratedBatch
import com.example.ui.theme.AppTheme
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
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
class PulseViewsUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun viewsUseScopedFollowsAndVisibleEngagementAndOlderMenusUseTheirOwnDetails() {
        val app = DefaultAppContainer(RuntimeEnvironment.getApplication())
        val phone = checkNotNull(app.storyPhone)
        val model = checkNotNull(app.pulseModelSettings)
        runBlocking { model.saveModel("fake/pulse") }
        var generatedCalls = 0
        val provider = object : ModelProvider {
            override suspend fun getModels(): List<OpenRouterModel> = emptyList()
            override suspend fun getEndpoints(modelId: String): List<ProviderEndpoint> = emptyList()
            override fun streamResponse(messages: List<RoleplayMessage>, options: GenerationOptions): kotlinx.coroutines.flow.Flow<StreamEvent> {
                generatedCalls++
                val body = """{"posts":[{"accountId":"board","eventId":"fair","kind":"reaction","text":"Offline revision $generatedCalls."}]}"""
                return flowOf(StreamEvent.Content(body), StreamEvent.Done(null))
            }
        }
        val (target, other, packId) = runBlocking {
            val lead = app.characterRepository.createManualCharacter(ManualCharacterFields(name = "Alex"))
            val persona = app.personaRepository.createManualPersona(ManualPersonaFields(name = "Rin"))
            val second = app.personaRepository.createManualPersona(ManualPersonaFields(name = "Second"))
            val chat = app.chatRepository.createSoloChat("Pulse views", persona, lead, "Alex", "Opening")
            val neighbor = app.chatRepository.createSoloChat("Other Pulse", second, lead, "Alex", "Opening")
            val initial = StoryPhoneActions.Target(chat, persona)
            val other = StoryPhoneActions.Target(neighbor, second)
            val packId = checkNotNull(phone.importReviewedPack(phone.previewFeedPack(initial, PACK.toByteArray()), true).starterId)
            phone.importReviewedPack(phone.previewFeedPack(other, PACK.toByteArray()), true)
            phone.togglePulseLike(initial, packId, "local", "older")
            val draft = phone.preparePulse(initial, packId, "local", listOf("fair"))
            val batch = PulseGeneratedBatch.parse("""{"posts":[{"accountId":"board","eventId":"fair","kind":"reaction","text":"Older generated reaction."}]}""", draft.request)
            phone.publishPulse(draft, batch, mapOf("Requested model" to "fake/older", "Total tokens" to "22"))
            Triple(initial, other, packId)
        }
        compose.setContent { AppTheme { PhonePulse(target, phone, model, provider, false) } }
        val feed = compose.onNodeWithTag("phone_pulse_feeds")
        fun visit(tag: String): SemanticsNodeInteraction = feed.performScrollToNode(hasTestTag(tag)).let { compose.onNodeWithTag(tag) }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Neighborhood").fetchSemanticsNodes().isNotEmpty() }
        visit("pulse_view_following").performClick()
        compose.onNodeWithText("No posts from accounts you follow on this platform.").assertExists()
        visit("pulse_manage_following").performClick()
        compose.onNodeWithTag("pulse_follow_board").assertIsOff().performClick()
        compose.waitUntil(10_000) {
            runBlocking { phone.feed(target).single().channels.single().accounts.single { it.id == "board" }.following }
        }
        compose.onNodeWithText("Done").performClick()
        val channel = runBlocking { phone.feed(target).single().channels.single() }
        assertEquals("music", channel.icon)
        assertEquals(0xFF224466, channel.accentColor)
        val followed = channel.postsFor(PulseFeedView.FOLLOWING)
        assertEquals(listOf("Older generated reaction.", "Board archive post."), followed.map { it.text })
        assertTrue(runBlocking { phone.feed(other).single().channels.single().postsFor(PulseFeedView.FOLLOWING).isEmpty() })
        assertEquals(listOf("Board archive post."), channel.postsFor(PulseFeedView.TRENDING).map { it.text })
        visit("pulse_view_trending").performClick()
        feed.performScrollToNode(hasText("Board archive post."))
        compose.onNodeWithText("Board archive post.").assertExists()
        compose.onNodeWithText("Shop post.").assertDoesNotExist()
        visit("pulse_view_for_you").performClick()
        feed.performScrollToNode(hasText("Shop post."))
        compose.onNodeWithText("Shop post.").assertExists()

        visit("pulse_menu_older-reply").performClick()
        listOf("Copy", "Edit", "Delete", "Save as Story Memory", "Generation Details").forEach {
            compose.onNodeWithText(it).assertExists()
        }
        compose.onNodeWithText("Regenerate").assertDoesNotExist()
        compose.onNodeWithText("Continue").assertDoesNotExist()
        compose.onNodeWithText("Generation Details").performClick()
        compose.onNodeWithText("Generation details weren’t recorded for this message.").assertExists()
        compose.onNodeWithText("Done").performClick()

        val generated = channel.posts.first { it.generation != null }
        visit("pulse_menu_${generated.id}").performClick()
        compose.onNodeWithText("Generation Details").performClick()
        compose.onNodeWithText("Requested model: fake/older").assertExists()
        compose.onNodeWithText("Total tokens: 22").assertExists()
        compose.onNodeWithText("Done").performClick()
        visit("pulse_menu_${generated.id}").performClick()
        compose.onNodeWithText("Regenerate").performClick()
        compose.onAllNodesWithText("Regenerate").filterToOne(hasClickAction()).performClick()
        compose.waitUntil(10_000) {
            runBlocking { phone.feed(target).single().channels.single().posts.any { it.text == "Offline revision 1." } }
        }
        visit("pulse_menu_${generated.id}").performClick()
        compose.onNodeWithText("Continue").performClick()
        compose.onAllNodesWithText("Continue").filterToOne(hasClickAction()).performClick()
        compose.waitUntil(10_000) {
            runBlocking { phone.feed(target).single().channels.single().posts.any { it.text == "Offline revision 2." } }
        }
        assertEquals(2, generatedCalls)
    }

    private companion object {
        const val PACK = """{"format":"elsewhere.world-pulse.feed-pack","version":1,"name":"Neighborhood Pack","platforms":[{"id":"local","name":"Neighborhood","style":"forum","icon":"music","accentColor":"#224466"}],"accounts":[{"id":"board","platformId":"local","handle":"board","displayName":"Board","role":"Bulletin"},{"id":"shop","platformId":"local","handle":"shop","displayName":"Shop","role":"Local business"}],"starterState":{"publicEvents":[{"id":"fair","visibility":"public","summary":"A local fair is planned."}],"posts":[{"id":"older","accountId":"board","kind":"ambient","text":"Board archive post.","replies":[{"id":"older-reply","accountId":"shop","kind":"reaction","text":"The shop remembers."}]},{"id":"shop-post","accountId":"shop","kind":"ambient","text":"Shop post."}]}}"""
    }
}
