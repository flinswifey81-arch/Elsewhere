package com.example.phone

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w320dp-h640dp", manifest = Config.NONE)
class PersonaPhoneLauncherTest {
    @get:Rule val compose = createComposeRule()

    @Test fun launcherKeepsNavigationReachableAndHonorsDisabledPulse() {
        val look = mutableStateOf(PhoneLook(pulseEnabled = false))
        val actions = mutableListOf<String>()
        compose.setContent {
            PersonaPhoneTheme(look.value) {
                PersonaPhoneLauncher(
                    look = look.value, wallpaperPhoto = null,
                    personaName = "Hazel",
                    onMessages = { actions.add("messages") },
                    onPulse = { actions.add("pulse") },
                    onSettings = { actions.add("settings") },
                    onClose = { actions.add("close") }
                )
            }
        }
        compose.onNodeWithTag("phone_launcher_clock").assertIsDisplayed()
        compose.onNodeWithTag("phone_launcher_dock").assertIsDisplayed()
        compose.onNodeWithTag("phone_recent_widget").assertDoesNotExist()
        compose.onNodeWithTag("phone_world_pulse").assertDoesNotExist()
        compose.onNodeWithTag("phone_texting").assertIsDisplayed().performClick()
        compose.onNodeWithTag("phone_settings").assertIsDisplayed().performClick()
        compose.onNodeWithTag("phone_return_story").assertIsDisplayed().performClick()
        compose.runOnIdle { look.value = look.value.copy(pulseEnabled = true) }
        compose.onNodeWithTag("phone_world_pulse").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(listOf("messages", "settings", "close", "pulse"), actions)
        }
    }
}
