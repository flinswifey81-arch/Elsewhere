package com.example.phone

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.phonelab.systems.ContactRole
import com.example.phonelab.systems.PhoneMessage
import com.example.phonelab.systems.PhoneStore
import com.example.phonelab.systems.Speaker
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [34])
class PhoneContactPreferencesTest {
    @Test fun aliasesAndPinsStayLocalToTheExactStoryPersonaAndContact() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val owner = StoryPhoneActions.Target("story-a", "persona-a")
        val store = PhoneContactPreferencesStore(context)
        val saved = store.update(owner, "character:one") {
            it.copy(alias = "  Garage Buddy  ", pinned = true)
                .markRead(PhoneStore.MessagePosition(1, 4))
        }
        assertEquals("Garage Buddy", saved.displayName("Alex"))
        assertEquals(saved, PhoneContactPreferencesStore(context).read(owner, "character:one"))
        assertEquals(PhoneContactPreferences(), store.read(owner.copy(chatId = "story-b"), "character:one"))
        assertEquals(PhoneContactPreferences(), store.read(owner.copy(personaId = "persona-b"), "character:one"))
        assertEquals(PhoneContactPreferences(), store.read(owner, "character:two"))
        val reset = store.update(owner, "character:one") { it.copy(alias = "") }
        assertEquals("Alex", reset.displayName("Alex"))
        assertTrue(reset.pinned)
    }

    @Test fun readMarkersUseStoredOrderNotWallClockAndNeverMoveBackward() {
        fun row(id: String, chapter: Int, seq: Long, speaker: Speaker = Speaker.CONTACT) =
            StoryPhoneActions.Contact("character:one", "Alex", ContactRole.LEAD,
                latest = PhoneMessage(id, chapter, speaker, "Text", 100L),
                latestPosition = PhoneStore.MessagePosition(chapter, seq))
        val first = row("first", 1, 9)
        val second = row("second", 1, 10)
        val nextChapter = row("later", 2, 1)
        val preferences = PhoneContactPreferences()
        assertTrue(preferences.unread(first))
        assertFalse(preferences.unread(row("outgoing", 1, 11, Speaker.PERSONA)))
        val seen = preferences.markRead(requireNotNull(second.latestPosition))
        assertFalse(seen.unread(first))
        assertFalse(seen.unread(second))
        assertEquals(seen, seen.markRead(requireNotNull(first.latestPosition)))
        assertTrue(seen.unread(row("third", 1, 11)))
        assertTrue(seen.unread(nextChapter))
        assertFalse(seen.unread(second.copy(latest = null)))
    }
}
