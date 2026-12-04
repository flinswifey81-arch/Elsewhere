package com.example.phone

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import androidx.room.withTransaction
import com.example.data.AppDatabase
import com.example.domain.repository.AppDataRevision
import com.example.data.model.WorldContinuityEventEntity
import com.example.data.model.CampaignContinuityItemEntity
import com.example.data.model.ScenarioCodec
import com.example.phonelab.PulseImportStore
import com.example.phonelab.PulseGeneratedPost
import com.example.phonelab.PulseRefreshPlanner
import com.example.phonelab.systems.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.security.MessageDigest

private const val TEXT_PAGE_SIZE = 40

/**
 * Layout-independent actions for the Lab variant. The existing Elsewhere DB is resolved
 * by the application, never opened by the offline proof of concept. No network or key access here.
 */
class StoryPhoneActions(
    private val database: AppDatabase, context: Context,
    private val dataCoordinator: com.example.domain.repository.AppDataMaintenanceCoordinator =
        com.example.domain.repository.AppDataMaintenanceCoordinator.Global
) : AutoCloseable {
    private val phone = PhoneStore(context)
    internal val proactiveSettings = ProactivePhoneSettings(context)
    private val textDrafts = PhoneAttachmentDrafts(context.applicationContext)
    private val photoBank = CharacterPhotoBank(context.applicationContext)
    private val textIdentity = PhoneTextIdentity(database)
    private val narrativeContext = PhoneNarrativeContext(database)
    private val pulseDirectory = context.noBackupFilesDir.toPath().resolve("phone-pulse")

    data class Target(val chatId: String, val personaId: String)
    data class Contact(
        val id: String, val name: String, val role: ContactRole, val introducedIn: String? = null,
        val latest: PhoneMessage? = null, val linkedPortraitId: String? = null,
        val latestPosition: PhoneStore.MessagePosition? = null
    )
    data class Inbox(
        val worldId: String, val campaignId: String, val chapterId: String, val contacts: List<Contact>,
        val campaignLinked: Boolean, val pulseCampaignLinked: Boolean
    )
    data class SceneContext(val participantMemory: List<String>, val playthroughLore: List<String>)
    data class PendingText internal constructor(
        val target: Target, val contactId: String, val messageId: String, val timestamp: Long,
        val request: PhoneTextRequest, internal val binding: String,
        internal val thread: ThreadKey, internal val revision: AppDataRevision,
        internal val regeneration: PhoneStore.Regeneration? = null,
        internal val textContext: PhoneTextContext = PhoneTextContext(),
        internal val outgoingAttachments: List<ByteArray> = emptyList(),
        internal val contactName: String? = null,
        internal val initiation: Initiation? = null,
        internal val historicalAttachments: Map<String, List<ByteArray>> = emptyMap()
    ) {
        internal val portrayal: String get() = textContext.identity.joinToString("\n")
    }

    internal data class Initiation(val rule: ProactivePhoneSettings.Rule, val latest: PhoneMessage?)

    class FeedPreview internal constructor(
        internal val target: Target,
        internal val store: PulseImportStore,
        val content: PulseImportStore.Preview,
        internal val revision: AppDataRevision
    )

    private data class Resolved(
        val scope: PhoneScope, val chapterId: String, val ordinal: Int,
        val available: List<Contact>, val currentActors: Set<String>,
        val campaignLinked: Boolean, val localScope: PhoneScope, val localThreads: Set<String>
    )

    /** An active Persona can text in a standalone story; publishing still requires a real Campaign. */
    suspend fun inbox(target: Target): Inbox = local {
        val state = resolve(target)
        // A damaged Pulse cache must not block a separate feature like Texting.
        val pulseShared = state.campaignLinked && runCatching { pulseScope(state) == state.scope }.getOrDefault(true)
        val contacts = state.available.map { contact ->
            val latest = if (!phone.existsOnDisk()) null else
                phone.history(state.thread(contact.id), state.textChapter(contact.id), 1).lastOrNull()
            contact.copy(latest = latest, latestPosition = latest?.let {
                phone.visiblePosition(state.thread(contact.id), state.textChapter(contact.id), it.id)
            })
        }.sortedWith(compareByDescending<Contact> { it.latest?.timestamp ?: Long.MIN_VALUE }.thenBy { it.name.lowercase() })
        Inbox(state.scope.worldId, state.scope.campaignId, state.chapterId, contacts, state.campaignLinked, pulseShared)
    }

    suspend fun messagePosition(target: Target, contactId: String, messageId: String): PhoneStore.MessagePosition? = local {
        val state = resolve(target)
        phone.visiblePosition(state.thread(contactId), state.textChapter(contactId), messageId)
    }

    suspend fun messages(target: Target, contactId: String): List<PhoneMessage> = local {
        val state=resolve(target)
        phone.history(state.thread(contactId), state.textChapter(contactId), 120)
    }

    suspend fun messagePage(
        target: Target, contactId: String, before: PhoneStore.HistoryCursor? = null
    ): PhoneStore.HistoryPage = local {
        val state = resolve(target)
        phone.historyPage(state.thread(contactId), state.textChapter(contactId), TEXT_PAGE_SIZE, before)
    }

    suspend fun message(target: Target, contactId: String, messageId: String): PhoneMessage? = local {
        val state = resolve(target)
        phone.visibleMessage(state.thread(contactId), state.textChapter(contactId), messageId)
    }

    suspend fun messagePhoto(target: Target, contactId: String, messageId: String): ByteArray? = local {
        val state = resolve(target)
        phone.readPhoto(state.thread(contactId), state.textChapter(contactId), messageId)
    }

    internal suspend fun messagePhotos(target: Target, contactId: String, messageId: String): List<PhoneStore.Attachment> = local {
        val state = resolve(target)
        phone.readPhotos(state.thread(contactId), state.textChapter(contactId), messageId)
    }

    internal suspend fun messagePhoto(target: Target, contactId: String, messageId: String, attachmentId: String): ByteArray? = local {
        val state = resolve(target)
        phone.readPhoto(state.thread(contactId), state.textChapter(contactId), messageId, attachmentId)
    }

    internal data class GalleryAttachment(
        val contactId: String, val contactName: String, val messageId: String,
        val speaker: Speaker, val timestamp: Long, val attachmentId: String
    )
    internal class GalleryAttachmentCursor internal constructor(
        internal val target: Target, internal val chapterId: String, internal val speaker: Speaker,
        internal val cursors: Map<String, PhoneStore.PhotoCursor>, internal val exhausted: Set<String>
    )
    internal data class GalleryAttachmentPage(val attachments: List<GalleryAttachment>, val older: GalleryAttachmentCursor?)

    /** Merge per-thread keyset pages; never load bytes just to enumerate the Gallery. */
    internal suspend fun galleryAttachmentPage(
        target: Target, received: Boolean, pageSize: Int, before: GalleryAttachmentCursor? = null
    ): GalleryAttachmentPage = local {
        require(pageSize in 1..100)
        val state = resolve(target)
        val speaker = if (received) Speaker.CONTACT else Speaker.PERSONA
        require(before == null || (before.target == target && before.chapterId == state.chapterId && before.speaker == speaker))
        if (!phone.existsOnDisk()) return@local GalleryAttachmentPage(emptyList(), null)
        data class Candidate(val contact: Contact, val photo: PhoneStore.VisiblePhoto)
        val cursors = before?.cursors.orEmpty().toMutableMap()
        val exhausted = before?.exhausted.orEmpty().toMutableSet()
        val pages = state.available.filterNot { it.id in exhausted }.associateWith {
            phone.visiblePhotosPage(state.thread(it.id), state.textChapter(it.id), speaker, pageSize, cursors[it.id])
        }
        val selected = pages.flatMap { (contact, page) -> page.photos.map { Candidate(contact, it) } }
            .sortedWith(compareByDescending<Candidate> { it.photo.timestamp }.thenByDescending { it.photo.sequence }
                .thenBy { it.photo.position }.thenBy { it.contact.id })
            .take(pageSize)
        val consumed = selected.groupBy { it.contact.id }
        for ((contact, page) in pages) {
            val taken = consumed[contact.id].orEmpty()
            taken.lastOrNull()?.let { cursors[contact.id] = it.photo.cursorAfter }
            if (taken.size == page.photos.size && page.older == null) exhausted += contact.id
        }
        val older = GalleryAttachmentCursor(target, state.chapterId, speaker, cursors, exhausted)
            .takeIf { state.available.any { contact -> contact.id !in exhausted } }
        GalleryAttachmentPage(selected.map { (contact, photo) ->
            GalleryAttachment(contact.id, contact.name, photo.messageId, speaker, photo.timestamp, photo.attachmentId)
        }, older)
    }

    internal suspend fun galleryAttachments(target: Target): List<GalleryAttachment> =
        galleryAttachmentPage(target, received = false, pageSize = 100).attachments +
            galleryAttachmentPage(target, received = true, pageSize = 100).attachments

    internal suspend fun draftPhotos(target: Target, contactId: String): List<ByteArray> = local {
        resolve(target).thread(contactId)
        textDrafts.read(target, contactId)
    }

    internal fun draftRevision(): AppDataRevision = dataCoordinator.captureRevision()

    internal suspend fun saveDraftPhotos(
        target: Target, contactId: String, photos: List<ByteArray>, revision: AppDataRevision = draftRevision()
    ) = local(revision) {
        resolve(target).thread(contactId)
        textDrafts.write(target, contactId, photos)
    }

    /** Persists the exact outgoing message and its picked attachments, but does not invoke a model. */
    suspend fun prepareText(
        target: Target, contactId: String, messageId: String, text: String, timestamp: Long, photo: ByteArray? = null
    ): PendingText = prepareText(target, contactId, messageId, text, timestamp, listOfNotNull(photo))

    suspend fun prepareText(
        target: Target, contactId: String, messageId: String, text: String, timestamp: Long, photos: List<ByteArray>
    ): PendingText = local {
        val state = resolve(target)
        val thread = register(state, contactId)
        val context = assembleTextContext(target, contactId, text, historical = false)
        phone.savePersonaText(thread, messageId, state.textChapter(contactId), text, timestamp, photos)
        prepareExistingReply(state, target, contactId, messageId, timestamp, context)
    }

    suspend fun retryText(target: Target, contactId: String, pendingId: String): PendingText = local {
        val state = resolve(target)
        val ordinal = state.textChapter(contactId)
        val current = phone.history(state.thread(contactId), ordinal, 1).singleOrNull()
        require(current != null && current.id == pendingId && current.speaker == Speaker.PERSONA && current.chapter == ordinal) {
            "This text can't be retried from this chapter."
        }
        prepareExistingReply(state, target, contactId, pendingId, current.timestamp,
            assembleTextContext(target, contactId, current.text, historical = true))
    }

    internal suspend fun previewText(
        target: Target, contactId: String, draft: String, photo: ByteArray? = null
    ): PhoneTextInput = previewText(target, contactId, draft, listOfNotNull(photo))

    internal suspend fun previewText(
        target: Target, contactId: String, draft: String, photos: List<ByteArray>
    ): PhoneTextInput = local {
        require(photos.size <= PhoneStore.MAX_ATTACHMENTS) { "Attach up to four photos per text." }
        val state = resolve(target)
        val thread = state.thread(contactId)
        val displayName = state.available.first { it.id == contactId }.name
        val storedBody = draft.takeUnless { it.isBlank() && photos.isNotEmpty() } ?: PhonePhotoContract.PHOTO_ONLY
        val ordinal = state.textChapter(contactId)
        val request = phone.previewReply(thread, ordinal, displayName, storedBody, attachmentCount = photos.size)
        PhoneTextInput(request, assembleTextContext(target, contactId, draft, historical = false),
            outgoingAttachments = photos.map(ByteArray::copyOf),
            historicalAttachments = priorTextPhotos(thread, ordinal, request, request.history.last().sourceMessageId))
    }

    suspend fun editText(target: Target, contactId: String, expectedMessage: PhoneMessage, text: String) = local {
        val state = resolve(target)
        phone.editMessage(state.thread(contactId), state.textChapter(contactId), expectedMessage, text.trim())
    }

    suspend fun deleteText(target: Target, contactId: String, expectedMessage: PhoneMessage) = local {
        val state = resolve(target)
        phone.deleteMessage(state.thread(contactId), state.textChapter(contactId), expectedMessage)
    }

    suspend fun prepareRegeneration(
        target: Target, contactId: String, replyId: String, continuation: Boolean = false
    ): PendingText = local {
        val state = resolve(target)
        val thread = state.thread(contactId)
        val regeneration = phone.prepareRegeneration(thread, state.textChapter(contactId), replyId, continuation)
        val source = regeneration.originalPersonaText
        PendingText(target, contactId, source.id, source.timestamp, regeneration.request, state.chapterId,
            thread, dataCoordinator.captureRevision(), regeneration,
            assembleTextContext(target, contactId, source.text, historical = true),
            outgoingAttachments = phone.readPhotos(thread, state.textChapter(contactId), source.id).map { it.jpeg },
            contactName = state.available.first { it.id == contactId }.name,
            historicalAttachments = priorTextPhotos(thread, state.textChapter(contactId), regeneration.request, source.id))
    }

    internal suspend fun configureProactive(target: Target, contactId: String, enabled: Boolean) = local {
        val state = resolve(target)
        state.thread(contactId)
        require(contactId in state.currentActors) { "Choose an active character in this Story." }
        proactiveSettings.configure(target, contactId, enabled)
    }

    internal suspend fun canRegenerateText(target: Target, contactId: String, id: String): Boolean = local {
        val state = resolve(target)
        phone.canRegenerate(state.thread(contactId), state.textChapter(contactId), id)
    }

    internal suspend fun prepareInitiatedText(
        target: Target, contactId: String, automatic: Boolean, now: Long = System.currentTimeMillis()
    ): PendingText? = local {
        val rule = proactiveSettings.current(target.chatId)?.takeIf { it.matches(target, contactId) } ?: return@local null
        if (automatic && !rule.due(now, null, null)) return@local null
        val state = resolve(target)
        if (contactId !in state.currentActors) return@local null
        val thread = state.thread(contactId)
        val ordinal = state.textChapter(contactId)
        val history = if (phone.existsOnDisk()) phone.history(thread, ordinal, 23) else emptyList()
        val latest = history.lastOrNull()
        if (latest?.speaker == Speaker.PERSONA) return@local null // Retry an unfinished Persona send, never replace it.
        val lastStoryAt = database.chatDao().getChatById(target.chatId)?.updatedAt ?: return@local null
        val activity = maxOf(lastStoryAt, latest?.timestamp ?: 0L)
        if (automatic && !rule.due(now, activity, latest?.id)) return@local null
        val context = assembleTextContext(target, contactId, "check in", historical = false)
            .copy(bankEntries = emptyList())
        if (!proactiveSettings.claim(rule, now, activity, latest?.id, automatic)) return@local null
        val person = state.available.first { it.id == contactId }.name
        val request = PhoneTextRequest(
            "Initiate a private text as the chosen contact, not as an answer to a new Persona message. " +
                "Keep it low-pressure, natural, and in character. Use only known facts; do not claim the Persona said or did anything new. " +
                "Never reveal that a check-in timer or a nudge caused this text.",
            history.map { row ->
                PhoneTextRequest.Turn(if (row.speaker == Speaker.PERSONA) PhoneTextRequest.Role.USER else PhoneTextRequest.Role.ASSISTANT,
                    row.text, sourceMessageId = row.id, hasPhoto = row.hasPhoto, attachmentCount = row.attachmentCount)
            } + PhoneTextRequest.Turn(PhoneTextRequest.Role.USER,
                "[APP EVENT, not a Persona message] This contact may send a short check-in of their own. Start the conversation naturally.")
        )
        PendingText(target, contactId, "internal-check-in", now, request, state.chapterId,
            thread, dataCoordinator.captureRevision(), textContext = context, contactName = person,
            initiation = Initiation(rule, latest))
    }

    private suspend fun prepareExistingReply(
        state: Resolved, target: Target, contactId: String, messageId: String, timestamp: Long, context: PhoneTextContext
    ): PendingText {
        val thread = state.thread(contactId)
        val ordinal = state.textChapter(contactId)
        val request = phone.prepareReply(thread, ordinal, messageId)
        return PendingText(target, contactId, messageId, timestamp,
            request,
            state.chapterId, thread, dataCoordinator.captureRevision(),
            textContext = context,
            outgoingAttachments = phone.readPhotos(thread, ordinal, messageId).map { it.jpeg },
            contactName = state.available.first { it.id == contactId }.name,
            historicalAttachments = priorTextPhotos(thread, ordinal, request, messageId))
    }

    /** Use request source IDs, not the current live history or a global photo bank. */
    private fun priorTextPhotos(
        thread: ThreadKey, ordinal: Int, request: PhoneTextRequest, currentMessageId: String?
    ): Map<String, List<ByteArray>> = request.history.asReversed().asSequence()
        .filter { it.role == PhoneTextRequest.Role.USER && it.hasPhoto }
        .mapNotNull { it.sourceMessageId }
        .filter { it != currentMessageId }
        .distinct()
        .take(PhoneStore.MAX_ATTACHMENTS)
        .mapNotNull { id -> phone.readPhotos(thread, ordinal, id).map { it.jpeg }.takeIf { it.isNotEmpty() }?.let { id to it } }
        .toMap()

    private suspend fun assembleTextContext(
        target: Target, contactId: String, outgoing: String, historical: Boolean
    ): PhoneTextContext {
        val eligible = narrativeContext.retrieve(target.chatId, target.personaId, contactId, outgoing, historical)
        val identity = textIdentity.forContact(target.chatId, target.personaId, contactId, historical)
        val bankEntries = if (historical) emptyList() else characterBankId(contactId)?.let { character ->
            photoBank.entries(character).take(PhonePhotoContract.MAX_OFFERED)
        }.orEmpty()
        return PhoneTextContext(identity, eligible.sharedTurns, eligible.memories,
            eligible.world, eligible.lore, eligible.scope, historical, bankEntries)
    }

    private fun characterBankId(contactId: String): String? =
        contactId.takeIf { it.startsWith("character:") }?.substringAfter(':')?.takeIf(String::isNotBlank)

    suspend fun textGenerationDetails(
        target: Target, contactId: String, replyId: String
    ): PhoneGenerationDetails? = local {
        val state = resolve(target)
        phone.generationDetails(state.thread(contactId), state.textChapter(contactId), replyId)
    }

    /** A complete reply updates its exact target or appends once to the current pending text. */
    suspend fun storeContactReply(
        pending: PendingText, replyId: String, text: String, timestamp: Long,
        details: PhoneGenerationDetails? = null, photoSelection: Int? = null, secondText: String? = null
    ) = local(pending.revision) {
        val state = resolve(pending.target)
        val thread = state.thread(pending.contactId)
        require(pending.binding == state.chapterId && pending.thread == thread) {
            "The chapter or thread changed before this reply arrived."
        }
        val cutoff = state.textChapter(pending.contactId)
        val regeneration = pending.regeneration
        val secondId = secondText?.let { "$replyId-2" }
        val initiated = pending.initiation
        if (initiated != null) {
            proactiveSettings.whileEnabled(initiated.rule, pending.timestamp) {
                register(state, pending.contactId)
                phone.commitInitiatedContact(thread, initiated.latest, replyId, cutoff, text, timestamp, details,
                    secondText, secondId)
                proactiveSettings.recorded(initiated.rule, pending.timestamp, secondId ?: replyId)
            }
            ProactivePhoneSettings.arrivals.tryEmit(pending.target to pending.contactId)
        } else if (regeneration == null) {
            val entry = photoSelection?.let { pending.textContext.bankEntries.getOrNull(it - 1) }
            val copiedPhoto = entry?.let { chosen ->
                characterBankId(pending.contactId)?.let { photoBank.read(it, chosen.id) }
            }
            val body = text.ifBlank {
                require(copiedPhoto != null) { "No complete text or available photo came back. Tap Retry reply." }
                PhonePhotoContract.PHOTO_ONLY
            }
            phone.commitContactReply(thread, pending.messageId, replyId, cutoff, body, timestamp,
                pending.request, details, copiedPhoto, secondText, secondId)
        } else {
            phone.commitRegeneration(thread, cutoff, regeneration, text, details)
        }
    }

    suspend fun saveSelected(
        target: Target, contactId: String, approvedId: String, selectedIds: List<String>,
        reviewedText: String, destination: Destination
    ): PhoneCarry = local {
        val state=resolve(target)
        require(state.campaignLinked || destination == Destination.STORY_MEMORY) { CAMPAIGN_REQUIRED }
        val thread=state.thread(contactId)
        phone.saveApproved(thread,approvedId,state.textChapter(contactId),destination,reviewedText,selectedIds)
    }

    /**
     * Record only the specific reviewed note for the Persona and contact. A repeated confirmation
     * of identical content and provenance is idempotent; no text is sent and no Story turn is added.
     */
    suspend fun addTextToStory(
        target: Target, contactId: String, selectedId: String, reviewedText: String
    ): PhoneCarry = addTextToStory(target, contactId, listOf(selectedId), reviewedText)

    suspend fun addTextToStory(
        target: Target, contactId: String, selectedIds: List<String>, reviewedText: String
    ): PhoneCarry = local {
        val state = resolve(target)
        require(contactId.startsWith("character:") && contactId in state.currentActors) {
            "Only Story Characters can recall these notes in their own Story replies."
        }
        val thread = state.thread(contactId)
        val ordinal = state.textChapter(contactId)
        val note = reviewedText.trim()
        require(note.isNotEmpty() && note.length <= 4000) {
            "Use a text memory of 1 to 4,000 characters."
        }
        val id = "text-story-note-" + digest(listOf(ordinal.toString()) + selectedIds + note)
        phone.saveApproved(thread, id, ordinal, Destination.STORY_MEMORY, note, selectedIds)
    }

    /** Only exact active Character recipients may read the Persona's reviewed text notes. */
    internal suspend fun approvedTextCarriesForCharacter(
        target: Target, characterId: String
    ): List<PhoneCarry> = local {
        if (!phone.existsOnDisk()) return@local emptyList()
        // Ordinary Story generation is a hot path. Resolve just the exact active
        // participants and current chapter, not every NPC/contact in the Campaign inbox.
        database.withTransaction {
            val chats = database.chatDao()
            val chat = chats.getChatById(target.chatId)
            if (chat == null || chat.contextResetOrderIndex != null ||
                chats.getChatParticipant(target.chatId, characterId)?.isActive != true ||
                chats.getPersonaParticipantsForChat(target.chatId).first()
                    .none { it.isActive && it.personaId == target.personaId }
            ) return@withTransaction emptyList()
            val contactId = "character:$characterId"
            val localId = "story-only:" + digest(listOf(target.chatId))
            val localThread = ThreadKey(PhoneScope(localId, localId, target.personaId), contactId)
            val campaignDao = database.campaignDao()
            val chapter = campaignDao.chapterForChat(target.chatId)
            if (chapter == null || phone.hasContact(localThread)) {
                return@withTransaction phone.recentApprovedStoryCarries(localThread, 1)
            }
            val campaign = campaignDao.getCampaign(chapter.campaignId)
                ?: return@withTransaction emptyList()
            if (chapter.ordinal !in 1..Int.MAX_VALUE.toLong()) return@withTransaction emptyList()
            val linkedThread = ThreadKey(PhoneScope(campaign.worldId, campaign.campaignId, target.personaId), contactId)
            phone.recentApprovedStoryCarries(linkedThread, chapter.ordinal.toInt())
        }
    }

    /** Stores the reviewed note on this playthrough's Campaign, not a narrator-wide or World prompt. */
    suspend fun saveCampaignNote(target: Target, contactId: String, carryId: String, title: String): String = local {
        require(title.isNotBlank() && title.length <= 160) { "Use a title of 1 to 160 characters." }
        val state = resolve(target)
        require(state.campaignLinked) { CAMPAIGN_REQUIRED }
        val source = requireNotNull(phone.playthroughNote(state.thread(contactId), carryId, state.textChapter(contactId))) {
            "Select a reviewed note from this thread."
        }
        val itemId = "phone-note-" + digest(listOf(state.scope.worldId,state.scope.campaignId,state.scope.personaId,contactId,carryId))
        database.withTransaction {
            val dao = database.campaignDao()
            if (dao.getContinuityItem(itemId) == null) dao.insertContinuityItem(CampaignContinuityItemEntity(
                itemId = itemId, campaignId = state.scope.campaignId, openedChapterId = state.chapterId,
                itemType = "DISCOVERY", title = title, details = source.approvedText
            ))
        }
        itemId
    }

    suspend fun pendingCanonDraftIds(target: Target, contactId: String): List<String> = local {
        val state=resolve(target)
        phone.pendingWorldDrafts(state.thread(contactId),state.textChapter(contactId)).map { it.id }
    }

    /**
     * Copies only the specifically reviewed text to the existing World review UI as a DRAFT.
     * It never accepts canon, and a repeat of the same approved item does not duplicate it.
     */
    suspend fun queueWorldReview(target: Target, contactId: String, approvedId: String, title: String): String = local {
        require(title.isNotBlank() && title.length <= 160) { "Use a title of 1 to 160 characters." }
        val state=resolve(target)
        require(state.campaignLinked) { CAMPAIGN_REQUIRED }
        val source=requireNotNull(phone.pendingWorldDrafts(state.thread(contactId),state.textChapter(contactId)).find { it.id==approvedId }) {
            "Select a saved World Canon draft from this contact."
        }
        val eventId="phone-draft-" + digest(listOf(state.scope.worldId,state.scope.campaignId,state.scope.personaId,contactId,approvedId))
        database.withTransaction {
            val dao=database.worldDao()
            val existing=dao.getEvent(eventId)
            if(existing==null) dao.insertEvent(WorldContinuityEventEntity(eventId=eventId,
                worldId=state.scope.worldId,title=title.trim(),facts=source.approvedText,status="DRAFT",sourceChatId=target.chatId))
            else require(existing.worldId == state.scope.worldId) { "Draft identifier is already in use." }
        }
        eventId
    }

    /** No narrator-wide memory. An actor must be actually present in the current chapter roster. */
    suspend fun sceneContext(target: Target, actorContactId: String?, replay: Boolean = false): SceneContext = local {
        if (replay) return@local SceneContext(emptyList(),emptyList())
        val state=resolve(target)
        val memory = if (actorContactId != null && actorContactId in state.currentActors) {
            val key = state.thread(actorContactId)
            phone.approvedStoryMemory(key.scope, actorContactId, state.textChapter(actorContactId))
        } else emptyList()
        SceneContext(memory,phone.approvedPlaythroughLore(state.scope,state.ordinal))
    }

    suspend fun previewFeedPack(target: Target, bytes: ByteArray): FeedPreview = local {
        val state=resolve(target)
        val scope = pulseScope(state)
        val store = storeFor(scope)
        FeedPreview(target, store, store.preview(bytes, scope.worldId, scope.campaignId), dataCoordinator.captureRevision())
    }

    suspend fun importReviewedPack(preview: FeedPreview, useStarter: Boolean): PulseImportStore.Receipt = local(preview.revision) {
        val state=resolve(preview.target)
        val scope = pulseScope(state)
        require(scope.worldId == preview.content.worldId && scope.campaignId == preview.content.campaignId) {
            "The chapter changed after preview. Open the import again."
        }
        preview.store.apply(preview.content,useStarter)
    }

    suspend fun exportFeedPack(target: Target, feedId: String): String = local {
        val scope = pulseScope(resolve(target))
        storeFor(scope).exportDefinition(scope.worldId, scope.campaignId, feedId)
    }

    suspend fun manualFeedPreview(target: Target, starter: String, platform: String, events: List<String>) = local {
        val state=resolve(target)
        val scope = pulseScope(state)
        PulseRefreshPlanner(storeFor(scope)).prepareManualRefresh(scope.worldId, scope.campaignId, starter, platform, events)
    }

    class PendingPulse internal constructor(
        internal val target: Target, internal val world: String, internal val campaign: String,
        internal val chapter: String, internal val starter: String, internal val platform: String,
        val request: PulseRefreshPlanner.RequestPreview,
        internal val revision: AppDataRevision
    )

    suspend fun preparePulse(target: Target, starter: String, platform: String, events: List<String>): PendingPulse = local {
        val state = resolve(target)
        val scope = pulseScope(state)
        val world = scope.worldId
        val campaign = scope.campaignId
        PendingPulse(target, world, campaign, state.chapterId, starter, platform,
            PulseRefreshPlanner(storeFor(scope)).prepareManualRefresh(world, campaign, starter, platform, events),
            dataCoordinator.captureRevision())
    }

    suspend fun publishPulse(pending: PendingPulse, posts: List<PulseGeneratedPost>, details: Map<String, String> = emptyMap()): Int = local(pending.revision) {
        val state = resolve(pending.target)
        val scope = pulseScope(state)
        require(scope.worldId == pending.world && scope.campaignId == pending.campaign &&
            state.chapterId == pending.chapter) { "The playthrough changed. Open the feed and start a new preview." }
        storeFor(scope).publishReviewedBatch(pending.world, pending.campaign, pending.starter, pending.platform,
            pending.request.events.map { it.id }.toSet(), pending.request.maxPosts, posts, details)
    }

    data class PulseGeneration(val accountId: String, val eventId: String)
    data class FeedReply(val byline: String, val kind: String, val text: String, val id: String,
        val generation: PulseGeneration? = null, val details: Map<String, String> = emptyMap())
    data class FeedPost(
        val id: String, val byline: String, val kind: String, val text: String, val replies: List<FeedReply>,
        val liked: Boolean = false, val likes: Int = 0, val sharedEvent: Boolean = false,
        val generation: PulseGeneration? = null, val details: Map<String, String> = emptyMap(),
        val accountId: String? = null
    )
    data class FeedAccount(val id: String, val byline: String, val following: Boolean)
    data class FeedChannel(
        val id: String, val name: String, val posts: List<FeedPost>,
        val publicEvents: List<PulseRefreshPlanner.PublicEvent> = emptyList(),
        val canGenerate: Boolean = false,
        val style: String = "timeline",
        val accounts: List<FeedAccount> = emptyList(),
        val icon: String? = null,
        val accentColor: Long? = null,
    )
    data class FeedPack(
        val id: String, val name: String, val channels: List<FeedChannel>,
        val publicEvents: List<PulseRefreshPlanner.PublicEvent> = emptyList()
    )

    /** A standalone feed can be used without a hand-authored pack. Import adds richer platforms/voices. */
    suspend fun createDefaultFeed(target: Target): String = local {
        val state = resolve(target)
        val scope = pulseScope(state)
        val store = storeFor(scope)
        // Do not put a newly created feed into the whole linked World: keep its participation in this playthrough.
        store.apply(store.preview(customFeedExample.toByteArray(), scope.worldId, scope.campaignId)).templateId
    }

    suspend fun postAsPersona(target: Target, pack: String, channel: String, text: String, sharePublicEvent: Boolean) = local {
        val state = resolve(target)
        val scope = pulseScope(state)
        storeFor(scope).publishAsPersona(scope.worldId, scope.campaignId, pack, channel,
            target.personaId, personaPublicName(target), text, sharePublicEvent)
    }

    suspend fun replyAsPersona(target: Target, pack: String, channel: String, post: String, text: String) = local {
        val state = resolve(target)
        val scope = pulseScope(state)
        storeFor(scope).replyAsPersona(scope.worldId, scope.campaignId, pack, channel, post,
            target.personaId, personaPublicName(target), text)
    }

    suspend fun togglePulseLike(target: Target, pack: String, channel: String, post: String): Boolean = local {
        val state = resolve(target)
        val scope = pulseScope(state)
        storeFor(scope).toggleLike(scope.worldId, scope.campaignId, pack, channel, post, target.personaId)
    }

    suspend fun setPulseFollowing(target: Target, pack: String, channel: String, account: String, following: Boolean) = local {
        val scope = pulseScope(resolve(target))
        storeFor(scope).setFollowing(scope.worldId, scope.campaignId, pack, channel, target.personaId, account, following)
    }

    suspend fun editPulseMessage(target: Target, pack: String, channel: String, post: String,
                                  reply: String?, original: String, replacement: String?,
                                  details: Map<String, String>? = null,
                                  expectedRevision: AppDataRevision = dataCoordinator.captureRevision()) = local(expectedRevision) {
        val scope = pulseScope(resolve(target))
        storeFor(scope).editMessage(scope.worldId, scope.campaignId, pack, channel, post,
            reply, original, replacement, details)
    }

    suspend fun preparePulseFromMessage(target: Target, pack: String, channel: String, generation: PulseGeneration): PendingPulse =
        local {
            val state = resolve(target)
            val scope = pulseScope(state)
            val request = PulseRefreshPlanner(storeFor(scope)).prepareManualRefresh(
                scope.worldId, scope.campaignId, pack, channel, listOf(generation.eventId), maxPosts = 1
            )
            val owner = requireNotNull(request.accounts.firstOrNull { it.id == generation.accountId }) {
                "This account is no longer available."
            }
            PendingPulse(target, scope.worldId, scope.campaignId, state.chapterId, pack, channel,
                request.copy(accounts = listOf(owner)), dataCoordinator.captureRevision())
        }

    private suspend fun personaPublicName(target: Target): String =
        requireNotNull(database.personaDao().getPersonaById(target.personaId)) { "This Persona no longer exists." }
            .personaName.trim().take(120).ifBlank { "Persona" }

    suspend fun savePulseToStory(target: Target, packId: String, channelId: String, postId: String, replyId: String? = null): Unit = local {
        val channel = feed(target).firstOrNull { it.id == packId }?.channels?.firstOrNull { it.id == channelId }
        val post = requireNotNull(channel?.posts?.firstOrNull { it.id == postId }) { "This post is no longer in the feed." }
        val reply = replyId?.let { id -> requireNotNull(post.replies.firstOrNull { it.id == id }) { "This reply is no longer in the feed." } }
        val selectedKind = reply?.kind ?: post.kind
        val rumor = selectedKind == "rumor"
        val byline = reply?.byline ?: post.byline
        val text = reply?.text ?: post.text
        val note = if (rumor) "Unverified public rumor by $byline on World Pulse (do not treat as established fact): $text"
            else "Public World Pulse ${if (reply == null) "post" else "reply"} by $byline: $text"
        com.example.domain.repository.StoryMemoryRepository(database, dataCoordinator).savePublicPulse(
            target.chatId, "pulse-" + digest(listOf(target.chatId, packId, channelId, postId, replyId.orEmpty())), note, rumor
        )
    }

    /** Display only this story or playthrough's reviewed starter, not posts from sibling stories. */
    suspend fun feed(target: Target): List<FeedPack> = local {
        val state = resolve(target)
        val scope = pulseScope(state)
        val store = storeFor(scope)
        val templates = store.templates(scope.worldId)
        val starters = store.campaignStarters(scope.worldId, scope.campaignId)
        val pure = templates.filterKeys { id -> starters.values.none { it.templateId == id } ||
            // A template-only feed with player activity must stay visible if a starter is imported later.
            hasPulseParticipation(store, scope, id, templates.getValue(id)) }
            .map { (id, template) -> Triple(id, template, null) }
        val withPosts = starters.mapNotNull { (id, starter) ->
            templates[starter.templateId]?.let { Triple(id, it, starter.stateJson) }
        }
        (withPosts + pure).map { (id, template, starter) ->
            val config = JSONObject(template)
            val accounts = config.getJSONArray("accounts").objects().associateBy { it.getString("id") }
            val starterObject = starter?.let(::JSONObject)
            val posts = starterObject?.getJSONArray("posts")?.objects().orEmpty()
            val events = starterObject?.getJSONArray("publicEvents")?.objects().orEmpty()
                .filter { it.getString("visibility") == "public" }
                .map { PulseRefreshPlanner.PublicEvent(it.getString("id"), it.getString("summary")) }
            fun byline(account: JSONObject) = "${account.getString("displayName")} · @" + account.getString("handle").removePrefix("@")
            val channels = config.getJSONArray("platforms").objects().map { platform ->
                val platformId = platform.getString("id")
                val participation = store.participation(scope.worldId, scope.campaignId, id, platformId)
                val generatedHere = store.publishedPosts(scope.worldId, scope.campaignId, id, platformId)
                    .asReversed().filter { accounts[it.accountId]?.getString("platformId") == platformId }
                val personaIds = participation.posts.map { it.id }.toSet()
                fun withEngagement(post: FeedPost): FeedPost? {
                    val revision = participation.revisions[post.id]
                    if (revision?.deleted == true) return null
                    val likes = participation.likes[post.id].orEmpty()
                    val replies = participation.replies[post.id].orEmpty().map { FeedReply(it.name, "persona", it.text, it.id) }
                    return post.copy(text = revision?.text ?: post.text,
                        kind = if (post.kind == "rumor" || revision?.details?.get("_rumor") == "true") "rumor" else post.kind,
                        details = (revision?.details?.takeIf { it.isNotEmpty() } ?: post.details) - "_rumor",
                        likes = likes.size, liked = target.personaId in likes,
                        replies = (post.replies + replies).mapNotNull { reply ->
                            val edit = participation.revisions[store.messageKey(post.id, reply.id)]
                            if (edit?.deleted == true) null else reply.copy(text = edit?.text ?: reply.text,
                                kind = if (reply.kind == "rumor" || edit?.details?.get("_rumor") == "true") "rumor" else reply.kind,
                                details = (edit?.details?.takeIf { it.isNotEmpty() } ?: reply.details) - "_rumor")
                        })
                }
                val personaPosts = participation.posts.asReversed().mapNotNull { post ->
                    val reactions = generatedHere.filter { it.eventId == post.id }.map {
                        FeedReply(byline(accounts.getValue(it.accountId)), it.kind, it.text, it.id,
                            PulseGeneration(it.accountId, it.eventId), it.details)
                    }
                    withEngagement(FeedPost(post.id, post.name, "persona", post.text, reactions, sharedEvent = post.sharedEvent))
                }
                val generated = generatedHere.filterNot { it.eventId in personaIds }.mapNotNull { post ->
                    withEngagement(FeedPost(post.id, byline(accounts.getValue(post.accountId)), post.kind, post.text, emptyList(),
                        generation = PulseGeneration(post.accountId, post.eventId), details = post.details, accountId = post.accountId))
                }
                val starterPosts = posts.mapNotNull { post ->
                    val owner = accounts[post.getString("accountId")]?.takeIf { it.getString("platformId") == platformId }
                        ?: return@mapNotNull null
                    withEngagement(FeedPost(post.getString("id"), byline(owner), post.getString("kind"), post.getString("text"),
                        post.optJSONArray("replies")?.objects().orEmpty().mapNotNull { reply ->
                            accounts[reply.getString("accountId")]?.takeIf { it.getString("platformId") == platformId }?.let { author ->
                                FeedReply(byline(author), reply.getString("kind"), reply.getString("text"), reply.getString("id"))
                            }
                        }, accountId = post.getString("accountId")))
                }
                val shared = personaPosts.filter { it.sharedEvent }.map { PulseRefreshPlanner.PublicEvent(it.id, it.text) }
                val following = participation.follows[target.personaId].orEmpty()
                val platformAccounts = accounts.values.filter { it.getString("platformId") == platformId }.map {
                    val accountId = it.getString("id")
                    FeedAccount(accountId, byline(it), accountId in following)
                }
                FeedChannel(platformId, platform.getString("name"), personaPosts + generated + starterPosts,
                    events + shared, platformAccounts.isNotEmpty(), platform.getString("style"), platformAccounts,
                    icon = platform.optString("icon").ifBlank { null },
                    accentColor = platform.optString("accentColor").removePrefix("#").toLongOrNull(16)
                        ?.takeIf { it in 0..0xFFFFFF }?.let { 0xFF000000 or it })
            }
            FeedPack(id, config.getString("name"), channels, events)
        }
    }

    private fun hasPulseParticipation(store: PulseImportStore, scope: PhoneScope, id: String, template: String): Boolean =
        JSONObject(template).getJSONArray("platforms").objects().any { row ->
            val social = store.participation(scope.worldId, scope.campaignId, id, row.getString("id"))
            social.posts.isNotEmpty() || social.replies.isNotEmpty() || social.likes.isNotEmpty() ||
                social.follows.isNotEmpty() || social.revisions.isNotEmpty()
        }

    private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

    private suspend fun resolve(target: Target): Resolved = database.withTransaction {
        val chats=database.chatDao()
        val campaignDao=database.campaignDao()
        val chapter = campaignDao.chapterForChat(target.chatId)
        val campaign = chapter?.let { requireNotNull(campaignDao.getCampaign(it.campaignId)) }
        if (chapter != null) require(chapter.ordinal in 1..Int.MAX_VALUE.toLong()) { "Chapter number is out of range." }
        val localId = "story-only:" + digest(listOf(target.chatId))
        val localScope = PhoneScope(localId, localId, target.personaId)
        require(chats.getPersonaParticipantsForChat(target.chatId).first().any { it.personaId==target.personaId && it.isActive }) {
            "This Persona is not active in the selected chapter."
        }
        val summary=requireNotNull(chats.getChatSummaryById(target.chatId))
        val leadIds=chats.getParticipantsForChatOnce(target.chatId).filter { it.isActive }.map { it.characterId }.toSet()
        val leads=summary.characters.filter { it.characterId in leadIds }.map {
            Contact("character:${it.characterId}",it.displayName,ContactRole.LEAD)
        }
        val chapters = if (chapter != null && campaign != null)
            campaignDao.chapters(campaign.campaignId).filter { it.ordinal <= chapter.ordinal }
                .map { it.chatId to it.title }
        else listOf(target.chatId to null)
        val npcs = chapters.flatMap { (chatId, title) ->
            val eligible = chatId == target.chatId || chats.getPersonaParticipantsForChat(chatId).first()
                .any { it.personaId == target.personaId && it.isActive }
            if (!eligible) emptyList() else database.npcDao().getDossiers(chatId).map {
                Contact("npc:${it.npcId}", it.displayName, ContactRole.NPC, title)
            }
        }
        val currentNpcIds = database.npcDao().getDossiers(target.chatId).map { "npc:${it.npcId}" }
        val authored = database.scenarioDao().session(target.chatId)?.let { ScenarioCodec.decode(it.definitionJson).npcs }.orEmpty()
        // Scenario templates can be reused; their authored NPC IDs are local to this Story.
        val authoredById = authored.associateBy { "scenario:" + digest(listOf(target.chatId, it.npcId)) }
        val authoredContacts = authoredById.map { (id, npc) ->
            Contact(id, npc.name.ifBlank { "NPC" }, ContactRole.NPC, chapter?.title, linkedPortraitId = npc.sourceCharacterId)
        }
        val scope = if (campaign == null) localScope else PhoneScope(campaign.worldId, campaign.campaignId, target.personaId)
        Resolved(scope, chapter?.chapterId ?: localId, chapter?.ordinal?.toInt() ?: 1,
            (leads + npcs + authoredContacts).distinctBy { it.id },
            (leads.map { it.id } + currentNpcIds + authoredById.keys).toSet(),
            campaign != null, localScope,
            if (campaign == null) emptySet() else phone.contacts(localScope).map { it.id }.toSet())
    }

    private fun Resolved.thread(contactId: String): ThreadKey {
        require(available.any { it.id==contactId }) { "This contact is not available in the selected chapter." }
        return ThreadKey(if (contactId in localThreads) localScope else scope, contactId)
    }
    private fun Resolved.textChapter(contactId: String): Int = if (contactId in localThreads) 1 else ordinal

    private fun register(state: Resolved, contactId: String): ThreadKey = state.thread(contactId).also { key ->
        val contact=state.available.first { it.id==contactId }
        phone.registerContact(key,contact.role,contact.name.take(120).ifBlank { "Contact" })
    }

    // An already-populated local feed stays with its Story if one later links a Campaign.
    // Never promote previously local posts to a shared timeline just by linking the Story.
    private fun pulseScope(state: Resolved): PhoneScope =
        if (!state.campaignLinked || storeFor(state.localScope).templates(state.localScope.worldId).isNotEmpty())
            state.localScope else state.scope

    private fun storeFor(scope: PhoneScope) = PulseImportStore(pulseDirectory, object : PulseImportStore.Membership {
        override fun worldExists(worldId: String) = scope.worldId == worldId
        override fun campaignBelongsToWorld(worldId: String, campaignId: String) =
            scope.worldId == worldId && scope.campaignId == campaignId
    })

    companion object {
        internal val customFeedExample = """
            {"format":"elsewhere.world-pulse.feed-pack","version":1,"name":"Story Feed",
             "platforms":[{"id":"timeline","name":"Timeline","style":"timeline"}],
             "accounts":[{"id":"local_regular","platformId":"timeline","handle":"localregular",
                          "displayName":"Local Regular","role":"Public commenter"}]}
        """.trimIndent()
        const val CAMPAIGN_REQUIRED = "Link this Story to a Campaign to save texts to Campaign lore or World Canon."
    }

    private fun digest(parts: List<String>): String =
        MessageDigest.getInstance("SHA-256").digest(parts.joinToString("\u0000").toByteArray()).joinToString("") { "%02x".format(it) }

    private suspend fun <T> local(
        revision: AppDataRevision = dataCoordinator.captureRevision(),
        block: suspend () -> T
    ): T = withContext(Dispatchers.IO) { dataCoordinator.withMutation(revision, block) }
    override fun close() = phone.close()
}
