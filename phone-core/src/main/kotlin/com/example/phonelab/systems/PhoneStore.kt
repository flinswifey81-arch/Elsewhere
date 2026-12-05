package com.example.phonelab.systems

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.UUID

/** Private Lab store. No access to the production database or model provider. */
class PhoneStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DATABASE_NAME, null, 5) {
    private val databaseFile = context.applicationContext.getDatabasePath(DATABASE_NAME)

    val groups = PhoneGroupStore(this)

    fun existsOnDisk(): Boolean = databaseFile.isFile

    data class Contact(val id: String, val role: ContactRole, val name: String)

    data class Regeneration internal constructor(
        val previousReply: PhoneMessage,
        val originalPersonaText: PhoneMessage?,
        val request: PhoneTextRequest,
        val continuation: Boolean,
        val initiated: Boolean,
        val appDirected: Boolean,
        val precedingBubble: PhoneMessage?
    )
    override fun onConfigure(db: SQLiteDatabase) { db.setForeignKeyConstraintsEnabled(true) }
    override fun onCreate(db: SQLiteDatabase) { SCHEMA.forEach { db.execSQL(it) } }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        require(oldVersion in 1..4 && newVersion == 5) { "No Phone Lab migration from $oldVersion to $newVersion" }
        if (oldVersion < 4) {
            if (oldVersion == 1) db.execSQL(SCHEMA_DETAILS)
            else {
                db.execSQL("ALTER TABLE phone_generation ADD COLUMN current_images INTEGER CHECK(current_images BETWEEN 0 AND 4)")
                db.execSQL("ALTER TABLE phone_generation ADD COLUMN historical_images INTEGER CHECK(historical_images BETWEEN 0 AND 4)")
            }
            if (oldVersion == 3) db.execSQL("ALTER TABLE phone_photo RENAME TO phone_photo_v3")
            db.execSQL(SCHEMA_PHOTOS)
            if (oldVersion == 3) {
                db.execSQL("INSERT INTO phone_photo(world,campaign,persona,contact,message,attachment,position,jpeg) " +
                    "SELECT world,campaign,persona,contact,message,'legacy-photo',0,jpeg FROM phone_photo_v3")
                db.execSQL("DROP TABLE phone_photo_v3")
            }
        }
        REPLAY_MIGRATIONS.forEach(db::execSQL)
        PhoneGroupStore.SCHEMA.forEach(db::execSQL)
    }

    fun registerContact(key: ThreadKey, role: ContactRole, name: String) {
        val value = key.values().apply { put("role", role.name); put("name", boundedText(name, 120)) }
        writableDatabase.inTransaction {
            if (update("phone_contact", value, THREAD, key.args()) == 0) insertOrThrow("phone_contact", null, value)
        }
    }
    fun hasContact(key: ThreadKey): Boolean = readableDatabase.queryList(
        "SELECT 1 FROM phone_contact WHERE $THREAD LIMIT 1", key.args()
    ) { getInt(0) }.isNotEmpty()

    fun contacts(scope: PhoneScope): List<Contact> = readableDatabase.queryList(
        "SELECT contact,role,name FROM phone_contact WHERE world=? AND campaign=? AND persona=? ORDER BY role,name,contact",
        arrayOf(scope.worldId, scope.campaignId, scope.personaId)
    ) { Contact(getString(0), ContactRole.valueOf(getString(1)), getString(2)) }

    fun savePersonaText(
        key: ThreadKey, messageId: String, ordinal: Int, text: String, timestamp: Long,
        photo: ByteArray? = null,
    ) = savePersonaText(key, messageId, ordinal, text, timestamp, listOfNotNull(photo))

    fun savePersonaText(
        key: ThreadKey, messageId: String, ordinal: Int, text: String, timestamp: Long,
        photos: List<ByteArray>,
    ) {
        append(key, messageId, ordinal, Speaker.PERSONA,
            if (photos.isNotEmpty() && text.isBlank()) PHOTO_ONLY_TEXT else text, timestamp, photos)
    }
    fun saveContactReply(key: ThreadKey, messageId: String, ordinal: Int, text: String, timestamp: Long) {
        append(key, messageId, ordinal, Speaker.CONTACT, text, timestamp)
    }
    /** Lab adapter only: local script output; this does not invoke a provider. */
    fun saveDemoExchange(key: ThreadKey, operationId: String, ordinal: Int, text: String,
                                  reply: String, timestamp: Long) {
        writableDatabase.inTransaction {
            savePersonaText(key, "$operationId-user", ordinal, text, timestamp)
            saveContactReply(key, "$operationId-reply", ordinal, reply, timestamp)
        }
    }

    /** Commit a provider or fixture reply only while its source is the current outgoing text. */
    fun commitContactReply(
        key: ThreadKey, sourceId: String, replyId: String, ordinal: Int, text: String, timestamp: Long,
        expectedRequest: PhoneTextRequest? = null,
        details: PhoneGenerationDetails? = null,
        photo: ByteArray? = null,
        secondText: String? = null,
        secondReplyId: String? = null,
    ) {
        val bytes = photo?.let(PhoneSentPhoto::copyValidated)
        val row = contactMessage(replyId, ordinal, text, timestamp, hasPhoto = bytes != null)
        val second = secondContactMessage(row, secondText, secondReplyId)
        require(second?.id != sourceId) { "A second reply needs its own message ID." }
        writableDatabase.inTransaction {
            val existing = find(key, replyId)
            if (existing != null) {
                val paired = adjacentMessage(key, row, before = false)?.takeIf { next ->
                    sameGeneration(row, next) && when (val reference = replayProvenance(key, next.id)) {
                        null -> next.id == "${row.id}-2"
                        else -> reference.first == ReplayKind.SECOND && reference.third == row.id
                    }
                }
                val source = adjacentMessage(key, row, before = true)
                require(source != null && source.id == stableId(sourceId) && source.speaker == Speaker.PERSONA &&
                    existing == row && samePhotos(key, row.id, listOfNotNull(bytes)) && paired == second &&
                    (second == null || samePhotos(key, second.id, emptyList()))) { "Reply ID already used" }
            } else {
                val current = history(key, ordinal, 1).singleOrNull()
                require(current != null && current.id == stableId(sourceId) && current.speaker == Speaker.PERSONA &&
                    current.chapter == row.chapter) {
                    "This reply belongs to an older outgoing text."
                }
                require(expectedRequest == null || prepareReply(key, ordinal, sourceId) == expectedRequest) {
                    "This thread changed before the reply arrived. Retry the current text."
                }
                insertContactGeneration(key, row, second, details, bytes, stableId(sourceId))
            }
        }
    }

    /** Append autonomous Contact bubbles only if the exact current thread tip still matches. */
    fun commitInitiatedContact(
        key: ThreadKey, expectedLatest: PhoneMessage?, replyId: String, ordinal: Int, text: String,
        timestamp: Long, details: PhoneGenerationDetails? = null,
        secondText: String? = null, secondReplyId: String? = null,
    ) {
        val row = contactMessage(replyId, ordinal, text, timestamp)
        val second = secondContactMessage(row, secondText, secondReplyId)
        writableDatabase.inTransaction {
            // An unreplied Persona text belongs to its own provider request and may never double
            // as the implied historical source of an autonomous message.
            require(expectedLatest?.speaker != Speaker.PERSONA) {
                "The Persona has a pending text. Reply to it before starting a new exchange."
            }
            require(history(key, Int.MAX_VALUE, 1).singleOrNull() == expectedLatest &&
                (expectedLatest == null || expectedLatest.chapter <= row.chapter)) {
                "This thread changed before the contact text arrived."
            }
            insertContactGeneration(key, row, second, details, null, null)
        }
    }

    private fun contactMessage(
        id: String, ordinal: Int, text: String, timestamp: Long, hasPhoto: Boolean = false
    ) = PhoneMessage(stableId(id), chapter(ordinal), Speaker.CONTACT, boundedText(text, 4000), timestamp, hasPhoto)

    private fun secondContactMessage(first: PhoneMessage, text: String?, id: String?): PhoneMessage? {
        require((text == null) == (id == null)) { "A second reply needs both text and a stable ID." }
        if (id == null) return null
        require(stableId(id) != first.id) { "A second reply needs its own message ID." }
        return first.copy(id = id, text = boundedText(requireNotNull(text), 4000), hasPhoto = false, attachmentCount = 0)
    }

    private fun SQLiteDatabase.insertContactGeneration(
        key: ThreadKey, first: PhoneMessage, second: PhoneMessage?,
        details: PhoneGenerationDetails?, photo: ByteArray?, sourceId: String?,
    ) {
        require(find(key, first.id) == null && (second == null || find(key, second.id) == null)) {
            "Reply ID already used"
        }
        insertMessage(key, first, listOfNotNull(photo))
        recordReplay(key, first.id, if (sourceId == null) ReplayKind.INITIATED else ReplayKind.REPLY, sourceId, null)
        if (details != null) putDetails(key, first.id, details)
        if (second != null) {
            insertMessage(key, second, emptyList())
            recordReplay(key, second.id, ReplayKind.SECOND, sourceId, first.id)
            if (details != null) putDetails(key, second.id, details)
        }
    }

    private enum class ReplayKind { REPLY, INITIATED, SECOND }

    private fun SQLiteDatabase.recordReplay(
        key: ThreadKey, message: String, kind: ReplayKind, sourceId: String?, previous: String?
    ) {
        check(update("phone_text", ContentValues().apply {
            put("replay_kind", kind.name)
            put("replay_source", sourceId)
            put("replay_previous", previous)
        }, "$THREAD AND id=?", key.args(message)) == 1)
    }

    private fun append(
        key: ThreadKey, messageId: String, ordinal: Int, speaker: Speaker, text: String, stamp: Long,
        photos: List<ByteArray> = emptyList(),
    ) {
        require(photos.size <= MAX_ATTACHMENTS) { "A text can contain up to four photos." }
        val bytes = photos.map(PhoneSentPhoto::copyValidated)
        val candidate = PhoneMessage(stableId(messageId), chapter(ordinal), speaker, boundedText(text, 4000),
            stamp, hasPhoto = bytes.isNotEmpty(), attachmentCount = bytes.size)
        writableDatabase.inTransaction {
            val previous = find(key, candidate.id)
            if (previous == null) insertMessage(key, candidate, bytes)
            else require(previous == candidate && samePhotos(key, candidate.id, bytes)) { "Message ID already used" }
        }
    }

    private fun SQLiteDatabase.insertMessage(key: ThreadKey, row: PhoneMessage, photos: List<ByteArray>) {
        insertOrThrow("phone_text", null, key.values().apply {
            put("id", row.id); put("chapter", row.chapter); put("speaker", row.speaker.name)
            put("body", row.text); put("stamp", row.timestamp)
        })
        photos.forEachIndexed { position, jpeg ->
            insertOrThrow("phone_photo", null, key.values().apply {
                put("message", row.id)
                put("attachment", UUID.randomUUID().toString())
                put("position", position)
                put("jpeg", jpeg)
            })
        }
    }

    private fun SQLiteDatabase.samePhotos(key: ThreadKey, id: String, expected: List<ByteArray>): Boolean {
        val actual = queryList("SELECT jpeg FROM phone_photo WHERE $THREAD AND message=? ORDER BY position", key.args(id)) {
            getBlob(0)
        }
        return actual.size == expected.size && actual.indices.all { actual[it].contentEquals(expected[it]) }
    }

    class Attachment internal constructor(val id: String, val position: Int, val jpeg: ByteArray)

    /** Read only the selected visible message's photos; bytes never alias stored data. */
    fun readPhotos(key: ThreadKey, cutoff: Int, messageId: String): List<Attachment> =
        readAttachments(key, cutoff, messageId, null)

    /** Compatibility for a single-photo consumer. */
    fun readPhoto(key: ThreadKey, cutoff: Int, messageId: String): ByteArray? =
        readPhotos(key, cutoff, messageId).firstOrNull()?.jpeg

    fun readPhoto(key: ThreadKey, cutoff: Int, messageId: String, attachmentId: String): ByteArray? =
        readAttachments(key, cutoff, messageId, stableId(attachmentId)).singleOrNull()?.jpeg

    private fun readAttachments(
        key: ThreadKey, cutoff: Int, messageId: String, attachmentId: String?
    ): List<Attachment> {
        val visibleCutoff = chapter(cutoff).toString()
        val id = stableId(messageId)
        if (!existsOnDisk()) return emptyList()
        return readableDatabase.queryList(
            "SELECT p.attachment,p.position,p.jpeg FROM phone_photo p JOIN phone_text t ON $PHOTO_JOIN " +
                "WHERE $PHOTO_THREAD AND p.message=? AND t.chapter<=? AND t.body<>''" +
                (if (attachmentId == null) "" else " AND p.attachment=?") + " ORDER BY p.position",
            if (attachmentId == null) key.args(id, visibleCutoff) else key.args(id, visibleCutoff, attachmentId)
        ) { Attachment(getString(0), getInt(1), getBlob(2)) }
    }

    fun prepareReply(key: ThreadKey, ordinal: Int, pendingPersonaMessageId: String): PhoneTextRequest =
        readableDatabase.inTransaction {
            val contact = requireNotNull(contacts(key.scope).find { it.id == key.contactId }) { "Contact is not in this phone" }
            PhoneTextRequest.compile(contact.name, pendingPersonaMessageId, history(key, ordinal, PhoneTextRequest.MAX_ITEMS))
        }

    /** Build the same chronological text window as Send without creating a contact or text row. */
    fun previewReply(
        key: ThreadKey, ordinal: Int, displayName: String, draft: String, attachmentCount: Int = 0
    ): PhoneTextRequest {
        require(attachmentCount in 0..MAX_ATTACHMENTS)
        val text = if (attachmentCount > 0 && draft.isBlank()) PHOTO_ONLY_TEXT else draft
        val pending = PhoneMessage("inspected-unsent-draft", chapter(ordinal), Speaker.PERSONA,
            boundedText(text, 4000), timestamp = 0L, hasPhoto = attachmentCount > 0, attachmentCount = attachmentCount)
        val saved = if (existsOnDisk()) history(key, ordinal, PhoneTextRequest.MAX_ITEMS - 1) else emptyList()
        return PhoneTextRequest.compile(displayName, pending.id, saved + pending)
    }

    /** A blank caption removes only the descriptive text when the message has photos. */
    fun editMessage(key: ThreadKey, cutoff: Int, expectedMessage: PhoneMessage, text: String) {
        val body = boundedText(
            if (expectedMessage.hasPhoto && text.isBlank()) PHOTO_ONLY_TEXT else text, 4000
        )
        writableDatabase.inTransaction {
            requireEditableMessage(key, cutoff, expectedMessage)
            replaceBody(key, expectedMessage.id, body)
        }
    }

    /**
     * Remove the body and hide the text from all threads and future provider requests. An empty
     * row retains only identity/order/provenance, so accepted notes keep their stable source ID
     * and regeneration cannot silently substitute a different earlier Persona text after deletion.
     */
    fun deleteMessage(key: ThreadKey, cutoff: Int, expectedMessage: PhoneMessage) {
        writableDatabase.inTransaction {
            requireEditableMessage(key, cutoff, expectedMessage)
            replaceBody(key, expectedMessage.id, "")
            delete("phone_photo", "$THREAD AND message=?", key.args(expectedMessage.id))
            delete("phone_generation", "$THREAD AND message=?", key.args(expectedMessage.id))
        }
    }

    fun prepareRegeneration(
        key: ThreadKey, cutoff: Int, replyId: String, continuation: Boolean = false
    ): Regeneration = readableDatabase.inTransaction { regeneration(key, cutoff, replyId, continuation) }

    /** Whether this historical bubble has a safe, independently replayable source or initiation. */
    fun canRegenerate(key: ThreadKey, cutoff: Int, replyId: String): Boolean {
        if (!existsOnDisk()) return false
        return readableDatabase.inTransaction { replayableExchange(key, cutoff, replyId) != null }
    }

    fun commitRegeneration(
        key: ThreadKey, cutoff: Int, expected: Regeneration, text: String, details: PhoneGenerationDetails? = null
    ) {
        val body = boundedText(
            if (expected.continuation) expected.previousReply.text + "\n" + text else text, 4000
        )
        writableDatabase.inTransaction {
            require(regeneration(key, cutoff, expected.previousReply.id, expected.continuation) == expected) {
                "That reply or its preceding texts changed. Try regenerating again."
            }
            replaceBody(key, expected.previousReply.id, body)
            if (!expected.continuation) delete("phone_photo", "$THREAD AND message=?", key.args(expected.previousReply.id))
            if (details != null) putDetails(key, expected.previousReply.id, details)
        }
    }

    private fun SQLiteDatabase.requireEditableMessage(key: ThreadKey, cutoff: Int, expected: PhoneMessage) {
        val current = find(key, stableId(expected.id))
        require(current == expected && current.chapter <= chapter(cutoff) && current.text.isNotBlank()) {
            "This text has changed or is no longer in the current thread."
        }
    }

    private fun SQLiteDatabase.replaceBody(key: ThreadKey, id: String, text: String) {
        val changed = update("phone_text", ContentValues().apply { put("body", text) }, "$THREAD AND id=?", key.args(id))
        check(changed == 1) { "This text no longer exists." }
    }

    private data class ReplayExchange(
        val reply: PhoneMessage,
        val source: PhoneMessage?,
        val previous: PhoneMessage? = null,
    )

    private fun SQLiteDatabase.regeneration(
        key: ThreadKey, cutoff: Int, replyId: String, continuation: Boolean
    ): Regeneration {
        val (reply, source, previous) = requireNotNull(replayableExchange(key, cutoff, replyId)) {
            "This reply's original exchange can't be established. Its historical context cannot be safely replayed."
        }
        require(!continuation || reply.text.length < 3999) {
            "This reply is already at the text limit. Edit it before continuing."
        }
        val seq = messageSequence(key, reply.id)
        val prefix = queryList(
            "SELECT $MESSAGE_COLUMNS FROM phone_text WHERE $THREAD AND " +
                "(chapter<? OR (chapter=? AND seq<?)) AND body<>'' ORDER BY chapter DESC,seq DESC LIMIT ?",
            key.args(reply.chapter.toString(), reply.chapter.toString(), seq.toString(), PhoneTextRequest.MAX_ITEMS.toString()),
            { message() }
        ).asReversed()
        val name = queryList("SELECT name FROM phone_contact WHERE $THREAD", key.args()) { getString(0) }.single()
        val initiated = source == null
        val appDirected = initiated || previous != null
        val request = if (!appDirected) PhoneTextRequest.compile(name, requireNotNull(source).id, prefix)
            else PhoneTextRequest(
                "Write only one bubble in this exact private text thread, as the selected contact. " +
                    "No actions, narration, Persona dialogue, or knowledge of other private conversations. " +
                    "Do not invent a new Persona message. Contact display name: ${boundedText(name, 120)}",
                prefix.map(::replayTurn)
            )
        val ending = when {
            continuation -> listOf(replayTurn(reply), PhoneTextRequest.Turn(PhoneTextRequest.Role.USER,
                "[APP DIRECTION] Continue the selected contact bubble with only the new words. This is not a Persona message."))
            previous != null -> listOf(PhoneTextRequest.Turn(PhoneTextRequest.Role.USER,
                "[APP DIRECTION] Write the separate second bubble after the first. Do not repeat it or assume a new Persona message."))
            initiated -> listOf(PhoneTextRequest.Turn(PhoneTextRequest.Role.USER,
                "[APP DIRECTION] Start the contact's original check-in. This is not a Persona message."))
            else -> emptyList()
        }
        return Regeneration(reply, source, request.copy(history = request.history + ending),
            continuation, initiated, appDirected, previous)
    }

    private fun replayTurn(row: PhoneMessage) = PhoneTextRequest.Turn(
        if (row.speaker == Speaker.PERSONA) PhoneTextRequest.Role.USER else PhoneTextRequest.Role.ASSISTANT,
        row.text, row.id, row.hasPhoto, row.attachmentCount
    )

    private fun SQLiteDatabase.replayableExchange(key: ThreadKey, cutoff: Int, replyId: String): ReplayExchange? {
        val reply = find(key, stableId(replyId)) ?: return null
        if (reply.speaker != Speaker.CONTACT || reply.chapter > chapter(cutoff) || reply.text.isBlank()) return null
        val before = adjacentMessage(key, reply, before = true)
        val after = adjacentMessage(key, reply, before = false)
        val saved = replayProvenance(key, reply.id)
        fun source(id: String?) = before?.takeIf { it.id == id && it.speaker == Speaker.PERSONA && it.text.isNotBlank() }
        if (saved != null) return when (saved.first) {
            ReplayKind.REPLY -> source(saved.second)?.let { ReplayExchange(reply, it) }
            ReplayKind.INITIATED -> ReplayExchange(reply, null)
            ReplayKind.SECOND -> {
                val previous = before?.takeIf { it.id == saved.third && sameGeneration(it, reply) && it.text.isNotBlank() }
                    ?: return null
                val parent = replayableExchange(key, cutoff, previous.id) ?: return null
                if (parent.previous != null || parent.source?.id != saved.second) null
                else ReplayExchange(reply, parent.source, previous)
            }
        }
        // The shipped app used a deterministic suffix for its second bubble. Legacy rows
        // without verifiable provenance fail closed rather than borrowing another exchange.
        if (before != null && sameGeneration(before, reply)) {
            if (reply.id != "${before.id}-2") return null
            val parent = replayableExchange(key, cutoff, before.id) ?: return null
            return if (parent.previous == null) ReplayExchange(reply, parent.source, before) else null
        }
        if (after != null && sameGeneration(reply, after) && after.id != "${reply.id}-2") return null
        if (before?.speaker == Speaker.PERSONA) return source(before.id)?.let { ReplayExchange(reply, it) }
        val generated = queryList("SELECT 1 FROM phone_generation WHERE $THREAD AND message=?", key.args(reply.id)) {
            getInt(0)
        }.isNotEmpty()
        return if (generated) ReplayExchange(reply, null) else null
    }

    private fun SQLiteDatabase.replayProvenance(key: ThreadKey, id: String): Triple<ReplayKind, String?, String?>? =
        queryList("SELECT replay_kind,replay_source,replay_previous FROM phone_text WHERE $THREAD AND id=?", key.args(id)) {
            getString(0)?.let { Triple(ReplayKind.valueOf(it), getString(1), getString(2)) }
        }.singleOrNull()

    private fun sameGeneration(first: PhoneMessage, next: PhoneMessage): Boolean =
        first.speaker == Speaker.CONTACT && next.speaker == Speaker.CONTACT && first.timestamp == next.timestamp

    private fun SQLiteDatabase.messageSequence(key: ThreadKey, id: String): Long =
        queryList("SELECT seq FROM phone_text WHERE $THREAD AND id=?", key.args(id)) { getLong(0) }.single()

    private fun SQLiteDatabase.adjacentMessage(
        key: ThreadKey, row: PhoneMessage, before: Boolean
    ): PhoneMessage? {
        val seq = messageSequence(key, row.id)
        val comparison = if (before) "<" else ">"
        val order = if (before) "DESC" else "ASC"
        return queryList(
            "SELECT $MESSAGE_COLUMNS FROM phone_text WHERE $THREAD AND chapter=? AND seq$comparison? " +
                "ORDER BY seq $order LIMIT 1",
            key.args(row.chapter.toString(), seq.toString()), { message() }
        ).singleOrNull()
    }

    fun generationDetails(key: ThreadKey, cutoff: Int, id: String): PhoneGenerationDetails? =
        readableDatabase.inTransaction {
            val row = find(key, stableId(id))
            if (row == null || row.chapter > chapter(cutoff) || row.speaker != Speaker.CONTACT || row.text.isBlank()) {
                return@inTransaction null
            }
            queryList("SELECT requested,resolved,provider,prompt,completion,total,reasoning,cached,cost,finish,duration,current_images,historical_images" +
                " FROM phone_generation WHERE $THREAD AND message=?", key.args(id)) {
                PhoneGenerationDetails(
                    requestedModel = getString(0), resolvedModel = getString(1), provider = getString(2),
                    promptTokens = nullableInt(3), completionTokens = nullableInt(4), totalTokens = nullableInt(5),
                    reasoningTokens = nullableInt(6), cachedTokens = nullableInt(7),
                    reportedCost = if (isNull(8)) null else getDouble(8), finishReason = getString(9),
                    durationMs = if (isNull(10)) null else getLong(10),
                    currentImageCount = nullableInt(11), historicalImageCount = nullableInt(12)
                )
            }.singleOrNull()
        }

    private fun SQLiteDatabase.putDetails(key: ThreadKey, messageId: String, details: PhoneGenerationDetails) {
        val current = details.currentImageCount ?: 0
        val historical = details.historicalImageCount ?: 0
        require(current in 0..MAX_ATTACHMENTS && historical in 0..(MAX_ATTACHMENTS - current)) {
            "Invalid Phone generation image total."
        }
        check(insertWithOnConflict("phone_generation", null, key.values().apply {
            put("message", messageId)
            put("requested", details.requestedModel); put("resolved", details.resolvedModel); put("provider", details.provider)
            put("prompt", details.promptTokens); put("completion", details.completionTokens); put("total", details.totalTokens)
            put("reasoning", details.reasoningTokens); put("cached", details.cachedTokens)
            put("cost", details.reportedCost); put("finish", details.finishReason); put("duration", details.durationMs)
            put("current_images", details.currentImageCount); put("historical_images", details.historicalImageCount)
        }, SQLiteDatabase.CONFLICT_REPLACE) != -1L) { "Could not save generation details." }
    }

    /** Earlier chapters cannot see later texts. */
    fun history(key: ThreadKey, cutoff: Int, maxItems: Int): List<PhoneMessage> {
        require(maxItems in 1..200) { "Invalid history limit" }
        return readableDatabase.queryList(
            "SELECT $MESSAGE_COLUMNS FROM phone_text WHERE $THREAD AND chapter<=? AND body<>'' ORDER BY chapter DESC,seq DESC LIMIT ?",
            key.args(chapter(cutoff).toString(), maxItems.toString()), { message() }
        ).asReversed()
    }

    data class VisiblePhoto(
        val messageId: String, val timestamp: Long, val attachmentId: String, val position: Int,
        val sequence: Long, val cursorAfter: PhotoCursor
    )

    class PhotoCursor internal constructor(
        internal val key: ThreadKey, internal val cutoff: Int, internal val speaker: Speaker,
        internal val timestamp: Long, internal val sequence: Long, internal val position: Int
    )

    data class PhotoPage(val photos: List<VisiblePhoto>, val older: PhotoCursor?)

    /** Metadata only. Keyset ordering is stable even if the boundary attachment is deleted. */
    fun visiblePhotosPage(
        key: ThreadKey, cutoff: Int, speaker: Speaker, pageSize: Int, before: PhotoCursor? = null
    ): PhotoPage {
        require(pageSize in 1..200) { "Invalid photo page size." }
        val ordinal = chapter(cutoff)
        require(before == null || (before.key == key && before.cutoff == ordinal && before.speaker == speaker)) {
            "The thread, chapter or attachment view changed. Reopen it before loading older photos."
        }
        if (!existsOnDisk()) return PhotoPage(emptyList(), null)
        val clause = if (before == null) "" else
            " AND (t.stamp < ? OR (t.stamp = ? AND (t.seq < ? OR (t.seq = ? AND p.position > ?))))"
        val args = if (before == null) key.args(ordinal.toString(), speaker.name, (pageSize + 1).toString())
        else key.args(ordinal.toString(), speaker.name, before.timestamp.toString(), before.timestamp.toString(),
            before.sequence.toString(), before.sequence.toString(), before.position.toString(), (pageSize + 1).toString())
        val rows = readableDatabase.queryList(
            "SELECT t.id,t.stamp,p.attachment,p.position,t.seq FROM phone_photo p JOIN phone_text t ON $PHOTO_JOIN " +
                "WHERE $PHOTO_THREAD AND t.chapter<=? AND t.speaker=? AND t.body<>''" +
                clause + " ORDER BY t.stamp DESC,t.seq DESC,p.position ASC LIMIT ?", args
        ) {
            val cursor = PhotoCursor(key, ordinal, speaker, getLong(1), getLong(4), getInt(3))
            VisiblePhoto(getString(0), cursor.timestamp, getString(2), cursor.position, cursor.sequence, cursor)
        }
        val selected = rows.take(pageSize)
        return PhotoPage(selected, selected.lastOrNull()?.cursorAfter?.takeIf { rows.size > pageSize })
    }

    fun visiblePhotos(key: ThreadKey, cutoff: Int, speaker: Speaker, limit: Int): List<VisiblePhoto> =
        visiblePhotosPage(key, cutoff, speaker, limit).photos

    /** A UI read watermark uses stored chapter/sequence order, never device-clock order. */
    data class MessagePosition(val chapter: Int, val sequence: Long) : Comparable<MessagePosition> {
        override fun compareTo(other: MessagePosition): Int =
            compareValuesBy(this, other, MessagePosition::chapter, MessagePosition::sequence)
    }

    /** Only the exact message in this visible thread may advance a read watermark. */
    fun visiblePosition(key: ThreadKey, cutoff: Int, id: String): MessagePosition? =
        readableDatabase.queryList(
            "SELECT chapter,seq FROM phone_text WHERE $THREAD AND chapter<=? AND id=? AND body<>''",
            key.args(chapter(cutoff).toString(), stableId(id))
        ) { MessagePosition(getInt(0), getLong(1)) }.singleOrNull()

    /** Opaque cursor for a single stable thread and chapter window. */
    class HistoryCursor internal constructor(
        internal val key: ThreadKey, internal val cutoff: Int, internal val chapter: Int, internal val sequence: Long
    )

    data class HistoryPage(val messages: List<PhoneMessage>, val older: HistoryCursor?)

    /** Bounded keyset reads survive deletes at the page boundary and never skip equal timestamps. */
    fun historyPage(key: ThreadKey, cutoff: Int, pageSize: Int, before: HistoryCursor? = null): HistoryPage {
        require(pageSize in 1..200) { "Invalid text page size" }
        val ordinal = chapter(cutoff)
        require(before == null || (before.key == key && before.cutoff == ordinal)) {
            "The thread or chapter changed. Reopen the conversation before loading older texts."
        }
        val predicate = if (before == null) "" else " AND (chapter < ? OR (chapter = ? AND seq < ?))"
        val args = if (before == null) key.args(ordinal.toString(), (pageSize + 1).toString())
        else key.args(ordinal.toString(), before.chapter.toString(), before.chapter.toString(),
            before.sequence.toString(), (pageSize + 1).toString())
        val rows = readableDatabase.queryList(
            "SELECT $MESSAGE_COLUMNS,seq FROM phone_text WHERE $THREAD AND chapter<=? AND body<>''" +
                predicate + " ORDER BY chapter DESC,seq DESC LIMIT ?", args
        ) { message() to getLong(6) }
        val selected = rows.take(pageSize)
        val oldest = selected.lastOrNull()
        return HistoryPage(selected.asReversed().map { it.first },
            if (rows.size > pageSize && oldest != null)
                HistoryCursor(key, ordinal, oldest.first.chapter, oldest.second)
            else null)
    }

    fun visibleMessage(key: ThreadKey, cutoff: Int, id: String): PhoneMessage? =
        readableDatabase.find(key, stableId(id))?.takeIf { it.chapter <= chapter(cutoff) && it.text.isNotBlank() }

    /** Store only the user's explicit approved note or quote, with same-thread provenance. */
    fun saveApproved(key: ThreadKey, saveId: String, ordinal: Int, destination: Destination, text: String,
                     selectedMessageIds: List<String>): PhoneCarry {
        val ids = selectedMessageIds.map(::stableId)
        require(ids.size in 1..32 && ids.distinct().size == ids.size) { "Select 1 to 32 distinct source messages" }
        val candidate = PhoneCarry(stableId(saveId), key, destination, boundedText(text, 12000), ids, chapter(ordinal))
        return writableDatabase.inTransaction {
            val previous = carry(key, saveId)
            if (previous != null) require(previous == candidate) { "Save ID already used" }
            else {
                require(ids.all { find(key, it)?.let { source -> source.chapter <= ordinal && source.text.isNotBlank() } == true }) {
                    "Source is outside this thread or chapter"
                }
                insertOrThrow("phone_carry", null, key.values().apply {
                    put("id", saveId); put("dest", destination.name); put("body", text); put("chapter", ordinal)
                })
                ids.forEachIndexed { index, message ->
                    insertOrThrow("phone_source", null, key.values().apply {
                        put("carry", saveId); put("message", message); put("position", index)
                    })
                }
            }
            candidate
        }
    }

    fun playthroughNote(key: ThreadKey, carryId: String, cutoff: Int): PhoneCarry? =
        readableDatabase.inTransaction {
            carry(key, carryId)?.takeIf { it.destination == Destination.PLAYTHROUGH_LORE && it.chapter <= cutoff }
        }

    fun pendingWorldDrafts(key: ThreadKey, cutoff: Int): List<PhoneCarry> = readableDatabase.inTransaction {
        queryList(
            "SELECT id FROM phone_carry WHERE $THREAD AND dest='WORLD_CANON_DRAFT' AND chapter<=? ORDER BY chapter,rowid",
            key.args(chapter(cutoff).toString())
        ) { getString(0) }.mapNotNull { carry(key, it) }
    }
    fun editApprovedText(key: ThreadKey, saveId: String, newText: String): Boolean =
        writableDatabase.update("phone_carry", ContentValues().apply { put("body", boundedText(newText, 12000)) },
            "$THREAD AND id=?", key.args(stableId(saveId))) == 1
    fun removeCarry(key: ThreadKey, saveId: String): Boolean =
        writableDatabase.delete("phone_carry", "$THREAD AND id=?", key.args(stableId(saveId))) == 1

    /** Input scope and actor must be resolved from trusted story records, not user-presentable labels. */
    fun approvedStoryMemory(scope: PhoneScope, eligibleActorId: String, cutoff: Int): List<String> =
        readableDatabase.queryList(
            "SELECT body FROM phone_carry WHERE world=? AND campaign=? AND chapter<=? AND dest='STORY_MEMORY' AND persona=? AND (persona=? OR contact=?) ORDER BY chapter,rowid",
            arrayOf(scope.worldId, scope.campaignId, chapter(cutoff).toString(), scope.personaId,
                stableId(eligibleActorId), eligibleActorId)
        ) { getString(0) }

    /** Exact participant thread; keep the model-facing lookup small even for long-running stories. */
    fun recentApprovedStoryCarries(key: ThreadKey, cutoff: Int): List<PhoneCarry> =
        readableDatabase.inTransaction {
            queryList(
                "SELECT id FROM phone_carry WHERE $THREAD AND dest='STORY_MEMORY' AND chapter<=? " +
                    "ORDER BY chapter DESC,rowid DESC LIMIT 8",
                key.args(chapter(cutoff).toString())
            ) { getString(0) }.mapNotNull { carry(key, it) }
        }

    fun approvedPlaythroughLore(scope: PhoneScope, cutoff: Int): List<String> =
        readableDatabase.queryList(
            "SELECT body FROM phone_carry WHERE world=? AND campaign=? AND chapter<=? AND dest='PLAYTHROUGH_LORE' ORDER BY chapter,rowid",
            arrayOf(scope.worldId, scope.campaignId, chapter(cutoff).toString())
        ) { getString(0) }

    fun exportBackupRows(include: (ThreadKey) -> Boolean): org.json.JSONObject =
        if (!existsOnDisk()) PhoneBackupRows.empty() else
            readableDatabase.inTransaction { PhoneBackupRows.read(this, include) }

    fun validateBackupRows(state: org.json.JSONObject, allowed: (ThreadKey) -> Boolean) {
        SQLiteDatabase.create(null).use { isolated ->
            isolated.setForeignKeyConstraintsEnabled(true)
            SCHEMA.forEach(isolated::execSQL)
            isolated.inTransaction { PhoneBackupRows.replace(this, state, allowed) }
        }
    }

    fun replaceBackupRows(state: org.json.JSONObject, allowed: (ThreadKey) -> Boolean) {
        writableDatabase.inTransaction { PhoneBackupRows.replace(this, state, allowed) }
    }

    /** Insert a fresh remapped World scope beside existing phone rows; never replace them. */
    fun importWorldRows(state: org.json.JSONObject, keys: Set<ThreadKey>) = writableDatabase.inTransaction {
        require(keys.none { containsThread(it) }) { "A remapped Phone thread already exists." }
        PhoneBackupRows.insert(this, state, { it in keys }, preserveSqliteSequence = false)
    }

    fun containsWorldThreads(keys: Set<ThreadKey>): Boolean =
        existsOnDisk() && readableDatabase.inTransaction { keys.any { containsThread(it) } }

    fun removeInterruptedWorldRows(keys: Set<ThreadKey>) {
        if (!existsOnDisk() || keys.isEmpty()) return
        writableDatabase.inTransaction {
            keys.forEach { key ->
                delete("phone_source", THREAD, key.args())
                delete("phone_generation", THREAD, key.args())
                delete("phone_carry", THREAD, key.args())
                delete("phone_text", THREAD, key.args())
                delete("phone_contact", THREAD, key.args())
            }
        }
    }

    private fun SQLiteDatabase.containsThread(key: ThreadKey): Boolean = queryList(
        "SELECT 1 FROM phone_contact WHERE $THREAD LIMIT 1", key.args()
    ) { getInt(0) }.isNotEmpty()

    companion object {
        const val PHOTO_ONLY_TEXT = "Photo"
        const val MAX_PHOTO_BYTES = PhoneSentPhoto.MAX_BYTES
        const val MAX_ATTACHMENTS = 4
        private const val DATABASE_NAME = "elsewhere-phone-lab-private.db"
        private const val THREAD = "world=? AND campaign=? AND persona=? AND contact=?"
        private const val PHOTO_THREAD = "p.world=? AND p.campaign=? AND p.persona=? AND p.contact=?"
        private const val PHOTO_JOIN = "t.world=p.world AND t.campaign=p.campaign AND t.persona=p.persona AND t.contact=p.contact AND t.id=p.message"
        private const val SCHEMA_CONTACTS = "CREATE TABLE phone_contact (world TEXT NOT NULL,campaign TEXT NOT NULL,persona TEXT NOT NULL,contact TEXT NOT NULL,role TEXT NOT NULL CHECK(role IN ('LEAD','NPC')),name TEXT NOT NULL,PRIMARY KEY(world,campaign,persona,contact))"
        private val REPLAY_MIGRATIONS = listOf(
            "ALTER TABLE phone_text ADD COLUMN replay_kind TEXT CHECK(replay_kind IN ('REPLY','INITIATED','SECOND'))",
            "ALTER TABLE phone_text ADD COLUMN replay_source TEXT",
            "ALTER TABLE phone_text ADD COLUMN replay_previous TEXT"
        )
        private const val SCHEMA_TEXTS = "CREATE TABLE phone_text (seq INTEGER PRIMARY KEY AUTOINCREMENT,world TEXT NOT NULL,campaign TEXT NOT NULL,persona TEXT NOT NULL,contact TEXT NOT NULL,id TEXT NOT NULL,chapter INTEGER NOT NULL CHECK(chapter >= 1),speaker TEXT NOT NULL CHECK(speaker IN ('PERSONA','CONTACT')),body TEXT NOT NULL,stamp INTEGER NOT NULL,replay_kind TEXT CHECK(replay_kind IN ('REPLY','INITIATED','SECOND')),replay_source TEXT,replay_previous TEXT,UNIQUE(world,campaign,persona,contact,id),FOREIGN KEY(world,campaign,persona,contact) REFERENCES phone_contact(world,campaign,persona,contact) ON DELETE CASCADE)"
        private const val SCHEMA_CARRY = "CREATE TABLE phone_carry (world TEXT NOT NULL,campaign TEXT NOT NULL,persona TEXT NOT NULL,contact TEXT NOT NULL,id TEXT NOT NULL,dest TEXT NOT NULL CHECK(dest IN ('STORY_MEMORY','PLAYTHROUGH_LORE','WORLD_CANON_DRAFT')),body TEXT NOT NULL,chapter INTEGER NOT NULL CHECK(chapter >= 1),PRIMARY KEY(world,campaign,persona,contact,id),FOREIGN KEY(world,campaign,persona,contact) REFERENCES phone_contact(world,campaign,persona,contact) ON DELETE CASCADE)"
        private const val SCHEMA_SOURCE = "CREATE TABLE phone_source (world TEXT NOT NULL,campaign TEXT NOT NULL,persona TEXT NOT NULL,contact TEXT NOT NULL,carry TEXT NOT NULL,message TEXT NOT NULL,position INTEGER NOT NULL,PRIMARY KEY(world,campaign,persona,contact,carry,message),FOREIGN KEY(world,campaign,persona,contact,carry) REFERENCES phone_carry(world,campaign,persona,contact,id) ON DELETE CASCADE,FOREIGN KEY(world,campaign,persona,contact,message) REFERENCES phone_text(world,campaign,persona,contact,id))"
        private const val SCHEMA_TIMELINE = "CREATE INDEX phone_timeline ON phone_text(world,campaign,persona,contact,chapter,seq)"
        private const val SCHEMA_PROJECTION = "CREATE INDEX phone_projection ON phone_carry(world,campaign,dest,chapter,persona,contact)"
        private const val SCHEMA_DETAILS = "CREATE TABLE phone_generation (world TEXT NOT NULL,campaign TEXT NOT NULL,persona TEXT NOT NULL,contact TEXT NOT NULL,message TEXT NOT NULL,requested TEXT,resolved TEXT,provider TEXT,prompt INTEGER,completion INTEGER,total INTEGER,reasoning INTEGER,cached INTEGER,cost REAL,finish TEXT,duration INTEGER,current_images INTEGER CHECK(current_images BETWEEN 0 AND 4),historical_images INTEGER CHECK(historical_images BETWEEN 0 AND 4),PRIMARY KEY(world,campaign,persona,contact,message),FOREIGN KEY(world,campaign,persona,contact,message) REFERENCES phone_text(world,campaign,persona,contact,id) ON DELETE CASCADE)"
        private const val SCHEMA_PHOTOS = "CREATE TABLE phone_photo (world TEXT NOT NULL,campaign TEXT NOT NULL,persona TEXT NOT NULL,contact TEXT NOT NULL,message TEXT NOT NULL,attachment TEXT NOT NULL,position INTEGER NOT NULL CHECK(position BETWEEN 0 AND 3),jpeg BLOB NOT NULL CHECK(length(jpeg) BETWEEN 1 AND 262144),PRIMARY KEY(world,campaign,persona,contact,message,attachment),UNIQUE(world,campaign,persona,contact,message,position),FOREIGN KEY(world,campaign,persona,contact,message) REFERENCES phone_text(world,campaign,persona,contact,id) ON DELETE CASCADE)"
        private const val MESSAGE_COLUMNS = "id,chapter,speaker,body,stamp,(SELECT count(*) FROM phone_photo p WHERE p.world=phone_text.world AND p.campaign=phone_text.campaign AND p.persona=phone_text.persona AND p.contact=phone_text.contact AND p.message=phone_text.id)"
        private val SCHEMA = listOf(SCHEMA_CONTACTS, SCHEMA_TEXTS, SCHEMA_CARRY, SCHEMA_SOURCE, SCHEMA_TIMELINE, SCHEMA_PROJECTION, SCHEMA_DETAILS, SCHEMA_PHOTOS) + PhoneGroupStore.SCHEMA
        private fun Cursor.nullableInt(index: Int): Int? = if (isNull(index)) null else getInt(index)

        private fun ThreadKey.args(vararg extra: String) = arrayOf(scope.worldId, scope.campaignId, scope.personaId, contactId, *extra)
        private fun ThreadKey.values() = ContentValues().apply {
            put("world", scope.worldId); put("campaign", scope.campaignId); put("persona", scope.personaId); put("contact", contactId)
        }
        private fun Cursor.message() = PhoneMessage(getString(0), getInt(1), Speaker.valueOf(getString(2)), getString(3),
            getLong(4), hasPhoto = getInt(5) > 0, attachmentCount = getInt(5))
        private fun SQLiteDatabase.find(key: ThreadKey, id: String) = queryList(
            "SELECT $MESSAGE_COLUMNS FROM phone_text WHERE $THREAD AND id=?", key.args(id), { message() }
        ).singleOrNull()
        private fun SQLiteDatabase.carry(key: ThreadKey, id: String): PhoneCarry? = queryList(
            "SELECT dest,body,chapter FROM phone_carry WHERE $THREAD AND id=?", key.args(id)
        ) {
            val destination = Destination.valueOf(getString(0)); val text = getString(1); val ordinal = getInt(2)
            val links = queryList("SELECT message FROM phone_source WHERE $THREAD AND carry=? ORDER BY position", key.args(id)) { getString(0) }
            PhoneCarry(id, key, destination, text, links, ordinal)
        }.singleOrNull()
        private fun <T> SQLiteDatabase.queryList(sql: String, args: Array<String>, row: Cursor.() -> T): List<T> =
            rawQuery(sql, args).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.row()) } }
        private inline fun <T> SQLiteDatabase.inTransaction(block: SQLiteDatabase.() -> T): T {
            beginTransaction()
            try { return block().also { setTransactionSuccessful() } } finally { endTransaction() }
        }
    }
}
