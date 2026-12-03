package com.example.phone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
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
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhonePhotoIntegrationTest {
    @Test fun exactPickedPhotoAndBankAssetRoundTripWithoutOfferingAnotherCharacterOrReplayingBank() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = DefaultAppContainer(context)
        val bank = CharacterPhotoBank(context)
        val leads = listOf("Ari", "Ari").map { app.characterRepository.createManualCharacter(ManualCharacterFields(name = it)) }
        val persona = app.personaRepository.createManualPersona(ManualPersonaFields(name = "Morgan"))
        val chats = leads.map { app.chatRepository.createSoloChat("Photo test", persona, it, "Ari", "") }
        app.chatRepository.saveEngineDefaults(EngineDefaultsEntity(selectedModelId = "mock/vision"))
        fun source(color: Int): File = File.createTempFile("phone-photo-", ".png", context.cacheDir).also { file ->
            val bitmap = Bitmap.createBitmap(36, 29, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(color)
                file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bitmap.recycle() }
        }

        val user = source(Color.RED)
        val owned = source(Color.GREEN)
        val other = source(Color.BLUE)
        try {
            val row = bank.add(leads[0], Uri.fromFile(owned))
            bank.rename(leads[0], row.id, "MY_GARAGE_PHOTO")
            val otherRow = bank.add(leads[1], Uri.fromFile(other))
            bank.rename(leads[1], otherRow.id, "OTHER_PRIVATE_BANK")
            val sent = mutableListOf<List<RoleplayMessage>>()
            var vision: Boolean? = true
            var answer = "# Message from Ari\n\nHere's mine.\n[[PHOTO:1]]"
            val provider = object : ModelProvider {
                override suspend fun getModels() = emptyList<OpenRouterModel>()
                override suspend fun getEndpoints(modelId: String) = emptyList<ProviderEndpoint>()
                override suspend fun supportsImageInput(modelId: String) = vision
                override fun cachedContextLength(modelId: String): Int = 16_000
                override fun streamResponse(messages: List<RoleplayMessage>, options: GenerationOptions) =
                    flowOf(StreamEvent.Content(answer), StreamEvent.Done(null)).also { sent.add(messages) }
            }
            val first = StoryPhoneActions.Target(chats[0], persona)
            val second = StoryPhoneActions.Target(chats[1], persona)
            val contact = "character:${leads[0]}"
            val outgoing = CharacterPhotoBank.prepareJpeg(context, Uri.fromFile(user))
            val storedBank = bank.read(leads[0], row.id)
            val phone = checkNotNull(app.storyPhone)
            val engine = PhoneReplyEngine(app.chatRepository, provider, phone)
            val inspected = engine.inspectDraft(first, contact, "My workbench", outgoing)
            assertTrue(inspected.messages.first().content.contains("MY_GARAGE_PHOTO"))
            assertFalse(inspected.messages.first().content.contains("OTHER_PRIVATE_BANK"))
            assertEquals(setOf(1), inspected.offeredPhotos)
            assertArrayEquals(outgoing, inspected.messages.last().images.single().bytes)
            assertTrue(sent.isEmpty())

            val result = engine.reply(phone.prepareText(first, contact, "m1", "My workbench", 1000, outgoing))
            assertEquals(1, sent.size)
            assertEquals(inspected.messages.map { it.content }, sent.single().map { it.content })
            assertArrayEquals(outgoing, sent.single().last().images.single().bytes)
            assertEquals("Here's mine.", phone.message(first, contact, result)?.text)
            assertTrue(phone.message(first, contact, result)?.hasPhoto == true)
            assertArrayEquals(storedBank, phone.messagePhoto(first, contact, result))
            val attachments = phone.galleryAttachments(first)
            assertEquals(setOf("m1", result), attachments.map { it.messageId }.toSet())
            assertEquals(com.example.phonelab.systems.Speaker.PERSONA, attachments.single { it.messageId == "m1" }.speaker)
            assertEquals(com.example.phonelab.systems.Speaker.CONTACT, attachments.single { it.messageId == result }.speaker)
            assertTrue(phone.galleryAttachments(second).isEmpty())
            val gallery = PhoneGalleryStore(context)
            val savedPhoto = gallery.saveCopy(first, requireNotNull(phone.messagePhoto(first, contact, result)), "From Ari")
            assertArrayEquals(storedBank, gallery.read(first, savedPhoto))
            assertNull(gallery.read(second, savedPhoto))
            assertNull(phone.messagePhoto(second, "character:${leads[1]}", result))
            assertTrue(bank.remove(leads[0], row.id))
            assertArrayEquals(storedBank, phone.messagePhoto(first, contact, result))
            assertTrue(engine.inspectHistorical(first, contact, result).offeredPhotos.isEmpty())

            // A subsequent caption-free reference can see the earlier picture,
            // while another thread cannot see it, and old regeneration cannot
            // see a photo sent after its original reply.
            val followUp = engine.inspectDraft(first, contact, "What was in that photo?")
            assertArrayEquals(outgoing, followUp.messages.single { it.sourceMessageId == "m1" }.images.single().bytes)
            assertTrue(followUp.messages.last().images.isEmpty())
            val otherContact = "character:${leads[1]}"
            val otherPreview = engine.inspectDraft(second, otherContact, "Hello")
            assertTrue(otherPreview.messages.all { it.images.isEmpty() })
            assertFalse(otherPreview.messages.first().content.contains("MY_GARAGE_PHOTO"))
            assertTrue(otherPreview.messages.first().content.contains("OTHER_PRIVATE_BANK"))
            val laterPhoto = CharacterPhotoBank.prepareJpeg(context, Uri.fromFile(other))
            answer = "I can see both photos."
            engine.reply(phone.prepareText(first, contact, "later-photo", "And this?", 2000, laterPhoto))
            assertArrayEquals(outgoing, sent.last().single { it.sourceMessageId == "m1" }.images.single().bytes)
            assertArrayEquals(laterPhoto, sent.last().last().images.single().bytes)
            val past = engine.inspectHistorical(first, contact, result)
            assertTrue(past.messages.none { it.sourceMessageId == "later-photo" })
            assertArrayEquals(outgoing, past.messages.flatMap { it.images }.single().bytes)
            val continued = engine.inspectHistorical(first, contact, result, continuation = true)
            assertArrayEquals(outgoing, continued.messages.flatMap { it.images }.single().bytes)

            val before = sent.size
            vision = false
            assertTrue(runCatching { engine.inspectDraft(second, otherContact, "Photo", outgoing) }
                .exceptionOrNull() is UnsupportedImageModelException)
            val pending = phone.prepareText(second, otherContact, "m2", "Photo", 3000, outgoing)
            assertTrue(runCatching { engine.reply(pending) }.exceptionOrNull() is UnsupportedImageModelException)
            assertEquals(before, sent.size)
            assertArrayEquals(outgoing, phone.messagePhoto(second, otherContact, "m2"))
            vision = null
            assertTrue(runCatching { engine.reply(phone.retryText(second, otherContact, "m2")) }
                .exceptionOrNull() is UnconfirmedImageCapabilityException)
            assertEquals(before, sent.size)
            vision = true
            engine.reply(phone.retryText(second, otherContact, "m2"))
            assertEquals(before + 1, sent.size)
            assertArrayEquals(outgoing, sent.last().last().images.single().bytes)
            assertArrayEquals(outgoing, phone.messagePhoto(second, otherContact, "m2"))
        } finally {
            user.delete()
            owned.delete()
            other.delete()
        }
    }
}
