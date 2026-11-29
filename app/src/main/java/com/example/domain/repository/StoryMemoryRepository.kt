package com.example.domain.repository

import androidx.room.withTransaction
import com.example.data.AppDatabase
import com.example.data.model.StoryMemoryActorEntity
import com.example.data.model.StoryMemoryKnowledgeChangeEntity
import com.example.data.model.StoryMemoryPerspectiveEntity
import com.example.data.model.StoryMemoryEntity
import com.example.data.model.StoryMemoryReturnEntity
import com.example.data.model.SpeakerType
import com.example.domain.memory.*
import com.example.domain.story.StoryResponseCodec
import com.example.domain.npc.NpcStructuredOutputParser
import kotlinx.coroutines.flow.Flow

/**
 * A directed, chat-local relationship statement between two verified actors.
 * Participants are stable typed IDs, not inferred from display names.
 * Mentioning someone does not imply that they know the relationship fact.
 */
data class StoryRelationshipEntry(
    val memory: StoryMemoryEntity,
    val from: StoryActorRef,
    val to: StoryActorRef
)

/** Explicit, user-written promise and its two stable story participants. */
data class StoryPromiseEntry(
    val memory: StoryMemoryEntity,
    val from: StoryActorRef,
    val to: StoryActorRef
)

enum class StoryPromiseOutcome { KEPT, BROKEN, RELEASED }

/** One user-triggered, local scan; no background task or paid extraction. */
data class StoryCandidateScanResult(
    val scannedMessages: Int,
    val newCandidates: Int
)

/** Source is inspected live; missing/edited/discarded variants fail closed. */
data class StoryCandidateSourcePreview(
    val speakerName: String?,
    val visibleSource: String?,
    val status: StoryMemoryExclusion
)


/**
 * Local user-controlled story memory. Kept out of generation until a separate
 * retrieval/assembler gate is reviewed. All edits take the shared maintenance
 * lock used by backup/restore; Room changes are atomic.
 */
class StoryMemoryRepository(
    private val database: AppDatabase,
    private val dataCoordinator: AppDataMaintenanceCoordinator = AppDataMaintenanceCoordinator.Global
) {
    private val dao get() = database.storyMemoryDao()

    fun observe(chatId: String): Flow<List<StoryMemoryEntity>> = dao.observeForChat(chatId)

    /** Initial snapshot so Story Memories does not depend on an asynchronous
     * Room Flow's first emission just to leave its loading screen. Live updates
     * still come from observe(), and both reads are strictly chat scoped. */
    suspend fun listForChat(chatId: String): List<StoryMemoryEntity> = dao.forChat(chatId)

    suspend fun get(chatId: String, memoryId: String): StoryMemoryEntity? =
        dao.get(memoryId)?.takeIf { it.chatId == chatId }

    suspend fun saveManual(
        chatId: String,
        text: String,
        claim: StoryMemoryClaim = StoryMemoryClaim.FACT
    ): StoryMemoryEntity = dataCoordinator.withMutation {
        require(text.trim().isNotEmpty()) { "Write something to remember." }
        require(text.length <= 12_000) { "A story memory must fit within 12,000 characters." }
        database.withTransaction {
            val chat = requireNotNull(database.chatDao().getChatById(chatId)) { "Chat no longer exists." }
            val latest = database.chatDao().getLatestMessageOrderIndex(chatId) ?: -1L
            val latestMemory = dao.maxSourceOrderForChat(chatId) ?: -1L
            val previousOrder = maxOf(latest, latestMemory, chat.contextResetOrderIndex ?: -1L)
            require(previousOrder < Long.MAX_VALUE) { "Story memory chronology is exhausted." }
            val ordinal = previousOrder + 1L
            // STORYTELLER_ONLY never grants a Character omniscient knowledge.
            StoryMemoryEntity(
                chatId = chatId, ownerId = chatId,
                content = text.trim(), claim = claim.name,
                visibility = StoryMemoryVisibility.STORYTELLER_ONLY.name,
                review = StoryMemoryReview.APPROVED.name,
                originKind = "MANUAL", sourceOrderIndex = ordinal
            ).also { dao.insert(it) }
        }
    }

    /** Explicitly approved in-fiction public material stays in the current Story, not in World Canon. */
    internal suspend fun savePublicPulse(chatId: String, id: String, text: String, rumor: Boolean) = dataCoordinator.withMutation {
        require(text.isNotBlank() && text.length <= 12_000)
        database.withTransaction {
            val chat = requireNotNull(database.chatDao().getChatById(chatId)) { "Story no longer exists." }
            if (dao.get(id) != null) return@withTransaction
            val source = maxOf(database.chatDao().getLatestMessageOrderIndex(chatId) ?: -1L,
                dao.maxSourceOrderForChat(chatId) ?: -1L, chat.contextResetOrderIndex ?: -1L)
            require(source < Long.MAX_VALUE) { "Story memory chronology is exhausted." }
            dao.insert(StoryMemoryEntity(
                memoryId = id, chatId = chatId, ownerId = chatId, content = text,
                claim = (if (rumor) StoryMemoryClaim.RUMOR else StoryMemoryClaim.EVENT).name,
                visibility = StoryMemoryVisibility.PUBLIC.name, review = StoryMemoryReview.APPROVED.name,
                originKind = "MANUAL", sourceOrderIndex = source + 1L
            ))
        }
    }

    /**
     * Player-authored relationship change. Existing relationship facts stay
     * in the same story-memory archive; superseding an earlier active entry
     * is an explicit action and never discards its old text or provenance.
     *
     * No inference, paid extraction, shared-World write or automatic knowledge
     * grant is performed. Two typed actor links distinguish directed dynamics
     * from ordinary memories that happen to mention a Character's name.
     */
    suspend fun saveRelationshipChange(
        chatId: String,
        from: StoryActorRef,
        to: StoryActorRef,
        text: String,
        supersedeMemoryId: String? = null
    ): StoryRelationshipEntry = dataCoordinator.withMutation {
        val cleaned = text.trim()
        require(cleaned.isNotEmpty() && cleaned.length <= 12_000) {
            "Relationship state must contain 1–12,000 characters."
        }
        require(from != to) { "A relationship needs two different people." }
        require(from.kind in setOf(StoryActorKind.CHARACTER, StoryActorKind.PERSONA) &&
            to.kind in setOf(StoryActorKind.CHARACTER, StoryActorKind.PERSONA)) {
            "Use a Character or Persona participant from this chat."
        }
        database.withTransaction {
            val summary = requireNotNull(database.chatDao().getChatSummaryById(chatId)) {
                "Chat no longer exists."
            }
            val validCharacters = summary.characters.map { it.characterId }.toSet()
            val validPersonas = summary.personas.map { it.personaId }.toSet()
            fun validateParticipant(actor: StoryActorRef) {
                val exists = when (actor.kind) {
                    StoryActorKind.CHARACTER -> actor.stableId in validCharacters
                    StoryActorKind.PERSONA -> actor.stableId in validPersonas
                    else -> false
                }
                require(exists) { "A relationship participant does not belong to this chat." }
            }
            validateParticipant(from)
            validateParticipant(to)

            val prior = supersedeMemoryId?.let { id ->
                val old = requireNotNull(get(chatId, id)) {
                    "The earlier relationship state no longer exists in this chat."
                }
                require(old.claim == StoryMemoryClaim.RELATIONSHIP.name &&
                    old.lifecycle == StoryMemoryLifecycle.ACTIVE.name) {
                    "Only an active relationship state can be superseded."
                }
                val previousPair = relationshipPair(dao.actors(id))
                require(previousPair == Pair(from, to)) {
                    "The earlier relationship has different participants or direction."
                }
                old
            }

            val latestMessage = database.chatDao().getLatestMessageOrderIndex(chatId) ?: -1L
            val latestMemory = dao.maxSourceOrderForChat(chatId) ?: -1L
            val ordinal = maxOf(
                latestMessage, latestMemory,
                summary.chat.contextResetOrderIndex ?: -1L
            )
            require(ordinal < Long.MAX_VALUE) { "Relationship chronology is exhausted." }
            val now = System.currentTimeMillis()
            val entry = StoryMemoryEntity(
                chatId = chatId,
                ownerId = chatId,
                content = cleaned,
                claim = StoryMemoryClaim.RELATIONSHIP.name,
                review = StoryMemoryReview.APPROVED.name,
                visibility = StoryMemoryVisibility.STORYTELLER_ONLY.name,
                originKind = "MANUAL",
                sourceOrderIndex = ordinal + 1L,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
                previousStateMemoryId = prior?.memoryId
            )
            dao.insert(entry)
            dao.insertActor(StoryMemoryActorEntity(
                memoryId = entry.memoryId,
                actorKind = from.kind.name,
                actorId = from.stableId,
                relation = "RELATIONSHIP_FROM"
            ))
            dao.insertActor(StoryMemoryActorEntity(
                memoryId = entry.memoryId,
                actorKind = to.kind.name,
                actorId = to.stableId,
                relation = "RELATIONSHIP_TO"
            ))
            // An old memory's narrative history remains available, but its
            // superseded content must not compete with the new active state
            // for retrieval—even if it used to be pinned or Character-known.
            prior?.let {
                dao.update(it.copy(
                    lifecycle = StoryMemoryLifecycle.SUPERSEDED.name,
                    updatedAtEpochMillis = now
                ))
            }
            StoryRelationshipEntry(entry, from, to)
        }
    }

    /** Inspect chronological relationship history in this chat only. */
    suspend fun getRelationshipHistory(chatId: String): List<StoryRelationshipEntry> =
        database.withTransaction {
            requireNotNull(database.chatDao().getChatById(chatId)) {
                "Chat no longer exists."
            }
            val entries = dao.forChat(chatId)
                .filter { it.claim == StoryMemoryClaim.RELATIONSHIP.name }
            val actors = dao.actorsForChat(chatId).groupBy { it.memoryId }
            entries.mapNotNull { memory ->
                val pair = relationshipPair(actors[memory.memoryId].orEmpty())
                pair?.let { StoryRelationshipEntry(memory, it.first, it.second) }
            }.sortedWith(
                compareBy<StoryRelationshipEntry> { it.memory.sourceOrderIndex }
                    .thenBy { it.memory.createdAtEpochMillis }
                    .thenBy { it.memory.memoryId }
            )
        }

    private fun relationshipPair(
        actors: List<StoryMemoryActorEntity>
    ): Pair<StoryActorRef, StoryActorRef>? =
        linkedPair(actors, "RELATIONSHIP_FROM", "RELATIONSHIP_TO")

    private fun promisePair(
        actors: List<StoryMemoryActorEntity>
    ): Pair<StoryActorRef, StoryActorRef>? =
        linkedPair(actors, "PROMISE_FROM", "PROMISE_TO")

    private fun linkedPair(
        actors: List<StoryMemoryActorEntity>,
        fromRelation: String,
        toRelation: String
    ): Pair<StoryActorRef, StoryActorRef>? {
        fun unique(relation: String): StoryActorRef? {
            val matches = actors.filter { it.relation == relation }
            if (matches.size != 1) return null
            val row = matches.single()
            val kind = runCatching { StoryActorKind.valueOf(row.actorKind) }.getOrNull()
                ?: return null
            if (kind !in setOf(StoryActorKind.CHARACTER, StoryActorKind.PERSONA)) return null
            return StoryActorRef(kind, row.actorId)
        }
        val from = unique(fromRelation) ?: return null
        val to = unique(toRelation) ?: return null
        return if (from == to) null else Pair(from, to)
    }


    /** A new, explicitly authored obligation. Mentioning actors never grants knowledge. */
    suspend fun savePromise(
        chatId: String,
        from: StoryActorRef,
        to: StoryActorRef,
        text: String
    ): StoryPromiseEntry = dataCoordinator.withMutation {
        val cleaned = text.trim()
        require(cleaned.isNotEmpty() && cleaned.length <= 12_000) {
            "Promise must contain 1–12,000 characters."
        }
        require(from != to) { "A promise requires different participants." }
        require(from.kind in setOf(StoryActorKind.CHARACTER, StoryActorKind.PERSONA) &&
            to.kind in setOf(StoryActorKind.CHARACTER, StoryActorKind.PERSONA)) {
            "A promise must use Character or Persona participants."
        }
        database.withTransaction {
            val summary = requireNotNull(database.chatDao().getChatSummaryById(chatId)) {
                "Chat no longer exists."
            }
            val characterIds = summary.characters.map { it.characterId }.toSet()
            val personaIds = summary.personas.map { it.personaId }.toSet()
            fun valid(actor: StoryActorRef): Boolean = when (actor.kind) {
                StoryActorKind.CHARACTER -> actor.stableId in characterIds
                StoryActorKind.PERSONA -> actor.stableId in personaIds
                else -> false
            }
            require(valid(from) && valid(to)) { "Promise participants must belong to this chat." }
            val latest = maxOf(
                database.chatDao().getLatestMessageOrderIndex(chatId) ?: -1L,
                dao.maxSourceOrderForChat(chatId) ?: -1L,
                summary.chat.contextResetOrderIndex ?: -1L
            )
            require(latest < Long.MAX_VALUE) { "Story memory chronology is exhausted." }
            val memory = StoryMemoryEntity(
                chatId = chatId, ownerId = chatId,
                content = cleaned, claim = StoryMemoryClaim.PROMISE.name,
                visibility = StoryMemoryVisibility.STORYTELLER_ONLY.name,
                review = StoryMemoryReview.APPROVED.name,
                lifecycle = StoryMemoryLifecycle.ACTIVE.name,
                sourceOrderIndex = latest + 1L
            )
            dao.insert(memory)
            for ((actor, relation) in listOf(from to "PROMISE_FROM", to to "PROMISE_TO")) {
                dao.insertActor(StoryMemoryActorEntity(
                    memoryId = memory.memoryId, actorKind = actor.kind.name,
                    actorId = actor.stableId, relation = relation
                ))
            }
            StoryPromiseEntry(memory, from, to)
        }
    }

    /** A kept/broken/released outcome is a NEW state; the original remains preserved. */
    suspend fun closePromise(
        chatId: String,
        promiseMemoryId: String,
        outcome: StoryPromiseOutcome,
        details: String
    ): StoryPromiseEntry = dataCoordinator.withMutation {
        val description = details.trim()
        require(description.isNotEmpty() && description.length <= 4_000) {
            "Write 1–4,000 characters describing the outcome."
        }
        database.withTransaction {
            val chat = requireNotNull(database.chatDao().getChatById(chatId)) {
                "Chat no longer exists."
            }
            val previous = requireNotNull(get(chatId, promiseMemoryId)) {
                "Promise is not present in this chat."
            }
            require(previous.claim == StoryMemoryClaim.PROMISE.name &&
                previous.lifecycle == StoryMemoryLifecycle.ACTIVE.name) {
                "Only an open promise can receive a final outcome."
            }
            val pair = requireNotNull(promisePair(dao.actors(previous.memoryId))) {
                "This promise has no verified Character/Persona participants."
            }
            // Closing a Character-only secret must never copy its text into a
            // storyteller memory. The player can explicitly change visibility
            // first; their old Character grant is not silently inherited.
            require(previous.visibility == StoryMemoryVisibility.STORYTELLER_ONLY.name) {
                "Make this promise storyteller-only before recording an outcome."
            }
            // Wack is a hard boundary. Resolving an old promise must not copy
            // its private pre-Wack content into post-Wack retrieval by accident.
            val boundary = chat.contextResetOrderIndex
            if (boundary != null && previous.sourceOrderIndex <= boundary) {
                require(dao.returns(previous.memoryId).any {
                    it.chatId == chatId && it.initiatedByUser &&
                        it.resetBoundaryOrderIndex == boundary &&
                        it.approvedAtOrderIndex > boundary &&
                        it.branchId == previous.branchId
                }) { "Restore this individual promise after Wack before recording an outcome." }
            }
            val label = when (outcome) {
                StoryPromiseOutcome.KEPT -> "Kept"
                StoryPromiseOutcome.BROKEN -> "Broken"
                StoryPromiseOutcome.RELEASED -> "Released"
            }
            // Only the player's new outcome text is copied forward. The
            // predecessor holds the original promise, so deleting or editing
            // it does not leave an automatic duplicate in the live successor.
            val content = "Promise outcome ($label): " + description
            val latest = maxOf(
                database.chatDao().getLatestMessageOrderIndex(chatId) ?: -1L,
                dao.maxSourceOrderForChat(chatId) ?: -1L,
                boundary ?: -1L
            )
            require(latest < Long.MAX_VALUE) { "Story memory chronology is exhausted." }
            val now = System.currentTimeMillis()
            val next = StoryMemoryEntity(
                chatId = chatId, ownerId = chatId, content = content,
                claim = StoryMemoryClaim.PROMISE.name,
                visibility = StoryMemoryVisibility.STORYTELLER_ONLY.name,
                review = StoryMemoryReview.APPROVED.name,
                lifecycle = StoryMemoryLifecycle.RESOLVED.name,
                sourceOrderIndex = latest + 1L,
                createdAtEpochMillis = now, updatedAtEpochMillis = now,
                previousStateMemoryId = previous.memoryId,
                promiseOutcome = outcome.name
            )
            dao.insert(next)
            for ((actor, relation) in listOf(
                pair.first to "PROMISE_FROM", pair.second to "PROMISE_TO"
            )) {
                dao.insertActor(StoryMemoryActorEntity(
                    memoryId = next.memoryId, actorKind = actor.kind.name,
                    actorId = actor.stableId, relation = relation
                ))
            }
            dao.update(previous.copy(
                lifecycle = StoryMemoryLifecycle.SUPERSEDED.name,
                updatedAtEpochMillis = now
            ))
            StoryPromiseEntry(next, pair.first, pair.second)
        }
    }

    suspend fun getPromiseHistory(chatId: String): List<StoryPromiseEntry> =
        database.withTransaction {
            requireNotNull(database.chatDao().getChatById(chatId)) { "Chat no longer exists." }
            val actors = dao.actorsForChat(chatId).groupBy { it.memoryId }
            dao.forChat(chatId)
                .asSequence()
                .filter { it.claim == StoryMemoryClaim.PROMISE.name }
                .mapNotNull { memory ->
                    promisePair(actors[memory.memoryId].orEmpty())?.let { pair ->
                        StoryPromiseEntry(memory, pair.first, pair.second)
                    }
                }
                .sortedWith(
                    compareBy<StoryPromiseEntry> { it.memory.sourceOrderIndex }
                        .thenBy { it.memory.memoryId }
                ).toList()
        }

    /** A saved message keeps exact variant/speaker fingerprint and order. */
    suspend fun saveFromMessage(chatId: String, messageId: String): StoryMemoryEntity =
        dataCoordinator.withMutation {
            database.withTransaction {
                requireNotNull(database.chatDao().getChatById(chatId)) { "Chat no longer exists." }
                val message = requireNotNull(database.messageDao().getMessageById(messageId))
                    { "Source message was deleted." }
                require(message.chatId == chatId) { "Message belongs to another story." }
                val variants = database.messageDao().getVariantsOnce(message.variantGroupId)
                require(variants.count { it.isPrimaryVariant } == 1 && message.isPrimaryVariant) {
                    "Only the selected message variant may be saved."
                }
                // Ensemble messages are stored as a structured envelope; save a
                // readable story excerpt while fingerprinting the actual source
                // bytes so future edits/branch changes remain detectable.
                val visibleSource = NpcStructuredOutputParser.finalVisibleStoryText(message.content)
                val content = (StoryResponseCodec.decode(visibleSource)
                    ?.let(StoryResponseCodec::readableTranscript)
                    ?: visibleSource).trim()
                require(content.isNotBlank() && content.length <= 12_000) {
                    "Message is empty or too long to save as one memory."
                }
                StoryMemoryEntity(
                    chatId = chatId, ownerId = chatId,
                    content = content, claim = StoryMemoryClaim.EVENT.name,
                    visibility = StoryMemoryVisibility.STORYTELLER_ONLY.name,
                    review = StoryMemoryReview.APPROVED.name,
                    originKind = "MESSAGE", sourceMessageId = message.messageId,
                    sourceVariantGroupId = message.variantGroupId,
                    sourceOrderIndex = message.orderIndex,
                    sourceSpeakerType = message.speakerType.name,
                    sourceSpeakerId = message.speakerId,
                    sourceCreatedAtEpochMillis = message.createdAt,
                    sourceSha256 = StoryMemoryEligibilityPolicy.sha256(message.content)
                ).also { dao.insert(it) }
            }
        }

    /**
     * Explicit opt-in offline scan of a bounded recent selected-message window.
     * A source excerpt is only a proposed candidate, never promoted to fact.
     * The signal finder does not infer participant knowledge or modify canon.
     */
    suspend fun scanRecentCandidateMessages(
        chatId: String,
        recentLimit: Int = 80,
        maxNewCandidates: Int = 12
    ): StoryCandidateScanResult = dataCoordinator.withMutation {
        require(recentLimit in 1..100 && maxNewCandidates in 1..20) {
            "Candidate scan limits are out of bounds."
        }
        database.withTransaction {
            val chat = requireNotNull(database.chatDao().getChatById(chatId)) {
                "Chat no longer exists."
            }
            val selected = database.messageDao().getSelectedHistoryReversePage(
                chatId, chat.contextResetOrderIndex, recentLimit, 0
            ).asReversed()
            val previouslySeen = dao.reviewedOrRecordedMessageIds(chatId).toMutableSet()
            var count = 0
            for (message in selected) {
                if (count >= maxNewCandidates) break
                if (message.messageId in previouslySeen ||
                    message.speakerType !in setOf(
                        SpeakerType.PERSONA, SpeakerType.CHARACTER, SpeakerType.NARRATOR
                    )
                ) continue
                // Imported or co-op histories may contain an inconsistent
                // selected variant. Don't create proposals from ambiguity.
                val variants = database.messageDao().getVariantsOnce(message.variantGroupId)
                if (variants.count { it.isPrimaryVariant && it.chatId == chatId } != 1 ||
                    !message.isPrimaryVariant
                ) continue
                val visible = NpcStructuredOutputParser.finalVisibleStoryText(message.content)
                val readable = (StoryResponseCodec.decode(visible)
                    ?.let(StoryResponseCodec::readableTranscript) ?: visible).trim()
                val proposal = StoryMemoryCandidateExtractor.suggest(readable) ?: continue
                val memory = StoryMemoryEntity(
                    chatId = chatId,
                    ownerId = chatId,
                    content = proposal.excerpt,
                    claim = proposal.claim.name,
                    visibility = StoryMemoryVisibility.STORYTELLER_ONLY.name,
                    review = StoryMemoryReview.PENDING_REVIEW.name,
                    originKind = "MESSAGE",
                    sourceMessageId = message.messageId,
                    sourceVariantGroupId = message.variantGroupId,
                    sourceOrderIndex = message.orderIndex,
                    sourceSpeakerType = message.speakerType.name,
                    sourceSpeakerId = message.speakerId,
                    sourceCreatedAtEpochMillis = message.createdAt,
                    sourceSha256 = StoryMemoryEligibilityPolicy.sha256(message.content)
                )
                dao.insert(memory)
                previouslySeen += message.messageId
                count++
            }
            StoryCandidateScanResult(selected.size, count)
        }
    }

    suspend fun previewCandidateSource(
        chatId: String,
        memoryId: String
    ): StoryCandidateSourcePreview = database.withTransaction {
        val candidate = requireNotNull(get(chatId, memoryId)) {
            "Candidate does not belong to this chat."
        }
        require(candidate.review == StoryMemoryReview.PENDING_REVIEW.name &&
            candidate.originKind == "MESSAGE") { "This is not a pending source candidate." }
        val source = candidate.sourceMessageId
            ?.let { database.messageDao().getMessageById(it) }
            ?.takeIf { it.chatId == chatId }
        val chat = requireNotNull(database.chatDao().getChatById(chatId)) {
            "Chat no longer exists."
        }
        val check = eligibility(
            candidate.copy(review = StoryMemoryReview.APPROVED.name),
            chatId, chat.contextResetOrderIndex,
            StoryActorRef(StoryActorKind.NARRATOR, "narrator:$chatId")
        ).reason
        val visible = source?.let {
            val text = NpcStructuredOutputParser.finalVisibleStoryText(it.content)
            (StoryResponseCodec.decode(text)
                ?.let(StoryResponseCodec::readableTranscript) ?: text).trim()
        }
        val localExcerpt = visible?.let { text ->
            if (text.length <= 2_400) text else {
                // Center the excerpt on the actual proposed text. A long
                // generated reply must not hide its evidence below the
                // preview truncation boundary.
                val match = text.indexOf(candidate.content)
                val start = if (match >= 0) (match - 700).coerceAtLeast(0) else 0
                val end = minOf(text.length, start + 2_400)
                (if (start > 0) "…" else "") +
                    text.substring(start, end) +
                    (if (end < text.length) "…" else "")
            }
        }
        StoryCandidateSourcePreview(
            source?.speakerDisplayNameSnapshot,
            localExcerpt,
            check
        )
    }

    /**
     * The player alone can approve or reject. Approval rechecks exact selected
     * variant, original source bytes, branch, Wack and current chat ownership
     * in the same transaction as the state change.
     *
     * Rejected proposals remain as inert history and aren't auto-resuggested.
     */
    suspend fun reviewCandidate(
        chatId: String,
        memoryId: String,
        approve: Boolean,
        editedText: String? = null,
        category: StoryMemoryClaim? = null
    ): StoryMemoryEntity = dataCoordinator.withMutation {
        database.withTransaction {
            val pending = requireNotNull(get(chatId, memoryId)) {
                "Candidate does not belong to this chat."
            }
            require(pending.review == StoryMemoryReview.PENDING_REVIEW.name &&
                pending.originKind == "MESSAGE") {
                "Only an unreviewed message candidate can be approved or rejected."
            }
            if (!approve) {
                return@withTransaction pending.copy(
                    review = StoryMemoryReview.REJECTED.name,
                    updatedAtEpochMillis = System.currentTimeMillis()
                ).also { dao.update(it) }
            }
            val text = (editedText ?: pending.content).trim()
            require(text.isNotBlank() && text.length <= 12_000) {
                "Approved memory must contain 1–12,000 characters."
            }
            val allowed = setOf(
                StoryMemoryClaim.FACT, StoryMemoryClaim.EVENT,
                StoryMemoryClaim.PROMISE, StoryMemoryClaim.DISCOVERY,
                StoryMemoryClaim.RUMOR, StoryMemoryClaim.SECRET,
                StoryMemoryClaim.UNRESOLVED_THREAD
            )
            val chosenClaim = category ?: StoryMemoryClaim.valueOf(pending.claim)
            require(chosenClaim in allowed) {
                "This category needs a dedicated actor or relationship workflow."
            }
            val chat = requireNotNull(database.chatDao().getChatById(chatId)) {
                "Chat no longer exists."
            }
            val updated = pending.copy(
                content = text,
                claim = chosenClaim.name,
                review = StoryMemoryReview.APPROVED.name,
                updatedAtEpochMillis = System.currentTimeMillis(),
                userEditedAt = if (text != pending.content) System.currentTimeMillis()
                    else pending.userEditedAt
            )
            val decision = eligibility(
                updated, chatId, chat.contextResetOrderIndex,
                StoryActorRef(StoryActorKind.NARRATOR, "narrator:$chatId")
            )
            require(decision.eligible) {
                "Source cannot be approved: ${decision.reason}. It may be edited, " +
                    "deleted, discarded, or outside the current Wack."
            }
            dao.update(updated)
            updated
        }
    }

    /** Update only user-managed fields. Provenance stays immutable. */
    suspend fun update(
        chatId: String, memoryId: String,
        text: String? = null, pinned: Boolean? = null, hidden: Boolean? = null,
        lifecycle: StoryMemoryLifecycle? = null
    ): StoryMemoryEntity = dataCoordinator.withMutation {
        database.withTransaction {
            val old = requireNotNull(get(chatId, memoryId)) { "Memory no longer exists in this chat." }
            val cleaned = text?.trim()
            if (cleaned != null) require(cleaned.isNotBlank() && cleaned.length <= 12_000) {
                "A memory must contain 1–12,000 characters."
            }
            // Once superseded by a newer relationship state, an older state
            // must never re-enter live recall via the generic Resolve action.
            // Resolved records similarly cannot be silently reopened as current.
            if (lifecycle != null && lifecycle.name != old.lifecycle) {
                require(old.lifecycle == StoryMemoryLifecycle.ACTIVE.name &&
                    lifecycle == StoryMemoryLifecycle.RESOLVED) {
                    "Only an active memory can be resolved; superseded history stays superseded."
                }
            }
            if (lifecycle == StoryMemoryLifecycle.RESOLVED &&
                old.claim == StoryMemoryClaim.PROMISE.name &&
                promisePair(dao.actors(old.memoryId)) != null) {
                throw IllegalArgumentException(
                    "Use Record outcome to close a tracked promise."
                )
            }
            val now = System.currentTimeMillis()
            old.copy(
                content = cleaned ?: old.content,
                pinned = pinned ?: old.pinned,
                hidden = hidden ?: old.hidden,
                lifecycle = lifecycle?.name ?: old.lifecycle,
                userEditedAt = if (cleaned != null) now else old.userEditedAt,
                updatedAtEpochMillis = now
            ).also { dao.update(it) }
        }
    }

    /** Explicit knowledge assignments are restricted to Character participants. */
    suspend fun setCharacterKnowledge(
        chatId: String, memoryId: String, characterIds: Set<String>
    ): StoryMemoryEntity = dataCoordinator.withMutation {
        database.withTransaction {
            val old = requireNotNull(get(chatId, memoryId)) { "Memory does not belong to this chat." }
            require(old.review == StoryMemoryReview.APPROVED.name) {
                "Review and approve the proposal before assigning Character knowledge."
            }
            val participants = database.chatDao().getParticipantsForChatOnce(chatId)
                .map { it.characterId }.toSet()
            require(characterIds.all { it in participants }) {
                "A knowledge recipient must be a Character participating in this chat."
            }
            require(characterIds.isEmpty() || old.claim != StoryMemoryClaim.CONTRADICTION.name) {
                "Contradictions remain storyteller-only until resolved."
            }
            if (old.claim == StoryMemoryClaim.BELIEF.name) {
                require(characterIds.size <= 1) { "A belief may belong to at most one Character." }
            }
            val currentlyKnown = dao.actors(memoryId).filter {
                it.relation == "KNOWS" && it.actorKind == StoryActorKind.CHARACTER.name
            }.map { it.actorId }.toSet()
            val added = characterIds - currentlyKnown
            val revoked = currentlyKnown - characterIds
            if (added.isNotEmpty() || revoked.isNotEmpty()) {
                val lastRevision = dao.latestKnowledgeRevision(memoryId)
                require(lastRevision < Long.MAX_VALUE) {
                    "Knowledge assignment revision limit reached."
                }
                val revision = lastRevision + 1L
                val messageOrder = database.chatDao().getLatestMessageOrderIndex(chatId)
                val boundary = database.chatDao().getChatById(chatId)?.contextResetOrderIndex
                val now = System.currentTimeMillis()
                // One atomic revision for the whole player action. Previous
                // grants and revocations remain inspectable but never imply
                // access during generation; only the current KNOWS rows do.
                dao.insertKnowledgeChanges(
                    (added.sorted().map { characterId ->
                        StoryMemoryKnowledgeChangeEntity(
                            memoryId = memoryId, revision = revision,
                            characterId = characterId, change = "GRANTED",
                            latestMessageOrderIndex = messageOrder,
                            wackBoundaryOrderIndex = boundary,
                            recordedAtEpochMillis = now
                        )
                    } + revoked.sorted().map { characterId ->
                        StoryMemoryKnowledgeChangeEntity(
                            memoryId = memoryId, revision = revision,
                            characterId = characterId, change = "REVOKED",
                            latestMessageOrderIndex = messageOrder,
                            wackBoundaryOrderIndex = boundary,
                            recordedAtEpochMillis = now
                        )
                    })
                )
            }
            dao.clearKnowledgeForMemory(memoryId)
            characterIds.sorted().forEach { characterId ->
                dao.insertActor(StoryMemoryActorEntity(
                    memoryId = memoryId,
                    actorKind = StoryActorKind.CHARACTER.name,
                    actorId = characterId, relation = "KNOWS"
                ))
            }
            val believer = characterIds.singleOrNull()
                ?.takeIf { old.claim == StoryMemoryClaim.BELIEF.name }
            old.copy(
                visibility = if (characterIds.isEmpty()) StoryMemoryVisibility.STORYTELLER_ONLY.name
                    else StoryMemoryVisibility.CHARACTER_ONLY.name,
                // Revoking the Character's access must not erase historically
                // attributed belief ownership from storyteller continuity.
                believedByKind = if (believer == null) old.believedByKind else StoryActorKind.CHARACTER.name,
                believedById = believer ?: old.believedById,
                updatedAtEpochMillis = System.currentTimeMillis()
            ).also { dao.update(it) }
        }
    }


    /**
     * Player-authored in-fiction perspective, separate from recipient access.
     * A recorded BELIEVES/SUSPECTS state NEVER grants memory access by itself.
     * Existing source, branch, review and Wack gates remain authoritative.
     */
    suspend fun recordCharacterPerspective(
        chatId: String,
        memoryId: String,
        characterId: String,
        stance: StoryCharacterPerspective,
        note: String = ""
    ): StoryMemoryPerspectiveEntity = dataCoordinator.withMutation {
        require(note.length <= 2_000) { "Perspective note must be at most 2,000 characters." }
        val cleanedNote = note.trim().takeIf { it.isNotEmpty() }
        database.withTransaction {
            val memory = requireNotNull(get(chatId, memoryId)) {
                "Memory does not belong to this chat."
            }
            require(memory.review == StoryMemoryReview.APPROVED.name) {
                "Review and approve the proposal before recording a Character perspective."
            }
            val contentSha256 = StoryMemoryEligibilityPolicy.sha256(memory.content)
            val chat = requireNotNull(database.chatDao().getChatById(chatId)) {
                "Chat no longer exists."
            }
            val members = database.chatDao().getParticipantsForChatOnce(chatId)
                .map { it.characterId }.toSet()
            require(characterId in members) {
                "Only a participating Character can have an in-story perspective."
            }
            val prior = dao.currentPerspectivesForMemory(memoryId)
                .singleOrNull { it.characterId == characterId }
            if (prior != null && prior.stance == stance.name &&
                prior.note == cleanedNote && prior.contentSha256 == contentSha256) {
                return@withTransaction prior
            }
            val previousRevision = dao.latestPerspectiveRevision(memoryId, characterId)
            require(previousRevision < Long.MAX_VALUE) {
                "Perspective revision limit reached."
            }
            val entry = StoryMemoryPerspectiveEntity(
                memoryId = memoryId,
                characterId = characterId,
                revision = previousRevision + 1L,
                stance = stance.name,
                contentSha256 = contentSha256,
                note = cleanedNote,
                latestMessageOrderIndex = database.chatDao().getLatestMessageOrderIndex(chatId),
                wackBoundaryOrderIndex = chat.contextResetOrderIndex
            )
            dao.insertPerspective(entry)
            entry
        }
    }

    suspend fun getCurrentCharacterPerspectives(
        chatId: String, memoryId: String
    ): List<StoryMemoryPerspectiveEntity> = database.withTransaction {
        requireNotNull(get(chatId, memoryId)) {
            "Memory does not belong to this chat."
        }
        dao.currentPerspectivesForMemory(memoryId)
    }

    suspend fun getCharacterPerspectiveHistory(
        chatId: String, memoryId: String, characterId: String
    ): List<StoryMemoryPerspectiveEntity> = database.withTransaction {
        requireNotNull(get(chatId, memoryId)) {
            "Memory does not belong to this chat."
        }
        dao.perspectiveHistory(memoryId, characterId)
    }

    /**
     * Player-accessible assignment history. These are manual permission
     * changes, NOT narrator claims or proof a character learned/forgot in RP.
     * The log is never supplied to StoryMemoryLocalRetriever.
     */
    suspend fun getCharacterKnowledgeHistory(
        chatId: String, memoryId: String
    ): List<StoryMemoryKnowledgeChangeEntity> = database.withTransaction {
        requireNotNull(get(chatId, memoryId)) {
            "Memory does not belong to this chat."
        }
        dao.knowledgeChangesForMemory(memoryId)
    }

    suspend fun getCharacterKnowers(chatId: String, memoryId: String): Set<String> {
        requireNotNull(get(chatId, memoryId)) { "Memory does not belong to this chat." }
        return dao.actors(memoryId).filter {
            it.relation == "KNOWS" && it.actorKind == StoryActorKind.CHARACTER.name
        }.map { it.actorId }.toSet()
    }

    suspend fun delete(chatId: String, memoryId: String) = dataCoordinator.withMutation {
        database.withTransaction {
            get(chatId, memoryId)?.let { dao.delete(it) }
        }
    }

    suspend fun getReturns(chatId: String, memoryId: String): List<StoryMemoryReturnEntity> {
        requireNotNull(get(chatId, memoryId)) { "Memory does not belong to this chat." }
        return dao.returns(memoryId)
    }

    /**
     * The user explicitly restores this exact record for the current Wack.
     * No source-variant/identity/secret-policy bypass. The grant is stored
     * atomically and is invalid after a new Wack boundary.
     */
    suspend fun restoreAcrossWack(chatId: String, memoryId: String): StoryMemoryReturnEntity =
        dataCoordinator.withMutation {
            database.withTransaction {
                val chat = requireNotNull(database.chatDao().getChatById(chatId)) {
                    "Chat no longer exists."
                }
                val boundary = requireNotNull(chat.contextResetOrderIndex) {
                    "There is no active Wack boundary."
                }
                val record = requireNotNull(get(chatId, memoryId)) {
                    "Memory does not belong to this chat."
                }
                require(record.sourceOrderIndex <= boundary) {
                    "This memory was created after the current Wack."
                }
                // Character-only memories can be restored without leaking that
                // private knowledge to the narrator or to another Character.
                val recipients = listOf(StoryActorRef(StoryActorKind.NARRATOR, "narrator:$chatId")) +
                    dao.actors(memoryId).filter { it.relation == "KNOWS" }.mapNotNull { row ->
                        runCatching {
                            StoryActorRef(StoryActorKind.valueOf(row.actorKind), row.actorId)
                        }.getOrNull()
                    }
                val decisions = recipients.map { recipient ->
                    eligibility(record, chatId, boundary = null, recipient = recipient)
                }
                require(decisions.any { it.eligible }) {
                    "This memory is not currently restorable: ${decisions.firstOrNull()?.reason}"
                }
                StoryMemoryReturnEntity(
                    memoryId = record.memoryId, resetBoundaryOrderIndex = boundary,
                    chatId = chatId, branchId = null,
                    approvedAtOrderIndex = maxOf(
                        (database.chatDao().getLatestMessageOrderIndex(chatId) ?: boundary) + 1L,
                        boundary + 1L
                    ),
                    initiatedByUser = true
                ).also { dao.insertReturn(it) }
            }
        }

    /** One local Room snapshot, one recipient, and no paid provider calls. */
    suspend fun retrieveForGeneration(
        chatId: String,
        recipient: StoryActorRef,
        sceneText: String,
        activeActors: Set<StoryActorRef> = emptySet(),
        maxMemories: Int = 8,
        maxSelectedTextCharacters: Int = 4_000,
        /** Channel-specific visibility restrictions, applied before relevance and budget selection. */
        eligibleForChannel: (StoryMemoryRecord) -> Boolean = { true }
    ): StoryMemorySearchResult = database.withTransaction {
        val chat = requireNotNull(database.chatDao().getChatById(chatId)) {
            "Chat no longer exists."
        }
        val returns = dao.returnsForChat(chatId).map(::toExplicitReturn).toSet()
        // Corrupt or unknown historical values fail closed; do not project
        // an unrecognizable audience or source into a provider prompt.
        val actorsByMemory = dao.actorsForChat(chatId).groupBy { it.memoryId }
        // Select ONLY this generation recipient's current perspective.
        // This cannot transfer another Character's private thoughts or
        // promote a player's note into a model-readable fact.
        val perspectivesByMemory = if (recipient.kind == StoryActorKind.CHARACTER) {
            dao.currentPerspectivesForRecipient(chatId, recipient.stableId)
                .associateBy { it.memoryId }
        } else emptyMap()
        val candidates = dao.forChat(chatId).mapNotNull { memory ->
            try {
                val original = recordFor(memory, actorsByMemory[memory.memoryId].orEmpty())
                val savedPerspective = perspectivesByMemory[memory.memoryId]
                // If an authored memory was edited, its previous perspective
                // cannot automatically become a claim about the new text.
                // Fail closed for this Character until the player re-confirms.
                val perspective = when {
                    savedPerspective == null -> null
                    savedPerspective.contentSha256 !=
                        StoryMemoryEligibilityPolicy.sha256(memory.content) ->
                        StoryCharacterPerspective.UNAWARE
                    else -> StoryCharacterPerspective.valueOf(savedPerspective.stance)
                }
                if (perspective == null) original else original.copy(
                    perspectives = mapOf(recipient to perspective),
                    content = if (perspective in setOf(
                        StoryCharacterPerspective.BELIEVES, StoryCharacterPerspective.SUSPECTS
                    )) perspective.wrapForCharacter(original.content) else original.content
                )
            } catch (_: IllegalArgumentException) { null }
        }
        // Campaign history is opt-in per memory and only flows forward to
        // LATER chapters. A Wack in the receiving chat cuts off all imported
        // Campaign history until a future explicitly reviewed per-memory
        // restore feature exists; it must never silently cross that boundary.
        val sharedCandidates = mutableListOf<StoryMemoryRecord>()
        if (chat.contextResetOrderIndex == null) {
            val shareRows = database.campaignDao().memorySharesForLaterChapter(chatId, 128)
            for (share in shareRows) {
                val memory = dao.get(share.sourceMemoryId) ?: continue
                val sourceChapter = database.campaignDao().getChapter(share.sourceChapterId)
                    ?: continue
                if (sourceChapter.campaignId != share.campaignId ||
                    sourceChapter.chatId != memory.chatId ||
                    memory.chatId == chatId ||
                    memory.scope != "CHAT" ||
                    memory.ownerId != memory.chatId ||
                    memory.branchId != null ||
                    StoryMemoryEligibilityPolicy.sha256(memory.content) != share.sourceContentSha256
                ) continue
                val sourceChat = database.chatDao().getChatById(memory.chatId) ?: continue
                // Source provenance, chosen variant, source Wack, review state,
                // visibility and recipient knowledge are all checked against
                // the ORIGINAL story. A Campaign link never grants knowledge.
                val eligible = try {
                    eligibility(memory, memory.chatId,
                        sourceChat.contextResetOrderIndex, recipient).eligible
                } catch (_: IllegalArgumentException) {
                    false // Unknown imported metadata must fail closed.
                }
                if (!eligible) continue
                val record = try {
                    recordFor(memory, dao.actors(memory.memoryId))
                } catch (_: IllegalArgumentException) { continue }
                val adjusted = if (recipient.kind == StoryActorKind.CHARACTER) {
                    val perspective = dao.currentPerspectivesForMemory(memory.memoryId)
                        .firstOrNull { it.characterId == recipient.stableId }
                    if (perspective == null) record
                    else {
                        // A source edit invalidates both the Campaign share
                        // and any previously authorized character perspective.
                        if (perspective.contentSha256 !=
                            StoryMemoryEligibilityPolicy.sha256(memory.content)) continue
                        val stance = try {
                            StoryCharacterPerspective.valueOf(perspective.stance)
                        } catch (_: IllegalArgumentException) { continue }
                        if (stance == StoryCharacterPerspective.UNAWARE) continue
                        record.copy(
                            perspectives = mapOf(recipient to stance),
                            content = if (stance in setOf(
                                StoryCharacterPerspective.BELIEVES,
                                StoryCharacterPerspective.SUSPECTS
                            )) stance.wrapForCharacter(record.content) else record.content
                        )
                    }
                } else record
                // The source remains CHAT-owned in storage. The generated
                // recipient sees an explicitly approved Campaign-scope view
                // with the original sourceChatId/provenance intact.
                sharedCandidates += adjusted.copy(
                    scope = StoryMemoryOwnerScope.CAMPAIGN,
                    ownerId = share.campaignId
                )
            }
        }

        val archived = MemoryProvenanceReader(database.messageDao()).read(
            chatId = chatId,
            sourceMessageIds = candidates.mapNotNull {
                (it.origin as? StoryMemoryOrigin.Message)?.messageId
            },
            variantGroupIds = candidates.mapNotNull {
                (it.origin as? StoryMemoryOrigin.Message)?.variantGroupId
            }
        )
        val sharedIds = sharedCandidates.map { it.memoryId }.toSet()
        val readContext = StoryMemoryReadContext(
            chatId = chatId, branchId = null,
            wackBoundaryOrderIndex = chat.contextResetOrderIndex,
            recipient = recipient, archivedMessages = archived,
            explicitReturns = returns
        )
        StoryMemoryLocalRetriever.searchValidated(
            candidates = (candidates + sharedCandidates).filter(eligibleForChannel),
            request = StoryMemorySearchRequest(
                readContext = readContext,
                sceneText = sceneText, activeActors = activeActors,
                maxMemories = maxMemories,
                maxSelectedTextCharacters = maxSelectedTextCharacters
            )
        ) { record ->
            if (record.memoryId in sharedIds) {
                // Already validated inside this same Room transaction against
                // SOURCE eligibility, the Campaign link and target Wack.
                StoryMemoryDecision(StoryMemoryExclusion.ELIGIBLE)
            } else StoryMemoryEligibilityPolicy.evaluate(record, readContext)
        }
    }

    suspend fun eligibility(
        memory: StoryMemoryEntity,
        chatId: String,
        boundary: Long?,
        recipient: StoryActorRef
    ): StoryMemoryDecision {
        if (memory.chatId != chatId) return StoryMemoryDecision(StoryMemoryExclusion.OTHER_STORY_OR_SCOPE)
        val record = recordFor(memory, dao.actors(memory.memoryId))
        return StoryMemoryEligibilityPolicy.evaluate(record, StoryMemoryReadContext(
            chatId = chatId, branchId = null, wackBoundaryOrderIndex = boundary,
            recipient = recipient,
            archivedMessages = MemoryProvenanceReader(database.messageDao()).read(
                chatId,
                listOfNotNull(memory.sourceMessageId),
                listOfNotNull(memory.sourceVariantGroupId)
            ),
            explicitReturns = dao.returns(memory.memoryId).map(::toExplicitReturn).toSet()
        ))
    }

    private fun toExplicitReturn(row: StoryMemoryReturnEntity): ExplicitMemoryReturn =
        ExplicitMemoryReturn(
            row.memoryId, row.chatId, row.resetBoundaryOrderIndex,
            row.approvedAtOrderIndex, row.branchId, row.initiatedByUser
        )

    private fun recordFor(
        memory: StoryMemoryEntity, actors: List<StoryMemoryActorEntity>
    ): StoryMemoryRecord {
        fun actor(kind: String, id: String): StoryActorRef? = runCatching {
            StoryActorRef(StoryActorKind.valueOf(kind), id)
        }.getOrNull()
        val knownBy = actors.filter { it.relation == "KNOWS" }
            .mapNotNull { actor(it.actorKind, it.actorId) }.toSet()
        val mentioned = actors.filter {
            it.relation in setOf(
                "MENTIONED", "RELATIONSHIP_FROM", "RELATIONSHIP_TO",
                "PROMISE_FROM", "PROMISE_TO"
            )
        }.mapNotNull { actor(it.actorKind, it.actorId) }.toSet()
        return StoryMemoryRecord(
            memoryId = memory.memoryId,
            content = memory.content,
            createdAtEpochMillis = memory.createdAtEpochMillis,
            updatedAtEpochMillis = memory.updatedAtEpochMillis,
            ownerId = memory.ownerId, sourceChatId = memory.chatId,
            scope = StoryMemoryOwnerScope.valueOf(memory.scope), branchId = memory.branchId,
            origin = if (memory.originKind == "MESSAGE") {
                StoryMemoryOrigin.Message(
                    messageId = requireNotNull(memory.sourceMessageId),
                    variantGroupId = requireNotNull(memory.sourceVariantGroupId),
                    orderIndex = memory.sourceOrderIndex,
                    speakerType = com.example.data.model.SpeakerType.valueOf(requireNotNull(memory.sourceSpeakerType)),
                    speakerId = requireNotNull(memory.sourceSpeakerId),
                    sourceCreatedAtEpochMillis = requireNotNull(memory.sourceCreatedAtEpochMillis),
                    sourceSha256 = memory.sourceSha256
                )
            } else {
                require(memory.originKind == "MANUAL") { "Unsupported memory provenance" }
                StoryMemoryOrigin.Manual(memory.sourceOrderIndex)
            },
            claim = StoryMemoryClaim.valueOf(memory.claim),
            visibility = StoryMemoryVisibility.valueOf(memory.visibility),
            knownBy = knownBy,
            believedBy = if (memory.believedByKind != null && memory.believedById != null)
                actor(memory.believedByKind, memory.believedById) else null,
            actors = mentioned,
            review = StoryMemoryReview.valueOf(memory.review),
            lifecycle = StoryMemoryLifecycle.valueOf(memory.lifecycle),
            hidden = memory.hidden, pinned = memory.pinned,
            userEditedAt = memory.userEditedAt
        )
    }
}
