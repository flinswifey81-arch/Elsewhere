package com.example.phone

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [34])
class PhoneGroupDraftStoreTest {
    @Test fun reloadIsOrderedAndScopedByStoryPersonaAndGroup() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val target = StoryPhoneActions.Target("draft-story", "first")
        val sibling = target.copy(personaId = "second")
        val nextStory = target.copy(chatId = "other-story")
        val group = "cast"
        val photos = List(4) { jpeg(it) }
        val first = PhoneGroupDraftStore(app)
        first.write(target, group, PhoneGroupDraftUi("Don’t send yet ☕", photos))
        first.write(nextStory, group, PhoneGroupDraftUi("Elsewhere"))
        val reopened = PhoneGroupDraftStore(app)
        val stored = reopened.read(target, group)
        assertEquals("Don’t send yet ☕", stored.text)
        assertEquals(4, stored.images.size)
        photos.zip(stored.images).forEach { (expected, actual) -> assertArrayEquals(expected, actual) }
        assertEquals(PhoneGroupDraftUi(), reopened.read(sibling, group))
        assertEquals(PhoneGroupDraftUi(), reopened.read(target, "other-cast"))
        assertEquals("Elsewhere", reopened.read(nextStory, group).text)
        reopened.removeStory(target.chatId)
        assertEquals(PhoneGroupDraftUi(), first.read(target, group))
        assertEquals("Elsewhere", first.read(nextStory, group).text)
    }

    @Test fun rejectedReplacementLeavesOriginalAndEmptyDraftClearsOnlyOneGroup() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val target = StoryPhoneActions.Target("atomic-story", "persona")
        val store = PhoneGroupDraftStore(app)
        store.write(target, "one", PhoneGroupDraftUi("original", listOf(jpeg(1))))
        store.write(target, "two", PhoneGroupDraftUi("keep"))
        assertTrue(runCatching {
            store.write(target, "one", PhoneGroupDraftUi("replacement", listOf(byteArrayOf(1))))
        }.isFailure)
        assertTrue(runCatching {
            store.write(target, "one", PhoneGroupDraftUi("replacement", List(5) { jpeg(it) }))
        }.isFailure)
        assertEquals("original", store.read(target, "one").text)
        assertArrayEquals(jpeg(1), store.read(target, "one").images.single())
        store.write(target, "one", PhoneGroupDraftUi())
        assertEquals(PhoneGroupDraftUi(), store.read(target, "one"))
        assertEquals("keep", store.read(target, "two").text)
    }

    // Draft storage validates framing and size; the production picker performs actual decode.
    private fun jpeg(value: Int) = byteArrayOf(0xff.toByte(), 0xd8.toByte(), value.toByte(), 0xff.toByte(), 0xd9.toByte())
}
