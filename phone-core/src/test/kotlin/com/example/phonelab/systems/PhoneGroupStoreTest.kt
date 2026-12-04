package com.example.phonelab.systems

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhoneGroupStoreTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val scope = GroupScope("story", "persona")
    private val first = GroupParticipant("character:a", ContactRole.LEAD, "Alex")
    private val second = GroupParticipant("npc:b", ContactRole.NPC, "Alex")
    private val late = GroupParticipant("npc:c", ContactRole.NPC, "Cam")
    private val p = GroupProvenance(1, "selected-branch", "story-turn-1")

    @Test fun newMembersKnowOnlyTheirDeliveriesAndExplicitShares() {
        PhoneStore(context).use { phone ->
            val store = phone.groups
            val key = store.create(scope, "group", "Team", listOf(first, second), p, 1).key
            store.savePersona(key, p, "before", "Player", "The launch code is blue.", 2)
            store.setParticipants(key, p, listOf(first, late), 3)
            val next = p.copy(storyAnchorId = "story-turn-2")
            store.savePersona(key, next, "ask", "Player", "Checking in?", 4)
            val text = store.prepareReply(key, next, late.id, "ask")
            assertEquals(listOf("ask"), text.request.history.map { it.sourceMessageId })
            assertThrows(IllegalArgumentException::class.java) {
                store.prepareReply(key, next, second.id, "ask")
            }
            assertEquals(listOf(true, true, false, true), store.membershipHistory(key, p).map { it.joined })
            assertTrue(store.shareEarlierMessage(key, p, "before", late.id, 5))
            assertFalse(store.shareEarlierMessage(key, p, "before", late.id, 6))
            assertEquals(listOf("before", "ask"), store.prepareReply(key, next, late.id, "ask").request.history.map { it.sourceMessageId })
            assertThrows(IllegalArgumentException::class.java) { store.commitReply(text, "stale", "Hi", 7) }
            assertEquals(listOf("before", "ask"), store.historyPage(key, next, 10).messages.map { it.message.id })
        }
    }

    @Test fun repeatedSpeakerRequestsAndHistoricalActionsProtectOriginalSourceAndExcludeFuture() {
        PhoneStore(context).use { phone ->
            val store = phone.groups
            val key = store.create(scope, "group", "Team", listOf(first, second), p, 1).key
            store.savePersona(key, p, "ask", "Player", "Ready?", 2)
            store.commitReply(store.prepareReply(key, p, first.id, "ask"), "one", "Yes", 3,
                PhoneGenerationDetails(promptTokens = 22), "Heading over", "two")
            val next = p.copy(storyAnchorId = "story-turn-2")
            val forSecond = store.prepareReply(key, next, second.id, "ask")
            assertEquals(listOf("one", "two", "ask"), forSecond.request.history.map { it.sourceMessageId })
            assertTrue(forSecond.request.history[0].text.contains("[Alex] Yes"))
            assertEquals(PhoneTextRequest.Role.USER, forSecond.request.history[0].role)
            store.commitReply(forSecond, "npc", "Not yet", 4)
            store.setParticipants(key, p, listOf(first, second, late), 5)
            store.savePersona(key, p, "future", "Player", "Future plan", 6)
            val replay = store.prepareReply(key, p, first.id, "ask", "two", continuation = true)
            assertEquals(p, replay.cutoff)
            assertEquals(listOf("ask", "two", null), replay.request.history.map { it.sourceMessageId })
            store.commitReply(replay, "two", "now", 7)
            assertEquals("Heading over\nnow", store.message(key, p, "two")!!.message.text)
            assertEquals("Yes", store.message(key, p, "one")!!.message.text)
            assertEquals(22, store.generationDetails(key, p, "one")!!.promptTokens)
            assertEquals(second.id, store.message(key, p, "npc")!!.senderId)
            val editedSource = store.message(key, p, "ask")!!
            store.editMessage(key, p, editedSource, "New words")
            assertThrows(IllegalArgumentException::class.java) { store.prepareReply(key, p, first.id, "ask", "one") }
        }
    }

    @Test fun retryUsesTheOriginalRecipientsAndDoesNotGiveNewMembersHistoricalText() {
        PhoneStore(context).use { phone ->
            val store = phone.groups
            val key = store.create(scope, "group", "Team", listOf(first, second), p, 1).key
            store.savePersona(key, p, "old", "Player", "Original", 2)
            store.commitReply(store.prepareReply(key, p, second.id, "old"), "earlier-reply", "Reply after source", 3)
            val next = p.copy(chapter = 2, storyAnchorId = "future-story-turn")
            store.setParticipants(key, next, listOf(first, late), 4)
            store.savePersona(key, next, "future", "Player", "Later", 5)
            assertTrue(store.shareEarlierMessage(key, next, "old", late.id, 6))
            assertThrows(IllegalArgumentException::class.java) { store.prepareReply(key, next, late.id, "old", retry = true) }
            val retry = store.prepareReply(key, next, first.id, "old", retry = true)
            assertEquals(p, retry.cutoff)
            assertEquals(listOf("old"), retry.request.history.map { it.sourceMessageId })
            val result = store.commitReply(retry, "retried", "Retry reply", 7)
            assertEquals(setOf(first.id), result.recipients)
            assertEquals(next, result.provenance)
            val historical = store.prepareReply(key, next, first.id, "old", "retried")
            assertEquals(p, historical.cutoff)
            assertEquals(listOf("old"), historical.request.history.map { it.sourceMessageId })
            assertFalse(store.prepareReply(key, next, late.id, "future").eligible.any { it.message.id == "retried" })
            store.validateBackupRows(store.exportBackupRows { it == scope }) { it == scope }
        }
    }

    @Test fun fourAttachmentsGroupAndDraftStayLocalAcrossPaginationAndReopen() {
        val bytes = listOf(0xff000001, 0xff000020, 0xff000400, 0xff004000).map {
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(it.toInt()) }.let { image ->
                ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.JPEG, 95, it); image.recycle() }.toByteArray()
            }
        }
        lateinit var key: PhoneGroupKey
        PhoneStore(context).use { phone ->
            val store = phone.groups
            key = store.create(scope, "group", "Team", listOf(first, second), p, 1).key
            val preview = store.previewReply(key, p, first.id, "draft", "Player", "", 4)
            assertEquals(4, preview.request.history.single().attachmentCount)
            assertEquals(PhoneStore.PHOTO_ONLY_TEXT, preview.source.message.text)
            assertTrue(store.historyPage(key, p, 10).messages.isEmpty())
            val sent = store.savePersona(key, p, "photos", "Player", "", 2, bytes)
            assertEquals(sent, store.savePersona(key, p, "photos", "Player", "", 2, bytes))
            store.savePersona(key, p, "after", "Player", "Done", 3)
            val last = store.historyPage(key, p, 1)
            assertEquals("after", last.messages.single().message.id)
            assertEquals("photos", store.historyPage(key, p, 1, last.older).messages.single().message.id)
            assertThrows(IllegalArgumentException::class.java) {
                store.historyPage(key.copy(scope = scope.copy(personaId = "another")), p, 1, last.older)
            }
            assertTrue(store.historyPage(key, p.copy(branchId = "different"), 10).messages.isEmpty())
            store.editMessage(key, p, sent, "Image caption")
        }
        PhoneStore(context).use { phone ->
            val store = phone.groups
            assertEquals("Image caption", store.message(key, p, "photos")!!.message.text)
            val stored = store.photos(key, p, "photos")
            assertEquals((0..3).toList(), stored.map { it.position })
            assertEquals(4, stored.map { it.id }.toSet().size)
            stored.forEachIndexed { i, photo -> assertArrayEquals(bytes[i], photo.jpeg) }
            assertEquals(4, store.recentPhotos(key, p, Speaker.PERSONA, 8).size)
            val top = store.photosPage(key, p, Speaker.PERSONA, 2, includeBytes = false)
            assertEquals(listOf(3, 2), top.photos.map { it.attachment.position })
            assertTrue(top.photos.all { it.attachment.jpeg.isEmpty() })
            assertSame(top.photos.last().cursorAfter, top.older)
            val older = store.photosPage(key, p, Speaker.PERSONA, 2, top.older)
            assertEquals(listOf(1, 0), older.photos.map { it.attachment.position })
            assertArrayEquals(bytes[3], store.photo(key, p, "photos", top.photos.first().attachment.id))
            store.deleteMessage(key, p, store.message(key, p, "photos")!!)
            assertTrue(store.photos(key, p, "photos").isEmpty())
            assertEquals("Done", store.message(key, p, "after")!!.message.text)
        }
    }

    @Test fun backupsCheckOwnershipAndMembershipAndRollBackRejectedRestore() {
        PhoneStore(context).use { phone ->
            val store = phone.groups
            val key = store.create(scope, "group", "Team", listOf(first, second), p, 1).key
            val separate = store.create(scope.copy(storyId = "other-story"), "group", "Other", listOf(first, second), p, 2).key
            val direct = ThreadKey(PhoneScope("world", "campaign", scope.personaId), first.id)
            phone.registerContact(direct, first.role, first.name)
            phone.savePersonaText(direct, "private", 1, "private one-to-one", 3)
            store.savePersona(key, p, "ask", "Player", "Are you here?", 4)
            store.commitReply(store.prepareReply(key, p, first.id, "ask"), "reply", "Yes", 5)
            assertEquals(1, store.unreadCount(key, p))
            store.acknowledgeRead(key, p)
            val backup = store.exportBackupRows { it == scope }
            assertFalse(backup.toString().contains("private one-to-one"))
            store.validateBackupRows(backup) { it == scope }
            assertThrows(IllegalArgumentException::class.java) { store.validateBackupRows(backup) { false } }
            val corrupt = org.json.JSONObject(backup.toString())
            corrupt.getJSONArray("deliveries").getJSONObject(0).put("recipient", "unknown")
            assertThrows(IllegalArgumentException::class.java) { store.replaceBackupRows(corrupt) { it == scope } }
            assertNotNull(store.get(separate, p))
            assertEquals(0, store.unreadCount(key, p))
            store.deleteStory(scope.storyId)
            store.importBackupRows(backup) { it == scope }
            assertNotNull(store.message(key, p, "reply"))
            assertEquals(0, store.unreadCount(key, p))
            assertNotNull(store.get(separate, p))
            assertEquals("private one-to-one", phone.history(direct, 1, 1).single().text)
        }
    }
}
