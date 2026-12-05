package com.example.phone

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Decode only visible pages, never the whole Gallery, and zoom a copy solely for presentation. */
@Composable
internal fun PhoneGalleryViewer(
    descriptions: List<String>,
    initialPage: Int,
    read: suspend (Int) -> ByteArray?,
    onDismiss: (Int) -> Unit
) {
    if (descriptions.isEmpty()) return
    var dismissedPage by remember { mutableIntStateOf(initialPage.coerceIn(descriptions.indices)) }
    Dialog(onDismissRequest = { onDismiss(dismissedPage) },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        PhoneGalleryViewerContent(descriptions, initialPage, load = { page ->
            val bytes = requireNotNull(read(page))
            withContext(Dispatchers.Default) {
                requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)).asImageBitmap()
            }
        }, onDismiss = onDismiss) { dismissedPage = it }
    }
}

/** The same viewer surface can render inside the modal or a hosted Compose view. */
@Composable
internal fun PhoneGalleryViewerContent(
    descriptions: List<String>,
    initialPage: Int,
    load: suspend (Int) -> ImageBitmap,
    onDismiss: (Int) -> Unit,
    onPageChanged: (Int) -> Unit = {}
) {
    if (descriptions.isEmpty()) return
    val pager = rememberPagerState(initialPage.coerceIn(descriptions.indices)) { descriptions.size }
    val scope = rememberCoroutineScope()
    LaunchedEffect(pager.currentPage) { onPageChanged(pager.currentPage) }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)
        .safeDrawingPadding().testTag("phone_gallery_viewer")) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onDismiss(pager.currentPage) }) { Text("Close photo") }
            Spacer(Modifier.weight(1f))
            Text("${pager.currentPage + 1} / ${descriptions.size}", style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = {
                val previous = pager.currentPage - 1
                if (previous >= 0) scope.launch { pager.animateScrollToPage(previous) }
            }, enabled = pager.currentPage > 0) { Text("Previous") }
            TextButton(onClick = {
                val next = pager.currentPage + 1
                if (next < descriptions.size) scope.launch { pager.animateScrollToPage(next) }
            }, enabled = pager.currentPage + 1 < descriptions.size) { Text("Next") }
        }
        HorizontalPager(pager, modifier = Modifier.fillMaxWidth().weight(1f).testTag("phone_gallery_image_pager")) { page ->
            GalleryZoomPage(descriptions[page], page, load)
        }
    }
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun GalleryZoomPage(description: String, page: Int, load: suspend (Int) -> ImageBitmap) {
    var scale by remember(page) { mutableFloatStateOf(1f) }
    var offset by remember(page) { mutableStateOf(Offset.Zero) }
    val bitmap by produceState<Result<ImageBitmap>?>(null, page, description) {
        value = try {
            Result.success(load(page))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).clipToBounds(),
            contentAlignment = Alignment.Center) {
            fun changeZoom(factor: Float, pan: Offset = Offset.Zero) {
                val next = (scale * factor).coerceIn(1f, 5f)
                val maxX = constraints.maxWidth * (next - 1f) / 2f
                val maxY = constraints.maxHeight * (next - 1f) / 2f
                offset = Offset((offset.x + pan.x).coerceIn(-maxX, maxX), (offset.y + pan.y).coerceIn(-maxY, maxY))
                scale = next
            }
            val transform = rememberTransformableState { factor, pan, _ -> changeZoom(factor, pan) }
            val result = bitmap
            val image = result?.getOrNull()
            when {
                image != null -> Image(image, description,
                    Modifier.fillMaxSize().transformable(transform, canPan = { scale > 1f })
                        .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
                    contentScale = ContentScale.Fit)
                result == null -> CircularProgressIndicator()
                else -> Text("Photo is no longer available.")
            }
            if (image != null) Row(Modifier.align(Alignment.BottomCenter)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.90f))) {
                TextButton(onClick = { changeZoom(1f / 1.5f) }, enabled = scale > 1f) { Text("Zoom out") }
                TextButton(onClick = { scale = 1f; offset = Offset.Zero }, enabled = scale > 1f) { Text("Reset zoom") }
                TextButton(onClick = { changeZoom(1.5f) }, enabled = scale < 5f) { Text("Zoom in") }
            }
        }
    }
}
