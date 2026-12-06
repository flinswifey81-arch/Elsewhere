package com.example.domain.provider

/** In-memory request material. Image bytes are never persisted in Room or logs. */
data class ProviderImage(
    val mimeType: String,
    val bytes: ByteArray,
    val sha256: String
)

object ProviderImageLimits {
    const val MAX_IMAGES = 4
    const val MAX_IMAGE_BYTES = 8L * 1024L * 1024L
    const val MAX_TOTAL_BYTES = 12L * 1024L * 1024L

    fun validate(images: List<ProviderImage>) {
        require(images.size <= MAX_IMAGES) { "A request can contain at most $MAX_IMAGES images." }
        var total = 0L
        images.forEach { image ->
            require(image.bytes.size.toLong() in 1..MAX_IMAGE_BYTES) { "An image is empty or too large." }
            total += image.bytes.size
            require(total <= MAX_TOTAL_BYTES) { "Images in one request exceed the safe aggregate size." }
        }
    }
}

class UnsupportedImageModelException(modelId: String) :
    IllegalStateException("The selected model ($modelId) does not support image input according to the model catalog. Choose a vision-capable model or remove the images.")

class UnconfirmedImageCapabilityException(modelId: String) :
    IllegalStateException("Could not confirm image input for the selected model ($modelId). No image request was sent. Check your connection and retry, or refresh the model catalog in Settings.")
