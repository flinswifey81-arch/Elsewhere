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
        val campaignLinked: Boolean, val pulseCampaignLinked: Boolean, val groupEligibleIds: Set<String> = emptySet()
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
        Inbox(state.scope.worldId, state.scope.campaignId, state.chapterId, contacts, state.campaignLinked, pulseShared, state.currentActors)
    }

    internal data class GroupSummary(
        val group: PhoneGroup, val members: List<GroupParticipant>, val latest: GroupMessage?, val unread: Int
    )

    internal data class PendingGroupReply(
        val target: Target, val snapshot: GroupReplySnapshot, val input: PhoneTextInput,
        val revision: AppDataRevision, val wackBoundary: Long?
    )

    // Each group belongs to a Story (not to its Campaign). This key stays valid for old saved texts
    // after a Wack, while the generation lease checks whether a Wack happened in flight.
    private fun Resolved.groupCutoff() = GroupProvenance(ordinal, "story")
    private suspend fun groupWriteCutoff(target: Target, state: Resolved): GroupProvenance {
        val boundary = database.chatDao().getChatById(target.chatId)?.contextResetOrderIndex
        val selected = database.messageDao().getPhoneSelectedTurns(target.chatId, boundary, 1).firstOrNull()
        return state.groupCutoff().copy(storyAnchorId = selected?.messageId)
    }

    private fun Target.groupKey(id: String) = PhoneGroupKey(GroupScope(chatId, personaId), id)

    internal suspend fun groups(target: Target): List<GroupSummary> = local {
        val cutoff = resolve(target).groupCutoff()
        phone.groups.list(GroupScope(target.chatId, target.personaId), cutoff).map { group ->
            GroupSummary(group, phone.groups.participants(group.key, cutoff),
                phone.groups.historyPage(group.key, cutoff, 1).messages.lastOrNull(),
                phone.groups.unreadCount(group.key, cutoff))
        }
    }

    internal suspend fun saveGroup(target: Target, id: String?, name: String, memberIds: Set<String>): String = local {
        require(name.trim().length in 1..120) { "Name this group before saving." }
        val state = resolve(target)
        val cutoff = groupWriteCutoff(target, state)
        val key = target.groupKey(id ?:  java.util.UUID.randomUUID().toString())
        val existing = if (id != null) phone.groups.participants(key, cutoff).associateBy { it.id } else emptyMap()
        val participants = memberIds.map { memberId ->
            state.available.firstOrNull { it.id == memberId && memberId in state.currentActors }
                ?.let { GroupParticipant(it.id, it.role, it.name.take(120)) }
                ?: requireNotNull(existing[memberId]) { "This contact isn't part of the current Story." }
        }
        val now = System.currentTimeMillis()
        if (id == null) phone.groups.create(key.scope, key.groupId, name, participants, cutoff, now)
        else {
            phone.groups.setParticipants(key, cutoff, participants, now)
            phone.groups.rename(key, cutoff, name, now)
        }
        key.groupId
    }

    internal suspend fun groupPage(target: Target, id: String, before: PhoneGroupStore.HistoryCursor? = null) = local {
        phone.groups.historyPage(target.groupKey(id), resolve(target).groupCutoff(), TEXT_PAGE_SIZE, before)
    }

    internal suspend fun readGroup(target: Target, id: String) = local {
        phone.groups.acknowledgeRead(target.groupKey(id), resolve(target).groupCutoff())
    }

    internal suspend fun groupMessage(target: Target, id: String, messageId: String) = local {
        phone.groups.message(target.groupKey(id), resolve(target).groupCutoff(), messageId)
    }

    internal suspend fun groupPhotos(target: Target, id: String, messageId: String) = local {
        phone.groups.photos(target.groupKey(id), resolve(target).groupCutoff(), messageId)
    }

    internal suspend fun shareEarlierGroupText(target: Target, groupId: String, messageId: String, memberId: String) = local {
        val state = resolve(target)
        require(memberId in state.currentActors) { "This participant isn't active in the Story." }
        phone.groups.shareEarlierMessage(target.groupKey(groupId), state.groupCutoff(), messageId, memberId,
            System.currentTimeMillis())
    }

    internal suspend fun groupDetails(target: Target, id: String, messageId: String) = local {
        phone.groups.generationDetails(target.groupKey(id), resolve(target).groupCutoff(), messageId)
    }

    internal suspend fun editGroupText(target: Target, id: String, messageId: String, text: String) = local {
        val key = target.groupKey(id)
        val cutoff = resolve(target).groupCutoff()
        val expected = requireNotNull(phone.groups.message(key, cutoff, messageId)) { "This text is unavailable." }
        phone.groups.editMessage(key, cutoff, expected, text.trim())
    }

    internal suspend fun deleteGroupText(target: Target, id: String, messageId: String) = local {
        val key = target.groupKey(id)
        val cutoff = resolve(target).groupCutoff()
        val expected = requireNotNull(phone.groups.message(key, cutoff, messageId)) { "This text is unavailable." }
        phone.groups.deleteMessage(key, cutoff, expected)
    }

    internal suspend fun saveGroupText(target: Target, groupId: String, text: String, photos: List<ByteArray>): String = local {
        val id = java.util.UUID.randomUUID().toString()
        val cutoff = groupWriteCutoff(target, resolve(target))
        val persona = requireNotNull(database.personaDao().getPersonaById(target.personaId)).personaName
        phone.groups.savePersona(target.groupKey(groupId), cutoff, id, persona.take(120).ifBlank { "Persona" },
            text.trim(), System.currentTimeMillis(), photos)
        id
    }

    internal suspend fun prepareGroupReply(
        target: Target, groupId: String, speakerId: String?, messageId: String, continuation: Boolean = false,
        useLiveStoryContext: Boolean = false
    ): PendingGroupReply = local {
        val key = target.groupKey(groupId)
        val state = resolve(target)
        val cutoff = groupWriteCutoff(target, state)
        val row = requireNotNull(phone.groups.message(key, cutoff, messageId)) { "This text is unavailable." }
        val replay = row.takeIf { it.message.speaker == Speaker.CONTACT }
        val speaker = replay?.senderId ?: requireNotNull(speakerId) { "Choose one group participant to reply." }
        if (replay == null) require(speaker in state.currentActors) { "That participant isn't active in this Story." }
        val source = if (replay == null) messageId else requireNotNull(replay.sourceId) { "This reply has no safe replay context." }
        val snapshot = phone.groups.prepareReply(key, cutoff, speaker, source, replay?.message?.id, continuation,
            retry = replay == null && !useLiveStoryContext)
        val boundary = database.chatDao().getChatById(target.chatId)?.contextResetOrderIndex
        val historical = replay != null || !useLiveStoryContext
        val eligibleContext = assembleTextContext(target, speaker, snapshot.source.message.text, historical)
        val context = eligibleContext.copy(bankEntries = emptyList(),
            identity = if (historical) listOf("Recorded group reply speaker: ${snapshot.speaker.name}") else eligibleContext.identity)
        val sourcePhotos = phone.groups.photos(key, cutoff, source).map { it.jpeg }
        val priorPhotos = snapshot.eligible.asReversed().asSequence()
            .filter { it.message.id != source && it.message.speaker == Speaker.PERSONA && it.message.hasPhoto }
            .take(PhoneStore.MAX_ATTACHMENTS)
            .associate { it.message.id to phone.groups.photos(key, cutoff, it.message.id).map { photo -> photo.jpeg } }
        PendingGroupReply(target, snapshot, PhoneTextInput(snapshot.request, context, continuation,
            doubleText = replay == null, outgoingAttachments = sourcePhotos, historicalAttachments = priorPhotos),
            dataCoordinator.captureRevision(), boundary)
    }

    internal suspend fun previewGroupText(
        target: Target, groupId: String, speakerId: String?, draft: String, photos: List<ByteArray>
    ): PhoneTextInput = local {
        val speaker = requireNotNull(speakerId) { "Choose one group participant to inspect." }
        val state = resolve(target)
        require(speaker in state.currentActors) { "This participant is no longer active in the Story." }
        val key = target.groupKey(groupId)
        val cutoff = state.groupCutoff()
        val name = requireNotNull(database.personaDao().getPersonaById(target.personaId)).personaName.take(120).ifBlank { "Persona" }
        val snapshot = phone.groups.previewReply(key, cutoff, speaker, java.util.UUID.randomUUID().toString(), name,
            draft.trim().ifBlank { if (photos.isEmpty()) "[Draft text preview]" else PhonePhotoContract.PHOTO_ONLY }, photos.size)
        val eligible = snapshot.eligible.asReversed().asSequence().filter {
            it.message.id != snapshot.source.message.id && it.message.speaker == Speaker.PERSONA && it.message.hasPhoto
        }.take(PhoneStore.MAX_ATTACHMENTS).associate { row ->
            row.message.id to phone.groups.photos(key, cutoff, row.message.id).map { it.jpeg }
        }
        PhoneTextInput(snapshot.request, assembleTextContext(target, speaker, draft, historical = false)
            .copy(bankEntries = emptyList()), outgoingAttachments = photos, historicalAttachments = eligible)
    }

    internal suspend fun saveReviewedGroupNote(target: Target, groupId: String, id: String, reviewed: String) = local {
        val state = resolve(target)
        requireNotNull(phone.groups.message(target.groupKey(groupId), state.groupCutoff(), id)) {
            "The original group text is no longer available."
        }
        // Explicit Storyteller-only memory. Membership is not a grant of private Story knowledge.
        com.example.domain.repository.StoryMemoryRepository(database, dataCoordinator).saveManual(target.chatId, reviewed)
    }

    internal suspend fun groupNotifications(target: Target): List<PhoneActivityNotice> = local {
        val cutoff = resolve(target).groupCutoff()
        phone.groups.list(GroupScope(target.chatId, target.personaId), cutoff).flatMap { group ->
            phone.groups.historyPage(group.key, cutoff, 40).messages.filter { it.message.speaker == Speaker.CONTACT }.map { row ->
                val link = PhoneActivityLink(PhoneActivityKind.GROUP_TEXT, group.key.groupId, row.message.id)
                PhoneActivityNotice(phoneNoticeId(link), row.message.timestamp, group.name,
                    "${row.senderName}: ${row.message.text}".take(240), link)
            }
        }.sortedByDescending { it.time }.take(240)
    }

    internal suspend fun validateGroupSend(pending: PendingGroupReply) = local(pending.revision) {
        val state = resolve(pending.target)
        require(database.chatDao().getChatById(pending.target.chatId)?.contextResetOrderIndex == pending.wackBoundary) {
            "Story continuity changed before the group reply. No request was sent."
        }
        if (pending.snapshot.original == null) require(pending.snapshot.speaker.id in state.currentActors) {
            "The selected speaker is no longer active in this Story."
        }
        phone.groups.requireCurrentReply(pending.snapshot)
    }

    internal suspend fun storeGroupReply(
        pending: PendingGroupReply, replyId: String, body: PhonePhotoContract.Reply, details: PhoneGenerationDetails
    ) = local(pending.revision) {
        val state = resolve(pending.target)
        require(database.chatDao().getChatById(pending.target.chatId)?.contextResetOrderIndex == pending.wackBoundary) {
            "Story continuity changed before the group reply arrived."
        }
        if (pending.snapshot.original == null) require(pending.snapshot.speaker.id in state.currentActors) {
            "The selected participant left the Story before replying."
        }
        phone.groups.commitReply(pending.snapshot, replyId, body.text, System.currentTimeMillis(), details,
            body.secondText, body.secondText?.let { "$replyId-2" })
    }

    internal suspend fun saveReviewedPhoneNote(target: Target, text: String) = local {
        resolve(target)
        com.example.domain.repository.StoryMemoryRepository(database, dataCoordinator).saveManual(target.chatId, text)
    }

    internal suspend fun privateNotifications(target: Target): List<PhoneActivityNotice> = local {
        val state = resolve(target)
        if (!phone.existsOnDisk()) return@local emptyList()
        state.available.flatMap { contact ->
            phone.history(state.thread(contact.id), state.textChapter(contact.id), 40)
                .filter { it.speaker == Speaker.CONTACT }
                .map { message ->
                    val link = PhoneActivityLink(PhoneActivityKind.TEXT, contact.id, message.id)
                    val preview = if (message.hasPhoto && message.text == PhonePhotoContract.PHOTO_ONLY)
                        "Photo" else message.text.take(240)
                    PhoneActivityNotice(phoneNoticeId(link), message.timestamp, contact.name, preview, link)
                }
        }.sortedByDescending { it.time }.take(240)
    }

    internal suspend fun pulseNotifications(target: Target): List<PhoneActivityNotice> =
        feed(target).flatMap { pack -> pack.channels.flatMap { channel ->
            val platform = pack.id + "\u0000" + channel.id
            channel.posts.flatMap { post ->
                buildList {
                    if (post.personaAuthor != target.personaId) post.savedAtMs?.let { time ->
                        val link = PhoneActivityLink(PhoneActivityKind.PULSE, platform, post.id)
                        add(PhoneActivityNotice(phoneNoticeId(link), time, channel.name,
                            post.text.ifBlank { "New photo post" }.take(240), link))
                    }
                    post.replies.filter { it.personaAuthor != target.personaId }.forEach { reply ->
                        reply.savedAtMs?.let { time ->
                            val link = PhoneActivityLink(PhoneActivityKind.PULSE, platform, reply.id)
                            add(PhoneActivityNotice(phoneNoticeId(link), time, channel.name, reply.text.take(240), link))
                        }
                    }
                }
            }
        } }.sortedByDescending { it.time }.take(120)

    internal suspend fun deleteSavedGroups(storyId: String) = local { phone.groups.deleteStory(storyId) }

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
        if (contactId.startsWith("group:")) phone.groups.photo(target.groupKey(contactId.substringAfter(':')),
            state.groupCutoff(), messageId, attachmentId)
        else phone.readPhoto(state.thread(contactId), state.textChapter(contactId), messageId, attachmentId)
    }

    internal data class GalleryAttachment(
        val contactId: String, val contactName: String, val messageId: String,
        val speaker: Speaker, val timestamp: Long, val attachmentId: String
    )
    internal class GalleryAttachmentCursor internal constructor(
        internal val target: Target, internal val chapterId: String, internal val speaker: Speaker,
        internal val cursors: Map<String, PhoneStore.PhotoCursor>, internal val exhausted: Set<String>,
        internal val groupCursors: Map<String, PhoneGroupStore.PhotoCursor> = emptyMap()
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
        data class Candidate(
            val attachment: GalleryAttachment, val sequence: Long, val position: Int,
            val privateCursor: PhoneStore.PhotoCursor? = null, val groupCursor: PhoneGroupStore.PhotoCursor? = null
        )
        val cursors = before?.cursors.orEmpty().toMutableMap()
        val groupCursors = before?.groupCursors.orEmpty().toMutableMap()
        val exhausted = before?.exhausted.orEmpty().toMutableSet()
        val pages = state.available.filterNot { it.id in exhausted }.associateWith {
            phone.visiblePhotosPage(state.thread(it.id), state.textChapter(it.id), speaker, pageSize, cursors[it.id])
        }
        val cutoff = state.groupCutoff()
        val groups = phone.groups.list(GroupScope(target.chatId, target.personaId), cutoff)
        val groupPages = groups.filterNot { "group:${it.key.groupId}" in exhausted }.associateWith {
            phone.groups.photosPage(it.key, cutoff, speaker, pageSize, groupCursors[it.key.groupId], includeBytes = false)
        }
        val pooled = pages.flatMap { (contact, page) -> page.photos.map { photo ->
            Candidate(GalleryAttachment(contact.id, contact.name, photo.messageId, speaker, photo.timestamp,
                photo.attachmentId), photo.sequence, photo.position, privateCursor = photo.cursorAfter)
        } } + groupPages.flatMap { (group, page) -> page.photos.map { photo ->
            val message = photo.message.message
            Candidate(GalleryAttachment("group:${group.key.groupId}", group.name, message.id, speaker,
                message.timestamp, photo.attachment.id), photo.message.sequence,
                -photo.attachment.position, groupCursor = photo.cursorAfter)
        } }
        val selected = pooled.sortedWith(compareByDescending<Candidate> { it.attachment.timestamp }
            .thenByDescending { it.sequence }.thenBy { it.position }.thenBy { it.attachment.contactId }).take(pageSize)
        val consumed = selected.groupBy { it.attachment.contactId }
        for ((contact, page) in pages) {
            val taken = consumed[contact.id].orEmpty()
            taken.lastOrNull()?.privateCursor?.let { cursors[contact.id] = it }
            if (taken.size == page.photos.size && page.older == null) exhausted += contact.id
        }
        for ((group, page) in groupPages) {
            val id = group.key.groupId
            val taken = consumed["group:$id"].orEmpty()
            taken.lastOrNull()?.groupCursor?.let { groupCursors[id] = it }
            if (taken.size == page.photos.size && page.older == null) exhausted += "group:$id"
        }
        val older = GalleryAttachmentCursor(target, state.chapterId, speaker, cursors, exhausted, groupCursors)
            .takeIf { state.available.any { contact -> contact.id !in exhausted } ||
                groups.any { "group:${it.key.groupId}" !in exhausted } }
        GalleryAttachmentPage(selected.map { it.attachment }, older)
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
        PendingText(target, contactId, source?.id ?: regeneration.previousReply.id,
            source?.timestamp ?: regeneration.previousReply.timestamp, regeneration.request, state.chapterId,
            thread, dataCoordinator.captureRevision(), regeneration,
            assembleTextContext(target, contactId, source?.text.orEmpty(), historical = true),
            outgoingAttachments = source?.let { phone.readPhotos(thread, state.textChapter(contactId), it.id).map { photo -> photo.jpeg } }.orEmpty(),
            contactName = state.available.first { it.id == contactId }.name,
            historicalAttachments = priorTextPhotos(thread, state.textChapter(contactId), regeneration.request, source?.id))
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

    suspend fun reviseReviewedPack(preview: FeedPreview, feedId: String, expectedDefinition: String) = local(preview.revision) {
        val scope = pulseScope(resolve(preview.target))
        require(scope.worldId == preview.content.worldId && scope.campaignId == preview.content.campaignId) {
            "The chapter changed after review. Open Feed Packs again."
        }
        preview.store.revise(preview.content, feedId, expectedDefinition)
    }

    suspend fun editPulsePlatform(target: Target, feedId: String, platformId: String,
                                  branding: PulseImportStore.Branding, expected: PulseImportStore.Branding) = local {
        val scope = pulseScope(resolve(target))
        storeFor(scope).editPlatform(scope.worldId, scope.campaignId, feedId, platformId, branding, expected)
    }

    suspend fun readPulsePhotos(target: Target, feedId: String, platformId: String, postId: String): List<ByteArray> = local {
        val scope = pulseScope(resolve(target))
        storeFor(scope).readPublicPhotos(scope.worldId, scope.campaignId, feedId, platformId, postId)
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

    suspend fun preparePulse(target: Target, starter: String, platform: String, events: List<String>, maxPosts: Int = 4): PendingPulse = local {
        val state = resolve(target)
        val scope = pulseScope(state)
        val world = scope.worldId
        val campaign = scope.campaignId
        PendingPulse(target, world, campaign, state.chapterId, starter, platform,
            PulseRefreshPlanner(storeFor(scope)).prepareManualRefresh(world, campaign, starter, platform, events, maxPosts),
            dataCoordinator.captureRevision())
    }

    suspend fun publishPulse(pending: PendingPulse, posts: List<PulseGeneratedPost>, details: Map<String, String> = emptyMap()): Int = local(pending.revision) {
        val state = resolve(pending.target)
        val scope = pulseScope(state)
        require(scope.worldId == pending.world && scope.campaignId == pending.campaign &&
            state.chapterId == pending.chapter) { "The playthrough changed. Open the feed and start a new preview." }
        val store = storeFor(scope)
        val current = PulseRefreshPlanner(store).prepareManualRefresh(
            pending.world, pending.campaign, pending.starter, pending.platform,
            pending.request.events.map { it.id }, pending.request.maxPosts
        )
        require(current.events == pending.request.events && current.platformName == pending.request.platformName &&
            current.accounts.containsAll(pending.request.accounts)) {
            "The public events or account definitions changed after preview. Review a fresh request."
        }
        store.publishReviewedBatch(pending.world, pending.campaign, pending.starter, pending.platform,
            pending.request.events.map { it.id }.toSet(), pending.request.maxPosts, posts, details)
    }

    data class PulseGeneration(val accountId: String, val eventId: String)
    data class FeedReply(val byline: String, val kind: String, val text: String, val id: String,
        val generation: PulseGeneration? = null, val details: Map<String, String> = emptyMap(),
        val savedAtMs: Long? = null, val personaAuthor: String? = null)
    data class FeedPost(
        val id: String, val byline: String, val kind: String, val text: String, val replies: List<FeedReply>,
        val liked: Boolean = false, val likes: Int = 0, val sharedEvent: Boolean = false,
        val generation: PulseGeneration? = null, val details: Map<String, String> = emptyMap(),
        val accountId: String? = null, val photoCount: Int = 0,
        val savedAtMs: Long? = null, val personaAuthor: String? = null,
    )
    data class FeedAccount(val id: String, val byline: String, val following: Boolean, val publicBio: String? = null)
    data class FeedChannel(
        val id: String, val name: String, val posts: List<FeedPost>,
        val publicEvents: List<PulseRefreshPlanner.PublicEvent> = emptyList(),
        val canGenerate: Boolean = false,
        val style: String = "timeline",
        val accounts: List<FeedAccount> = emptyList(),
        val icon: String? = null,
        val accentColor: Long? = null,
        val branding: PulseImportStore.Branding = PulseImportStore.Branding(name, style, icon, null),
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

    suspend fun postAsPersona(target: Target, pack: String, channel: String, text: String, sharePublicEvent: Boolean,
                              publicPhotos: List<ByteArray> = emptyList(),
                              expectedRevision: AppDataRevision = dataCoordinator.captureRevision()) = local(expectedRevision) {
        val state = resolve(target)
        val scope = pulseScope(state)
        storeFor(scope).publishAsPersona(scope.worldId, scope.campaignId, pack, channel,
            target.personaId, personaPublicName(target), text, sharePublicEvent, publicPhotos)
    }

    suspend fun replyAsPersona(target: Target, pack: String, channel: String, post: String, text: String,
                               expectedRevision: AppDataRevision = dataCoordinator.captureRevision()) = local(expectedRevision) {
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
        require(text.isNotBlank()) { "Add a public caption before saving this post to Story." }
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
                    .sortedByDescending { it.savedAtMs ?: Long.MIN_VALUE }
                val personaIds = participation.posts.map { it.id }.toSet()
                fun withEngagement(post: FeedPost): FeedPost? {
                    val revision = participation.revisions[post.id]
                    if (revision?.deleted == true) return null
                    val likes = participation.likes[post.id].orEmpty()
                    val replies = participation.replies[post.id].orEmpty().map { FeedReply(it.name, "persona", it.text, it.id, savedAtMs = it.savedAtMs, personaAuthor = it.personaId) }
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
                            PulseGeneration(it.accountId, it.eventId), it.details, savedAtMs = it.savedAtMs)
                    }
                    withEngagement(FeedPost(post.id, post.name, "persona", post.text, reactions, sharedEvent = post.sharedEvent,
                        photoCount = post.photoCount, savedAtMs = post.savedAtMs, personaAuthor = post.personaId))
                }
                val generated = generatedHere.filterNot { it.eventId in personaIds }.mapNotNull { post ->
                    withEngagement(FeedPost(post.id, byline(accounts.getValue(post.accountId)), post.kind, post.text, emptyList(),
                        generation = PulseGeneration(post.accountId, post.eventId), details = post.details, accountId = post.accountId,
                        savedAtMs = post.savedAtMs))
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
                    FeedAccount(accountId, byline(it), accountId in following, it.optString("publicBio").ifBlank { null })
                }
                val chronological = (personaPosts + generated).sortedByDescending { it.savedAtMs ?: Long.MIN_VALUE }
                FeedChannel(platformId, platform.getString("name"), chronological + starterPosts,
                    events + shared, platformAccounts.isNotEmpty(), platform.getString("style"), platformAccounts,
                    icon = platform.optString("icon").ifBlank { null },
                    accentColor = platform.optString("accentColor").removePrefix("#").toLongOrNull(16)
                        ?.takeIf { it in 0..0xFFFFFF }?.let { 0xFF000000 or it },
                    branding = PulseImportStore.Branding(platform.getString("name"), platform.getString("style"),
                        platform.optString("icon").ifBlank { null }, platform.optString("accentColor").ifBlank { null }))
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
