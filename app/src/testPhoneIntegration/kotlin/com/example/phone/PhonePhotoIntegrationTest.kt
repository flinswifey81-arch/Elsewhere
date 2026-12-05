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

    @Test fun sendsOneRequestWithOrderedPhotosAndRetriesWithoutDuplicatingAttachments() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = DefaultAppContainer(context)
        val lead = app.characterRepository.createManualCharacter(ManualCharacterFields(name = "Ari"))
        val persona = app.personaRepository.createManualPersona(ManualPersonaFields(name = "Morgan"))
        val chat = app.chatRepository.createSoloChat("Multi-photo test", persona, lead, "Ari", "")
        val contact = "character:$lead"
        val target = StoryPhoneActions.Target(chat, persona)
        app.chatRepository.saveEngineDefaults(EngineDefaultsEntity(selectedModelId = "mock/vision"))
        val images = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.MAGENTA).map { color ->
            val file = File.createTempFile("photo-", ".png", context.cacheDir)
            val bitmap = Bitmap.createBitmap(36, 29, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(color)
                file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                CharacterPhotoBank.prepareJpeg(context, Uri.fromFile(file))
            } finally {
                bitmap.recycle()
                file.delete()
            }
        }
        val requests = mutableListOf<List<RoleplayMessage>>()
        var fail = false
        val provider = object : ModelProvider {
            override suspend fun getModels() = emptyList<OpenRouterModel>()
            override suspend fun getEndpoints(modelId: String) = emptyList<ProviderEndpoint>()
            override suspend fun supportsImageInput(modelId: String) = true
            override fun cachedContextLength(modelId: String): Int = 32_000
            override fun streamResponse(messages: List<RoleplayMessage>, options: GenerationOptions) =
                (if (fail) flowOf(StreamEvent.Error(IllegalStateException("HTTP 429: fixture")))
                else flowOf(StreamEvent.Content("I've got them."), StreamEvent.Done(null))).also { requests.add(messages) }
        }
        val phone = checkNotNull(app.storyPhone)
        val engine = PhoneReplyEngine(app.chatRepository, provider, phone)
        phone.saveDraftPhotos(target, contact, images)
        PhoneAttachmentDrafts(context).let { reopened ->
            assertEquals(images.map { it.toList() }, reopened.read(target, contact).map { it.toList() })
            reopened.write(target, contact, images.filterIndexed { index, _ -> index != 1 })
        }
        assertEquals(listOf(images[0], images[2], images[3]).map { it.toList() },
            phone.draftPhotos(target, contact).map { it.toList() })
        val secondChat = app.chatRepository.createSoloChat("Other", persona, lead, "Ari", "")
        assertTrue(phone.draftPhotos(StoryPhoneActions.Target(secondChat, persona), contact).isEmpty())
        phone.saveDraftPhotos(target, contact, emptyList())
        var originalReply = ""
        for (count in 1..4) {
            val caption = if (count == 4) "" else "Caption $count"
            val messageId = "set-$count"
            val preview = engine.inspectDraft(target, contact, caption, images.take(count))
            val previousNumber = requests.size
            val replyId = engine.reply(phone.prepareText(target, contact, messageId, caption, count.toLong(), images.take(count)))
            if (count == 3) originalReply = replyId
            assertEquals(previousNumber + 1, requests.size)
            assertEquals(count, preview.currentImageCount)
            assertEquals(images.take(count).map { it.toList() }, requests.last().last().images.map { it.bytes.toList() })
            assertEquals(preview.messages.map { it.images.map(ProviderImage::sha256) },
                requests.last().map { it.images.map(ProviderImage::sha256) })
            assertTrue(requests.last().sumOf { it.images.size } <= 4)
            assertEquals(count, phone.textGenerationDetails(target, contact, replyId)?.currentImageCount)
            assertEquals(preview.historicalImageCount, phone.textGenerationDetails(target, contact, replyId)?.historicalImageCount)
            if (caption.isBlank()) assertEquals(PhonePhotoContract.PHOTO_ONLY, phone.message(target, contact, messageId)?.text)
        }
        assertEquals(0, engine.inspectHistorical(target, contact, originalReply, continuation = true)
            .messages.count { it.sourceMessageId == "set-4" })
        assertEquals(3, engine.inspectHistorical(target, contact, originalReply).currentImageCount)

        val saved = requireNotNull(phone.message(target, contact, "set-4"))
        val originals = phone.messagePhotos(target, contact, saved.id).map { it.id }
        phone.editText(target, contact, saved, "Shared caption")
        assertEquals(originals, phone.messagePhotos(target, contact, saved.id).map { it.id })
        fail = true
        assertTrue(runCatching { engine.reply(phone.prepareText(target, contact, "retry-set", "", 8, images)) }.isFailure)
        val beforeRetry = phone.messagePhotos(target, contact, "retry-set").map { it.id }
        assertEquals(4, beforeRetry.size)
        fail = false
        engine.reply(phone.retryText(target, contact, "retry-set"))
        assertEquals(beforeRetry, phone.messagePhotos(target, contact, "retry-set").map { it.id })
        assertEquals(1, phone.messages(target, contact).count { it.id == "retry-set" })
        val a = phone.galleryAttachmentPage(target, false, 3)
        val b = phone.galleryAttachmentPage(target, false, 3, checkNotNull(a.older))
        assertEquals(6, (a.attachments + b.attachments).map { it.messageId to it.attachmentId }.distinct().size)
        phone.deleteText(target, contact, requireNotNull(phone.message(target, contact, "retry-set")))
        assertTrue(phone.messagePhotos(target, contact, "retry-set").isEmpty())
        assertEquals(originals, phone.messagePhotos(target, contact, "set-4").map { it.id })
    }

}
