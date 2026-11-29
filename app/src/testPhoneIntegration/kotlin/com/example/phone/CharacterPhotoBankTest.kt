package com.example.phone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CharacterPhotoBankTest {
    @Test fun manualUploadIsNormalizedAndNeverResolvesUnderAnotherCharacterId() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val unique = UUID.randomUUID().toString()
        val character = "../same-display-name/$unique"
        val other = "same-display-name/$unique"
        val fixture = File.createTempFile("character-bank-fixture", ".jpg", context.cacheDir)
        val sourceMarker = "PRIVATE SOURCE METADATA: not copied into a sent JPEG"
        try {
            val bitmap = Bitmap.createBitmap(1200, 800, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.CYAN)
            fixture.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 94, it)) }
            bitmap.recycle()
            fixture.appendBytes(sourceMarker.toByteArray())
            val bank = CharacterPhotoBank(context)
            val entry = bank.add(character, Uri.fromFile(fixture))
            assertEquals(listOf(entry), bank.entries(character))
            assertTrue(bank.entries(other).isEmpty())
            assertNull(bank.read(other, entry.id))
            assertNull(bank.read(character, "../${entry.id}"))
            assertFalse(bank.remove(other, entry.id))
            val captured = assertNotNullPhoto(bank.read(character, entry.id))
            assertTrue(captured.size <= CharacterPhotoBank.MAX_JPEG_BYTES)
            assertFalse(String(captured, Charsets.ISO_8859_1).contains(sourceMarker))
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(captured, 0, captured.size, bounds)
            assertEquals("image/jpeg", bounds.outMimeType)
            assertTrue(maxOf(bounds.outWidth, bounds.outHeight) in 1..960)
            assertEquals("Work portrait", bank.rename(character, entry.id, " Work portrait ").label)
            assertEquals("Work portrait", bank.entries(character).single().label)
            assertArrayEquals(captured, bank.read(character, entry.id))
            assertTrue(bank.remove(character, entry.id))
            assertNull(bank.read(character, entry.id))
            assertTrue(captured.isNotEmpty()) // existing sent copies can own these bytes separately
        } finally { fixture.delete() }
    }

    @Test fun bankBoundsInvalidImagesAndNumberOfPhotos() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val character = "bank-limit-${UUID.randomUUID()}"
        val fixture = File.createTempFile("character-bank-limit", ".png", context.cacheDir)
        val bank = CharacterPhotoBank(context)
        try {
            fixture.writeText("This is not a readable picture.")
            assertTrue(runCatching { bank.add(character, Uri.fromFile(fixture)) }.isFailure)
            assertTrue(bank.entries(character).isEmpty())
            val image = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            fixture.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            image.recycle()
            repeat(CharacterPhotoBank.MAX_ENTRIES) { bank.add(character, Uri.fromFile(fixture)) }
            assertTrue(runCatching { bank.add(character, Uri.fromFile(fixture)) }.isFailure)
            assertEquals(CharacterPhotoBank.MAX_ENTRIES, bank.entries(character).size)
        } finally {
            bank.entries(character).forEach { bank.remove(character, it.id) }
            fixture.delete()
        }
    }

    private fun assertNotNullPhoto(data: ByteArray?): ByteArray = requireNotNull(data) { "Photo was not saved" }
}
