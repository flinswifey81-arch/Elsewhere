package com.example.phone

import android.content.Context
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ProviderInfo
import android.content.res.AssetFileDescriptor
import android.os.Bundle
import android.database.Cursor
import android.database.MatrixCursor
import android.os.ParcelFileDescriptor
import java.io.File
import org.robolectric.shadows.ShadowContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import androidx.media3.common.Player
import org.json.JSONObject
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

    @Test fun portableWorldMusicRetainsOrderedPlaylistMetadataWithoutAudioAccess() = runBlocking<Unit> {
        val original = "music-archive-source"
        val copied = "music-archive-copy"
        val a = song("A")
        val b = song("B")
        val start = PhoneMusicConfig().createPlaylist("Archive mix")
        val list = start.playlists.single().id
        val music = start.importTracks(list, listOf(a, b)).move(list, b.id, -1).copy(visible = false)
        val store = PhoneMusicStore(context)
        store.write(original, music)
        val encoded = checkNotNull(store.portableWorldSnapshot(original))
        assertFalse(encoded.toString().contains("content:"))
        assertThrows(IllegalArgumentException::class.java) {
            val bad = JSONObject(encoded.toString())
            bad.getJSONArray("tracks").getJSONObject(0).put("uri", a.uri)
            store.validatePortableWorld(bad)
        }
        val decoded = store.validatePortableWorld(encoded)
        store.adoptPortableWorld(copied, decoded)
        assertEquals(listOf(b.id, a.id), PhoneMusicStore(context).read(copied).queue(list).map { it.id })
        assertEquals(listOf("", ""), store.read(copied).tracks.map { it.uri })
        assertEquals(music, store.read(original))
        assertThrows(IllegalArgumentException::class.java) { store.adoptPortableWorld(copied, decoded) }
        store.replaceOwnedWorld(copied, null)
        assertNull(store.readOwnedWorld(copied))
    }

    @Test fun treeSourcesRequireExactEncodedTreeAndDocumentPath() {
        val tree = DocumentsContract.buildTreeDocumentUri("fixture.docs", "primary:Music")
        val child = DocumentsContract.buildDocumentUriUsingTree(tree, "primary:Music/live/concert.flac")
        assertEquals(tree, localMusicTreeFor(child))
        assertFalse(hasLocalMusicGrant(context, child))
        assertNull(localMusicTreeFor(tree))
        assertNull(localMusicTreeFor(child.buildUpon().appendPath("children").build()))
        assertNull(localMusicTreeFor(child.buildUpon().appendQueryParameter("q", "1").build()))
        assertNull(localMusicTreeFor(Uri.parse("https://fixture.docs/tree/x/document/y")))
    }

    @Test fun journalRestoresScopedOrderedQueueAndPositionWithoutRestoringUnlinkedAudio() {
        val world = "resume-music"
        val a = song("A")
        val b = song("B")
        val c = song("C")
        val checkpoint = MusicPlaybackCheckpoint(listOf(c.id, a.id, b.id), a.id, 89000L,
            shuffle = true, repeatMode = Player.REPEAT_MODE_ONE)
        PhoneMusicPlaybackJournal(context).writeHashed(phoneMusicHash(world), checkpoint)
        val reopened = PhoneMusicPlaybackJournal(context)
        assertNull(reopened.read("other"))
        val restored = checkNotNull(reopened.read(world))
        val recovery = checkNotNull(restored.recover(PhoneMusicConfig(tracks = listOf(a,b,c))) { true })
        assertEquals(listOf(c,a,b), recovery.tracks)
        assertEquals(1, recovery.index)
        assertEquals(89000L, recovery.positionMs)
        assertTrue(recovery.shuffle)
        assertEquals(Player.REPEAT_MODE_ONE, recovery.repeatMode)
        val missing = checkNotNull(restored.recover(PhoneMusicConfig(tracks = listOf(a,b,c))) { it.id != a.id })
        assertEquals(listOf(c,b), missing.tracks)
        assertEquals(1, missing.index)
        assertEquals(0L, missing.positionMs)
        assertNull(restored.recover(PhoneMusicConfig(tracks = listOf(a,b,c))) { false })
        reopened.clear(world)
        assertNull(reopened.read(world))
    }

    @Test fun folderImportUsesOneReadGrantAndReleasesOnlyAfterTheLastMusicReference() = runBlocking<Unit> {
        val authority = "selected.music.docs"
        val tree = DocumentsContract.buildTreeDocumentUri(authority, "Music")
        val unrelated = DocumentsContract.buildTreeDocumentUri(authority, "Unrelated")
        val audio = File.createTempFile("fixture-song", ".wav", context.cacheDir)
        val original = byteArrayOf(1, 2, 3, 4)
        audio.writeBytes(original)
        val visited = mutableListOf<String>()
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri): String? = "audio/wav"
            override fun insert(uri: Uri, values: ContentValues?): Uri? = error("No writes")
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("No writes")
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = error("No writes")
            override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
                check(mode == "r" && localMusicTreeFor(uri) == tree)
                return if (DocumentsContract.getDocumentId(uri) == "blocked") null
                    else ParcelFileDescriptor.open(audio, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? =
                openFile(uri, mode)?.let { AssetFileDescriptor(it, 0, AssetFileDescriptor.UNKNOWN_LENGTH) }
            override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: Bundle?): AssetFileDescriptor? =
                openAssetFile(uri, "r")
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
                check(DocumentsContract.getTreeDocumentId(uri) == "Music")
                val directory = DocumentsContract.getDocumentId(uri)
                visited += directory
                return MatrixCursor(checkNotNull(projection)).apply {
                    when (directory) {
                        "Music" -> {
                            addRow(arrayOf("song", "Opening.wav", "audio/wav"))
                            addRow(arrayOf("Album", "Album", DocumentsContract.Document.MIME_TYPE_DIR))
                            addRow(arrayOf("skip", "notes.txt", "text/plain"))
                        }
                        "Album" -> {
                            addRow(arrayOf("finale", "Finale.wav", "audio/wav"))
                            addRow(arrayOf("blocked", "Missing.wav", "audio/wav"))
                        }
                        else -> error("Traversal escaped selected directory")
                    }
                }
            }
        }
        provider.attachInfo(context, ProviderInfo().apply {
            this.authority = "selected.music.docs"
            this.exported = false
        })
        ShadowContentResolver.registerProviderInternal(authority, provider)
        context.contentResolver.takePersistableUriPermission(unrelated, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val result = importPhoneMusicFolder(context, tree)
        assertEquals(listOf("Music", "Album"), visited)
        assertEquals(listOf("Opening", "Finale"), result.tracks.map { it.title })
        assertEquals(1, result.skipped)
        val source = Uri.parse(result.tracks.single { it.title == "Opening" }.uri)
        assertTrue(hasLocalMusicGrant(context, source))
        assertEquals(listOf(tree, unrelated).toSet(),
            context.contentResolver.persistedUriPermissions.map { it.uri }.toSet())
        val store = PhoneMusicStore(context)
        val first = "folder-reference-1"
        val second = "folder-reference-2"
        store.write(first, PhoneMusicConfig(tracks = result.tracks))
        store.write(second, PhoneMusicConfig(tracks = listOf(result.tracks.first())))
        store.write(first, PhoneMusicConfig())
        assertTrue(hasLocalMusicGrant(context, source))
        store.write(second, PhoneMusicConfig())
        assertFalse(hasLocalMusicGrant(context, source))
        assertEquals(listOf(unrelated), context.contentResolver.persistedUriPermissions.map { it.uri })
        assertArrayEquals(original, audio.readBytes())
        audio.delete()
    }

    @Test fun standaloneStoryDeletionLeavesWorldAndOtherStoryLibrariesAlone() = runBlocking<Unit> {
        val story = "remove-standalone"
        val removed = "story-only:" + phoneMusicHash(story)
        val other = "story-only:" + phoneMusicHash("keep-standalone")
        val world = "keep-world-library"
        val config = PhoneMusicConfig(tracks = listOf(song("Test Track")))
        val store = PhoneMusicStore(context)
        store.write(removed, config)
        store.write(other, config)
        store.write(world, config)
        val track = config.tracks.single().id
        val history = PhoneMusicPlaybackJournal(context)
        history.writeHashed(phoneMusicHash(removed), MusicPlaybackCheckpoint(listOf(track), track, 50,
            shuffle = false, repeatMode = Player.REPEAT_MODE_OFF))
        store.removeStandaloneStory(story)
        assertNull(store.readOwnedWorld(removed))
        assertNull(history.read(removed))
        assertEquals(config, store.read(other))
        assertEquals(config, store.read(world))
    }
}
