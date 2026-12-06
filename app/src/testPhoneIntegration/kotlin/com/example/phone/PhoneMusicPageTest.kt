package com.example.phone

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w393dp-h851dp", manifest = Config.NONE)
class PhoneMusicPageTest {
    @get:Rule val compose = createComposeRule()

    @Test fun selectingPlaylistDispatchesItsQueueAndCanRemoveMembershipWithoutDeletingAudio() {
        val aUri = "content://fixture/audio/a"
        val bUri = "content://fixture/audio/b"
        val a = LocalAudioTrack(phoneMusicHash(aUri), aUri, "Midnight Run", "Fixture Artist", durationMs = 180000)
        val b = LocalAudioTrack(phoneMusicHash(bUri), bUri, "Garage Theme", "Fixture Artist")
        val config = mutableStateOf(PhoneMusicConfig(tracks = listOf(a,b),
            playlists = listOf(LocalMusicPlaylist("race", "Race Night", listOf(a.id)))))
        val calls = mutableListOf<Pair<List<String>, Boolean>>()
        compose.setContent {
            PersonaPhoneTheme(PhoneLook()) {
                PhoneMusicPage(config.value, LocalPlaybackState(connected = true), { config.value = it },
                    onPlay = { tracks, _, shuffle -> calls.add(tracks.map { it.id } to shuffle); null },
                    controls = LocalPlaybackActions())
            }
        }
        compose.onNodeWithTag("phone_music_playlist_race").performClick()
        val page = compose.onNodeWithTag("phone_music_page")
        page.performScrollToNode(hasTestTag("phone_music_shuffle_all"))
        compose.onNodeWithTag("phone_music_shuffle_all").performClick()
        compose.runOnIdle { assertEquals(listOf(listOf(a.id) to true), calls) }
        page.performScrollToNode(hasTestTag("phone_music_manage"))
        compose.onNodeWithTag("phone_music_manage").performClick()
        page.performScrollToNode(hasContentDescription("Remove Midnight Run"))
        compose.onNodeWithText("Relink file").assertExists()
        compose.onNodeWithContentDescription("Remove Midnight Run").performClick()
        page.performScrollToNode(hasTestTag("phone_music_confirm_remove"))
        compose.onNodeWithTag("phone_music_confirm_remove").performClick()
        compose.runOnIdle {
            assertEquals(listOf(a,b), config.value.tracks)
            assertTrue(config.value.queue("race").isEmpty())
        }
    }

    @Test fun nowPlayingShowsTrackAndDispatchesTransportWithoutAnyProvider() {
        val actions = mutableListOf<String>()
        compose.setContent {
            PersonaPhoneTheme(PhoneLook()) {
                LocalNowPlayingCard(LocalPlaybackState(connected = true, activeHere = true,
                    mediaId = "fixture:track", title = "Midnight Run", artist = "Fixture Artist",
                    positionMs = 30000, durationMs = 180000, playing = true, canSeek = true, hasNext = true),
                    track = null,
                    controls = LocalPlaybackActions(toggle = { actions.add("pause") },
                        next = { actions.add("next") }, shuffle = { actions.add("shuffle") },
                        repeat = { actions.add("repeat") }))
            }
        }
        compose.onNodeWithText("Midnight Run").assertIsDisplayed()
        compose.onNodeWithText("0:30").assertIsDisplayed()
        compose.onNodeWithTag("phone_music_seek").assertIsDisplayed()
        compose.onRoot().captureRoboImage(filePath = "build/outputs/roborazzi/ui-review/redesign_phone_local_now_playing.png")
        compose.onNodeWithContentDescription("Pause playback").performClick()
        compose.onNodeWithContentDescription("Next track").performClick()
        compose.onNodeWithContentDescription("Turn shuffle on").performClick()
        compose.onNodeWithContentDescription("Repeat off; change repeat mode").performClick()
        compose.runOnIdle { assertEquals(listOf("pause","next","shuffle","repeat"), actions) }
    }

    @Test fun openAndCloseDedicatedPlayerKeepsItsTransportConnected() {
        val calls = mutableListOf<String>()
        compose.setContent {
            PersonaPhoneTheme(PhoneLook()) {
                PhoneMusicPage(PhoneMusicConfig(), LocalPlaybackState(connected = true, activeHere = true,
                    mediaId = "fixture:track", title = "Moonlit Instrumental", durationMs = 180000,
                    playing = true, canSeek = true), onChange = {},
                    onPlay = { _, _, _ -> error("Should not start a new queue") },
                    controls = LocalPlaybackActions(toggle = { calls.add("pause") }))
            }
        }
        compose.onNodeWithTag("phone_music_open_player").performClick()
        compose.onNodeWithTag("phone_music_full_player").assertIsDisplayed()
        compose.onNodeWithText("Now Playing").assertIsDisplayed()
        compose.onAllNodesWithContentDescription("Pause playback").filter(
            hasAnyAncestor(hasTestTag("phone_music_full_player"))).onFirst().performClick()
        compose.onNodeWithContentDescription("Back to Music").performClick()
        compose.onNodeWithTag("phone_music_full_player").assertDoesNotExist()
        compose.onNodeWithTag("phone_music_open_player").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("pause"), calls) }
    }

    @Test fun customCoverRemainsAnIndependentPortableCopyAndCanBeReset() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = PhoneMusicStore(context)
        val art = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream()
        assertTrue(art.compress(Bitmap.CompressFormat.JPEG, 75, bytes))
        art.recycle()
        val cover = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
        val config = PhoneMusicConfig().createPlaylist("Cover Stories")
        val list = config.playlists.single().id
        val withCover = config.setPlaylistCover(list, cover)
        store.replaceOwnedWorld("cover-source", withCover)
        val transferred = store.validatePortableWorld(checkNotNull(store.portableWorldSnapshot("cover-source")))
        assertEquals(cover, transferred.playlists.single().coverJpeg)
        store.adoptPortableWorld("cover-target", transferred)
        store.replaceOwnedWorld("cover-target", transferred.setPlaylistCover(list, null))
        assertNull(store.read("cover-target").playlists.single().coverJpeg)
        assertEquals(cover, store.read("cover-source").playlists.single().coverJpeg)
        assertThrows(IllegalArgumentException::class.java) { config.setPlaylistCover(list, "not-a-jpeg") }
    }
}
