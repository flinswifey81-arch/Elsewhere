package com.example.phone

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneNotificationStateTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private fun owner() = StoryPhoneActions.Target(UUID.randomUUID().toString(), UUID.randomUUID().toString())
    private fun notice(id: String, time: Long, kind: PhoneActivityKind = PhoneActivityKind.TEXT): PhoneActivityNotice {
        val link = PhoneActivityLink(kind, "conversation", id)
        return PhoneActivityNotice(phoneNoticeId(link), time, "Contact", "Private preview", link)
    }

    @Test fun rowsUseOnlyCurrentSavedActivityAndPersistReadDismissAndClear() {
        val owner = owner()
        val first = notice("first", 1)
        val second = notice("second", 2, PhoneActivityKind.GROUP_TEXT)
        val store = PhoneNotificationState(context)
        assertTrue(store.rows(owner, emptyList()).isEmpty())
        assertEquals(listOf(second, first), store.rows(owner, listOf(first, second, first)).map { it.notice })
        store.markRead(owner, first)
        store.dismiss(owner, second)
        val reopened = PhoneNotificationState(context)
        assertEquals(listOf(PhoneNoticeRow(first, false)), reopened.rows(owner, listOf(first, second)))
        reopened.clear(owner, listOf(first, second))
        val future = notice("future", 3)
        assertEquals(listOf(PhoneNoticeRow(future, true)), store.rows(owner, listOf(first, second, future)))
        assertEquals(3, store.rows(owner.copy(personaId = "other"), listOf(first, second, future)).count { it.unread })
    }

    @Test fun backupKeepsDispositionsAndPrivacyButNeverStoresPreviewOrAnotherOwner() {
        val first = owner()
        val second = owner()
        val saved = notice("persisted", 1)
        val store = PhoneNotificationState(context)
        store.markRead(first, saved)
        store.options(first, PhoneNotificationOptions(true, PhoneNotificationPrivacy.HIDDEN, true))
        store.markRead(second, saved)
        val selected = setOf(first.chatId to first.personaId)
        val snapshot = store.backupSnapshot(selected)
        assertEquals(1, snapshot.length())
        assertFalse(snapshot.toString().contains("Private preview"))
        assertTrue(runCatching { store.validateBackup(snapshot, setOf(second.chatId to second.personaId)) }.isFailure)
        store.deleteStory(first.chatId)
        assertTrue(store.rows(first, listOf(saved)).single().unread)
        store.replaceBackup(snapshot, selected)
        assertFalse(store.rows(first, listOf(saved)).single().unread)
        assertEquals(PhoneNotificationPrivacy.HIDDEN, store.options(first).privacy)
        assertTrue(store.rows(first, emptyList()).isEmpty())
    }
}
