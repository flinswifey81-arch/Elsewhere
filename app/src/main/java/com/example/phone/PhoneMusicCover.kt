package com.example.phone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** Covers are independent normalized app copies. No permission on the selected original is retained. */
internal suspend fun prepareMusicCover(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
    val input = CharacterPhotoBank.prepareJpeg(context, uri)
    val source = requireNotNull(BitmapFactory.decodeByteArray(input, 0, input.size)) {
        "The selected image could not be read."
    }
    val side = maxOf(source.width, source.height)
    val limit = PhoneMusicStore.MAX_COVER_SIDE
    val resized = if (side > limit) Bitmap.createScaledBitmap(source,
        (source.width * limit / side).coerceAtLeast(1), (source.height * limit / side).coerceAtLeast(1), true) else source
    try {
        for (quality in listOf(86, 74, 62, 50, 35)) {
            val output = ByteArrayOutputStream()
            check(resized.compress(Bitmap.CompressFormat.JPEG, quality, output)) { "Could not save the image." }
            val jpeg = output.toByteArray()
            if (jpeg.size <= PhoneMusicStore.MAX_COVER_BYTES) {
                return@withContext Base64.encodeToString(jpeg, Base64.NO_WRAP).also { PhoneMusicStore.validateCover(it) }
            }
        }
        error("The selected cover could not be made small enough.")
    } finally {
        if (resized !== source) resized.recycle()
        source.recycle()
    }
}
