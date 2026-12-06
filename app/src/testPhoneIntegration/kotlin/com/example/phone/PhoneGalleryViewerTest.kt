package com.example.phone

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.asImageBitmap
import android.graphics.Color
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import com.example.ui.theme.AppTheme
import com.example.di.DefaultAppContainer
import com.example.data.model.ManualCharacterFields
import com.example.data.model.ManualPersonaFields
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w393dp-h851dp", manifest = Config.NONE)
class PhoneGalleryViewerTest {
    @get:Rule val compose = createComposeRule()

    @Test fun fullScreenGalleryZoomsAndSwipesBetweenPhotos() {
        val images = listOf(jpeg(Color.RED), jpeg(Color.BLUE))
        val bitmaps = images.map { requireNotNull(BitmapFactory.decodeByteArray(it, 0, it.size)).asImageBitmap() }
        var closedAt: Int? = null
        compose.setContent {
            AppTheme {
                PhoneGalleryViewerContent(listOf("Red photo", "Blue photo"), 0,
                    load = { bitmaps[it] }, onDismiss = { closedAt = it })
            }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithContentDescription("Red photo", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("1 / 2").assertExists()
        compose.onNodeWithText("Zoom in").assertIsEnabled().performClick()
        compose.onNodeWithText("Reset zoom").assertIsEnabled().performClick()
        compose.onNodeWithText("Reset zoom").assertIsNotEnabled()
        compose.onNodeWithTag("phone_gallery_image_pager").performTouchInput {
            swipe(Offset(width * 0.86f, height * 0.44f), Offset(width * 0.14f, height * 0.44f), durationMillis = 280)
        }
        compose.mainClock.advanceTimeBy(700)
        compose.onNodeWithText("2 / 2").assertExists()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithContentDescription("Blue photo", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("2 / 2").assertExists()
        compose.onNodeWithText("Close photo").performClick()
        assertEquals(1, closedAt)
    }

    @Test fun galleryAttachesSelectedPhotosInSelectionOrderWithoutSending() {
        val context = RuntimeEnvironment.getApplication()
        val app = DefaultAppContainer(context)
        val phone = requireNotNull(app.storyPhone)
        val images = listOf(jpeg(Color.RED), jpeg(Color.BLUE))
        val (target, ids) = runBlocking {
            val persona = app.personaRepository.createManualPersona(ManualPersonaFields(name = "Rin"))
            val character = app.characterRepository.createManualCharacter(ManualCharacterFields(name = "Alex"))
            val story = app.chatRepository.createSoloChat("Gallery drafting", persona, character)
            val target = StoryPhoneActions.Target(story, persona)
            target to PhoneGalleryStore(context).saveCopies(target, images, "Gallery photo")
        }
        var shared: Pair<String, List<ByteArray>>? = null
        compose.setContent {
            AppTheme {
                PhoneGalleryPage(target, phone, listOf("test-contact" to "Alex"),
                    onWallpaper = { error("Did not ask to change wallpaper") },
                    onShare = { _, _ -> error("Should use the multi-photo draft callback") },
                    onShareMultiple = { id, photos -> shared = id to photos })
            }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("phone_gallery_select").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("phone_gallery_select").performClick()
        compose.onNodeWithTag("phone_gallery_item_saved:${ids[1]}").performClick()
        compose.onNodeWithTag("phone_gallery_item_saved:${ids[0]}").performClick()
        compose.onNodeWithTag("phone_gallery_multi_share").performScrollTo().assertIsEnabled().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Alex").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Alex").performClick()
        val (contact, attachments) = requireNotNull(shared)
        assertEquals("test-contact", contact)
        assertEquals(2, attachments.size)
        assertArrayEquals(images[1], attachments[0])
        assertArrayEquals(images[0], attachments[1])
    }

    private fun jpeg(color: Int): ByteArray = ByteArrayOutputStream().use { out ->
        val bitmap = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out))
            out.toByteArray()
        } finally { bitmap.recycle() }
    }
}
