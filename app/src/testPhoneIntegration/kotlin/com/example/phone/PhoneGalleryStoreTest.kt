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

    @Test fun galleryBatchChangesAreAtomicAndOwnerScoped() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val owner = StoryPhoneActions.Target("batch-gallery", "first")
        val sibling = owner.copy(personaId = "second")
        val store = PhoneGalleryStore(context)
        val first = image(Color.RED)
        val second = image(Color.GREEN)
        val ids = store.saveCopies(owner, listOf(first, second), "From Messages")
        assertEquals(2, ids.distinct().size)
        assertArrayEquals(first, store.read(owner, ids[0]))
        assertArrayEquals(second, store.read(owner, ids[1]))
        assertEquals(ids.reversed(), store.saveCopies(owner, listOf(second, first), "Deduped"))
        val foreignPhoto = store.saveCopy(sibling, second, "Another phone")
        val album = store.createAlbum(owner, "Messages")
        val otherAlbum = store.createAlbum(sibling, "Private album")

        assertTrue(runCatching { store.favorite(owner, listOf(ids[0], foreignPhoto), true) }.isFailure)
        assertFalse(store.snapshot(owner).photos.any { it.favorite })
        assertTrue(runCatching { store.setMembership(owner, listOf(ids[0], "missing"), album, true) }.isFailure)
        assertTrue(runCatching { store.setMembership(owner, ids, otherAlbum, true) }.isFailure)
        assertTrue(store.snapshot(owner).photos.all { it.albums.isEmpty() })
        assertTrue(runCatching { store.remove(owner, listOf(ids[0], foreignPhoto)) }.isFailure)
        assertEquals(ids.toSet(), store.snapshot(owner).photos.map { it.id }.toSet())

        store.favorite(owner, ids, true)
        store.setMembership(owner, ids, album, true)
        assertTrue(PhoneGalleryStore(context).snapshot(owner).photos.all { it.favorite && it.albums == setOf(album) })
        store.favorite(owner, ids, false)
        assertFalse(store.snapshot(owner).photos.any { it.favorite })
        store.remove(owner, ids)
        assertTrue(store.snapshot(owner).photos.isEmpty())
        assertEquals(album, store.snapshot(owner).albums.single().id)
        assertArrayEquals(second, store.read(sibling, foreignPhoto))
    }

    @Test fun storyDeletionCleansOnlyItsGalleryContactMediaAndDrafts() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = com.example.di.DefaultAppContainer(context)
        val lead = app.characterRepository.createManualCharacter(com.example.data.model.ManualCharacterFields(name = "Lead"))
        val active = app.personaRepository.createManualPersona(com.example.data.model.ManualPersonaFields(name = "Active"))
        val archived = app.personaRepository.createManualPersona(com.example.data.model.ManualPersonaFields(name = "Archived"))
        val first = app.chatRepository.createSoloChat("Discard", active, lead)
        val sibling = app.chatRepository.createSoloChat("Keep", active, lead)
        val target = StoryPhoneActions.Target(first, active)
        val archivedTarget = target.copy(personaId = archived)
        val keep = target.copy(chatId = sibling)
        val gallery = PhoneGalleryStore(context)
        val media = PhoneContactMediaStore(context)
        val drafts = PhoneAttachmentDrafts(context)
        val appearance = PhoneAppearanceStore(context)
        val contact = "character:$lead"
        val bytes = image(Color.CYAN)
        suspend fun save(t: StoryPhoneActions.Target) {
            gallery.saveCopy(t, bytes, "Copy")
            gallery.createAlbum(t, "Album")
            media.setJpeg(t, contact, PhoneContactMediaStore.Kind.PORTRAIT, bytes)
            media.setJpeg(t, contact, PhoneContactMediaStore.Kind.WALLPAPER, bytes)
            drafts.write(t, contact, listOf(bytes))
        }
        save(target)
        save(archivedTarget)
        save(keep)
        appearance.setGalleryWallpaper(active, bytes)
        app.personaRepository.archivePersona(archived)

        app.messageAttachmentRepository.deleteChatAndOwnedFiles(first)
        for (deleted in listOf(target, archivedTarget)) {
            assertTrue(gallery.snapshot(deleted).photos.isEmpty())
            assertTrue(gallery.snapshot(deleted).albums.isEmpty())
            assertNull(media.portrait(deleted, contact))
            assertNull(media.wallpaper(deleted, contact))
            assertTrue(drafts.read(deleted, contact).isEmpty())
        }
        assertEquals(1, gallery.snapshot(keep).photos.size)
        assertEquals(1, gallery.snapshot(keep).albums.size)
        assertArrayEquals(bytes, media.portrait(keep, contact)?.readBytes())
        assertArrayEquals(bytes, media.wallpaper(keep, contact)?.readBytes())
        assertArrayEquals(bytes, drafts.read(keep, contact).single())

        app.chatRepository.deleteChat(sibling)
        assertTrue(gallery.snapshot(keep).photos.isEmpty())
        assertNull(media.portrait(keep, contact))
        assertTrue(drafts.read(keep, contact).isEmpty())
        assertArrayEquals(bytes, appearance.file(active)?.readBytes())
    }

    private fun image(color: Int): ByteArray = java.io.ByteArrayOutputStream().use { out ->
        val bitmap = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out))
            out.toByteArray()
        } finally { bitmap.recycle() }
    }
}
