package com.example.phone

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDateTime

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w360dp-h740dp", manifest = Config.NONE)
class PhoneOrganizerUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun notesOnlyPassReviewedTextAndPrivacyIsDefault() {
        val shared = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                PhoneNotesPage(PhoneOrganizerScope("notes-ui-story", "ui-persona")) { shared += it }
            }
        }
        compose.onNodeWithText("New note").performClick()
        compose.onNodeWithTag("phone_note_title").performTextInput("Garage plans")
        compose.onNodeWithTag("phone_note_body").performTextInput("Private draft")
        compose.onNodeWithText("Save note").performClick()
        compose.waitUntil(8_000) { compose.onAllNodesWithText("Share").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Share").performClick()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(emptyList<String>(), shared)
        compose.onNodeWithText("Share").performClick()
        compose.onNodeWithTag("phone_note_review_text").performTextReplacement("Only share this")
        compose.onNodeWithText("Review in Story").performClick()
        compose.runOnIdle { assertEquals(listOf("Only share this"), shared) }
        compose.onNodeWithText("Private draft").assertExists()
        compose.onNodeWithText("Share").performClick()
        compose.onNode(hasSetTextAction() and hasText("Text to share"), useUnmergedTree = true)
            .performTextReplacement("Reviewed summary")
        compose.onNodeWithText("Review in Story").performClick()
        assertEquals(listOf("Reviewed summary"), shared)
        compose.onNodeWithTag("phone_notes_search").performTextInput("does not match")
        compose.onNodeWithText("No matching notes.").assertIsDisplayed()
    }

    @Test fun calendarMonthCreatesAnAllDayEventAndShowsItInAgenda() {
        compose.setContent {
            MaterialTheme {
                PhoneCalendarPage(PhoneOrganizerScope("calendar-ui-story", "ui-persona"),
                    narrativeNow = LocalDateTime.of(2035, 7, 1, 9, 0))
            }
        }
        compose.onNodeWithTag("phone_calendar_day_2035-07-06").performClick()
        compose.onNodeWithText("New event").performClick()
        compose.onNodeWithTag("phone_calendar_title").performTextInput("Anniversary")
        compose.onNodeWithText("Save event").performClick()
        compose.waitUntil(8_000) { compose.onAllNodesWithText("Save event").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Agenda").performClick()
        compose.waitUntil(8_000) { compose.onAllNodesWithText("Anniversary").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("2035-07-06 · All day").assertIsDisplayed()
        compose.onNodeWithText("Story time: 2035-07-01 · 09:00").assertIsDisplayed()
    }
}
