package com.example.phone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhoneGalleryStoreTest {
    @Test fun privateCopiesAlbumsFavoritesAndWallpaperAreIndependent() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val owner = StoryPhoneActions.Target("gallery-story-a", "gallery-persona")
        val otherStory = owner.copy(chatId = "gallery-story-b")
        val otherPersona = owner.copy(personaId = "gallery-other-persona")
        val source = File.createTempFile("gallery-image-", ".png", context.cacheDir)
        val bitmap = Bitmap.createBitmap(48, 64, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.MAGENTA)
            source.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
        try {
            val store = PhoneGalleryStore(context)
            val id = store.importPhoto(owner, Uri.fromFile(source))
            val bytes = requireNotNull(store.read(owner, id))
            assertEquals(id, store.saveCopy(owner, bytes, "Duplicate copy"))
            val album = store.createAlbum(owner, "Favorites from school")
            store.favorite(owner, id, true)
            store.setMembership(owner, id, album, true)
            val reopened = PhoneGalleryStore(context)
            val saved = reopened.snapshot(owner).photos.single()
            assertTrue(saved.favorite)
            assertEquals(setOf(album), saved.albums)
            assertEquals("Favorites from school", reopened.snapshot(owner).albums.single().name)
            assertTrue(reopened.snapshot(otherStory).photos.isEmpty())
            assertTrue(reopened.snapshot(otherPersona).albums.isEmpty())
            assertNull(reopened.read(otherPersona, id))
            val foreignAlbum = reopened.createAlbum(otherStory, "Not this story")
            try {
                reopened.setMembership(owner, id, foreignAlbum, true)
                fail("Cross-story album membership must be rejected")
            } catch (_: IllegalArgumentException) { }
            val anotherAlbum = reopened.createAlbum(owner, "Festival")
            assertTrue(runCatching { reopened.renameAlbum(owner, album, "festival") }.isFailure)
            assertTrue(runCatching { reopened.renameAlbum(owner, foreignAlbum, "Renamed") }.isFailure)
            reopened.renameAlbum(owner, album, "  School days  ")
            val renamed = reopened.snapshot(owner)
            assertEquals(setOf(album), renamed.photos.single().albums)
            assertEquals("School days", renamed.albums.single { it.id == album }.name)
            assertEquals("Festival", renamed.albums.single { it.id == anotherAlbum }.name)
            assertEquals("Not this story", reopened.snapshot(otherStory).albums.single().name)
            val appearance = PhoneAppearanceStore(context)
            val revision = appearance.setGalleryWallpaper(owner.personaId, bytes)
            assertEquals(revision, appearance.read(owner.personaId).photoRevision)
            reopened.removeAlbum(owner, album)
            assertTrue(reopened.snapshot(owner).photos.single().albums.isEmpty())
            reopened.remove(owner, id)
            assertTrue(reopened.snapshot(owner).photos.isEmpty())
            assertNull(reopened.read(owner, id))
            assertTrue(source.exists())
            assertArrayEquals(bytes, appearance.file(owner.personaId)?.readBytes())
        } finally { source.delete() }
    }
}
