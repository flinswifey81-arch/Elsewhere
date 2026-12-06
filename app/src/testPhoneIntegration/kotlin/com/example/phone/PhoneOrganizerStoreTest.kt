package com.example.phone

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.domain.repository.AppDataMaintenanceCoordinator
import com.example.domain.repository.StaleAppDataMutationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalTime

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [34])
class PhoneOrganizerStoreTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val owner = PhoneOrganizerScope("story-a", "persona-a")
    private val date = LocalDate.of(2035, 7, 1)

    @Test fun notesRoundTripLongBodyChecklistTimestampsAndSearchWithoutCrossingOwners() = runBlocking<Unit> {
        var stamp = 110L
        val store = PhoneOrganizerStore(context) { stamp }
        val body = "x".repeat(11995) + " FINAL"
        val initial = store.saveNote(owner, PhonePersonaNote(
            title = "  Garage  ", body = body.drop(1), checklist = listOf(PhoneNoteCheck("turbo gasket", true))
        )).notes.single()
        assertEquals(12_000, initial.body.length)
        assertEquals("Garage", initial.title)
        assertTrue(initial.matches("FINAL"))
        assertTrue(initial.matches(" GASKET "))
        assertFalse(initial.matches("JOURNAL"))
        assertTrue(initial.reviewedStoryText().contains("[x] turbo gasket"))
        stamp = 210L
        val edited = store.saveNote(owner, initial.copy(pinned = true)).notes.single()
        assertEquals(initial.createdAt, edited.createdAt)
        assertEquals(210L, edited.modifiedAt)
        val reopened = PhoneOrganizerStore(context)
        assertEquals(edited, reopened.read(owner).notes.single())
        assertTrue(reopened.read(owner.copy(personaId = "persona-b")).notes.isEmpty())
        assertTrue(reopened.read(owner.copy(storyId = "story-b")).notes.isEmpty())
        assertTrue(reopened.deleteNote(owner, edited.id).notes.isEmpty())
    }

    @Test fun calendarUsesOnlyFictionalTimeAndKeepsStableReminderId() = runBlocking<Unit> {
        val store = PhoneOrganizerStore(context)
        val event = PhoneCalendarEvent(title = "Anniversary", description = "Bring flowers", location = "Park",
            participants = "Lee", date = date, start = LocalTime.of(14, 0), end = LocalTime.of(15, 0), reminderMinutes = 30)
        val allDay = PhoneCalendarEvent(title = "Birthday", date = date, reminderMinutes = 0)
        store.saveEvent(owner, event)
        store.saveEvent(owner, allDay)
        val reopened = PhoneOrganizerStore(context)
        assertEquals(setOf(event, allDay), reopened.read(owner).events.toSet())
        assertTrue(reopened.reminders(owner, null).isEmpty())
        assertTrue(reopened.reminders(owner, date.minusDays(1).atTime(23, 59)).isEmpty())
        assertEquals(listOf(allDay.id), reopened.reminders(owner, date.atTime(13, 29)).map { it.eventId })
        val expected = reopened.reminders(owner, date.atTime(13, 30))
        assertEquals(listOf(allDay.id, event.id), expected.map { it.eventId })
        assertEquals(expected, reopened.reminders(owner, date.atTime(14, 45)))
        assertEquals(date.atTime(13, 30), expected[1].dueAt)
        assertEquals(listOf(allDay.id), reopened.reminders(owner, date.atTime(15, 1)).map { it.eventId })
        assertTrue(reopened.reminders(owner.copy(storyId = "unrelated"), date.atTime(14, 0)).isEmpty())
        assertTrue(reopened.deleteEvent(owner, event.id).events.none { it.id == event.id })
    }

    @Test fun ownerAuthoredClockPersistsWithoutBorrowingAnotherOwnerOrDeviceClock() = runBlocking<Unit> {
        val store = PhoneOrganizerStore(context)
        val event = PhoneCalendarEvent(title = "Lunch", date = date, start = LocalTime.NOON, reminderMinutes = 15)
        store.saveEvent(owner, event)
        assertTrue(store.reminders(owner).isEmpty())
        val fictionalNow = date.atTime(11, 50)
        store.setFictionalNow(owner, fictionalNow)
        val reopened = PhoneOrganizerStore(context)
        assertEquals(fictionalNow, reopened.read(owner).fictionalNow)
        assertEquals(event.id, reopened.reminders(owner).single().eventId)
        assertTrue(reopened.reminders(owner, date.atTime(11, 0)).isEmpty())
        val other = owner.copy(personaId = "other-owner")
        reopened.saveEvent(other, event)
        assertTrue(reopened.reminders(other).isEmpty())
        reopened.setFictionalNow(owner, null)
        assertTrue(reopened.reminders(owner).isEmpty())
    }

    @Test fun exactWorldSnapshotRemapsOwnersAndCollisionRejectsAtomically() = runBlocking<Unit> {
        val store = PhoneOrganizerStore(context) { 100 }
        val unrelated = owner.copy(storyId = "story-b")
        val imported = PhoneOrganizerScope("imported-story", "imported-persona")
        val archiveSource = store.saveNote(owner, PhonePersonaNote(title = "Private", body = "Hidden")).notes.single()
        store.saveEvent(owner, PhoneCalendarEvent(title = "Party", date = date))
        store.saveEvent(unrelated, PhoneCalendarEvent(title = "Wrong story", date = date))
        val stalePersona = owner.copy(personaId = "former-persona")
        store.saveEvent(stalePersona, PhoneCalendarEvent(title = "Former Persona", date = date))
        val exactOwners = store.backupSnapshotForOwners(setOf(owner.storyId to owner.personaId))
        assertEquals(listOf(owner), store.validateBackup(exactOwners).map { it.scope })
        store.deleteEvent(stalePersona, store.read(stalePersona).events.single().id)
        val world = store.backupSnapshotForStories(setOf(owner.storyId))
        assertEquals(listOf(owner), store.validateBackup(world).map { it.scope })
        store.mergeBackup(world) { if (it == owner) imported else null }
        assertEquals(archiveSource, store.read(imported).notes.single())
        assertEquals("Party", store.read(imported).events.single().title)
        assertEquals("Wrong story", store.read(unrelated).events.single().title)
        store.mergeBackup(world) { imported } // identical reload is idempotent
        assertEquals(1, store.read(imported).notes.size)
        store.saveNote(imported, archiveSource.copy(title = "Local change"))
        val before = store.backupSnapshot().toString()
        assertThrows(IllegalArgumentException::class.java) { store.mergeBackup(world) { imported } }
        assertThrows(IllegalArgumentException::class.java) { store.mergeBackup(world) { null } }
        assertEquals(before, store.backupSnapshot().toString())
        store.deleteStory(owner.storyId)
        assertTrue(store.read(owner).notes.isEmpty())
        assertEquals("Local change", store.read(imported).notes.single().title)
    }

    @Test fun snapshotRoundTripValidationIsNonDestructiveAndReplacementBlocksStaleEdits() = runBlocking<Unit> {
        val store = PhoneOrganizerStore(context)
        store.saveNote(owner, PhonePersonaNote(title = "Old note"))
        val snapshot = store.backupSnapshot()
        val baseline = snapshot.toString()
        val duplicate = JSONObject(baseline)
        duplicate.getJSONArray("scopes").also { it.put(it.getJSONObject(0)) }
        assertThrows(IllegalArgumentException::class.java) { store.replaceBackup(duplicate) }
        assertEquals(baseline, store.backupSnapshot().toString())
        val stale = store.captureRevision()
        AppDataMaintenanceCoordinator.Global.withDataReplacement {
            store.replaceBackup(JSONObject().put("version", 1).put("scopes", JSONArray()))
        }
        assertTrue(store.read(owner).notes.isEmpty())
        val failure = runCatching { store.saveNote(owner, PhonePersonaNote(title = "stale"), stale) }
        assertTrue(failure.exceptionOrNull() is StaleAppDataMutationException)
        store.replaceBackup(snapshot)
        assertEquals(baseline, store.backupSnapshot().toString())
    }
}
