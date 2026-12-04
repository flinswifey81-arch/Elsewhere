package com.example.phonelab.systems

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import org.json.JSONObject
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class PhoneStoreIntegrationTest {
    @Test fun twoContactsAndTwoPlaythroughsKeepSeparateHistoryAndCarryAcrossChapters() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val phrase = "private office nickname"
        val a = PhoneScope("world","chaptered","lillypad")
        val b = a.copy(campaignId = "alternate")
        val otherPersona = a.copy(personaId = "another-persona")
        val lead = ThreadKey(a,"bakugo")
        val npc = ThreadKey(a,"dispatch")
        val otherLead = ThreadKey(b,"bakugo")

        PhoneStore(context).use { phone ->
            phone.registerContact(lead, ContactRole.LEAD, "Same display name")
            phone.registerContact(npc, ContactRole.NPC, "Same display name")
            phone.registerContact(otherLead, ContactRole.LEAD, "Same display name")
            phone.savePersonaText(lead,"a1",1,"What time?",1)
            phone.saveContactReply(lead,"a2",1,"Eight. $phrase",2)
            phone.savePersonaText(lead,"a3",3,"Are we still on?",3)
            phone.saveContactReply(npc,"n1",1,"Drill starts at nine.",4)
            phone.saveContactReply(otherLead,"a2",1,"Different timeline",5)
            phone.saveContactReply(otherLead,"a2",1,"Different timeline",5)
            assertEquals(setOf("bakugo","dispatch"), phone.contacts(a).map { it.id }.toSet())
            assertEquals(2, phone.history(lead,2,20).size)
            assertEquals(1, phone.history(otherLead,5,20).size)
            assertEquals(listOf("What time?", "Eight. $phrase", "Are we still on?"),
                phone.prepareReply(lead,3,"a3").history.map { it.text })
            assertThrows(IllegalArgumentException::class.java) {
                phone.prepareReply(lead,2,"a3")
            }
            assertThrows(IllegalArgumentException::class.java) {
                phone.saveApproved(lead,"invalid",1,Destination.STORY_MEMORY,"Not allowed",listOf("n1"))
            }
            assertThrows(IllegalArgumentException::class.java) {
                phone.saveApproved(lead,"invalid",1,Destination.STORY_MEMORY,"Not allowed",listOf("a3"))
            }
            val approved = phone.saveApproved(lead,"memory",2,Destination.STORY_MEMORY,"Meet at eight",listOf("a1","a2"))
            assertEquals(approved, phone.saveApproved(lead,"memory",2,Destination.STORY_MEMORY,"Meet at eight",listOf("a1","a2")))
            phone.saveApproved(npc,"memory",2,Destination.STORY_MEMORY,"Drill at nine",listOf("n1"))
            phone.saveApproved(lead,"lore",2,Destination.PLAYTHROUGH_LORE,"There is a rooftop garden",listOf("a2"))
            phone.saveApproved(lead,"draft",2,Destination.WORLD_CANON_DRAFT,"Unreviewed",listOf("a2"))
        }
        PhoneStore(context).use { phone ->
            assertEquals(listOf("Meet at eight"), phone.approvedStoryMemory(a,"bakugo",3))
            assertEquals(listOf("Drill at nine"), phone.approvedStoryMemory(a,"dispatch",3))
            assertEquals(listOf("Meet at eight","Drill at nine"), phone.approvedStoryMemory(a,"lillypad",3))
            assertTrue(phone.approvedStoryMemory(a,"bakugo",1).isEmpty())
            assertTrue(phone.approvedStoryMemory(b,"bakugo",3).isEmpty())
            assertTrue(phone.approvedStoryMemory(otherPersona,"bakugo",3).isEmpty())
            assertEquals(listOf("There is a rooftop garden"), phone.approvedPlaythroughLore(a,3))
            assertTrue(phone.approvedPlaythroughLore(b,3).isEmpty())
            assertEquals("Unreviewed", phone.pendingWorldDrafts(lead,3).single().approvedText)
            assertTrue(phone.editApprovedText(lead,"memory","Meet at the agency at eight"))
            assertEquals(listOf("Meet at the agency at eight"), phone.approvedStoryMemory(a,"bakugo",3))
            assertTrue(phone.removeCarry(lead,"memory"))
            assertTrue(phone.approvedStoryMemory(a,"bakugo",3).isEmpty())
            assertTrue(phone.history(lead,3,20).any { phrase in it.text })
        }
    }

    @Test fun editDeleteAndHistoricalRegenerationStayOnTheExactThreadAndReply() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val lead = ThreadKey(PhoneScope("test-world", "test-campaign", "player"), "lead")
        val sibling = lead.copy(contactId = "other-lead")
        PhoneStore(context).use { phone ->
            for (thread in listOf(lead, sibling)) {
                phone.registerContact(thread, ContactRole.LEAD, "Same display name")
                phone.savePersonaText(thread, "out1", 1, "Can you visit?", 1)
                phone.saveContactReply(thread, "in1", 1, "Original reply", 2)
                phone.savePersonaText(thread, "out2", 2, "Newer text", 3)
                phone.saveContactReply(thread, "in2", 2, "Newer reply", 4)
            }
            val keep = phone.saveApproved(lead, "story", 2, Destination.STORY_MEMORY, "Reviewed independently", listOf("in1"))
            val original = phone.history(lead, 2, 20)
            val ticket = phone.prepareRegeneration(lead, 2, "in1")
            assertEquals(listOf("Can you visit?"), ticket.request.history.map { it.text })
            val first = original.first()
            phone.editMessage(lead, 2, first, "Please come tomorrow.")
            assertThrows(IllegalArgumentException::class.java) { phone.commitRegeneration(lead, 2, ticket, "Stale reply") }
            assertEquals("Original reply", phone.history(lead, 2, 20)[1].text)
            val refreshed = phone.prepareRegeneration(lead, 2, "in1")
            phone.commitRegeneration(lead, 2, refreshed, "Edited exchange")
            val revised = phone.history(lead, 2, 20)
            assertEquals(original.map { it.id }, revised.map { it.id })
            assertEquals(listOf("Please come tomorrow.", "Edited exchange", "Newer text", "Newer reply"), revised.map { it.text })
            assertEquals(original, phone.history(sibling, 2, 20))
            assertThrows(IllegalArgumentException::class.java) { phone.deleteMessage(lead, 1, revised.last()) }
            phone.deleteMessage(lead, 2, revised[0])
            assertThrows(IllegalArgumentException::class.java) { phone.prepareRegeneration(lead, 2, "in1") }
            phone.deleteMessage(lead, 2, revised[1])
            assertEquals(listOf("out2", "in2"), phone.history(lead, 2, 20).map { it.id })
            assertEquals(keep, phone.recentApprovedStoryCarries(lead, 2).single())
            assertThrows(IllegalArgumentException::class.java) {
                phone.saveApproved(lead,"new",2,Destination.STORY_MEMORY,"Cannot save a deleted source",listOf("in1"))
            }
            assertEquals(original, phone.history(sibling, 2, 20))
        }
    }

    @Test fun historyPagesStayScopedAndStableAcrossEqualTimestampsAndDeletedBoundary() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val thread = ThreadKey(PhoneScope("history-pages", "season-1", "player"), "lead")
        val sibling = thread.copy(scope = thread.scope.copy(personaId = "other"))
        PhoneStore(context).use { phone ->
            phone.registerContact(thread, ContactRole.LEAD, "Lead")
            phone.registerContact(sibling, ContactRole.LEAD, "Lead")
            (1..205).forEach { phone.saveContactReply(thread, "row-$it", (it - 1) / 100 + 1, "Text $it", 1L) }
            phone.saveContactReply(sibling, "sibling-row", 1, "Private sibling text", 1L)
            val first = phone.historyPage(thread, 2, 40)
            assertEquals((161..200).map { "row-$it" }, first.messages.map { it.id })
            phone.deleteMessage(thread, 2, first.messages.first())
            assertThrows(IllegalArgumentException::class.java) {
                phone.historyPage(sibling, 2, 40, first.older)
            }
            assertThrows(IllegalArgumentException::class.java) {
                phone.historyPage(thread, 1, 40, first.older)
            }
            val older = mutableListOf<String>()
            var cursor = first.older
            while (cursor != null) {
                val page = phone.historyPage(thread, 2, 40, cursor)
                older.addAll(0, page.messages.map { it.id })
                cursor = page.older
            }
            assertEquals((1..160).map { "row-$it" }, older)
            // Read indicators obey the same exact thread and chapter boundary as history.
            val prior = requireNotNull(phone.visiblePosition(thread, 2, "row-199"))
            val latest = requireNotNull(phone.visiblePosition(thread, 2, "row-200"))
            assertTrue(latest > prior)
            assertNull(phone.visiblePosition(thread, 2, "row-201"))
            assertNull(phone.visiblePosition(thread, 2, "row-161"))
            assertNull(phone.visiblePosition(thread, 2, "sibling-row"))
            assertNull(phone.visibleMessage(thread, 2, "row-201"))
            assertNull(phone.visibleMessage(thread, 2, "row-161"))
            assertNull(phone.visibleMessage(thread, 2, "sibling-row"))
        }
    }

    @Test fun v1TextDataSurvivesUpgradeAndLatestContinuationKeepsItsRealDetails() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val lead = ThreadKey(PhoneScope("migration-world", "campaign", "player"), "casey")
        PhoneStore(context).use { phone ->
            phone.registerContact(lead, ContactRole.LEAD, "Casey")
            phone.savePersonaText(lead, "out-1", 1, "Is there room?", 1)
            phone.saveContactReply(lead, "reply-1", 1, "Yes.", 2)
            // Recreate the old installed schema, not an empty DB or destructive fallback.
            phone.writableDatabase.execSQL("DROP TABLE phone_photo")
            phone.writableDatabase.execSQL("DROP TABLE phone_generation")
            phone.writableDatabase.removeV5FixtureColumns()
            phone.writableDatabase.version = 1
        }
        val details = PhoneGenerationDetails(
            requestedModel = "mock/request", resolvedModel = "mock/resolved", provider = "Provider One",
            promptTokens = 27, completionTokens = 5, totalTokens = 32, reportedCost = 0.0001,
            finishReason = "stop", durationMs = 122
        )
        PhoneStore(context).use { phone ->
            assertNull(phone.generationDetails(lead, 1, "reply-1"))
            assertEquals(listOf("Is there room?", "Yes."), phone.history(lead, 1, 20).map { it.text })
            val continuation = phone.prepareRegeneration(lead, 1, "reply-1", continuation = true)
            assertEquals("Yes.", continuation.request.history[1].text)
            assertTrue(continuation.request.history.last().text.startsWith("[APP DIRECTION]"))
            phone.commitRegeneration(lead, 1, continuation, "Come inside.", details)
            assertEquals(listOf("out-1", "reply-1"), phone.history(lead, 1, 20).map { it.id })
            assertEquals("Yes.\nCome inside.", phone.history(lead, 1, 20).last().text)
            assertEquals(details, phone.generationDetails(lead, 1, "reply-1"))
            phone.savePersonaText(lead, "out-2", 1, "On my way.", 3)
            val previous = phone.prepareRegeneration(lead, 1, "reply-1", continuation = true)
            assertFalse(previous.request.history.any { it.text == "On my way." })
            phone.commitRegeneration(lead, 1, previous, "The door is open.", details)
            val history = phone.history(lead, 1, 20)
            assertEquals("Yes.\nCome inside.\nThe door is open.", history[1].text)
            assertEquals("On my way.", history.last().text)
            assertEquals(details, phone.generationDetails(lead, 1, "reply-1"))
            phone.deleteMessage(lead, 1, phone.history(lead, 1, 20)[1])
            assertNull(phone.generationDetails(lead, 1, "reply-1"))
        }
    }
    @Test fun shippedPhotosStayWithExactMessagesAndOnlyTheVisibleChapter() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val thread = ThreadKey(PhoneScope("photo-world", "photo-campaign", "photo-persona"), "photo-contact")
        val other = thread.copy(contactId = "other-contact")
        val alternate = thread.copy(scope = thread.scope.copy(campaignId = "alternate"))
        val first = Base64.decode(PHOTO_A, Base64.NO_WRAP)
        val second = Base64.decode(PHOTO_B, Base64.NO_WRAP)
        PhoneStore(context).use { phone ->
            for (key in listOf(thread, other, alternate)) phone.registerContact(key, ContactRole.LEAD, "Same name")
            val supplied = first.copyOf()
            phone.savePersonaText(thread, "out", 2, "  ", 10, supplied)
            supplied.fill(0)
            assertNull(phone.readPhoto(thread, 1, "out"))
            assertNull(phone.readPhoto(other, 2, "out"))
            assertNull(phone.readPhoto(alternate, 2, "out"))
            assertArrayEquals(first, phone.readPhoto(thread, 2, "out"))
            assertEquals(PhoneStore.PHOTO_ONLY_TEXT, phone.historyPage(thread, 2, 1).messages.single().text)
            assertTrue(phone.history(thread, 2, 1).single().hasPhoto)
            assertThrows(IllegalArgumentException::class.java) {
                phone.savePersonaText(thread, "out", 2, " ", 10, second)
            }
            assertThrows(IllegalArgumentException::class.java) {
                phone.commitContactReply(thread, "absent", "bad", 2, "Wrong source", 12, photo = second)
            }
            assertNull(phone.visibleMessage(thread, 2, "bad"))
            assertThrows(IllegalArgumentException::class.java) {
                phone.savePersonaText(thread, "bad-file", 2, "Unsupported", 12, ByteArray(100))
            }
            assertNull(phone.visibleMessage(thread, 2, "bad-file"))
            phone.commitContactReply(thread, "out", "in", 2, "Here.", 11, photo = second)
        }
        PhoneStore(context).use { phone ->
            assertArrayEquals(second, phone.readPhoto(thread, 2, "in"))
            val continuation = phone.prepareRegeneration(thread, 2, "in", continuation = true)
            phone.commitRegeneration(thread, 2, continuation, "There's the door.")
            assertArrayEquals(second, phone.readPhoto(thread, 2, "in"))
            val regenerate = phone.prepareRegeneration(thread, 2, "in")
            phone.commitRegeneration(thread, 2, regenerate, "A different answer.")
            assertFalse(phone.visibleMessage(thread, 2, "in")!!.hasPhoto)
            assertNull(phone.readPhoto(thread, 2, "in"))
            phone.deleteMessage(thread, 2, phone.visibleMessage(thread, 2, "out")!!)
            assertNull(phone.readPhoto(thread, 2, "out"))
        }
    }

    @Test fun v2UpgradeAndLogicalPhotoArchivesRoundTripAndRejectUnrelatedRows() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val thread = ThreadKey(PhoneScope("photo-v2", "camera", "lens"), "contact")
        val photo = Base64.decode(PHOTO_A, Base64.NO_WRAP)
        PhoneStore(context).use { phone ->
            phone.registerContact(thread, ContactRole.LEAD, "Camera")
            phone.savePersonaText(thread, "legacy", 1, "Existing V2 text", 1)
            phone.writableDatabase.execSQL("DROP TABLE phone_photo")
            phone.writableDatabase.makeLegacyGenerationSchema()
            phone.writableDatabase.removeV5FixtureColumns()
            phone.writableDatabase.version = 2
        }
        PhoneStore(context).use { phone ->
            assertEquals("Existing V2 text", phone.history(thread, 1, 1).single().text)
            assertFalse(phone.history(thread, 1, 1).single().hasPhoto)
            phone.savePersonaText(thread, "photo", 2, "New V3 text", 2, photo)
            val exported = phone.exportBackupRows { it == thread }
            assertEquals(1, exported.getJSONArray("phone_photo").length())
            phone.validateBackupRows(exported) { it == thread }
            val wrong = JSONObject(exported.toString())
            wrong.getJSONArray("phone_photo").getJSONObject(0).put("contact", "other-contact")
            assertThrows(IllegalArgumentException::class.java) { phone.validateBackupRows(wrong) { true } }
            val legacy = JSONObject(exported.toString()).apply { remove("phone_photo") }
            phone.replaceBackupRows(legacy) { it == thread }
            assertNull(phone.readPhoto(thread, 2, "photo"))
            assertThrows(IllegalArgumentException::class.java) {
                phone.importWorldRows(JSONObject(exported.toString()), emptySet())
            }
            phone.replaceBackupRows(exported) { it == thread }
            assertArrayEquals(photo, phone.readPhoto(thread, 2, "photo"))
            val mismatched = JSONObject(exported.toString())
            mismatched.getJSONArray("phone_photo").getJSONObject(0).put("message", "unknown")
            assertThrows(IllegalArgumentException::class.java) { phone.replaceBackupRows(mismatched) { true } }
            assertArrayEquals(photo, phone.readPhoto(thread, 2, "photo"))
        }
    }

    @Test fun committedReplyPairIsAtomicAndReplaysEachBubbleWithoutChangingItsNeighbor() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val key = ThreadKey(PhoneScope("pair-world", "pair-campaign", "persona"), "lead")
        val photo = Base64.decode(PHOTO_A, Base64.DEFAULT)
        val details = PhoneGenerationDetails(requestedModel = "test/model", completionTokens = 17)
        PhoneStore(context).use { phone ->
            phone.registerContact(key, ContactRole.LEAD, "Lead")
            phone.savePersonaText(key, "old", 1, "Earlier", 1)
            phone.saveContactReply(key, "id-taken", 1, "Existing ID", 2)
            phone.savePersonaText(key, "source", 2, "Any plans?", 3)
            val expected = phone.prepareReply(key, 2, "source")
            assertThrows(IllegalArgumentException::class.java) {
                phone.commitContactReply(key, "source", "first", 2, "Yep", 4, expected, details, photo, "Later", "id-taken")
            }
            assertEquals(listOf("old", "id-taken", "source"), phone.history(key, 2, 20).map { it.id })
            assertNull(phone.readPhoto(key, 2, "first"))
            // Fail after first message, details and photo were inserted to check actual rollback.
            phone.writableDatabase.execSQL(
                "CREATE TRIGGER fail_second BEFORE INSERT ON phone_text WHEN NEW.id='second' " +
                    "BEGIN SELECT RAISE(ABORT, 'injected second insert failure'); END"
            )
            try {
                assertThrows(android.database.sqlite.SQLiteConstraintException::class.java) {
                    phone.commitContactReply(key, "source", "first", 2, "Yep", 4, expected, details, photo, "Later", "second")
                }
            } finally {
                phone.writableDatabase.execSQL("DROP TRIGGER fail_second")
            }
            assertEquals(listOf("old", "id-taken", "source"), phone.history(key, 2, 20).map { it.id })
            assertNull(phone.generationDetails(key, 2, "first"))
            assertNull(phone.readPhoto(key, 2, "first"))
            repeat(2) {
                phone.commitContactReply(key, "source", "first", 2, "Yep", 4, expected, details, photo, "Later", "second")
            }
            assertThrows(IllegalArgumentException::class.java) {
                phone.commitContactReply(key, "source", "first", 2, "Yep", 4, expected, details, photo)
            }
            val (first, second) = phone.history(key, 2, 2)
            assertEquals(listOf("first", "second"), listOf(first.id, second.id))
            assertEquals(listOf(Speaker.CONTACT, Speaker.CONTACT), listOf(first.speaker, second.speaker))
            assertArrayEquals(photo, phone.readPhoto(key, 2, first.id))
            assertNull(phone.readPhoto(key, 2, second.id))
            assertEquals(details, phone.generationDetails(key, 2, first.id))
            assertEquals(details, phone.generationDetails(key, 2, second.id))
            val firstTicket = phone.prepareRegeneration(key, 2, first.id)
            assertEquals("source", firstTicket.originalPersonaText?.id)
            assertFalse(firstTicket.request.history.any { it.sourceMessageId == second.id })
            val secondTicket = phone.prepareRegeneration(key, 2, second.id)
            assertEquals("source", secondTicket.originalPersonaText?.id)
            assertEquals(first.id, secondTicket.precedingBubble?.id)
            assertEquals(first.id, secondTicket.request.history.dropLast(1).last().sourceMessageId)
            assertTrue(secondTicket.request.history.last().text.contains("second bubble"))
            phone.commitRegeneration(key, 2, secondTicket, "After dinner", details.copy(totalTokens = 9))
            val edited = requireNotNull(phone.visibleMessage(key, 2, second.id))
            assertEquals("After dinner", edited.text)
            assertEquals(first, phone.visibleMessage(key, 2, first.id))
            assertEquals(details, phone.generationDetails(key, 2, first.id))
            assertEquals(9, phone.generationDetails(key, 2, second.id)?.totalTokens)
            assertTrue(phone.canRegenerate(key, 2, "id-taken"))
            phone.editMessage(key, 2, edited, "Tomorrow")
            phone.deleteMessage(key, 2, phone.history(key, 2, 1).single())
            assertEquals(first, phone.history(key, 2, 1).single())
            assertTrue(phone.canRegenerate(key, 2, first.id))
            assertFalse(phone.canRegenerate(key, 2, second.id))
            assertTrue(phone.prepareRegeneration(key, 2, first.id, true).continuation)
            phone.replaceBackupRows(phone.exportBackupRows { it == key }) { it == key }
            assertEquals(first, phone.history(key, 2, 1).single())
            assertTrue(phone.canRegenerate(key, 2, first.id))
            assertFalse(phone.canRegenerate(key, 2, second.id))
        }
    }

    @Test fun autonomousAppendUsesExactLiveTipIncludingEmptyAndNeverInventsPersonaSource() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val key = ThreadKey(PhoneScope("autonomous-world", "campaign", "persona"), "lead")
        val sibling = key.copy(contactId = "sibling")
        PhoneStore(context).use { phone ->
            phone.registerContact(key, ContactRole.LEAD, "Same name")
            phone.registerContact(sibling, ContactRole.LEAD, "Same name")
            phone.saveContactReply(sibling, "first", 1, "This belongs to a different contact.", 1)
            assertThrows(IllegalArgumentException::class.java) {
                phone.commitInitiatedContact(key, phone.history(sibling, 1, 1).single(), "first", 1, "Wrong tip", 1)
            }
            phone.commitInitiatedContact(key, null, "first", 1, "Hey there", 1, secondText = "You around?", secondReplyId = "second")
            assertEquals(listOf("first", "second"), phone.history(key, 1, 20).map { it.id })
            val first = phone.prepareRegeneration(key, 1, "first")
            assertTrue(first.initiated)
            assertNull(first.originalPersonaText)
            assertTrue(first.request.history.single().text.contains("not a Persona message"))
            val second = phone.prepareRegeneration(key, 1, "second", continuation = true)
            assertTrue(second.initiated)
            assertNull(second.originalPersonaText)
            assertEquals(listOf("first", "second"), second.request.history.mapNotNull { it.sourceMessageId })
            phone.commitRegeneration(key, 1, second, "No pressure.")
            assertEquals(listOf("Hey there", "You around?\nNo pressure."), phone.history(key, 1, 20).map { it.text })
            assertTrue(phone.history(key, 1, 20).none { it.speaker == Speaker.PERSONA })
            val tip = phone.history(key, 1, 1).single()
            assertThrows(IllegalArgumentException::class.java) {
                phone.commitInitiatedContact(key, tip, "collision-test", 2, "Not written", 2,
                    secondText = "ID taken", secondReplyId = "first")
            }
            assertEquals(tip, phone.history(key, 2, 1).single())
            phone.savePersonaText(key, "out", 2, "I'm here", 2)
            val outgoing = phone.history(key, 2, 1).single()
            assertThrows(IllegalArgumentException::class.java) {
                phone.commitInitiatedContact(key, tip, "late", 1, "Old chapter", 2)
            }
            assertThrows(IllegalArgumentException::class.java) {
                phone.commitInitiatedContact(key, outgoing, "not-a-reply", 2, "Still pending", 2)
            }
            val pending = phone.prepareReply(key, 2, "out")
            assertEquals(listOf(PhoneTextRequest.Role.ASSISTANT, PhoneTextRequest.Role.ASSISTANT, PhoneTextRequest.Role.USER),
                pending.history.map { it.role })
            phone.commitContactReply(key, "out", "ordinary", 2, "Good", 3, pending)
            val matched = phone.history(key, 2, 1).single()
            phone.commitInitiatedContact(key, matched, "follow-up", 2, "One more thing", 4)
            assertTrue(phone.canRegenerate(key, 2, "ordinary"))
            val followUp = phone.prepareRegeneration(key, 2, "follow-up")
            assertTrue(followUp.initiated)
            assertNull(followUp.originalPersonaText)
            assertTrue(followUp.request.history.none { it.text == "This belongs to a different contact." })
            assertEquals("This belongs to a different contact.", phone.history(sibling, 2, 1).single().text)
        }
    }

    @Test fun v4MigratesShippedDoubleTextAndFailsClosedAfterOriginalDeletion() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val key = ThreadKey(PhoneScope("legacy-replay-world", "campaign", "persona"), "lead")
        val meta = PhoneGenerationDetails(requestedModel = "mock/model", totalTokens = 8)
        PhoneStore(context).use { phone ->
            phone.registerContact(key, ContactRole.LEAD, "Lead")
            phone.savePersonaText(key, "source", 1, "Original text", 1)
            phone.commitContactReply(key, "source", "generated", 1, "First", 2, details = meta,
                secondText = "Second", secondReplyId = "generated-2")
            phone.commitInitiatedContact(key, phone.history(key, 1, 1).single(), "initiative", 1, "Check-in", 3, meta)
            phone.writableDatabase.removeV5FixtureColumns()
            phone.writableDatabase.version = 4
        }
        PhoneStore(context).use { phone ->
            val ticket = phone.prepareRegeneration(key, 1, "generated-2")
            assertEquals("source", ticket.originalPersonaText?.id)
            assertFalse(ticket.request.history.any { it.sourceMessageId == "initiative" })
            assertTrue(phone.prepareRegeneration(key, 1, "initiative").initiated)
            assertEquals(meta, phone.generationDetails(key, 1, "initiative"))
            phone.deleteMessage(key, 1, requireNotNull(phone.visibleMessage(key, 1, "source")))
            assertFalse(phone.canRegenerate(key, 1, "generated"))
            assertFalse(phone.canRegenerate(key, 1, "generated-2"))
            assertTrue(phone.canRegenerate(key, 1, "initiative"))
        }
    }

    @Test fun corruptedReplayProvenanceCannotAttachAnUnrelatedSourceDuringRestore() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val key = ThreadKey(PhoneScope("replay-archive", "campaign", "persona"), "lead")
        PhoneStore(context).use { phone ->
            phone.registerContact(key, ContactRole.LEAD, "Lead")
            phone.savePersonaText(key, "source", 1, "Original", 1)
            phone.commitContactReply(key, "source", "reply", 1, "First", 2,
                secondText = "Second", secondReplyId = "another-bubble")
            val before = phone.history(key, 1, 5)
            val corrupt = JSONObject(phone.exportBackupRows { it == key }.toString())
            corrupt.getJSONArray("phone_text").getJSONObject(2).put("replay_previous", "missing")
            assertThrows(IllegalArgumentException::class.java) { phone.replaceBackupRows(corrupt) { it == key } }
            assertEquals(before, phone.history(key, 1, 5))
            assertEquals("reply", phone.prepareRegeneration(key, 1, "another-bubble").precedingBubble?.id)
        }
    }

    @Test fun v3AttachmentMigrationPreservesScopedMessageAndGenerationIdentity() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val thread = ThreadKey(PhoneScope("photo-v3", "campaign", "player"), "lead")
        val photos = listOf(PHOTO_A, PHOTO_B).map { Base64.decode(it, Base64.NO_WRAP) }
        val details = PhoneGenerationDetails(requestedModel = "fixture/model", totalTokens = 31)
        PhoneStore(context).use { phone ->
            phone.registerContact(thread, ContactRole.LEAD, "Lead")
            phone.savePersonaText(thread, "out", 2, "", 70, photos[0])
            phone.commitContactReply(thread, "out", "in", 2, "Old reply", 71, details = details, photo = photos[1])
            phone.writableDatabase.apply {
                makeLegacyGenerationSchema()
                execSQL("ALTER TABLE phone_photo RENAME TO photo_fixture_v4")
                execSQL("CREATE TABLE phone_photo (world TEXT NOT NULL,campaign TEXT NOT NULL,persona TEXT NOT NULL," +
                    "contact TEXT NOT NULL,message TEXT NOT NULL,jpeg BLOB NOT NULL CHECK(length(jpeg) BETWEEN 1 AND 262144)," +
                    "PRIMARY KEY(world,campaign,persona,contact,message),FOREIGN KEY(world,campaign,persona,contact,message) " +
                    "REFERENCES phone_text(world,campaign,persona,contact,id) ON DELETE CASCADE)")
                execSQL("INSERT INTO phone_photo SELECT world,campaign,persona,contact,message,jpeg FROM photo_fixture_v4")
                execSQL("DROP TABLE photo_fixture_v4")
                removeV5FixtureColumns()
                version = 3
            }
        }
        PhoneStore(context).use { phone ->
            assertEquals(5, phone.writableDatabase.version)
            assertEquals(emptyList<PhoneMessage>(), phone.history(thread, 1, 100))
            val messages = phone.history(thread, 2, 100)
            assertEquals(listOf("out", "in"), messages.map { it.id })
            assertEquals(listOf(Speaker.PERSONA, Speaker.CONTACT), messages.map { it.speaker })
            assertEquals(listOf(70L, 71L), messages.map { it.timestamp })
            assertEquals(listOf(1, 1), messages.map { it.attachmentCount })
            assertEquals(details, phone.generationDetails(thread, 2, "in"))
            for ((index, message) in messages.withIndex()) {
                val attachment = phone.readPhotos(thread, 2, message.id).single()
                assertEquals(0, attachment.position)
                assertArrayEquals(photos[index], phone.readPhoto(thread, 2, message.id, attachment.id))
            }
            val legacy = phone.exportBackupRows { it == thread }.apply {
                getJSONArray("phone_photo").let { rows -> repeat(rows.length()) { index ->
                    rows.getJSONObject(index).apply { remove("attachment"); remove("position") }
                } }
                getJSONArray("phone_generation").getJSONObject(0).apply {
                    remove("current_images"); remove("historical_images")
                }
            }
            phone.replaceBackupRows(legacy) { it == thread }
            assertArrayEquals(photos[0], phone.readPhotos(thread, 2, "out").single().jpeg)
            assertEquals(details, phone.generationDetails(thread, 2, "in"))
        }
    }

    @Test fun multiPhotoRowsKeepOrderAcrossIdempotentRetryReopenEditAndReplay() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val thread = ThreadKey(PhoneScope("multi-photo", "campaign", "player"), "lead")
        val siblings = listOf(
            thread.copy(contactId = "other-lead"),
            thread.copy(scope = thread.scope.copy(personaId = "other-persona")),
            thread.copy(scope = thread.scope.copy(campaignId = "other-story"))
        )
        val a = Base64.decode(PHOTO_A, Base64.NO_WRAP)
        val b = Base64.decode(PHOTO_B, Base64.NO_WRAP)
        val ordered = listOf(a, b, b, a)
        lateinit var ids: List<String>
        PhoneStore(context).use { phone ->
            (siblings + thread).forEach { phone.registerContact(it, ContactRole.LEAD, "Same name") }
            for (count in 1..4) {
                val body = if (count % 2 == 0) "" else "Shared caption #${count}"
                phone.savePersonaText(thread, "out-$count", 2, body, count.toLong(), ordered.take(count))
                val current = phone.prepareReply(thread, 2, "out-$count").history.last()
                assertEquals(count, current.attachmentCount)
                assertEquals(if (body.isEmpty()) "Photo" else body, current.text)
            }
            assertEquals(4, phone.previewReply(thread, 2, "Lead", "", 4).history.last().attachmentCount)
            assertThrows(IllegalArgumentException::class.java) {
                phone.savePersonaText(thread, "too-many", 2, "", 5, ordered + b)
            }
            assertNull(phone.visibleMessage(thread, 2, "too-many"))
            ids = phone.readPhotos(thread, 2, "out-4").map { it.id }
            phone.savePersonaText(thread, "out-4", 2, "", 4, ordered.map { it.copyOf() })
            assertEquals(ids, phone.readPhotos(thread, 2, "out-4").map { it.id })
            assertEquals(4, ids.distinct().size)
            assertThrows(IllegalArgumentException::class.java) {
                phone.savePersonaText(thread, "out-4", 2, "", 4, ordered.reversed().drop(1) + b)
            }
            phone.readPhotos(thread, 2, "out-4").first().jpeg.fill(0)
            assertArrayEquals(a, phone.readPhoto(thread, 2, "out-4", ids[0]))
            assertTrue(phone.readPhotos(thread, 1, "out-4").isEmpty())
            assertTrue(siblings.all { phone.readPhoto(it, 2, "out-4", ids[0]) == null })
            phone.commitContactReply(thread, "out-4", "reply", 2, "Got them.", 5,
                details = PhoneGenerationDetails(currentImageCount = 4, historicalImageCount = 0))
            phone.savePersonaText(thread, "future", 3, "", 6, listOf(b))
        }
        PhoneStore(context).use { phone ->
            val saved = phone.readPhotos(thread, 2, "out-4")
            assertEquals(ids, saved.map { it.id })
            assertEquals((0..3).toList(), saved.map { it.position })
            saved.forEachIndexed { index, attachment -> assertArrayEquals(ordered[index], attachment.jpeg) }
            phone.editMessage(thread, 2, phone.visibleMessage(thread, 2, "out-4")!!, "A new caption")
            assertEquals(ids, phone.readPhotos(thread, 2, "out-4").map { it.id })
            phone.editMessage(thread, 2, phone.visibleMessage(thread, 2, "out-4")!!, " ")
            assertEquals(PhoneStore.PHOTO_ONLY_TEXT, phone.visibleMessage(thread, 2, "out-4")!!.text)
            assertEquals(ids, phone.readPhotos(thread, 2, "out-4").map { it.id })
            assertThrows(IllegalArgumentException::class.java) {
                phone.editMessage(thread, 2, phone.visibleMessage(thread, 2, "reply")!!, "")
            }
            assertEquals("Got them.", phone.visibleMessage(thread, 2, "reply")!!.text)
            assertEquals(4, phone.generationDetails(thread, 2, "reply")!!.currentImageCount)
            val replay = phone.prepareRegeneration(thread, 3, "reply")
            assertEquals("out-4", replay.request.history.last().sourceMessageId)
            assertEquals(4, replay.request.history.last().attachmentCount)
            assertFalse(replay.request.history.any { it.sourceMessageId == "future" })
            phone.commitRegeneration(thread, 3, replay, "Replayed")
            val continuation = phone.prepareRegeneration(thread, 3, "reply", continuation = true)
            assertTrue(continuation.request.history.any { it.sourceMessageId == "out-4" && it.attachmentCount == 4 })
            assertFalse(continuation.request.history.any { it.sourceMessageId == "future" })
            phone.commitRegeneration(thread, 3, continuation, "Continued")
            assertEquals(ids, phone.readPhotos(thread, 2, "out-4").map { it.id })
            phone.deleteMessage(thread, 2, phone.visibleMessage(thread, 2, "out-4")!!)
            assertTrue(phone.readPhotos(thread, 2, "out-4").isEmpty())
            assertEquals(3, phone.readPhotos(thread, 2, "out-3").size)
        }
    }

    @Test fun attachmentPagingAndArchivePreserveEachPhotoAndRejectOrderGapsAtomically() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val thread = ThreadKey(PhoneScope("multi-archive", "campaign", "player"), "lead")
        val photo = Base64.decode(PHOTO_A, Base64.NO_WRAP)
        PhoneStore(context).use { phone ->
            phone.registerContact(thread, ContactRole.LEAD, "Lead")
            phone.savePersonaText(thread, "older", 1, "", 12, List(4) { photo })
            phone.savePersonaText(thread, "newer", 2, "", 12, List(3) { photo })
            val first = phone.visiblePhotosPage(thread, 2, Speaker.PERSONA, 2)
            val expected = listOf("newer:0", "newer:1", "newer:2", "older:0", "older:1", "older:2", "older:3")
            fun label(p: PhoneStore.VisiblePhoto) = "${p.messageId}:${p.position}"
            assertEquals(expected.take(2), first.photos.map(::label))
            assertEquals(expected.drop(1), phone.visiblePhotosPage(thread, 2, Speaker.PERSONA, 10,
                first.photos.first().cursorAfter).photos.map(::label))
            assertThrows(IllegalArgumentException::class.java) {
                phone.visiblePhotosPage(thread, 1, Speaker.PERSONA, 2, first.older)
            }
            val archive = phone.exportBackupRows { it == thread }
            val ids = phone.visiblePhotos(thread, 2, Speaker.PERSONA, 10).map { it.attachmentId }
            phone.replaceBackupRows(archive) { it == thread }
            val restored = phone.visiblePhotos(thread, 2, Speaker.PERSONA, 10)
            assertEquals(expected, restored.map(::label))
            assertEquals(ids, restored.map { it.attachmentId })
            val broken = JSONObject(archive.toString()).apply {
                val rows = getJSONArray("phone_photo")
                val missing = (0 until rows.length()).first {
                    val row = rows.getJSONObject(it)
                    row.getString("message") == "newer" && row.getInt("position") == 0
                }
                rows.remove(missing)
            }
            assertThrows(IllegalArgumentException::class.java) { phone.replaceBackupRows(broken) { true } }
            assertEquals(ids, phone.visiblePhotos(thread, 2, Speaker.PERSONA, 10).map { it.attachmentId })
            phone.deleteMessage(thread, 2, phone.visibleMessage(thread, 2, "newer")!!)
            assertEquals(expected.drop(3), phone.visiblePhotosPage(thread, 2, Speaker.PERSONA, 10,
                first.older).photos.map(::label))
        }
    }

    private fun SQLiteDatabase.removeV5FixtureColumns() {
        listOf("phone_group_photo", "phone_group_delivery", "phone_group_text", "phone_group_member", "phone_group")
            .forEach { execSQL("DROP TABLE IF EXISTS $it") }
        // Robolectric's legacy SQLite does not support ALTER TABLE ... DROP COLUMN.
        // Rebuild the old table with constraints temporarily disabled and retain exact row IDs.
        setForeignKeyConstraintsEnabled(false)
        try {
            val fields = "seq,world,campaign,persona,contact,id,chapter,speaker,body,stamp"
            execSQL("CREATE TEMP TABLE legacy_phone_text AS SELECT $fields FROM phone_text")
            execSQL("DROP TABLE phone_text")
            execSQL("CREATE TABLE phone_text (seq INTEGER PRIMARY KEY AUTOINCREMENT,world TEXT NOT NULL," +
                "campaign TEXT NOT NULL,persona TEXT NOT NULL,contact TEXT NOT NULL,id TEXT NOT NULL," +
                "chapter INTEGER NOT NULL CHECK(chapter>=1),speaker TEXT NOT NULL CHECK(speaker IN ('PERSONA','CONTACT'))," +
                "body TEXT NOT NULL,stamp INTEGER NOT NULL,UNIQUE(world,campaign,persona,contact,id)," +
                "FOREIGN KEY(world,campaign,persona,contact) REFERENCES phone_contact(world,campaign,persona,contact) ON DELETE CASCADE)")
            execSQL("CREATE INDEX phone_timeline ON phone_text(world,campaign,persona,contact,chapter,seq)")
            execSQL("INSERT INTO phone_text($fields) SELECT $fields FROM legacy_phone_text")
            execSQL("DROP TABLE legacy_phone_text")
        } finally {
            setForeignKeyConstraintsEnabled(true)
        }
    }

    private fun SQLiteDatabase.makeLegacyGenerationSchema() {
        execSQL("ALTER TABLE phone_generation RENAME TO generation_fixture_v4")
        execSQL("CREATE TABLE phone_generation (world TEXT NOT NULL,campaign TEXT NOT NULL,persona TEXT NOT NULL," +
            "contact TEXT NOT NULL,message TEXT NOT NULL,requested TEXT,resolved TEXT,provider TEXT,prompt INTEGER,completion INTEGER," +
            "total INTEGER,reasoning INTEGER,cached INTEGER,cost REAL,finish TEXT,duration INTEGER," +
            "PRIMARY KEY(world,campaign,persona,contact,message),FOREIGN KEY(world,campaign,persona,contact,message) " +
            "REFERENCES phone_text(world,campaign,persona,contact,id) ON DELETE CASCADE)")
        execSQL("INSERT INTO phone_generation SELECT world,campaign,persona,contact,message,requested,resolved,provider," +
            "prompt,completion,total,reasoning,cached,cost,finish,duration FROM generation_fixture_v4")
        execSQL("DROP TABLE generation_fixture_v4")
    }

    private companion object {
        const val PHOTO_A = "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/wAALCAAEAAQBAREA/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/9oACAEBAAA/APJ6/9k="
        const val PHOTO_B = "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/wAALCAAEAAQBAREA/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/9oACAEBAAA/AOPr/9k="
    }

}
