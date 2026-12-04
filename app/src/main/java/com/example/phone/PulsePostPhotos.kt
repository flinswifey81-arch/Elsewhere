package com.example.phone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
internal fun PulsePostPhotos(
    photoCount: Int,
    featured: Boolean,
    openViewer: (List<String>, Int, List<ByteArray>) -> Unit,
    read: suspend () -> List<ByteArray>,
) {
    if (photoCount == 0) return
    val loaded by produceState<List<ByteArray>?>(null, photoCount) {
        value = try { read() }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { emptyList() }
    }
    val descriptions = List(photoCount) { "Public post photo ${it + 1}" }
    fun open(index: Int) {
        val photos = loaded ?: return
        if (index in photos.indices) openViewer(descriptions, index, photos)
    }
    val indices = descriptions.indices
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (featured) {
            PulsePhotoThumbnail(descriptions.first(), Modifier.fillMaxWidth().aspectRatio(1.38f),
                photo = loaded?.getOrNull(0), failed = loaded != null && loaded.orEmpty().isEmpty(), onOpen = { open(0) })
        }
        val tiles = if (featured) indices.drop(1) else indices.toList()
        tiles.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEach { index ->
                    PulsePhotoThumbnail(descriptions[index], Modifier.weight(1f).height(110.dp),
                        photo = loaded?.getOrNull(index), failed = loaded?.getOrNull(index) == null && loaded != null, onOpen = { open(index) })
                }
                if (row.size == 1 && !featured && photoCount > 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun PulsePhotoThumbnail(description: String, modifier: Modifier, photo: ByteArray?, failed: Boolean, onOpen: () -> Unit) {
    Surface(modifier.clip(RoundedCornerShape(14.dp)).clickable(enabled = photo != null, onClickLabel = "Open $description",
        onClick = onOpen).testTag("pulse_public_photo"), shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        Box(contentAlignment = Alignment.Center) {
            val bytes = photo
            if (bytes != null) PhonePhotoView(bytes, description, Modifier.fillMaxSize())
            else Text(if (failed) "Photo unavailable" else "Loading photo", style = MaterialTheme.typography.labelSmall)
        }
    }
}
