package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.model.*
import com.example.domain.repository.AppDataMaintenanceCoordinator
import com.example.domain.repository.MessageAttachmentRepository
import com.example.domain.repository.ProfileImageRepository
import com.example.domain.world.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class WorldArchiveTransferCoordinatorTest {
    private lateinit var database: AppDatabase
    private lateinit var transfer: WorldArchiveTransferCoordinator
    private lateinit var coordinator: AppDataMaintenanceCoordinator
    private lateinit var context: Context
    private val sessionId = UUID.randomUUID().toString()
    private val sourceWorldId = "source-$sessionId"
    private val sourceChatId = "chat-$sessionId"
    private val messageId = "message-$sessionId"

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries().build()
        coordinator = AppDataMaintenanceCoordinator()
        val restorer = WorldArchiveAdditiveRestorer(database, context.filesDir, coordinator, context)
        transfer = WorldArchiveTransferCoordinator(
            context, database,
            MessageAttachmentRepository(context, database, coordinator),
            ProfileImageRepository(context, coordinator),
            restorer, coordinator
        )
    }

    @After fun tearDown() { database.close() }

    private suspend fun seedWorld(note: Boolean = false) {
        database.worldDao().insertWorld(
            WorldEntity(worldId = sourceWorldId, title = "A Clockwork Wonderland")
        )
        database.backupDao().insertChats(listOf(
            ChatEntity(chatId = sourceChatId, chatType = ChatType.SOLO, displayName = "The Tea Room")
        ))
        database.backupDao().insertMessages(listOf(
            MessageEntity(messageId = messageId, chatId = sourceChatId,
                speakerType = SpeakerType.SYSTEM, speakerId = "narrator",
                speakerDisplayNameSnapshot = "Narrator",
                content = "The clock struck thirteen.", orderIndex = 0)
        ))
        database.backupDao().insertChatSettings(listOf(
            ChatSettingsEntity(chatId = sourceChatId, draftMessage = if (note) "Never shared draft" else null)
        ))
        database.worldDao().insertMembership(
            WorldMembershipEntity(sourceWorldId, WorldResourceType.CHAT.name, sourceChatId)
        )
    }

    @Test fun previewExportInspectAndAdditiveImportKeepOldWorldIntact() = runBlocking {
        seedWorld()
        val preview = transfer.previewExport(sourceWorldId)
        assertEquals("A Clockwork Wonderland", preview.title)
        assertEquals(1, preview.messages)
        assertEquals(1, preview.chats)
        assertFalse(preview.containsPrivateMaterial)

        val output = ByteArrayOutputStream()
        val password = "a secure world password".toCharArray()
        transfer.exportReviewed(preview, output, password, includePrivateMaterial = false)
        assertTrue(password.all { it == '\u0000' })
        assertTrue(output.size() > 80)

        val unlock = "a secure world password".toCharArray()
        val candidate = transfer.inspectForImport(
            ByteArrayInputStream(output.toByteArray()), unlock
        )
        candidate.use {
            assertEquals(1, it.preview.chats)
            assertEquals(1, it.preview.messages)
            assertEquals("A Clockwork Wonderland", it.preview.worldTitle)
            val confirm = "a secure world password".toCharArray()
            val result = transfer.importReviewed(it, confirm)
            assertTrue(confirm.all { it == '\u0000' })
            assertNotEquals(sourceWorldId, result.worldId)
            assertEquals(2, database.worldDao().getWorlds().size)
            assertEquals(2, database.backupDao().getChats().size)
            assertEquals(2, database.backupDao().getMessages().size)
            assertEquals("The clock struck thirteen.",
                database.backupDao().getMessages().single { m ->
                    m.chatId == sourceChatId
                }.content)
            assertNotNull(database.worldDao().getWorld(sourceWorldId))
            assertNotNull(database.worldDao().getWorld(result.worldId))
        }
    }

    // The archived bytes must be real JPEGs with decoded dimensions and MIME.
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun phoneAndPulseRoundTripIntoNewWorldAndFailedImportLeavesNoOrphans() = runBlocking<Unit> {
        seedWorld()
        val player = "player-$sessionId"
        val contact = "lead-$sessionId"
        database.personaDao().insertPersona(PersonaEntity(player, "Player", "Player", emptyList(), 1,
            null, null, null, null, null, null, null, null))
        database.characterDao().insertCharacter(CharacterEntity(contact, "Lead", "Lead", emptyList(), 1,
            null, null, null, null, null, null, null, null, null, null, null, null))
        val campaignRepo = com.example.domain.repository.CampaignRepository(database, coordinator)
        val selected = campaignRepo.createCampaign(sourceWorldId, "Selected Campaign")
        campaignRepo.addChapter(selected.campaignId, sourceChatId, "Imported chapter")
        val sibling = "sibling-$sessionId"
        val siblingChat = "sibling-chat-$sessionId"
        database.worldDao().insertWorld(WorldEntity(worldId = sibling, title = "Other World"))
        database.backupDao().insertChats(listOf(ChatEntity(chatId = siblingChat, chatType = ChatType.SOLO,
            displayName = "Unselected Chat")))
        val otherCampaign = campaignRepo.createCampaign(sibling, "Unselected Campaign")
        campaignRepo.addChapter(otherCampaign.campaignId, siblingChat, "Other chapter")
        for (id in listOf(sourceChatId, siblingChat)) {
            database.chatDao().insertChatParticipant(ChatParticipantEntity(id, contact))
            database.chatDao().insertChatPersonaParticipant(ChatPersonaParticipantEntity(id, player))
        }
        val chosen = com.example.phone.StoryPhoneActions.Target(sourceChatId, player)
        val hidden = com.example.phone.StoryPhoneActions.Target(siblingChat, player)
        val contactId = "character:$contact"
        val password = "a secure world password"
        val jpeg = android.util.Base64.decode("/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/wAALCAAEAAQBAREA/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/9oACAEBAAA/APJ6/9k=", android.util.Base64.NO_WRAP)
        val hiddenJpeg = android.util.Base64.decode("/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/wAALCAAEAAQBAREA/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/9oACAEBAAA/AOPr/9k=", android.util.Base64.NO_WRAP)
        val secondJpeg = java.io.ByteArrayOutputStream().also { output ->
            android.graphics.Bitmap.createBitmap(10, 10, android.graphics.Bitmap.Config.ARGB_8888).also { bitmap ->
                bitmap.eraseColor(android.graphics.Color.BLUE)
                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, output))
                bitmap.recycle()
            }
        }.toByteArray()
        val gallery = com.example.phone.PhoneGalleryStore(context)
        val galleryId = gallery.saveCopy(chosen, secondJpeg, "Courtyard")
        val albumId = gallery.createAlbum(chosen, "Snapshots")
        gallery.setMembership(chosen, galleryId, albumId, true)
        gallery.favorite(chosen, galleryId, true)
        gallery.saveCopy(hidden, hiddenJpeg, "Private sibling photo")
        val bank = com.example.phone.CharacterPhotoBank(context)
        val incoming = File.createTempFile("world-bank", ".jpg", context.cacheDir).apply { writeBytes(secondJpeg) }
        val bankId = try {
            bank.add(contact, android.net.Uri.fromFile(incoming)).id
        } finally { incoming.delete() }
        bank.rename(contact, bankId, "Reference portrait")
        val bankBytes = requireNotNull(bank.read(contact, bankId))
        val appearance = com.example.phone.PhoneContactMediaStore(context)
        appearance.setJpeg(chosen, contactId, com.example.phone.PhoneContactMediaStore.Kind.WALLPAPER, secondJpeg)
        appearance.setJpeg(hidden, contactId, com.example.phone.PhoneContactMediaStore.Kind.WALLPAPER, hiddenJpeg)
        val music = com.example.phone.PhoneMusicStore(context)
        val track = com.example.phone.LocalAudioTrack(com.example.phone.phoneMusicHash("old-demo"), "content://private/original",
            "Evening theme")
        music.write(sourceWorldId, com.example.phone.PhoneMusicConfig(tracks = listOf(track)))
        val sourceKey = com.example.phonelab.systems.ThreadKey(
            com.example.phonelab.systems.PhoneScope(sourceWorldId, selected.campaignId, player), contactId)
        val hiddenKey = com.example.phonelab.systems.ThreadKey(
            com.example.phonelab.systems.PhoneScope(sibling, otherCampaign.campaignId, player), contactId)
        com.example.phone.StoryPhoneActions(database, context, coordinator).use { phone ->
            com.example.phonelab.systems.PhoneStore(context).use {
                it.registerContact(sourceKey, com.example.phonelab.systems.ContactRole.LEAD, "Lead")
                it.savePersonaText(sourceKey, "out", 1, "Selected private text.", 100, photos = listOf(jpeg, secondJpeg))
                it.commitContactReply(sourceKey, "out", "reply", 1, "Selected reply.", 101,
                    details = com.example.phonelab.systems.PhoneGenerationDetails(provider = "Fixture", promptTokens = 17),
                    photo = jpeg)
                it.registerContact(hiddenKey, com.example.phonelab.systems.ContactRole.LEAD, "Lead")
                it.savePersonaText(hiddenKey, "out", 1, "Do not export this text.", 100, photo = hiddenJpeg)
            }
            phone.addTextToStory(chosen, contactId, "reply", "Reviewed appointment.")

            val template = phone.createDefaultFeed(chosen)
            phone.postAsPersona(chosen, template, "timeline", "Selected Pulse post.", false)
            val selectedPost = phone.feed(chosen).single().channels.single().posts.single()
            assertTrue(phone.togglePulseLike(chosen, template, "timeline", selectedPost.id))
            val hiddenTemplate = phone.createDefaultFeed(hidden)
            phone.postAsPersona(hidden, hiddenTemplate, "timeline", "Do not export this Pulse post.", false)

            val preview = transfer.previewExport(sourceWorldId)
            assertTrue(preview.includesPhone)
            assertTrue(runCatching {
                transfer.exportReviewed(preview, ByteArrayOutputStream(), password.toCharArray(), false)
            }.isFailure)
            val output = ByteArrayOutputStream()
            transfer.exportReviewed(preview, output, password.toCharArray(), true)
            val archive = output.toByteArray()
            WorldArchiveEncryptedIO(context.cacheDir).inspectEncrypted(archive.inputStream(), password.toCharArray()).use { verified ->
                val text = verified.assetFiles.getValue(WorldPhoneArchive.PATH).readText()
                assertFalse(text.contains("Do not export"))
                assertFalse(text.contains("content://private/original"))
                assertFalse(text.contains(android.util.Base64.encodeToString(hiddenJpeg, android.util.Base64.NO_WRAP)))
                val namespace = "offline-phone-failure-$sessionId"
                val ids = verified.planNewWorldImport(namespace)
                val mapped = WorldArchiveSemanticRemapper.rewrite(verified.state, ids).state
                val legacy = org.json.JSONObject(text).apply {
                    put("version", 1)
                    remove("media")
                    remove("extras")
                    val rows = getJSONObject("rows")
                    val photos = rows.getJSONArray("phone_photo")
                    val old = org.json.JSONArray()
                    repeat(photos.length()) { index ->
                        val row = photos.getJSONObject(index)
                        if (row.optInt("position") == 0) {
                            row.remove("position")
                            row.remove("attachment")
                            old.put(row)
                        }
                    }
                    rows.put("phone_photo", old)
                }
                val oldProjected = WorldPhoneArchive.validateAndRemap(context, legacy.toString(), verified.state, mapped, ids)
                assertNull(oldProjected.media)
                assertEquals(2, oldProjected.rows.getJSONArray("phone_photo").length())
                val corrupted = org.json.JSONObject(text).apply {
                    getJSONObject("media").getJSONArray("photos").getJSONObject(0).put("owner", "foreign-gallery")
                }
                assertTrue(runCatching {
                    WorldPhoneArchive.validateAndRemap(context, corrupted.toString(), verified.state, mapped, ids)
                }.exceptionOrNull()?.message.orEmpty().contains("unselected owner"))
                val failed = runCatching {
                    WorldArchiveAdditiveRestorer(database, context.filesDir, coordinator, context)
                        .importAsNewWorld(verified, namespace) { checkpoint ->
                            if (checkpoint == WorldArchiveAdditiveRestorer.TestCheckpoint.AFTER_RECORDS_INSERTED) error("Fixture rollback")
                        }
                }
                assertTrue(failed.isFailure)
                val rolledBackWorld = ids.get(WorldArchiveIdKind.WORLD, sourceWorldId)
                assertNull(database.worldDao().getWorld(rolledBackWorld))
                assertFalse(WorldPhoneArchive.pulseFile(context, rolledBackWorld).exists())
                val key = com.example.phonelab.systems.ThreadKey(com.example.phonelab.systems.PhoneScope(
                    rolledBackWorld, ids.get(WorldArchiveIdKind.CAMPAIGN, selected.campaignId),
                    ids.get(WorldArchiveIdKind.PERSONA, player)), "character:${ids.get(WorldArchiveIdKind.CHARACTER, contact)}")
                assertFalse(com.example.phonelab.systems.PhoneStore(context).use { it.containsWorldThreads(setOf(key)) })
                val galleryTarget = com.example.phone.StoryPhoneActions.Target(
                    ids.get(WorldArchiveIdKind.CHAT, sourceChatId), ids.get(WorldArchiveIdKind.PERSONA, player)
                )
                assertTrue(gallery.snapshot(galleryTarget).photos.isEmpty())
                assertTrue(gallery.snapshot(galleryTarget).albums.isEmpty())
                assertNull(appearance.wallpaper(galleryTarget, key.contactId))
                assertNull(music.readOwnedWorld(rolledBackWorld))
                assertTrue(bank.entries(ids.get(WorldArchiveIdKind.CHARACTER, contact)).isEmpty())
                assertArrayEquals(secondJpeg, gallery.read(chosen, galleryId))
                assertArrayEquals(bankBytes, bank.read(contact, bankId))
            }

            transfer.inspectForImport(archive.inputStream(), password.toCharArray()).use { candidate ->
                assertTrue(candidate.preview.includesPhone)
                val result = transfer.importReviewed(candidate, password.toCharArray())
                assertTrue(result.includesPhone)
                val newCampaign = database.campaignDao().getAllCampaigns().single { it.worldId == result.worldId }
                val newChat = database.campaignDao().chapters(newCampaign.campaignId).single().chatId
                val newPersona = database.chatDao().getPersonaParticipantsForChat(newChat).first().single().personaId
                val newCharacter = database.chatDao().getParticipantsForChatOnce(newChat).single().characterId
                assertNotEquals(player, newPersona)
                assertNotEquals(contact, newCharacter)
                val target = com.example.phone.StoryPhoneActions.Target(newChat, newPersona)
                val newContact = "character:$newCharacter"
                assertArrayEquals(secondJpeg, appearance.wallpaper(target, newContact)?.readBytes())
                val copiedMusic = requireNotNull(music.readOwnedWorld(result.worldId))
                assertEquals("Evening theme", copiedMusic.tracks.single().title)
                assertTrue(copiedMusic.tracks.single().uri.isBlank())
                assertEquals(track.uri, music.read(sourceWorldId).tracks.single().uri)
                val copiedGallery = gallery.snapshot(target)
                assertEquals("Snapshots", copiedGallery.albums.single().name)
                assertEquals(setOf(albumId), copiedGallery.photos.single().albums)
                assertTrue(copiedGallery.photos.single().favorite)
                assertArrayEquals(secondJpeg, gallery.read(target, galleryId))
                assertEquals("Reference portrait", bank.entries(newCharacter).single().label)
                assertArrayEquals(bankBytes, bank.read(newCharacter, bankId))
                gallery.remove(target, galleryId)
                bank.remove(newCharacter, bankId)
                assertArrayEquals(secondJpeg, gallery.read(chosen, galleryId))
                assertArrayEquals(bankBytes, bank.read(contact, bankId))
                val texts = phone.messages(target, newContact)
                assertEquals(listOf("Selected private text.", "Selected reply."), texts.map { it.text })
                assertNotEquals("reply", texts.last().id)
                assertTrue(texts.last().hasPhoto)
                val newKey = com.example.phonelab.systems.ThreadKey(
                    com.example.phonelab.systems.PhoneScope(result.worldId, newCampaign.campaignId, newPersona), newContact)
                com.example.phonelab.systems.PhoneStore(context).use {
                    assertArrayEquals(jpeg, it.readPhoto(newKey, 1, texts.last().id))
                    val attachments = it.readPhotos(newKey, 1, texts.first().id)
                    assertEquals(2, attachments.size)
                    assertEquals(listOf(0, 1), attachments.map { row -> row.position })
                    assertEquals(2, attachments.map { row -> row.id }.toSet().size)
                    assertArrayEquals(jpeg, attachments[0].jpeg)
                    assertArrayEquals(secondJpeg, attachments[1].jpeg)
                    assertArrayEquals(jpeg, it.readPhoto(sourceKey, 1, "reply"))
                    assertNull(it.readPhoto(newKey, 1, "reply"))
                }
                assertEquals(17, phone.textGenerationDetails(target, newContact, texts.last().id)?.promptTokens)
                assertEquals(listOf("Reviewed appointment."), phone.sceneContext(target, newContact).participantMemory)
                val pulse = phone.feed(target).single().channels.single().posts.single()
                assertEquals("Selected Pulse post.", pulse.text)
                assertTrue(pulse.liked)
                assertEquals("reply", phone.messages(chosen, contactId).last().id)
                assertEquals("Do not export this text.", phone.messages(hidden, contactId).single().text)
            }
        }
    }

    @Test fun exportRejectsChangesAfterApprovalBeforeWritingAnyBytes() = runBlocking {
        seedWorld()
        val approved = transfer.previewExport(sourceWorldId)
        database.backupDao().insertMessages(listOf(
            MessageEntity(messageId = "new-$sessionId", chatId = sourceChatId,
                speakerType = SpeakerType.SYSTEM, speakerId = "narrator",
                speakerDisplayNameSnapshot = "Narrator", content = "A new chapter.", orderIndex = 1)
        ))
        val output = ByteArrayOutputStream()
        val password = "a secure world password".toCharArray()
        val failedExport = runCatching {
            transfer.exportReviewed(approved, output, password, includePrivateMaterial = false)
        }
        assertTrue(failedExport.exceptionOrNull() is IllegalArgumentException)
        assertEquals(0, output.size())
        assertTrue(password.all { it == '\u0000' })
    }

    @Test fun exportPickerPipelinePreservesActualAttachmentBytesAndOriginalFile() = runBlocking {
        seedWorld()
        val bytes = "A disposable picture used only for Worlds test".toByteArray()
        val relative = "message_attachments/world-source-${sessionId}.png"
        val original = File(context.filesDir, relative).apply {
            parentFile!!.mkdirs()
            writeBytes(bytes)
        }
        try {
            val checksum = MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
            database.backupDao().insertMessageAttachments(listOf(
                MessageAttachmentEntity(
                    attachmentId = "source-image-$sessionId",
                    chatId = sourceChatId, messageId = messageId,
                    relativePath = relative, mimeType = "image/png",
                    byteSize = bytes.size.toLong(), pixelWidth = 1, pixelHeight = 1,
                    sha256 = checksum, sortPosition = 0, createdAt = 1L
                )
            ))
            val preview = transfer.previewExport(sourceWorldId)
            assertEquals(1, preview.attachmentCount)
            val output = ByteArrayOutputStream()
            transfer.exportReviewed(preview, output,
                "a secure world password".toCharArray(), includePrivateMaterial = false)
            transfer.inspectForImport(ByteArrayInputStream(output.toByteArray()),
                "a secure world password".toCharArray()).use { candidate ->
                assertEquals(1, candidate.preview.messageAttachments)
                val restored = transfer.importReviewed(candidate, "a secure world password".toCharArray())
                assertEquals(1, restored.imageFiles)
            }
            assertEquals(2, database.backupDao().getMessageAttachments().size)
            val imported = database.backupDao().getMessageAttachments()
                .single { it.chatId != sourceChatId }
            assertArrayEquals(bytes, File(context.filesDir, imported.relativePath).readBytes())
            assertEquals(checksum, imported.sha256)
            assertArrayEquals(bytes, original.readBytes())
        } finally {
            original.delete()
        }
    }

    @Test fun privateDraftsRequireExplicitExportConsent() = runBlocking {
        seedWorld(note = true)
        val approved = transfer.previewExport(sourceWorldId)
        assertTrue(approved.containsUnsentDrafts)
        val result = runCatching {
            transfer.exportReviewed(approved, ByteArrayOutputStream(),
                "a secure world password".toCharArray(), includePrivateMaterial = false)
        }
        assertTrue(result.isFailure)
        val written = ByteArrayOutputStream()
        transfer.exportReviewed(approved, written,
            "a secure world password".toCharArray(), includePrivateMaterial = true)
        val candidate = transfer.inspectForImport(
            ByteArrayInputStream(written.toByteArray()),
            "a secure world password".toCharArray()
        )
        candidate.use { assertTrue(it.preview.containsUnsentDrafts) }
    }

    @Test fun archiveHistoryFollowsExplicitWorldLinksWithoutDeletingTheUnderlyingChat() = runBlocking {
        seedWorld()
        assertEquals(1, transfer.previewExport(sourceWorldId).chats)
        assertEquals(1, transfer.localChatChoices().count { it.chatId == sourceChatId })
        database.worldDao().deleteMembership(
            sourceWorldId, WorldResourceType.CHAT.name, sourceChatId
        )
        val withoutLink = transfer.previewExport(sourceWorldId)
        assertEquals(0, withoutLink.chats)
        assertEquals(0, withoutLink.messages)
        assertEquals(1, database.backupDao().getChats().size)
        assertEquals("The clock struck thirteen.",
            database.backupDao().getMessages().single().content)
        database.worldDao().insertMembership(
            WorldMembershipEntity(sourceWorldId, WorldResourceType.CHAT.name, sourceChatId)
        )
        assertEquals(1, transfer.previewExport(sourceWorldId).chats)
    }

    @Test fun wrongConfirmationPasswordDoesNotWriteImportedRows() = runBlocking {
        seedWorld()
        val preview = transfer.previewExport(sourceWorldId)
        val output = ByteArrayOutputStream()
        transfer.exportReviewed(preview, output,
            "a secure world password".toCharArray(), false)
        transfer.inspectForImport(ByteArrayInputStream(output.toByteArray()),
            "a secure world password".toCharArray()).use { reviewed ->
            val result = runCatching {
                transfer.importReviewed(reviewed, "wrong password here".toCharArray())
            }
            assertTrue(result.isFailure)
            assertEquals(listOf(sourceWorldId), database.worldDao().getWorlds().map { it.worldId })
            assertEquals(listOf(sourceChatId), database.backupDao().getChats().map { it.chatId })
        }
    }
}
