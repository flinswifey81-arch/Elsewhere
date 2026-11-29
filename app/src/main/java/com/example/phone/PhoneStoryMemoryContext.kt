package com.example.phone

import com.example.domain.memory.StoryActorKind
import com.example.domain.memory.StoryActorRef
import com.example.domain.memory.StoryMemoryClaim
import com.example.domain.memory.StoryMemoryOrigin
import com.example.domain.memory.StoryMemoryOwnerScope
import com.example.domain.memory.StoryMemoryRecord
import com.example.domain.memory.StoryMemoryReview
import com.example.domain.memory.StoryMemoryVisibility
import kotlinx.coroutines.CancellationException

/**
 * Phone notes are a private, local approval, not native Story Memory rows. The transport is only
 * for one Character's ordinary response to the exact Persona. Shared narrator prompts contain
 * other actors, so they must never read these notes even if this Character is the current lead.
 * Phone message chronology is independent of Wack's transcript order, so a reset fails closed.
 */
internal suspend fun approvedPhoneMemoriesForReply(
    phone: StoryPhoneActions?,
    target: StoryPhoneActions.Target,
    characterId: String,
    sharedRequest: Boolean,
    historicalReplay: Boolean,
    wackBoundary: Long?
): List<StoryMemoryRecord> {
    if (phone == null || sharedRequest || historicalReplay || wackBoundary != null) return emptyList()
    val recipient = StoryActorRef(StoryActorKind.CHARACTER, characterId)
    val persona = StoryActorRef(StoryActorKind.PERSONA, target.personaId)
    val notes = try {
        phone.approvedTextCarriesForCharacter(target, characterId)
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        // Missing/inactive Persona, stale participants, or damaged optional phone data
        // must not disclose a note or prevent the ordinary Story from running.
        return emptyList()
    }
    return notes.map { note ->
        // This request-only record uses the normal optional Story Memory fitting rules.
        // It is not persisted as a transcript message and does not contain raw text history.
        StoryMemoryRecord(
            memoryId = note.id,
            content = note.approvedText,
            createdAtEpochMillis = 0,
            updatedAtEpochMillis = 0,
            ownerId = target.chatId,
            sourceChatId = target.chatId,
            scope = StoryMemoryOwnerScope.CHAT,
            branchId = null,
            origin = StoryMemoryOrigin.Manual(0),
            claim = StoryMemoryClaim.EVENT,
            visibility = StoryMemoryVisibility.NAMED_ACTORS,
            knownBy = setOf(recipient, persona),
            actors = setOf(recipient, persona),
            review = StoryMemoryReview.APPROVED,
            privatePhoneExchange = true
        )
    }
}
