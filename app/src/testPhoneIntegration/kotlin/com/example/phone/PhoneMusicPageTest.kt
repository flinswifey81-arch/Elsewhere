package com.example.phone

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
}
