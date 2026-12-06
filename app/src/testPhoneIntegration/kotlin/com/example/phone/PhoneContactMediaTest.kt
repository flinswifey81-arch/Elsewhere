package com.example.phone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.domain.repository.AppDataMaintenanceCoordinator
import com.example.domain.repository.StaleAppDataMutationException
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhoneContactMediaTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val owner = StoryPhoneActions.Target("story-alpha", "persona-alpha")
    private val siblingStory = owner.copy(chatId = "story-beta")
    private val siblingPersona = owner.copy(personaId = "persona-beta")
    private val contact = "character:ren"
    private val npc = "npc:ren"
    private val portrait = PhoneContactMediaStore.Kind.PORTRAIT
    private val wallpaper = PhoneContactMediaStore.Kind.WALLPAPER

    @Test fun uploadsAreIndependentAcrossMediaKindContactPersonaAndStory() = runBlocking<Unit> {
        val source = File.createTempFile("contact-picture", ".jpg", context.cacheDir)
        val original = jpeg(Color.RED)
        source.writeBytes(original)
        try {
            val store = PhoneContactMediaStore(context)
            val preferences = PhoneContactPreferencesStore(context)
            preferences.update(owner, contact) { it.copy(alias = "R", pinned = true) }
            store.importPhoto(owner, contact, portrait, Uri.fromFile(source))
            store.setJpeg(owner, contact, wallpaper, original)
            store.setJpeg(owner, npc, portrait, original)
            store.setJpeg(siblingPersona, contact, portrait, original)
            store.setJpeg(siblingStory, contact, portrait, original)
            val reopened = PhoneContactMediaStore(context)
            assertNotNull(reopened.portrait(owner, contact))
            assertArrayEquals(original, reopened.wallpaper(owner, contact)?.readBytes())
            assertNull(reopened.wallpaper(siblingStory, contact))
            assertNull(reopened.wallpaper(siblingPersona, contact))
            assertNull(reopened.wallpaper(owner, npc))
            reopened.reset(owner, contact, portrait)
            assertNull(reopened.portrait(owner, contact))
            assertArrayEquals(original, reopened.wallpaper(owner, contact)?.readBytes())
            assertArrayEquals(original, reopened.portrait(owner, npc)?.readBytes())
            assertEquals("R", preferences.read(owner, contact).alias)
            assertTrue(preferences.read(owner, contact).pinned)
            reopened.removeStory(owner.chatId)
            assertNull(reopened.wallpaper(owner, contact))
            assertNull(reopened.portrait(siblingPersona, contact))
            assertArrayEquals(original, reopened.portrait(siblingStory, contact)?.readBytes())
            assertArrayEquals(original, source.readBytes())
        } finally { source.delete() }
    }

    @Test fun archiveReplacementValidatesBeforePromotionAndCannotReplayStaleImport() = runBlocking<Unit> {
        val store = PhoneContactMediaStore(context)
        val coordinator = AppDataMaintenanceCoordinator.Global
        val red = jpeg(Color.RED)
        val blue = jpeg(Color.BLUE)
        val revision = store.captureRevision()
        store.setJpeg(owner, contact, portrait, red)
        store.setJpeg(siblingStory, contact, portrait, blue)
        val saved = linkedMapOf<PhoneContactMediaStore.Archived, ByteArray>()
        coordinator.withSnapshotMaintenance {
            store.archive({ it.storyId == owner.chatId }) { scope, kind, file ->
                saved[PhoneContactMediaStore.Archived(scope, kind)] = file.readBytes()
            }
        }
        assertEquals(1, saved.size)
        assertArrayEquals(red, saved.values.single())
        val malformed = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xd9.toByte())
        coordinator.withDataReplacement {
            assertTrue(runCatching { store.replaceArchive(saved.keys.toList()) { malformed } }.isFailure)
        }
        assertArrayEquals(red, store.portrait(owner, contact)?.readBytes())
        assertArrayEquals(blue, store.portrait(siblingStory, contact)?.readBytes())
        assertTrue(runCatching { store.setJpeg(owner, contact, portrait, blue, revision) }.exceptionOrNull()
            is StaleAppDataMutationException)
        coordinator.withDataReplacement {
            store.replaceArchive(saved.keys.toList()) { saved.getValue(it) }
        }
        assertArrayEquals(red, store.portrait(owner, contact)?.readBytes())
        assertNull(store.portrait(siblingStory, contact))
    }

    private fun jpeg(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(40, 52, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out))
                out.toByteArray()
            }
        } finally { bitmap.recycle() }
    }
}
