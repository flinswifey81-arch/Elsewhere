package com.example.phone

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [34])
class PhoneMusicTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private fun song(name: String): LocalAudioTrack {
        val uri = "content://com.example.documents/document/$name"
        return LocalAudioTrack(phoneMusicHash(uri), uri, name, "Artist", "Album", 123000)
    }

    @Test fun libraryAndPlaylistsRemainWorldScopedAndPersistInOrder() = runBlocking<Unit> {
        val first = "race-world"
        val second = "hero-world"
        val a = song("Midnight")
        val b = song("Overdrive")
        val config = PhoneMusicConfig().createPlaylist("Race Night")
        val id = config.playlists.single().id
        val imported = config.importTracks(id, listOf(a, b, a))
        assertEquals(listOf(a, b), imported.tracks)
        assertEquals(listOf(a, b), imported.queue(id))
        val moved = imported.move(id, b.id, -1).renamePlaylist(id, "Race Night II")
        assertEquals(listOf(b, a), moved.queue(id))
        assertEquals(listOf(a, b), moved.queue(null))
        val store = PhoneMusicStore(context)
        store.write(first, moved.copy(visible = false))
        store.write(second, PhoneMusicConfig().importTracks(null, listOf(song("Agency"))))
        val reopened = PhoneMusicStore(context)
        assertEquals(moved.copy(visible = false), reopened.read(first))
        assertEquals("Agency", reopened.read(second).tracks.single().title)
        assertEquals(PhoneMusicConfig(), reopened.read("story-only:standalone"))
    }

    @Test fun removingPlaylistMembershipDoesNotRemoveLibraryOrOtherMemberships() {
        val a = song("A")
        val b = song("B")
        val start = PhoneMusicConfig().createPlaylist("Race").createPlaylist("Garage")
        val first = start.playlists[0].id
        val second = start.playlists[1].id
        val loaded = start.importTracks(first, listOf(a,b)).importTracks(second, listOf(a))
        val removed = loaded.removeTrack(first, a.id)
        assertEquals(listOf(a,b), removed.tracks)
        assertEquals(listOf(b), removed.queue(first))
        assertEquals(listOf(a), removed.queue(second))
        val fromLibrary = removed.removeTrack(null, a.id)
        assertEquals(listOf(b), fromLibrary.tracks)
        assertTrue(fromLibrary.queue(second).isEmpty())
        assertEquals(loaded, loaded.move(first, a.id, -1))
    }

    @Test fun queueUsesDistinctWorldMediaIdsAndOnlyContentUrisQualify() {
        val a = song("A")
        val first = localMediaItems("one", listOf(a)).single()
        val second = localMediaItems("two", listOf(a)).single()
        assertNotEquals(first.mediaId, second.mediaId)
        assertTrue(first.mediaId.startsWith(localMusicScope("one")))
        assertEquals("A", first.mediaMetadata.title.toString())
        assertTrue(isLocalMusicUri(Uri.parse(a.uri)))
        assertFalse(hasLocalMusicGrant(context, Uri.parse(a.uri)))
        for (uri in listOf("https://example.com/track.mp3", "file:///sdcard/music.mp3", "content:", "")) {
            assertFalse(isLocalMusicUri(Uri.parse(uri)))
        }
        assertEquals("2:03", musicTime(123000))
        assertEquals("1:01:01", musicTime(3661000))
    }

    @Test fun relinkingKeepsTrackIdentityAndPlaylistOrderForLegacyLibrary() = runBlocking<Unit> {
        val world = "legacy-world"
        val a = song("Original")
        val b = song("Second")
        val old = """{"tracks":[{"uri":"${a.uri}","title":"Original"},{"uri":"${b.uri}","title":"Second"}],"playlists":[{"id":"mix","name":"Mix","tracks":["${b.id}","${a.id}"]}]}"""
        context.getSharedPreferences("phone_music_files_v1", Context.MODE_PRIVATE).edit()
            .putString(phoneMusicHash(world), old).commit()

        val store = PhoneMusicStore(context)
        val loaded = store.read(world)
        assertEquals(listOf(b.id, a.id), loaded.queue("mix").map { it.id })
        assertThrows(IllegalArgumentException::class.java) { loaded.relinkTrack(a.id, b.uri) }
        val replacement = song("Replacement")
        store.write(world, loaded.relinkTrack(a.id, replacement.uri))

        val reopened = store.read(world)
        assertEquals(a.id, reopened.queue("mix").last().id)
        assertEquals("Original", reopened.queue("mix").last().title)
        assertEquals(replacement.uri, reopened.queue("mix").last().uri)
        assertEquals(reopened, reopened.importTracks("mix", listOf(replacement)))
        val restoredOriginal = reopened.importTracks("mix", listOf(a))
        assertEquals(3, restoredOriginal.tracks.size)
        assertNotEquals(a.id, restoredOriginal.tracks.last().id)
        assertEquals(a.uri, restoredOriginal.queue("mix").last().uri)
    }
}
