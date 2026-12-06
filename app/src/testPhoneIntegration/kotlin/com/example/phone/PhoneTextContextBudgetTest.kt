package com.example.phone

import com.example.data.model.ChatSettingsEntity
import com.example.domain.provider.Role
import com.example.phonelab.systems.PhoneTextRequest
import org.junit.Assert.*
import org.junit.Test

class PhoneTextContextBudgetTest {
    @Test fun sizesContextToTheActualModelAndKeepsOutgoingText() {
        val thread = (1..10).flatMap {
            listOf(
                PhoneTextRequest.Turn(PhoneTextRequest.Role.USER, "old outgoing $it " + "x".repeat(2800)),
                PhoneTextRequest.Turn(PhoneTextRequest.Role.ASSISTANT, "old reply $it " + "y".repeat(2800))
            )
        } + PhoneTextRequest.Turn(PhoneTextRequest.Role.USER, "Are you still at work?")
        val input = PhoneTextInput(
            PhoneTextRequest("Text only.", thread),
            PhoneTextContext(
                identity = listOf("Contact: Ari", "Active Persona: Morgan", "They are spouses."),
                memories = listOf("[PROMISE] Meet Friday.", "O".repeat(10_000)),
                sharedTurns = listOf("Ari said they left for work."),
                world = listOf("A city district with a late shift."),
                lore = listOf("An open station.")
            )
        )
        val settings = ChatSettingsEntity("chat", selectedModelId = "fixture/text")
        val small = PhoneTextContextAssembler.assemble(input, settings, 4_096)
        val roomy = PhoneTextContextAssembler.assemble(input, settings, 80_000)
        assertTrue(small.allowed)
        assertEquals(2_048, small.inputCeilingTokens)
        assertEquals(2_048, small.options.maxTokens)
        assertEquals("Are you still at work?", small.messages.last().content)
        assertTrue(small.messages.first().content.contains("They are spouses."))
        assertTrue(small.messages.first().content.contains("[PROMISE] Meet Friday."))
        assertTrue(small.messages.first().content.contains("left for work"))
        assertTrue(small.omitted.any { it.contains("private-thread messages omitted") })
        assertTrue(small.estimatedInputTokens <= 2_048)
        assertTrue(roomy.allowed)
        assertTrue(roomy.estimatedInputTokens > 12_000)
        assertEquals(thread.size + 1, roomy.messages.size)
        assertEquals(Role.SYSTEM, roomy.messages.first().role)
        assertTrue(roomy.omitted.isEmpty())
    }

    @Test fun historicalPicturesAreOptionalButCurrentPhotoIsProtected() {
        val request = PhoneTextRequest("Text only.", listOf(
            PhoneTextRequest.Turn(PhoneTextRequest.Role.USER, "Earlier photo", "old", true),
            PhoneTextRequest.Turn(PhoneTextRequest.Role.ASSISTANT, "I saw it."),
            PhoneTextRequest.Turn(PhoneTextRequest.Role.USER, "Current photo", "current", true)
        ))
        val current = byteArrayOf(1, 2, 3)
        val previous = byteArrayOf(4, 5, 6)
        val input = PhoneTextInput(request, PhoneTextContext(), outgoingPhoto = current,
            historyPhotos = mapOf("old" to previous))
        val settings = ChatSettingsEntity("chat", selectedModelId = "fixture/vision")
        val baseline = PhoneTextContextAssembler.assemble(input.copy(historyPhotos = emptyMap()), settings, 80_000, true)
        val roomy = PhoneTextContextAssembler.assemble(input, settings, 80_000, true)
        assertEquals(2, roomy.messages.sumOf { it.images.size })
        assertArrayEquals(previous, roomy.messages.single { it.sourceMessageId == "old" }.images.single().bytes)
        val tight = PhoneTextContextAssembler.assemble(input, settings, baseline.estimatedInputTokens + 2_048, true)
        assertTrue(tight.allowed)
        assertEquals("Current photo", tight.messages.last().content)
        assertArrayEquals(current, tight.messages.last().images.single().bytes)
        assertTrue(tight.messages.single { it.sourceMessageId == "old" }.images.isEmpty())
        assertTrue(tight.omitted.any { it.contains("earlier photo(s) not included") })
    }

    @Test fun protectsTheOriginalSegmentInContinueAndBlocksAnOversizedEssentialTurn() {
        val history = listOf(
            PhoneTextRequest.Turn(PhoneTextRequest.Role.USER, "ineligible stale exchange".repeat(180)),
            PhoneTextRequest.Turn(PhoneTextRequest.Role.ASSISTANT, "another old reply"),
            PhoneTextRequest.Turn(PhoneTextRequest.Role.USER, "Original outgoing"),
            PhoneTextRequest.Turn(PhoneTextRequest.Role.ASSISTANT, "Prior answer"),
            PhoneTextRequest.Turn(PhoneTextRequest.Role.USER, "[APP DIRECTION] Continue")
        )
        val settings = ChatSettingsEntity("chat")
        val input = PhoneTextInput(PhoneTextRequest("Text only.", history), PhoneTextContext(historical = true), true)
        val fit = PhoneTextContextAssembler.assemble(input, settings, 3_700)
        assertTrue(fit.allowed)
        assertEquals(listOf("Original outgoing", "Prior answer", "[APP DIRECTION] Continue"),
            fit.messages.drop(1).map { it.content })
        val over = input.copy(request = input.request.copy(history = history.map { it.copy(text = it.text + "z".repeat(3000)) }))
        assertFalse(PhoneTextContextAssembler.assemble(over, settings, 3_700).allowed)
    }
}
