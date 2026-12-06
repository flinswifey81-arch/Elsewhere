package com.example.phone

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.example.ui.theme.AppTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w393dp-h851dp", manifest = Config.NONE)
class PhoneGroupScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun newGroupRequiresTwoContactsAndPreservesExactIds() {
        var saved: Pair<String, Set<String>>? = null
        compose.setContent {
            AppTheme {
                val editor = remember { mutableStateOf(false) }
                Button(onClick = { editor.value = true }) { Text("New group") }
                if (editor.value) PhoneGroupEditorDialog(null, listOf(ren, neptunia),
                    onDismiss = { editor.value = false }, onSave = { name, members ->
                        saved = name to members
                        editor.value = false
                    })
            }
        }
        compose.onNodeWithText("New group").performClick()
        compose.onNodeWithTag("phone_group_name").performTextReplacement("Courtyard")
        compose.onNodeWithTag("phone_group_save").assertIsNotEnabled()
        compose.onNodeWithTag("phone_group_select_ren").performClick()
        compose.onNodeWithTag("phone_group_save").assertIsNotEnabled()
        compose.onNodeWithTag("phone_group_select_nep").performClick()
        compose.onNodeWithTag("phone_group_save").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals("Courtyard" to setOf("ren", "nep"), saved) }
    }

    @Test fun imageOnlyComposerRemovesIndividualPhotoAndRequestsOnlyChosenSpeaker() {
        val images = listOf(photo(Color.RED), photo(Color.GREEN), photo(Color.BLUE))
        var saved = PhoneGroupDraftUi()
        var sent: Triple<String, List<ByteArray>, String?>? = null
        val shared = mutableStateOf<List<ByteArray>?>(images)
        val group = PhoneGroupUi("courtyard", "Courtyard", listOf(ren, neptunia))
        compose.setContent {
            AppTheme {
                Box(Modifier.fillMaxSize()) {
                    PhoneGroupConversation(group, emptyList(), false, actions(
                        send = { text, photos, id -> sent = Triple(text, photos, id) },
                        save = { saved = it }), shared.value, { shared.value = null })
                }
            }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("phone_group_remove_photo_1").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("phone_group_remove_photo_1").performClick()
        compose.onNodeWithTag("phone_group_speaker_picker").performClick()
        compose.onNodeWithText("Ren").performClick()
        compose.onNodeWithTag("phone_group_send").assertIsEnabled().performClick()
        compose.runOnIdle {
            val (text, attached, speaker) = requireNotNull(sent)
            assertEquals("", text)
            assertEquals("ren", speaker)
            assertEquals(2, attached.size)
            assertArrayEquals(images[0], attached[0])
            assertArrayEquals(images[2], attached[1])
            assertEquals(PhoneGroupDraftUi(), saved)
        }
    }

    @Test fun launcherWidgetOpensOnlyTheSelectedUnreadGroup() {
        val look = PhoneLook()
        var opened: String? = null
        compose.setContent {
            PersonaPhoneTheme(look) {
                PersonaPhoneLauncher(look, null, "Cora", {}, {}, {}, {},
                    unreadConversations = 1,
                    recentGroup = PhoneGroupUi("courtyard", "Courtyard", listOf(ren, neptunia),
                        latestPreview = "Ren: The lantern moved.", unread = true),
                    onRecentGroup = { opened = it })
            }
        }
        compose.onNodeWithText("Unread").assertExists()
        compose.onNodeWithTag("phone_group_inbox_courtyard").performClick()
        compose.runOnIdle { assertEquals("courtyard", opened) }
    }

    @Test fun groupRowsKeepStableSenderAndExposeHistoricalActions() {
        val group = PhoneGroupUi("courtyard", "Courtyard", listOf(ren, neptunia), unread = true)
        val older = PhoneGroupMessageUi("old", ren, false, "The lantern slipped its hook.", 1L, canReplay = true)
        val newer = PhoneGroupMessageUi("new", neptunia, false, "I saw it first.", 2L, canReplay = false)
        var regenerated: Pair<String, Boolean>? = null
        var sharedId: String? = null
        compose.setContent {
            AppTheme {
                PhoneGroupConversation(group, listOf(older, newer), false,
                    actions(replay = { id, continuation -> regenerated = id to continuation },
                        shareEarlier = { sharedId = it }))
            }
        }
        compose.onNodeWithText("Ren").assertExists()
        compose.onNodeWithText("Neptunia").assertExists()
        compose.onNodeWithTag("phone_group_message_options_old").performClick()
        compose.onNodeWithText("Regenerate").performClick()
        compose.runOnIdle {
            assertEquals("old" to false, regenerated)
            assertNull(sharedId)
        }
        compose.onNodeWithTag("phone_group_message_options_old").performClick()
        compose.onNodeWithText("Share with group member…").performClick()
        compose.runOnIdle { assertEquals("old", sharedId) }
    }

    @Test fun providerFailureAfterSavingOutboundShowsFailureAndDoesNotOfferToResendDraft() {
        val group = PhoneGroupUi("courtyard", "Courtyard", listOf(ren, neptunia))
        var saved = PhoneGroupDraftUi()
        var attempts = 0
        compose.setContent {
            AppTheme {
                PhoneGroupConversation(group, emptyList(), false,
                    actions(send = { _, _, _ ->
                        attempts++
                        throw PhoneGroupDeliveryFailure("The text is saved but the reply failed.")
                    }, save = { saved = it }))
            }
        }
        compose.onNodeWithTag("phone_group_composer").performTextInput("Meet by the lantern?")
        compose.onNodeWithTag("phone_group_speaker_picker").performClick()
        compose.onNodeWithText("Ren").performClick()
        compose.onNodeWithTag("phone_group_send").assertIsEnabled().performClick()
        compose.onNodeWithText("The text is saved but the reply failed.").assertExists()
        compose.onNodeWithTag("phone_group_send").assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(1, attempts)
            assertEquals(PhoneGroupDraftUi(), saved)
        }
    }

    private fun actions(
        send: suspend (String, List<ByteArray>, String?) -> Unit = { _, _, _ -> },
        save: suspend (PhoneGroupDraftUi) -> Unit = {},
        replay: suspend (String, Boolean) -> Unit = { _, _ -> },
        shareEarlier: ((String) -> Unit)? = null
    ) = PhoneGroupThreadActions(
        loadOlder = {}, send = send, replay = replay, edit = { _, _ -> }, delete = {},
        attachments = { emptyList() }, loadDraft = { PhoneGroupDraftUi() }, saveDraft = save,
        saveGalleryPhotos = {}, chooseGallery = {}, inspect = { _, _, _ -> }, generationDetails = {},
        addToStory = {}, manage = {}, setPortrait = {}, setWallpaper = {}, shareEarlier = shareEarlier)

    private fun photo(color: Int): ByteArray = ByteArrayOutputStream().use { bytes ->
        val bitmap = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, bytes))
            bytes.toByteArray()
        } finally { bitmap.recycle() }
    }

    private val ren = PhoneGroupContactUi("ren", "Ren")
    private val neptunia = PhoneGroupContactUi("nep", "Neptunia")
}
