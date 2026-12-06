package com.example.phone

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.data.model.EngineDefaultsEntity
import com.example.data.model.ManualCharacterFields
import com.example.data.model.ManualPersonaFields
import com.example.di.DefaultAppContainer
import com.example.domain.provider.*
import com.example.ui.theme.AppTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w393dp-h851dp", manifest = Config.NONE)
class PhoneTextContextInspectorUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun textComposerInspectsUnsentDraftWithoutWritingOrSending() {
        val app = DefaultAppContainer(RuntimeEnvironment.getApplication())
        val phone = checkNotNull(app.storyPhone)
        val provider = object : ModelProvider {
            override suspend fun getModels(): List<OpenRouterModel> = error("Inspector must not fetch models")
            override suspend fun getEndpoints(modelId: String): List<ProviderEndpoint> = error("Inspector must not fetch endpoints")
            override suspend fun supportsImageInput(modelId: String) = true
            override fun cachedContextLength(modelId: String): Int = 65_536
            override fun streamResponse(messages: List<RoleplayMessage>, options: GenerationOptions): kotlinx.coroutines.flow.Flow<StreamEvent> =
                error("Inspector must not call a provider")
        }
        val (target, contact) = runBlocking {
            val lead = app.characterRepository.createManualCharacter(ManualCharacterFields(name = "Alex"))
            val persona = app.personaRepository.createManualPersona(ManualPersonaFields(name = "Rin"))
            val chat = app.chatRepository.createSoloChat("Text Inspector", persona, lead, "Alex", "Private Story-only opening")
            app.chatRepository.saveEngineDefaults(EngineDefaultsEntity(selectedModelId = "fake/text-inspector"))
            val target = StoryPhoneActions.Target(chat, persona)
            val contact = phone.inbox(target).contacts.single()
            val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
            val photo = try {
                ByteArrayOutputStream().use {
                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it))
                    it.toByteArray()
                }
            } finally {
                bitmap.recycle()
            }
            val pending = phone.prepareText(target, contact.id, "old-out", "Older text.", 100L, photo)
            phone.storeContactReply(pending, "old-in", "Older reply.", 200L)
            target to contact
        }
        val engine = PhoneReplyEngine(app.chatRepository, provider, phone)
        compose.setContent { AppTheme { PhoneThread(target, "Rin", contact, phone, engine, false) } }
        val editor = compose.onNodeWithTag("phone_text_composer")
        val inspect = compose.onNodeWithTag("phone_text_inspect_context")
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("phone_text_composer") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        inspect.assertDoesNotExist()
        editor.performTextInput("Draft for Alex only.")
        compose.onNodeWithTag("phone_author_tools").performClick()
        inspect.assertIsEnabled().performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("phone_text_context_preview").fetchSemanticsNodes().isNotEmpty()
        }
        val preview = compose.onNodeWithTag("phone_text_context_preview")
        preview.performScrollToNode(hasText("Model: fake/text-inspector"))
        compose.onNodeWithText("Model: fake/text-inspector").assertExists()
        preview.performScrollToNode(hasText("Includes 1 image attachment(s)."))
        compose.onNodeWithText("Includes 1 image attachment(s).").assertExists()
        preview.performScrollToNode(hasTestTag("phone_text_context_part_3"))
        compose.onNodeWithText("4. USER").assertExists()
        compose.onNode(
            hasText("Draft for Alex only.") and hasAnyAncestor(hasTestTag("phone_text_context_part_3")),
            useUnmergedTree = true
        ).assertExists()
        compose.onNodeWithText("Private Story-only opening", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Done").performClick()
        assertEquals(listOf("old-out", "old-in"), runBlocking { phone.messages(target, contact.id).map { it.id } })
        editor.assertTextContains("Draft for Alex only.")
    }
}
