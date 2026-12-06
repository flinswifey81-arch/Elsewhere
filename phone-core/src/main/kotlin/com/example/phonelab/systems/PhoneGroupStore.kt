package com.example.phonelab.systems

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Groups never use Campaign keys, one-to-one contact histories, or an omniscient prompt. */
data class GroupScope(val storyId: String, val personaId: String) {
    init { stableId(storyId); stableId(personaId) }
}
data class PhoneGroupKey(val scope: GroupScope, val groupId: String) {
    init { stableId(groupId) }
}
data class GroupParticipant(val id: String, val role: ContactRole, val name: String) {
    init { stableId(id); boundedText(name, 120) }
}
data class GroupProvenance(val chapter: Int, val branchId: String, val storyAnchorId: String? = null) {
    init { chapter(chapter); stableId(branchId); storyAnchorId?.let(::stableId) }
}
data class PhoneGroup(val key: PhoneGroupKey, val name: String, val createdAt: Long, val updatedAt: Long,
                      val lastReadSequence: Long, val creation: GroupProvenance)
data class GroupMessage(
    val message: PhoneMessage, val senderId: String, val senderName: String,
    val provenance: GroupProvenance, val sequence: Long, val recipients: Set<String>,
    internal val editedSequence: Long, val sourceId: String?,
    internal val generationBoundary: Long?, internal val generationMember: GroupParticipant?,
    internal val generationProvenance: GroupProvenance?,
)
data class GroupMembershipEvent(val sequence: Long, val participant: GroupParticipant, val joined: Boolean,
                                val provenance: GroupProvenance)
@ConsistentCopyVisibility
data class GroupReplySnapshot internal constructor(
    val key: PhoneGroupKey, val speaker: GroupParticipant, val source: GroupMessage,
    val original: GroupMessage?, val request: PhoneTextRequest, val eligible: List<GroupMessage>,
    val cutoff: GroupProvenance, val continuation: Boolean, internal val currentCutoff: GroupProvenance,
    internal val boundary: Long, internal val retry: Boolean, internal val writeRevision: Long?,
)

class PhoneGroupStore internal constructor(private val owner: PhoneStore) {
    class HistoryCursor internal constructor(
        internal val key: PhoneGroupKey, internal val cutoff: GroupProvenance, internal val sequence: Long
    )
    data class HistoryPage(val messages: List<GroupMessage>, val older: HistoryCursor?)
    data class GroupPhoto(val key: PhoneGroupKey, val message: GroupMessage, val attachment: PhoneStore.Attachment,
                          val cursorAfter: PhotoCursor)
    class PhotoCursor internal constructor(
        internal val key: PhoneGroupKey, internal val cutoff: GroupProvenance, internal val speaker: Speaker,
        internal val timestamp: Long, internal val sequence: Long, internal val position: Int
    )
    data class PhotoPage(val photos: List<GroupPhoto>, val older: PhotoCursor?)

    fun create(scope: GroupScope, id: String, name: String, participants: List<GroupParticipant>,
               provenance: GroupProvenance, timestamp: Long): PhoneGroup {
        val key = PhoneGroupKey(scope, id)
        val members = validateParticipants(scope, participants, allowEmpty = false)
        return owner.writableDatabase.transaction {
            insertOrThrow("phone_group", null, key.values().apply {
                put("name", boundedText(name.trim(), 120))
                put("created", timestamp); put("updated", timestamp); put("next", 1L)
                put("last_read", 0L); provenance(provenance)
            })
            members.values.forEach { addMembership(key, it, true, provenance, timestamp) }
            requireNotNull(group(key))
        }
    }

    fun list(scope: GroupScope, cutoff: GroupProvenance): List<PhoneGroup> =
        if (!owner.existsOnDisk()) emptyList() else owner.readableDatabase.rows(
            "SELECT gid,name,created,updated,last_read,chapter,branch,anchor FROM phone_group WHERE story=? AND persona=? " +
                "AND chapter<=? AND branch=? ORDER BY updated DESC,gid",
            arrayOf(scope.storyId, scope.personaId, cutoff.chapter.toString(), cutoff.branchId)
        ) { group(scope) }

    fun get(key: PhoneGroupKey, cutoff: GroupProvenance): PhoneGroup? =
        if (!owner.existsOnDisk()) null else owner.readableDatabase.group(key)?.takeIf { it.creation.visibleIn(cutoff) }

    fun rename(key: PhoneGroupKey, cutoff: GroupProvenance, name: String, timestamp: Long): PhoneGroup =
        owner.writableDatabase.transaction {
            requireVisible(key, cutoff)
            update("phone_group", ContentValues().apply { put("name", boundedText(name.trim(), 120)); put("updated", timestamp) },
                GROUP, key.args())
            requireNotNull(group(key))
        }

    fun setParticipants(key: PhoneGroupKey, cutoff: GroupProvenance, participants: List<GroupParticipant>, timestamp: Long) {
        val desired = validateParticipants(key.scope, participants, allowEmpty = true)
        owner.writableDatabase.transaction {
            requireVisible(key, cutoff); requireWritableCutoff(key, cutoff)
            val previousEvents = events(key, cutoff, Long.MAX_VALUE)
            val previousRoles = previousEvents.associate { it.participant.id to it.participant.role }
            require(desired.all { (id, actor) -> previousRoles[id]?.let { it == actor.role } != false }) {
                "A saved group member's role cannot change."
            }
            val current = membersFrom(previousEvents)
            current.values.filter { it.id !in desired }.forEach { addMembership(key, it, false, cutoff, timestamp) }
            desired.values.filter { it.id !in current }.forEach { addMembership(key, it, true, cutoff, timestamp) }
        }
    }

    fun participants(key: PhoneGroupKey, cutoff: GroupProvenance): List<GroupParticipant> =
        owner.readableDatabase.members(key, cutoff, Long.MAX_VALUE).values.toList()

    fun membershipHistory(key: PhoneGroupKey, cutoff: GroupProvenance): List<GroupMembershipEvent> =
        owner.readableDatabase.events(key, cutoff, Long.MAX_VALUE)

    fun message(key: PhoneGroupKey, cutoff: GroupProvenance, id: String): GroupMessage? =
        owner.readableDatabase.find(key, stableId(id))?.takeIf { it.provenance.visibleIn(cutoff) }

    fun photos(key: PhoneGroupKey, cutoff: GroupProvenance, id: String): List<PhoneStore.Attachment> =
        if (message(key, cutoff, id) == null) emptyList() else owner.readableDatabase.attachments(key, id)

    fun photo(key: PhoneGroupKey, cutoff: GroupProvenance, id: String, attachmentId: String): ByteArray? =
        if (message(key, cutoff, id) == null) null else owner.readableDatabase.rows(
            "SELECT jpeg FROM phone_group_photo WHERE $GROUP AND message=? AND attachment=?", key.args(id, stableId(attachmentId))
        ) { getBlob(0) }.singleOrNull()

    fun savePersona(key: PhoneGroupKey, cutoff: GroupProvenance, id: String, personaName: String,
                    text: String, timestamp: Long, photos: List<ByteArray> = emptyList()): GroupMessage {
        stableId(id); boundedText(personaName, 120)
        val checkedPhotos = validatePhotos(photos)
        val body = boundedText(text.ifBlank { if (checkedPhotos.isEmpty()) "" else PhoneStore.PHOTO_ONLY_TEXT }, 4000)
        return owner.writableDatabase.transaction {
            requireVisible(key, cutoff)
            find(key, id)?.let { existing ->
                require(existing.provenance == cutoff && existing.senderId == key.scope.personaId &&
                    existing.senderName == personaName && existing.message.text == body &&
                    existing.message.timestamp == timestamp && attachments(key, id).let { a ->
                        a.size == checkedPhotos.size && a.indices.all { a[it].jpeg.contentEquals(checkedPhotos[it]) }
                    }) { "Message ID already used." }
                return@transaction existing
            }
            requireWritableCutoff(key, cutoff)
            val recipients = members(key, cutoff, Long.MAX_VALUE).keys
            require(recipients.isNotEmpty()) { "Add a participant before texting this group." }
            addMessage(key, cutoff, id, key.scope.personaId, personaName, body, timestamp, recipients,
                checkedPhotos, null, null, null, null, null)
        }
    }

    fun prepareReply(key: PhoneGroupKey, cutoff: GroupProvenance, speakerId: String, sourceId: String,
                     replayId: String? = null, continuation: Boolean = false, retry: Boolean = false): GroupReplySnapshot =
        owner.readableDatabase.transaction { prepare(key, cutoff, speakerId, sourceId, replayId, continuation, retry) }

    fun requireCurrentReply(snapshot: GroupReplySnapshot) {
        owner.readableDatabase.transaction {
            require(prepare(snapshot.key, snapshot.currentCutoff, snapshot.speaker.id, snapshot.source.message.id,
                snapshot.original?.message?.id, snapshot.continuation, snapshot.retry) == snapshot) {
                "The group changed before this reply. Inspect or retry the selected text."
            }
        }
    }

    /** Commit exactly the selected sender. A double text has the same sender and historical basis. */
    fun commitReply(snapshot: GroupReplySnapshot, replyId: String, text: String, timestamp: Long,
                    details: PhoneGenerationDetails? = null, secondText: String? = null,
                    secondReplyId: String? = null): GroupMessage {
        stableId(replyId); boundedText(text, 4000)
        require((secondText == null) == (secondReplyId == null))
        require(snapshot.original == null || secondText == null) { "Historical actions replace only the selected bubble." }
        secondText?.let { boundedText(it, 4000) }
        secondReplyId?.let { require(stableId(it) != replyId) }
        val key = snapshot.key
        return owner.writableDatabase.transaction {
            require(prepare(key, snapshot.currentCutoff, snapshot.speaker.id, snapshot.source.message.id,
                snapshot.original?.message?.id, snapshot.continuation, snapshot.retry) == snapshot) {
                "The group changed before the reply arrived. Retry the selected text."
            }
            val original = snapshot.original
            if (original != null) {
                require(replyId == original.message.id)
                val body = if (snapshot.continuation) boundedText(original.message.text + "\n" + text, 4000) else text
                update("phone_group_text", ContentValues().apply {
                    put("body", body); put("details", details?.json()?.toString())
                    put("edited_seq", next(key, timestamp))
                }, "$GROUP AND id=?", key.args(replyId))
                requireNotNull(find(key, replyId))
            } else {
                require(find(key, replyId) == null && (secondReplyId == null || find(key, secondReplyId) == null)) {
                    "Reply ID already used."
                }
                val currentMembers = members(key, snapshot.currentCutoff, Long.MAX_VALUE).keys
                val recipients = if (snapshot.retry) currentMembers.intersect(members(key, snapshot.cutoff, snapshot.boundary).keys)
                    else currentMembers
                val first = addMessage(key, snapshot.currentCutoff, replyId, snapshot.speaker.id, snapshot.speaker.name,
                    text, timestamp, recipients, emptyList(), snapshot.source.message.id, snapshot.boundary,
                    snapshot.speaker, snapshot.cutoff, details)
                if (secondReplyId != null) addMessage(key, snapshot.currentCutoff, secondReplyId, snapshot.speaker.id,
                    snapshot.speaker.name, requireNotNull(secondText), timestamp, recipients, emptyList(),
                    snapshot.source.message.id, snapshot.boundary, snapshot.speaker, snapshot.cutoff, details)
                first
            }
        }
    }

    fun editMessage(key: PhoneGroupKey, cutoff: GroupProvenance, expected: GroupMessage, text: String,
                    timestamp: Long = expected.message.timestamp) {
        val body = boundedText(text.ifBlank { if (expected.message.hasPhoto) PhoneStore.PHOTO_ONLY_TEXT else "" }, 4000)
        owner.writableDatabase.transaction {
            requireCurrent(key, cutoff, expected)
            if (expected.message.text != body) update("phone_group_text",
                ContentValues().apply { put("body", body); put("edited_seq", next(key, timestamp)) },
                "$GROUP AND id=?", key.args(expected.message.id))
        }
    }

    fun deleteMessage(key: PhoneGroupKey, cutoff: GroupProvenance, expected: GroupMessage) {
        owner.writableDatabase.transaction {
            requireCurrent(key, cutoff, expected)
            next(key, expected.message.timestamp)
            check(delete("phone_group_text", "$GROUP AND id=?", key.args(expected.message.id)) == 1)
        }
    }

    fun generationDetails(key: PhoneGroupKey, cutoff: GroupProvenance, id: String): PhoneGenerationDetails? =
        if (message(key, cutoff, id) == null) null else owner.readableDatabase.details(key, id)

    fun acknowledgeRead(key: PhoneGroupKey, cutoff: GroupProvenance) {
        if (get(key, cutoff) == null) return
        owner.writableDatabase.execSQL(
            "UPDATE phone_group SET last_read=MAX(last_read,COALESCE((SELECT MAX(seq) FROM phone_group_text " +
                "WHERE $GROUP AND chapter<=? AND branch=?),0)) WHERE $GROUP",
            key.args(cutoff.chapter.toString(), cutoff.branchId, *key.args())
        )
    }

    fun unreadCount(key: PhoneGroupKey, cutoff: GroupProvenance): Int {
        val g = get(key, cutoff) ?: return 0
        return owner.readableDatabase.rows(
            "SELECT count(*) FROM phone_group_text WHERE $GROUP AND chapter<=? AND branch=? AND seq>? AND sender<>?",
            key.args(cutoff.chapter.toString(), cutoff.branchId, g.lastReadSequence.toString(), key.scope.personaId)
        ) { getInt(0) }.single()
    }

    fun deleteStory(storyId: String) {
        if (owner.existsOnDisk()) owner.writableDatabase.delete("phone_group", "story=?", arrayOf(stableId(storyId)))
    }

    private fun SQLiteDatabase.prepare(
        key: PhoneGroupKey, cutoff: GroupProvenance, speakerId: String, sourceId: String,
        replayId: String?, continuation: Boolean, retry: Boolean,
    ): GroupReplySnapshot {
        requireVisible(key, cutoff)
        require((replayId != null || !continuation) && (replayId == null || !retry))
        val source = requireNotNull(find(key, stableId(sourceId))?.takeIf { it.provenance.visibleIn(cutoff) }) {
            "The originating text is no longer available."
        }
        require(source.senderId == key.scope.personaId) { "Choose a Persona text to answer." }
        val original = replayId?.let {
            requireNotNull(find(key, stableId(it))?.takeIf { row -> row.provenance.visibleIn(cutoff) }) {
                "The selected reply is no longer available."
            }
        }
        require(original == null || (original.senderId == speakerId && original.sourceId == sourceId)) {
            "That bubble was not generated by the selected group participant."
        }
        val currentRevision = if (original == null) latest(key) else null
        val boundary = original?.generationBoundary ?: if (retry) source.sequence else requireNotNull(currentRevision)
        val generationCutoff = original?.generationProvenance ?: if (retry) source.provenance else cutoff
        val member = if (original == null) {
            requireWritableCutoff(key, cutoff)
            require(stableId(speakerId) in members(key, cutoff, requireNotNull(currentRevision))) {
                "That contact is not a current group participant."
            }
            requireNotNull(members(key, generationCutoff, boundary)[speakerId]) {
                "That contact was not a group participant at the selected text."
            }
        } else requireNotNull(original.generationMember)
        require(deliveredBy(key, sourceId, speakerId, boundary) && source.sequence <= boundary && source.editedSequence <= boundary) {
            "The participant did not receive the original text, or the text was edited after that exchange."
        }
        if (original == null && !retry) {
            require(rows("SELECT chapter,branch FROM phone_group_text WHERE $GROUP AND seq>? AND sender=? LIMIT 1",
                key.args(source.sequence.toString(), key.scope.personaId)) { getInt(0) }.isEmpty()) {
                "Select the most recent outgoing group text."
            }
        }
        require(!continuation || requireNotNull(original).message.text.length < 3999) {
            "This reply is already at the text limit. Edit it before continuing."
        }
        val eligible = eligibleMessages(key, generationCutoff, boundary, speakerId, source)
        return GroupReplySnapshot(key, member, source, original, groupRequest(eligible, source, speakerId, original, continuation),
            eligible, generationCutoff, continuation, cutoff, boundary, retry, currentRevision)
    }

    /** Uses the same participant eligibility and shaping as generation without saving a draft text. */
    fun previewReply(key: PhoneGroupKey, cutoff: GroupProvenance, speakerId: String, draftId: String,
                     personaName: String, text: String, attachmentCount: Int = 0): GroupReplySnapshot =
        owner.readableDatabase.transaction {
            requireVisible(key, cutoff); requireWritableCutoff(key, cutoff)
            require(attachmentCount in 0..PhoneStore.MAX_ATTACHMENTS)
            require(find(key, stableId(draftId)) == null) { "Draft ID is already in the conversation." }
            val boundary = latest(key)
            val members = members(key, cutoff, boundary)
            val member = requireNotNull(members[stableId(speakerId)]) { "That contact is not a current group participant." }
            val body = boundedText(text.ifBlank { if (attachmentCount > 0) PhoneStore.PHOTO_ONLY_TEXT else "" }, 4000)
            val sequence = boundary + 1
            val source = GroupMessage(PhoneMessage(draftId, cutoff.chapter, Speaker.PERSONA, body, 0,
                attachmentCount > 0, attachmentCount), key.scope.personaId, boundedText(personaName, 120),
                cutoff, sequence, members.keys, sequence, null, null, null, null)
            val eligible = eligibleMessages(key, cutoff, boundary, speakerId, source)
            GroupReplySnapshot(key, member, source, null, groupRequest(eligible, source, speakerId, null, false),
                eligible, cutoff, false, cutoff, boundary, false, boundary)
        }

    private fun SQLiteDatabase.eligibleMessages(
        key: PhoneGroupKey, generationCutoff: GroupProvenance, boundary: Long, speakerId: String, source: GroupMessage
    ): List<GroupMessage> {
        val prior = rows(
            "SELECT $MESSAGE_COLUMNS FROM phone_group_text WHERE $GROUP AND chapter<=? AND branch=? AND seq<=? " +
                "AND edited_seq<=? AND id<>? AND EXISTS (SELECT 1 FROM phone_group_delivery d WHERE $DELIVERY_JOIN AND d.recipient=? AND d.delivered_seq<=?) " +
                "ORDER BY seq DESC LIMIT ?",
            key.args(generationCutoff.chapter.toString(), generationCutoff.branchId, boundary.toString(),
                boundary.toString(), source.message.id, speakerId, boundary.toString(), (PhoneTextRequest.MAX_ITEMS - 1).toString())
        ) { readMessage(key)(this) }.asReversed()
        return prior + source
    }

    private fun groupRequest(eligible: List<GroupMessage>, source: GroupMessage, speakerId: String,
                             original: GroupMessage?, continuation: Boolean): PhoneTextRequest {
        val turns = eligible.map {
            val m = it.message
            // Untrusted sender labels remain message data, not system instructions.
            val body = if (it == source) m.text else "[${it.senderName}] ${m.text}"
            PhoneTextRequest.Turn(
                if (it.senderId == speakerId) PhoneTextRequest.Role.ASSISTANT else PhoneTextRequest.Role.USER,
                body, m.id, m.hasPhoto, m.attachmentCount
            )
        } + if (continuation && original != null) listOf(
            PhoneTextRequest.Turn(PhoneTextRequest.Role.ASSISTANT, original.message.text, original.message.id),
            PhoneTextRequest.Turn(PhoneTextRequest.Role.USER,
                "[APP DIRECTION] Continue your last text. Only write the new words, without repeating it."),
        ) else emptyList()
        return PhoneTextRequest(
            "This is a private group text. Write only the selected contact's actual text bubbles. " +
                "Do not write for the Persona or other people. Do not add sender headings, physical actions, stage directions, or narration. " +
                "Messages by other members are clearly attributed. Only use messages the selected contact received " +
                "and eligible Story facts that contact knows. Never infer that contact knows anyone's private messages." +
                if (continuation) " Continue the selected contact's last draft without repeating it." else "",
            turns
        )

    }

    private fun SQLiteDatabase.addMessage(
        key: PhoneGroupKey, p: GroupProvenance, id: String, sender: String, name: String, body: String,
        timestamp: Long, recipients: Set<String>, photos: List<ByteArray>, source: String?, boundary: Long?,
        member: GroupParticipant?, generationProvenance: GroupProvenance?, details: PhoneGenerationDetails?,
    ): GroupMessage {
        val seq = next(key, timestamp)
        insertOrThrow("phone_group_text", null, key.values().apply {
            put("id", id); put("seq", seq); put("edited_seq", seq); provenance(p)
            put("sender", sender); put("sender_name", name); put("body", body); put("stamp", timestamp)
            put("source", source); put("basis", boundary); put("source_role", member?.role?.name)
            put("gen_chapter", generationProvenance?.chapter); put("gen_branch", generationProvenance?.branchId)
            put("gen_anchor", generationProvenance?.storyAnchorId)
            put("details", details?.json()?.toString())
        })
        recipients.forEach { recipient ->
            insertOrThrow("phone_group_delivery", null, key.values().apply { put("message", id); put("recipient", recipient); put("delivered_seq", seq) })
        }
        photos.forEachIndexed { position, photo ->
            insertOrThrow("phone_group_photo", null, key.values().apply {
                put("message", id); put("position", position); put("attachment", UUID.randomUUID().toString()); put("jpeg", photo)
            })
        }
        return requireNotNull(find(key, id))
    }

    private fun SQLiteDatabase.addMembership(
        key: PhoneGroupKey, member: GroupParticipant, isJoin: Boolean, p: GroupProvenance, timestamp: Long,
    ) {
        val seq = next(key, timestamp)
        insertOrThrow("phone_group_member", null, key.values().apply {
            put("seq", seq); provenance(p); put("member", member.id); put("role", member.role.name)
            put("name", member.name); put("joined", if (isJoin) 1 else 0)
        })
    }

    private fun SQLiteDatabase.events(key: PhoneGroupKey, cutoff: GroupProvenance, boundary: Long): List<GroupMembershipEvent> =
        rows("SELECT seq,member,role,name,joined,chapter,branch,anchor FROM phone_group_member WHERE $GROUP " +
            "AND chapter<=? AND branch=? AND seq<=? ORDER BY seq",
            key.args(cutoff.chapter.toString(), cutoff.branchId, boundary.toString())) {
            GroupMembershipEvent(getLong(0), GroupParticipant(getString(1), ContactRole.valueOf(getString(2)), getString(3)),
                getInt(4) != 0, readProvenance(5))
        }

    private fun SQLiteDatabase.members(key: PhoneGroupKey, cutoff: GroupProvenance, boundary: Long): Map<String, GroupParticipant> =
        membersFrom(events(key, cutoff, boundary))

    private fun membersFrom(events: List<GroupMembershipEvent>): Map<String, GroupParticipant> =
        linkedMapOf<String, GroupParticipant>().also { active ->
            events.forEach {
                if (it.joined) active[it.participant.id] = it.participant else active.remove(it.participant.id)
            }
        }

    private fun SQLiteDatabase.group(key: PhoneGroupKey): PhoneGroup? =
        rows("SELECT gid,name,created,updated,last_read,chapter,branch,anchor FROM phone_group WHERE $GROUP", key.args()) {
            group(key.scope)
        }.singleOrNull()

    private fun Cursor.group(scope: GroupScope) = PhoneGroup(PhoneGroupKey(scope, getString(0)), getString(1),
        getLong(2), getLong(3), getLong(4), readProvenance(5))

    private fun SQLiteDatabase.requireVisible(key: PhoneGroupKey, cutoff: GroupProvenance): PhoneGroup =
        requireNotNull(group(key)?.takeIf { it.creation.visibleIn(cutoff) }) { "Group unavailable in this Story branch." }

    private fun SQLiteDatabase.requireWritableCutoff(key: PhoneGroupKey, cutoff: GroupProvenance) {
        require(rows("SELECT 1 FROM phone_group_text WHERE $GROUP AND (chapter>? OR branch<>?) UNION ALL " +
            "SELECT 1 FROM phone_group_member WHERE $GROUP AND (chapter>? OR branch<>?) LIMIT 1",
            key.args(cutoff.chapter.toString(), cutoff.branchId, *key.args(cutoff.chapter.toString(), cutoff.branchId))) {
            getInt(0)
        }.isEmpty()) { "Cannot append new activity at an earlier group position." }
    }

    private fun SQLiteDatabase.requireCurrent(key: PhoneGroupKey, cutoff: GroupProvenance, expected: GroupMessage) {
        requireVisible(key, cutoff)
        require(expected.provenance.visibleIn(cutoff) && find(key, expected.message.id) == expected) {
            "The selected group bubble changed."
        }
    }

    private fun SQLiteDatabase.latest(key: PhoneGroupKey): Long = rows(
        "SELECT next FROM phone_group WHERE $GROUP", key.args()
    ) { getLong(0) - 1L }.single()

    private fun SQLiteDatabase.next(key: PhoneGroupKey, timestamp: Long): Long {
        val seq = Math.addExact(latest(key), 1L)
        check(update("phone_group", ContentValues().apply { put("next", Math.addExact(seq, 1L)); put("updated", timestamp) },
            GROUP, key.args()) == 1)
        return seq
    }

    private fun SQLiteDatabase.history(key: PhoneGroupKey, cutoff: GroupProvenance, limit: Int, before: Long = Long.MAX_VALUE) =
        rows("SELECT $MESSAGE_COLUMNS FROM phone_group_text WHERE $GROUP AND chapter<=? AND branch=? AND seq<? " +
            "ORDER BY seq DESC LIMIT ?", key.args(cutoff.chapter.toString(), cutoff.branchId, before.toString(), limit.toString())) {
            readMessage(key)(this)
        }

    private fun SQLiteDatabase.find(key: PhoneGroupKey, id: String): GroupMessage? =
        rows("SELECT $MESSAGE_COLUMNS FROM phone_group_text WHERE $GROUP AND id=?", key.args(id)) {
            readMessage(key)(this)
        }.singleOrNull()

    private fun SQLiteDatabase.readMessage(key: PhoneGroupKey): Cursor.() -> GroupMessage = {
        val id = getString(0)
        val senderId = getString(2)
        val senderName = getString(3)
        val provenance = readProvenance(6)
        val photoCount = getInt(16)
        val recipients = rows(
            "SELECT recipient FROM phone_group_delivery WHERE $GROUP AND message=? ORDER BY recipient", key.args(id)
        ) { getString(0) }.toSet()
        val role = getString(12)?.let(ContactRole::valueOf)
        GroupMessage(PhoneMessage(id, provenance.chapter, if (senderId == key.scope.personaId) Speaker.PERSONA else Speaker.CONTACT,
            getString(4), getLong(5), photoCount > 0, photoCount), senderId, senderName, provenance, getLong(1), recipients,
            getLong(9), getString(10), if (isNull(11)) null else getLong(11),
            role?.let { GroupParticipant(senderId, it, senderName) },
            if (isNull(13)) null else readProvenance(13))
    }

    private fun SQLiteDatabase.attachments(key: PhoneGroupKey, id: String): List<PhoneStore.Attachment> =
        rows("SELECT attachment,position,jpeg FROM phone_group_photo WHERE $GROUP AND message=? ORDER BY position", key.args(id)) {
            PhoneStore.Attachment(getString(0), getInt(1), getBlob(2))
        }

    private fun SQLiteDatabase.details(key: PhoneGroupKey, id: String): PhoneGenerationDetails? =
        rows("SELECT details FROM phone_group_text WHERE $GROUP AND id=?", key.args(id)) {
            getString(0)?.let { JSONObject(it).generationDetails() }
        }.singleOrNull()

    fun historyPage(key: PhoneGroupKey, cutoff: GroupProvenance, pageSize: Int, before: HistoryCursor? = null): HistoryPage {
        require(pageSize in 1..100)
        require(before == null || before.key == key && before.cutoff == cutoff)
        val all = owner.readableDatabase.history(key, cutoff, pageSize + 1, before?.sequence ?: Long.MAX_VALUE)
        val page = all.take(pageSize).asReversed()
        return HistoryPage(page, if (all.size > pageSize) HistoryCursor(key, cutoff, page.first().sequence) else null)
    }

    /** Only scoped sent/received copies; callers own any additional Gallery copy. */
    fun recentPhotos(key: PhoneGroupKey, cutoff: GroupProvenance, speaker: Speaker, limit: Int): List<GroupPhoto> =
        photosPage(key, cutoff, speaker, limit).photos

    fun photosPage(key: PhoneGroupKey, cutoff: GroupProvenance, speaker: Speaker, limit: Int,
                   before: PhotoCursor? = null, includeBytes: Boolean = true): PhotoPage {
        require(limit in 1..100 && (before == null || before.key == key && before.cutoff == cutoff && before.speaker == speaker))
        val db = owner.readableDatabase
        val prior = if (before == null) "" else
            " AND (t.stamp<? OR (t.stamp=? AND (t.seq<? OR (t.seq=? AND p.position<?))))"
        val extra = if (before == null) emptyArray() else arrayOf(
            before.timestamp.toString(), before.timestamp.toString(), before.sequence.toString(),
            before.sequence.toString(), before.position.toString()
        )
        val mediaColumn = if (includeBytes) "p.jpeg" else "NULL"
        val all = db.rows("SELECT t.id,p.attachment,p.position,$mediaColumn FROM phone_group_text t JOIN phone_group_photo p " +
            "ON $PHOTO_JOIN WHERE t.story=? AND t.persona=? AND t.gid=? AND t.chapter<=? AND t.branch=? " +
            "AND t.sender${if (speaker == Speaker.PERSONA) "=" else "<>"}?$prior ORDER BY t.stamp DESC,t.seq DESC,p.position DESC LIMIT ?",
            key.args(cutoff.chapter.toString(), cutoff.branchId, key.scope.personaId, *extra, (limit + 1).toString())) {
            val message = requireNotNull(db.find(key, getString(0)))
            val position = getInt(2)
            GroupPhoto(key, message, PhoneStore.Attachment(getString(1), position, getBlob(3) ?: byteArrayOf()),
                PhotoCursor(key, cutoff, speaker, message.message.timestamp, message.sequence, position))
        }
        val page = all.take(limit)
        val older = page.lastOrNull()?.takeIf { all.size > limit }?.cursorAfter
        return PhotoPage(page, older)
    }

    /** Explicitly share one visible group message with one current member, never a one-to-one text. */
    fun shareEarlierMessage(key: PhoneGroupKey, cutoff: GroupProvenance, messageId: String, recipientId: String,
                            timestamp: Long): Boolean = owner.writableDatabase.transaction {
        requireVisible(key, cutoff); requireWritableCutoff(key, cutoff)
        require(stableId(recipientId) in members(key, cutoff, Long.MAX_VALUE)) { "That contact is not in the group." }
        require(find(key, stableId(messageId))?.provenance?.visibleIn(cutoff) == true) { "No visible group text to share." }
        if (deliveredBy(key, messageId, recipientId, Long.MAX_VALUE)) false
        else {
            val seq = next(key, timestamp)
            insertOrThrow("phone_group_delivery", null, key.values().apply {
                put("message", messageId); put("recipient", recipientId); put("delivered_seq", seq)
            })
            true
        }
    }

    private fun SQLiteDatabase.deliveredBy(key: PhoneGroupKey, id: String, recipient: String, boundary: Long): Boolean =
        rows("SELECT 1 FROM phone_group_delivery WHERE $GROUP AND message=? AND recipient=? AND delivered_seq<=?",
            key.args(id, recipient, boundary.toString())) { getInt(0) }.isNotEmpty()

    fun exportBackupRows(include: (GroupScope) -> Boolean): JSONObject = if (!owner.existsOnDisk()) emptyBackup() else
        owner.readableDatabase.transaction {
            JSONObject().put("version", 1).also { archive ->
                TABLES.forEach { table ->
                    val entries = rows("SELECT ${table.columns.joinToString(",") { it.name }} FROM ${table.name} ORDER BY rowid",
                        emptyArray()) {
                        val scope = GroupScope(getString(0), getString(1))
                        if (!include(scope)) null else JSONObject().also { row ->
                            table.columns.forEachIndexed { i, col ->
                                val value: Any = if (isNull(i)) JSONObject.NULL else when (col.kind) {
                                    Kind.ID, Kind.TEXT, Kind.JSON -> getString(i)
                                    Kind.NUMBER -> getLong(i)
                                    Kind.PHOTO -> android.util.Base64.encodeToString(getBlob(i), android.util.Base64.NO_WRAP)
                                }
                                row.put(col.name, value)
                            }
                        }
                    }.filterNotNull()
                    archive.put(table.key, JSONArray(entries))
                }
            }
        }

    fun validateBackupRows(archive: JSONObject, allowed: (GroupScope) -> Boolean) {
        SQLiteDatabase.create(null).use { db ->
            db.setForeignKeyConstraintsEnabled(true)
            SCHEMA.forEach(db::execSQL)
            db.transaction { restore(archive, allowed, replace = false) }
        }
    }

    fun replaceBackupRows(archive: JSONObject, allowed: (GroupScope) -> Boolean) {
        owner.writableDatabase.transaction { restore(archive, allowed, replace = true) }
    }

    fun importBackupRows(archive: JSONObject, allowed: (GroupScope) -> Boolean) {
        owner.writableDatabase.transaction { restore(archive, allowed, replace = false) }
    }

    private fun SQLiteDatabase.restore(archive: JSONObject, allowed: (GroupScope) -> Boolean, replace: Boolean) {
        require(archive.keys().asSequence().toSet() == (TABLES.map { it.key } + "version").toSet() &&
            archive.getInt("version") == 1) { "Unsupported group backup." }
        val keys = linkedSetOf<PhoneGroupKey>()
        var totalPhotos = 0L
        if (replace) delete("phone_group", null, null)
        TABLES.forEach { table ->
            val entries = archive.getJSONArray(table.key)
            require(entries.length() <= table.maxRows) { "Group archive row limit exceeded." }
            repeat(entries.length()) { index ->
                val row = entries.getJSONObject(index)
                require(row.keys().asSequence().toSet() == table.columns.map { it.name }.toSet()) { "Invalid group archive row." }
                val scope = GroupScope(row.getString("story"), row.getString("persona"))
                val key = PhoneGroupKey(scope, row.getString("gid"))
                require(allowed(scope)) { "Group archive has an invalid Story or Persona owner." }
                if (table.key == "groups") require(keys.add(key)) { "Duplicate group." }
                else require(key in keys) { "Orphaned group archive row." }
                val values = ContentValues()
                table.columns.forEach { col ->
                    if (row.isNull(col.name)) { require(col.optional); values.putNull(col.name) }
                    else when (col.kind) {
                        Kind.ID -> values.put(col.name, stableId(row.get(col.name) as String))
                        Kind.TEXT -> values.put(col.name, boundedText(row.get(col.name) as String, col.size))
                        Kind.JSON -> {
                            val raw = boundedText(row.get(col.name) as String, 4096)
                            JSONObject(raw).generationDetails().json()
                            values.put(col.name, raw)
                        }
                        Kind.NUMBER -> {
                            val n = row.get(col.name)
                            require(n is Int || n is Long) { "Invalid group archive number." }
                            val num = (n as Number).toLong()
                            require(num in 0..Long.MAX_VALUE - 1) { "Invalid group archive sequence." }
                            values.put(col.name, num)
                        }
                        Kind.PHOTO -> {
                            val encoded = row.get(col.name) as String
                            require(encoded.length <= ((PhoneStore.MAX_PHOTO_BYTES + 2) / 3) * 4)
                            val bytes = PhoneSentPhoto.copyValidated(android.util.Base64.decode(encoded, android.util.Base64.NO_WRAP))
                            totalPhotos += bytes.size
                            require(totalPhotos <= 64L * 1024L * 1024L) { "Group photo archive capacity exceeded." }
                            values.put(col.name, bytes)
                        }
                    }
                }
                insertOrThrow(table.name, null, values)
            }
        }
        keys.forEach { auditArchiveGroup(it) }
    }

    /** Audit imported membership, delivery and generation semantics, not just foreign keys. */
    private fun SQLiteDatabase.auditArchiveGroup(key: PhoneGroupKey) {
        val g = requireNotNull(group(key))
        val cutoff = GroupProvenance(Int.MAX_VALUE, g.creation.branchId)
        val ceiling = latest(key)
        require(g.lastReadSequence <= ceiling)
        val entries = events(key, cutoff, Long.MAX_VALUE)
        val messages = history(key, cutoff, TABLES.first { it.key == "messages" }.maxRows)
        val visibleCount = rows("SELECT (SELECT count(*) FROM phone_group_member WHERE $GROUP)," +
            "(SELECT count(*) FROM phone_group_text WHERE $GROUP)", key.args(*key.args())) {
            getInt(0) + getInt(1)
        }.single()
        require(visibleCount == entries.size + messages.size) { "Unexpected group branch in archive." }
        val sequence = (entries.map { it.sequence } + messages.map { it.sequence })
        val usedSequences = sequence.toMutableSet()
        require(sequence.size == usedSequences.size && sequence.all { it in 1..ceiling })
        val active = linkedMapOf<String, GroupParticipant>()
        val snapshots = java.util.TreeMap<Long, Map<String, GroupParticipant>>()
        val stableRoles = mutableMapOf<String, ContactRole>()
        var lastChapter = g.creation.chapter
        val eventBySequence = entries.associateBy { it.sequence }
        val messageBySequence = messages.associateBy { it.sequence }
        val messageById = messages.associateBy { it.message.id }
        val sharesToAudit = mutableListOf<Pair<String, Long>>()
        for (seq in sequence.sorted()) {
            val event = eventBySequence[seq]
            if (event != null) {
                require(event.provenance.chapter >= lastChapter && event.participant.id != key.scope.personaId)
                lastChapter = event.provenance.chapter
                val actor = event.participant
                require(stableRoles.put(actor.id, actor.role)?.let { it == actor.role } != false)
                if (event.joined) require(active.put(actor.id, actor) == null)
                else require(active.remove(actor.id)?.role == actor.role)
                require(active.size <= MAX_MEMBERS)
                snapshots[seq] = active.toMap()
            } else {
                val m = messageBySequence.getValue(seq)
                require(m.provenance.chapter >= lastChapter && m.editedSequence in seq..ceiling)
                if (m.editedSequence > seq) require(usedSequences.add(m.editedSequence)) { "Duplicate group history position." }
                lastChapter = m.provenance.chapter
                val originalRecipients = rows("SELECT recipient FROM phone_group_delivery WHERE $GROUP AND message=? AND delivered_seq=?",
                    key.args(m.message.id, seq.toString())) { getString(0) }.toSet()
                val generationCutoff = m.generationProvenance
                val generationBoundary = m.generationBoundary
                val expectedRecipients = if (generationCutoff == null || generationBoundary == null) active.keys
                    else active.keys.intersect(snapshots.floorEntry(generationBoundary)?.value.orEmpty().keys)
                require(originalRecipients == expectedRecipients) { "Group archive has invalid original recipients." }
                val shared = rows("SELECT recipient,delivered_seq FROM phone_group_delivery WHERE $GROUP AND message=? AND delivered_seq<>?",
                    key.args(m.message.id, seq.toString())) { getString(0) to getLong(1) }
                // A share can occur later than the message, so check its recipient after every
                // membership event has been folded rather than using the current roster here.
                shared.forEach { (member, at) ->
                    require(at in (seq + 1)..ceiling && usedSequences.add(at)) { "Group archive has an invalid prior-message share." }
                    sharesToAudit += member to at
                }
                if (m.senderId == key.scope.personaId) require(m.sourceId == null && m.generationBoundary == null &&
                    m.generationMember == null && m.generationProvenance == null)
                else {
                    val member = requireNotNull(m.generationMember)
                    val basis = requireNotNull(m.generationBoundary)
                    require(basis in 1 until seq && active[member.id]?.role == member.role &&
                        generationCutoff != null && generationCutoff.visibleIn(m.provenance))
                    require(snapshots.floorEntry(basis)?.value?.get(member.id) == member)
                    val sourceId = requireNotNull(m.sourceId)
                    // A deliberately deleted originating text is not resurrected, and cannot be replayed.
                    messageById[sourceId]?.let { source ->
                        require(source.senderId == key.scope.personaId && source.sequence <= basis &&
                            deliveredBy(key, sourceId, member.id, basis)) { "Group archive has a foreign reply source." }
                    }
                }
                require(attachments(key, m.message.id).map { it.position } == (0 until m.message.attachmentCount).toList())
            }
        }
        require(sharesToAudit.all { (member, at) -> member in snapshots.lowerEntry(at)?.value.orEmpty() }) {
            "Group archive has an invalid prior-message share recipient."
        }
    }

    private enum class Kind { ID, TEXT, NUMBER, PHOTO, JSON }
    private data class Col(val name: String, val kind: Kind, val optional: Boolean = false, val size: Int = 120)
    private data class Table(val key: String, val name: String, val maxRows: Int, val columns: List<Col>)

    companion object {
        private const val MAX_MEMBERS = 24
        private const val GROUP = "story=? AND persona=? AND gid=?"
        private const val DELIVERY_JOIN = "d.story=phone_group_text.story AND d.persona=phone_group_text.persona AND d.gid=phone_group_text.gid AND d.message=phone_group_text.id"
        private const val PHOTO_JOIN = "p.story=t.story AND p.persona=t.persona AND p.gid=t.gid AND p.message=t.id"
        private const val MESSAGE_COLUMNS = "id,seq,sender,sender_name,body,stamp,chapter,branch,anchor,edited_seq,source,basis,source_role,gen_chapter,gen_branch,gen_anchor," +
            "(SELECT count(*) FROM phone_group_photo p WHERE p.story=phone_group_text.story AND p.persona=phone_group_text.persona AND p.gid=phone_group_text.gid AND p.message=phone_group_text.id)"
        private const val OWNER = "story TEXT NOT NULL,persona TEXT NOT NULL,gid TEXT NOT NULL"
        private const val PROVENANCE = "chapter INTEGER NOT NULL CHECK(chapter BETWEEN 1 AND 2147483647),branch TEXT NOT NULL,anchor TEXT"
        private const val GROUP_FK = "FOREIGN KEY(story,persona,gid) REFERENCES phone_group(story,persona,gid) ON DELETE CASCADE"
        private const val MESSAGE_FK = "FOREIGN KEY(story,persona,gid,message) REFERENCES phone_group_text(story,persona,gid,id) ON DELETE CASCADE"
        private const val ROLES = "('LEAD','NPC')"
        internal val SCHEMA = listOf(
            "CREATE TABLE phone_group ($OWNER,name TEXT NOT NULL,created INTEGER NOT NULL,updated INTEGER NOT NULL,next INTEGER NOT NULL CHECK(next>=1),last_read INTEGER NOT NULL CHECK(last_read>=0),$PROVENANCE,PRIMARY KEY(story,persona,gid))",
            "CREATE TABLE phone_group_member ($OWNER,seq INTEGER NOT NULL CHECK(seq>=1),$PROVENANCE,member TEXT NOT NULL,role TEXT NOT NULL CHECK(role IN $ROLES),name TEXT NOT NULL,joined INTEGER NOT NULL CHECK(joined IN (0,1)),PRIMARY KEY(story,persona,gid,seq),$GROUP_FK)",
            "CREATE TABLE phone_group_text ($OWNER,id TEXT NOT NULL,seq INTEGER NOT NULL CHECK(seq>=1),edited_seq INTEGER NOT NULL CHECK(edited_seq>=seq),$PROVENANCE,sender TEXT NOT NULL,sender_name TEXT NOT NULL,body TEXT NOT NULL,stamp INTEGER NOT NULL,source TEXT,basis INTEGER CHECK(basis>=1),source_role TEXT CHECK(source_role IN $ROLES),gen_chapter INTEGER CHECK(gen_chapter BETWEEN 1 AND 2147483647),gen_branch TEXT,gen_anchor TEXT,details TEXT,PRIMARY KEY(story,persona,gid,id),UNIQUE(story,persona,gid,seq),$GROUP_FK)",
            "CREATE TABLE phone_group_delivery ($OWNER,message TEXT NOT NULL,recipient TEXT NOT NULL,delivered_seq INTEGER NOT NULL CHECK(delivered_seq>=1),PRIMARY KEY(story,persona,gid,message,recipient),$MESSAGE_FK)",
            "CREATE TABLE phone_group_photo ($OWNER,message TEXT NOT NULL,attachment TEXT NOT NULL,position INTEGER NOT NULL CHECK(position BETWEEN 0 AND 3),jpeg BLOB NOT NULL CHECK(length(jpeg) BETWEEN 1 AND 262144),PRIMARY KEY(story,persona,gid,message,attachment),UNIQUE(story,persona,gid,message,position),$MESSAGE_FK)",
            "CREATE INDEX phone_group_visible ON phone_group_text(story,persona,gid,branch,chapter,seq)",
        )
        private fun id(name: String, optional: Boolean = false) = Col(name, Kind.ID, optional)
        private fun num(name: String, optional: Boolean = false) = Col(name, Kind.NUMBER, optional)
        private fun txt(name: String, size: Int = 120) = Col(name, Kind.TEXT, size = size)
        private val scope = listOf(id("story"), id("persona"), id("gid"))
        private val provenance = listOf(num("chapter"), id("branch"), id("anchor", true))
        private val TABLES = listOf(
            Table("groups", "phone_group", 1_000, scope + provenance + listOf(txt("name"), num("created"), num("updated"), num("next"), num("last_read"))),
            Table("memberships", "phone_group_member", 20_000, scope + provenance + listOf(num("seq"), id("member"), id("role"), txt("name"), num("joined"))),
            Table("messages", "phone_group_text", 100_000, scope + provenance + listOf(id("id"), num("seq"), num("edited_seq"), id("sender"), txt("sender_name"), txt("body",4000), num("stamp"), id("source", true), num("basis", true), id("source_role", true), num("gen_chapter", true), id("gen_branch", true), id("gen_anchor", true), Col("details", Kind.JSON, true))),
            Table("deliveries", "phone_group_delivery", 500_000, scope + listOf(id("message"), id("recipient"), num("delivered_seq"))),
            Table("photos", "phone_group_photo", 8_000, scope + listOf(id("message"), id("attachment"), num("position"), Col("jpeg", Kind.PHOTO))),
        )

        fun emptyBackup(): JSONObject = JSONObject().put("version", 1).also { archive ->
            TABLES.forEach { archive.put(it.key, JSONArray()) }
        }

        private fun validateParticipants(scope: GroupScope, members: List<GroupParticipant>, allowEmpty: Boolean): Map<String, GroupParticipant> {
            require(members.size in (if (allowEmpty) 0 else 2)..MAX_MEMBERS) { "A group needs 2 to $MAX_MEMBERS contacts at creation." }
            val byId = members.associateBy { it.id }
            require(byId.size == members.size && scope.personaId !in byId) { "Each group contact must be unique." }
            return byId
        }
        private fun validatePhotos(photos: List<ByteArray>): List<ByteArray> {
            require(photos.size <= PhoneStore.MAX_ATTACHMENTS) { "A text can contain up to four photos." }
            return photos.map(PhoneSentPhoto::copyValidated)
        }
        private fun GroupProvenance.visibleIn(other: GroupProvenance) = branchId == other.branchId && chapter <= other.chapter
        private fun PhoneGroupKey.args(vararg extra: String) = arrayOf(scope.storyId, scope.personaId, groupId, *extra)
        private fun PhoneGroupKey.values() = ContentValues().apply {
            put("story", scope.storyId); put("persona", scope.personaId); put("gid", groupId)
        }
        private fun ContentValues.provenance(p: GroupProvenance) {
            put("chapter", p.chapter); put("branch", p.branchId); put("anchor", p.storyAnchorId)
        }
        private fun Cursor.readProvenance(i: Int) = GroupProvenance(getInt(i), getString(i + 1), getString(i + 2))
        private inline fun <T> SQLiteDatabase.rows(sql: String, args: Array<String>, read: Cursor.() -> T): List<T> =
            rawQuery(sql, args).use { c -> buildList { while (c.moveToNext()) add(c.read()) } }
        private inline fun <T> SQLiteDatabase.transaction(block: SQLiteDatabase.() -> T): T {
            beginTransaction()
            try { return block().also { setTransactionSuccessful() } } finally { endTransaction() }
        }

        private fun PhoneGenerationDetails.json() = JSONObject().apply {
            fun p(k: String, v: Any?) { if (v != null) put(k, v) }
            p("requested", requestedModel); p("resolved", resolvedModel); p("provider", provider);
            p("prompt", promptTokens); p("completion", completionTokens); p("total", totalTokens)
            p("reasoning", reasoningTokens); p("cached", cachedTokens); p("cost", reportedCost)
            p("finish", finishReason); p("duration", durationMs); p("current", currentImageCount); p("historical", historicalImageCount)
        }
        private fun JSONObject.generationDetails(): PhoneGenerationDetails {
            fun s(k: String) = if (has(k)) boundedText(get(k) as String, 512) else null
            fun i(k: String, max: Int = Int.MAX_VALUE) = if (has(k)) (get(k) as Int).also { require(it in 0..max) } else null
            return PhoneGenerationDetails(s("requested"), s("resolved"), s("provider"), i("prompt"), i("completion"), i("total"),
                i("reasoning"), i("cached"), if (has("cost")) (get("cost") as Number).toDouble().also { require(it.isFinite() && it >= 0) } else null,
                s("finish"), if (has("duration")) (get("duration") as Number).toLong().also { require(it >= 0) } else null,
                i("current", 4), i("historical", 4))
        }
    }
}
