package com.example.phone

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test fun userCanSaveOpenAndRemoveAPlaylistWithoutNotificationAccess() {
        val config = mutableStateOf(PhoneMusicConfig())
        val opened = mutableListOf<String>()
        var permissionOpens = 0
        compose.setContent {
            PersonaPhoneTheme(PhoneLook()) {
                PhoneMusicPage(config.value, PhoneMediaState(), { config.value = it },
                    onOpenPlaylist = { opened.add(it); true },
                    onOpenMediaSettings = { permissionOpens++; true },
                    onTransport = { _, _ -> false })
            }
        }
        compose.onNodeWithTag("phone_music_add_playlist").performScrollTo().performClick()
        compose.onNodeWithTag("phone_music_save_playlist").assertIsNotEnabled()
        compose.onNodeWithTag("phone_music_playlist_name").performTextInput("Race Night")
        compose.onNodeWithTag("phone_music_playlist_url").performTextInput("https://example.com/race")
        compose.onNodeWithTag("phone_music_save_playlist").assertIsEnabled().performClick()
        var id = ""
        compose.runOnIdle {
            id = config.value.playlists.single().id
            assertFalse(config.value.controlsEnabled)
            assertEquals(0, permissionOpens)
        }
        compose.onNodeWithText("Race Night").performScrollTo().assertIsDisplayed()
        compose.onRoot().captureRoboImage(filePath = "build/outputs/roborazzi/ui-review/redesign_phone_music.png")
        compose.onNodeWithTag("phone_music_open_$id").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("https://example.com/race"), opened) }
        compose.onNodeWithText("Remove").performScrollTo().performClick()
        compose.onNodeWithText("Remove playlist?").assertIsDisplayed()
        compose.onNodeWithTag("phone_music_confirm_remove").performClick()
        compose.runOnIdle { assertEquals(emptyList<PhonePlaylist>(), config.value.playlists) }
    }
}
