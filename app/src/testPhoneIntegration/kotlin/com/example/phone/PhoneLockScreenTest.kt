package com.example.phone

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w393dp-h851dp", manifest = Config.NONE)
class PhoneLockScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun exposesOnlyAllowedPreviewsAndSupportsSwipeAndReturnWithoutDeviceSecurity() {
        val privacy = mutableStateOf(PhoneNotificationPrivacy.TITLE_ONLY)
        val destination = PhoneActivityLink(PhoneActivityKind.TEXT, "contact", "saved")
        val activity = PhoneActivityNotice(phoneNoticeId(destination), 1L, "Sky", "Private appointment", destination)
        var unlocked = 0
        var returned = 0
        compose.setContent {
            PersonaPhoneTheme(PhoneLook()) {
                PhoneLockScreen(PhoneLook(), null, PhoneNotificationOptions(privacy = privacy.value),
                    listOf(PhoneNoticeRow(activity, true)), onUnlock = { unlocked++ }, onStory = { returned++ })
            }
        }
        compose.onNodeWithTag("phone_lock_clock").assertExists()
        compose.onNodeWithText("Sky").assertExists()
        compose.onNodeWithText("Private appointment").assertDoesNotExist()
        compose.runOnIdle { privacy.value = PhoneNotificationPrivacy.PREVIEW }
        compose.onNodeWithText("Private appointment").assertExists()
        compose.runOnIdle { privacy.value = PhoneNotificationPrivacy.HIDDEN }
        compose.onNodeWithText("Sky").assertDoesNotExist()
        compose.onNodeWithTag("phone_lock_screen").performTouchInput { swipeUp() }
        compose.runOnIdle { assertEquals(1, unlocked) }
        compose.onNodeWithTag("phone_unlock").performClick()
        compose.onNodeWithText("Return to Story").performClick()
        compose.runOnIdle { assertEquals(2, unlocked); assertEquals(1, returned) }
    }
}
