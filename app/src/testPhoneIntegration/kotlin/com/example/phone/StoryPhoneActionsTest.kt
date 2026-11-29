package com.example.phone

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.model.*
import com.example.domain.repository.CampaignRepository
import com.example.domain.repository.WorldRepository
import com.example.phonelab.PulseGeneratedBatch
import com.example.phonelab.systems.ContactRole
import com.example.phonelab.systems.Destination
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class StoryPhoneActionsTest {
    @Test fun actualWorldCampaignChapterAndIdentityDriveThePhone() = runBlocking<Unit> {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context,AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val worlds=WorldRepository(db)
            val campaigns=CampaignRepository(db)
            val world=worlds.createWorld("Racing AU")
            val shared=campaigns.createCampaign(world.worldId,"First season")
            val sibling=campaigns.createCampaign(world.worldId,"Another timeline")
            val player=PersonaEntity("shai","Shai","Shai",emptyList(),1,null,null,null,null,null,null,null,null)
            val other=player.copy(personaId="different",displayName="Shai")
            db.personaDao().insertPersona(player)
            db.personaDao().insertPersona(other)
            val lead=CharacterEntity("lead","Alex","Alex",emptyList(),1,null,null,null,null,null,null,null,null,null,null,null,null)
            val rival=lead.copy(characterId="rival")
            db.characterDao().insertCharacter(lead)
            db.characterDao().insertCharacter(rival)
            for(id in listOf("first","second","alternate","unlinked")) {
                db.chatDao().insertChat(ChatEntity(id,id,ChatType.SOLO))
                db.chatDao().insertChatPersonaParticipant(ChatPersonaParticipantEntity(id,player.personaId))
                db.chatDao().insertChatParticipant(ChatParticipantEntity(id,lead.characterId))
                if(id=="second") db.chatDao().insertChatParticipant(ChatParticipantEntity(id,rival.characterId))
            }
            db.npcDao().insertDossier(NpcDossierEntity(npcId="mechanic",chatId="first",displayName="Alex"))
            db.npcDao().insertDossier(NpcDossierEntity(npcId="other-mechanic",chatId="alternate",displayName="Alex"))
            campaigns.addChapter(shared.campaignId,"first","On the Grid")
            campaigns.addChapter(shared.campaignId,"second","Next Race")
            campaigns.addChapter(sibling.campaignId,"alternate","Alternate")
            val first=StoryPhoneActions.Target("first",player.personaId)
            val next=first.copy(chatId="second")
            val alt=first.copy(chatId="alternate")
            StoryPhoneActions(db,context).use { phone ->
                val inbox=phone.inbox(first)
                assertEquals(shared.campaignId,inbox.campaignId)
                assertEquals(setOf(ContactRole.LEAD, ContactRole.NPC),inbox.contacts.map { it.role }.toSet())
                assertEquals(listOf("Alex","Alex"),inbox.contacts.map { it.name })
                assertTrue(runCatching { phone.inbox(first.copy(personaId=other.personaId)) }.isFailure)
                assertFalse(phone.inbox(first.copy(chatId="unlinked")).campaignLinked)
                assertTrue(runCatching { phone.messages(first,"npc:other-mechanic") }.isFailure)
                val pending=phone.prepareText(first,"character:lead","out","Private line; see you at the garage.",1L)
                val npcPending=phone.prepareText(first,"npc:mechanic","out","What time does the garage open?",2L)
                assertTrue(npcPending.request.history.none { "Private line" in it.text })
                phone.storeContactReply(pending,"in","Eight.",3L)
                phone.storeContactReply(npcPending,"in","Workshop at ten.",4L)
                phone.saveSelected(first,"character:lead","memory",listOf("out","in"),"Meet at eight.",Destination.STORY_MEMORY)
                phone.saveSelected(first,"npc:mechanic","lore",listOf("in"),"The garage has an open workshop.",Destination.PLAYTHROUGH_LORE)
                phone.saveSelected(first,"npc:mechanic","candidate",listOf("in"),"There is a public garage.",Destination.WORLD_CANON_DRAFT)
                val note=phone.saveCampaignNote(first,"npc:mechanic","lore","Workshop")
                assertEquals(note,phone.saveCampaignNote(first,"npc:mechanic","lore","Workshop"))
                val persistedNote = db.campaignDao().getContinuityItem(note)!!
                assertEquals(shared.campaignId, persistedNote.campaignId)
                assertEquals("The garage has an open workshop.", persistedNote.details)
                assertEquals("", persistedNote.resolution)
                val draft=phone.queueWorldReview(first,"npc:mechanic","candidate","Garage")
                assertEquals(draft,phone.queueWorldReview(first,"npc:mechanic","candidate","Garage"))
                val stored=db.worldDao().getEvent(draft)!!
                assertEquals("DRAFT",stored.status)
                assertEquals("There is a public garage.",stored.facts)
                assertFalse(stored.facts.contains("Private line"))
                assertEquals(listOf("Meet at eight."),phone.sceneContext(next,"character:lead").participantMemory)
                assertTrue(phone.sceneContext(next,"character:rival").participantMemory.isEmpty())
                assertTrue(phone.sceneContext(next,null).participantMemory.isEmpty())
                assertTrue(phone.sceneContext(next,"character:lead",replay=true).participantMemory.isEmpty())
                assertEquals(listOf("The garage has an open workshop."),phone.sceneContext(next,null).playthroughLore)
                assertTrue(phone.sceneContext(alt,"character:lead").participantMemory.isEmpty())
                assertTrue(phone.sceneContext(alt,null).playthroughLore.isEmpty())
                val reviewed = phone.addTextToStory(first, "character:lead", "in", "We texted about meeting at eight.")
                assertEquals(reviewed, phone.addTextToStory(first, "character:lead", "in", "We texted about meeting at eight."))
                suspend fun memory(
                    target: StoryPhoneActions.Target,
                    characterId: String = "lead",
                    shared: Boolean = false,
                    replay: Boolean = false,
                    boundary: Long? = null
                ) = approvedPhoneMemoriesForReply(phone, target, characterId, shared, replay, boundary)
                val notes = memory(next)
                assertEquals(listOf("We texted about meeting at eight.", "Meet at eight."), notes.map { it.content })
                assertTrue(notes.none { "Private line" in it.content })
                assertTrue(memory(first, "rival").isEmpty())
                assertTrue(memory(next, "rival").isEmpty())
                assertTrue(memory(alt).isEmpty())
                assertTrue(memory(first.copy(chatId = "unlinked")).isEmpty())
                assertTrue(memory(next, shared = true).isEmpty())
                assertTrue(memory(next, replay = true).isEmpty())
                assertTrue(memory(next, boundary = 1L).isEmpty())
                db.chatDao().insertChatPersonaParticipant(ChatPersonaParticipantEntity("second", other.personaId))
                assertTrue(memory(next.copy(personaId = other.personaId)).isEmpty())
                assertTrue(runCatching {
                    phone.addTextToStory(first, "npc:mechanic", "in", "No dedicated NPC request")
                }.isFailure)
                assertEquals(2,phone.messages(next,"npc:mechanic").size)
                assertTrue(phone.messages(alt,"character:lead").isEmpty())
                val old=phone.prepareText(first,"character:lead","old","Older text",5L)
                phone.prepareText(first,"character:lead","new","Newer text",6L)
                assertTrue(runCatching { phone.storeContactReply(old,"stale","Too late",7L) }.isFailure)
                val preview=phone.previewFeedPack(first, pack.toByteArray())
                val imported=phone.importReviewedPack(preview,true)
                val visible = phone.feed(first).single()
                assertEquals("Garage Board", visible.channels.single().name)
                assertEquals(listOf("Local rumor"), visible.channels.single().posts.map { it.text })
                assertTrue(phone.feed(alt).single().channels.single().posts.isEmpty())
                val request=phone.manualFeedPreview(first,checkNotNull(imported.starterId),"garage",listOf("workshop"))
                assertEquals("A public workshop is on the calendar.", request.events.single().summary)
                assertFalse(request.toString().contains("Private line"))
                val pendingBatch = phone.preparePulse(first, imported.starterId!!, "garage", listOf("workshop"))
                val localBatch = """{"posts":[{"accountId":"shop","eventId":"workshop","kind":"reaction","text":"See everyone at the workshop."}]}"""
                val generated = PulseGeneratedBatch.parse(localBatch, pendingBatch.request)
                assertTrue(runCatching { PulseGeneratedBatch.parse(localBatch.replace("workshop", "secret"), pendingBatch.request) }.isFailure)
                assertEquals(listOf("Local rumor"), phone.feed(first).single().channels.single().posts.map { it.text })
                assertEquals(1, phone.publishPulse(pendingBatch, generated))
                assertEquals(0, phone.publishPulse(pendingBatch, generated))
                assertEquals(listOf("See everyone at the workshop.", "Local rumor"),
                    phone.feed(first).single().channels.single().posts.map { it.text })
                assertTrue(phone.feed(alt).single().channels.single().posts.isEmpty())

                assertTrue(runCatching { phone.manualFeedPreview(alt,checkNotNull(imported.starterId),"garage",listOf("workshop")) }.isFailure)
            }
        } finally { db.close() }
    }
    @Test fun standalonePhonesResolveScenarioNpcsAndKeepTextsAndFeedsIsolatedAfterLinking() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val unique = java.util.UUID.randomUUID().toString()
        try {
            val persona = PersonaEntity("player-$unique", "Player", "Player", emptyList(), 1,
                null, null, null, null, null, null, null, null)
            db.personaDao().insertPersona(persona)
            val chats = listOf("workshop-$unique", "neighbor-$unique")
            val npc = ScenarioNpc(npcId = "aria", name = "Aria", personality = "Answers in terse radio chatter.")
            val definition = ScenarioDefinition(title = "Garage", premise = "Wait for the gate", npcs = listOf(npc))
            for (id in chats) {
                db.chatDao().insertChat(ChatEntity(id, id, ChatType.SCENARIO))
                db.chatDao().insertChatPersonaParticipant(ChatPersonaParticipantEntity(id, persona.personaId))
                db.scenarioDao().insertSession(ScenarioSessionEntity(id, "shared-template", ScenarioCodec.encode(definition)))
            }
            val story = StoryPhoneActions.Target(chats.first(), persona.personaId)
            val neighbor = StoryPhoneActions.Target(chats.last(), persona.personaId)
            StoryPhoneActions(db, context).use { phone ->
                val box = phone.inbox(story)
                assertFalse(box.campaignLinked)
                assertFalse(box.pulseCampaignLinked)
                val contact = box.contacts.single()
                assertEquals("Aria", contact.name)
                assertNotEquals(contact.id, phone.inbox(neighbor).contacts.single().id)
                val pending = phone.prepareText(story, contact.id, "out", "Are you ready?", 1L)
                assertTrue(pending.portrayal.contains("terse radio chatter"))
                assertEquals(listOf("Are you ready?"), pending.request.history.map { it.text })
                phone.storeContactReply(pending, "in", "Ready.", 2L)
                assertEquals(listOf("Are you ready?", "Ready."), phone.messages(story, contact.id).map { it.text })
                assertTrue(phone.messages(neighbor, phone.inbox(neighbor).contacts.single().id).isEmpty())
                val packPreview = phone.previewFeedPack(story, pack.toByteArray())
                val receipt = phone.importReviewedPack(packPreview, true)
                val generation = phone.preparePulse(story, receipt.starterId!!, "garage", listOf("workshop"))
                val generated = PulseGeneratedBatch.parse(
                    """{"posts":[{"accountId":"shop","eventId":"workshop","kind":"reaction","text":"Local post."}]}""", generation.request
                )
                assertEquals(1, phone.publishPulse(generation, generated))
                assertEquals(listOf("Local post.", "Local rumor"), phone.feed(story).single().channels.single().posts.map { it.text })
                assertTrue(phone.feed(neighbor).isEmpty())
                val shared = phone.postAsPersona(story, receipt.starterId!!, "garage", "Public open-house announcement.", true)
                assertTrue(runCatching { phone.preparePulse(neighbor, receipt.starterId!!, "garage", listOf(shared)) }.isFailure)
                val ordinary = phone.postAsPersona(story, receipt.starterId!!, "garage", "Ordinary public banter.", false)
                assertTrue(runCatching { phone.preparePulse(story, receipt.starterId!!, "garage", listOf(ordinary)) }.isFailure)
                val reactions = phone.preparePulse(story, receipt.starterId!!, "garage", listOf(shared))
                val replyBatch = PulseGeneratedBatch.parse(
                    """{"posts":[{"accountId":"shop","eventId":"$shared","kind":"rumor","text":"Rumor says there will be a race."}]}""", reactions.request)
                assertEquals(1, phone.publishPulse(reactions, replyBatch))
                assertEquals(0, phone.publishPulse(reactions, replyBatch))
                phone.replyAsPersona(story, receipt.starterId!!, "garage", shared, "Come see for yourself.")
                assertTrue(phone.togglePulseLike(story, receipt.starterId!!, "garage", shared))
                val withSocial = phone.feed(story).single().channels.single().posts.first { it.id == shared }
                assertEquals("Player", withSocial.byline)
                assertTrue(withSocial.liked)
                assertEquals(listOf("rumor", "persona"), withSocial.replies.map { it.kind })
                assertTrue(db.storyMemoryDao().forChat(story.chatId).isEmpty())
                val rumorReply = withSocial.replies.first()
                phone.savePulseToStory(story, receipt.starterId!!, "garage", shared, rumorReply.id)
                phone.savePulseToStory(story, receipt.starterId!!, "garage", shared, rumorReply.id)
                val memory = db.storyMemoryDao().forChat(story.chatId).single()
                assertEquals("RUMOR", memory.claim)
                assertTrue(memory.content.contains("unverified", ignoreCase = true))
                assertTrue(db.storyMemoryDao().forChat(neighbor.chatId).isEmpty())
                assertFalse(phone.togglePulseLike(story, receipt.starterId!!, "garage", shared))
                assertTrue(runCatching {
                    phone.saveSelected(story, contact.id, "note", listOf("in"), "Ready.", Destination.WORLD_CANON_DRAFT)
                }.isFailure)
                val world = WorldRepository(db).createWorld("Synthetic world")
                val campaigns = CampaignRepository(db)
                val campaign = campaigns.createCampaign(world.worldId, "Synthetic campaign")
                campaigns.addChapter(campaign.campaignId, story.chatId, "This chapter")
                assertTrue(phone.inbox(story).campaignLinked)
                assertFalse(phone.inbox(story).pulseCampaignLinked)
                assertEquals(2, phone.messages(story, contact.id).size)
                assertEquals(4, phone.feed(story).single().channels.single().posts.size)
                campaigns.addChapter(campaign.campaignId, neighbor.chatId, "Next chapter")
                assertTrue(phone.feed(neighbor).isEmpty())

                // A pre-existing imported post has no generation trace, but its menu still works.
                val oldPost = phone.feed(story).single().channels.single().posts.first { it.text == "Local rumor" }
                assertTrue(oldPost.details.isEmpty())
                phone.editPulseMessage(story, receipt.starterId!!, "garage", oldPost.id, null, oldPost.text, "Edited old rumor.")
                assertTrue(runCatching {
                    phone.editPulseMessage(story, receipt.starterId!!, "garage", oldPost.id, null, oldPost.text, null)
                }.isFailure)
                phone.editPulseMessage(story, receipt.starterId!!, "garage", oldPost.id, null, "Edited old rumor.", null)
                assertEquals(3, phone.feed(story).single().channels.single().posts.size)
                phone.editPulseMessage(story, receipt.starterId!!, "garage", shared, rumorReply.id, rumorReply.text,
                    "Revised public rumor.", mapOf("Requested model" to "fake/pulse"))
                val revised = phone.feed(story).single().channels.single().posts.first { it.id == shared }.replies.first()
                assertEquals("Revised public rumor.", revised.text)
                assertEquals("fake/pulse", revised.details["Requested model"])
                phone.editPulseMessage(story, receipt.starterId!!, "garage", shared, rumorReply.id, revised.text, null)
                assertEquals(listOf("Come see for yourself."), phone.feed(story).single().channels.single().posts
                    .first { it.id == shared }.replies.map { it.text })
                assertEquals(memory.content, db.storyMemoryDao().forChat(story.chatId).single().content)
            }
        } finally { db.close() }
    }
    private companion object {
        val pack="""{"format":"elsewhere.world-pulse.feed-pack","version":1,"name":"Garage","platforms":[{"id":"garage","name":"Garage Board","style":"forum"}],"accounts":[{"id":"shop","platformId":"garage","handle":"theshop","displayName":"The Shop","role":"Business"}],"starterState":{"publicEvents":[{"id":"workshop","visibility":"public","summary":"A public workshop is on the calendar."}],"posts":[{"id":"tip","accountId":"shop","kind":"rumor","text":"Local rumor"}]}}"""
    }
}
