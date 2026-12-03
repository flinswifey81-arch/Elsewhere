package com.example.phone

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.phonelab.systems.Speaker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class GalleryContent(
    val saved: PhoneGalleryStore.Snapshot,
    val attachments: List<StoryPhoneActions.GalleryAttachment>
)

private sealed interface GalleryItem {
    val key: String
    val title: String

    data class Saved(val photo: PhoneGalleryStore.Photo) : GalleryItem {
        override val key = "saved:" + photo.id
        override val title = photo.title
    }

    data class Message(val attachment: StoryPhoneActions.GalleryAttachment) : GalleryItem {
        override val key = "message:" + attachment.contactId + "\u0000" + attachment.messageId
        override val title = if (attachment.speaker == Speaker.PERSONA) "Sent to ${attachment.contactName}"
            else "From ${attachment.contactName}"
    }
}

private suspend fun GalleryItem.read(
    store: PhoneGalleryStore, phone: StoryPhoneActions, target: StoryPhoneActions.Target
): ByteArray? = when (this) {
    is GalleryItem.Saved -> store.read(target, photo.id)
    is GalleryItem.Message -> phone.messagePhoto(target, attachment.contactId, attachment.messageId)
}

@Composable
internal fun PhoneGalleryPage(
    target: StoryPhoneActions.Target,
    phone: StoryPhoneActions,
    contacts: List<Pair<String, String>>,
    onWallpaper: suspend (ByteArray) -> Unit,
    onShare: (String, ByteArray) -> Unit,
    inboxRevision: Int = 0
) {
    val context = LocalContext.current
    val store = remember(context.applicationContext) { PhoneGalleryStore(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var filter by rememberSaveable { mutableStateOf("roll") }
    var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var albumDialogId by remember { mutableStateOf<String?>(null) }
    var albumName by remember { mutableStateOf("") }
    var deletePhoto by remember { mutableStateOf<PhoneGalleryStore.Photo?>(null) }
    var deleteAlbum by remember { mutableStateOf<PhoneGalleryStore.Album?>(null) }
    var shareBytes by remember { mutableStateOf<ByteArray?>(null) }
    val loaded by produceState<Result<GalleryContent>?>(null, target, revision, inboxRevision) {
        value = try {
            Result.success(GalleryContent(store.snapshot(target), phone.galleryAttachments(target)))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }
    val data = loaded?.getOrNull()
    val saved = data?.saved ?: PhoneGalleryStore.Snapshot()
    val messages = data?.attachments.orEmpty().map { GalleryItem.Message(it) }
    val all = saved.photos.map { GalleryItem.Saved(it) } + messages
    val selected = all.find { it.key == selectedKey }
    val currentAlbum = saved.albums.find { filter == "album:" + it.id }

    fun change(success: String? = null, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        notice = null
        scope.launch {
            try { action(); if (success != null) notice = success; revision++ }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { notice = e.message ?: "Gallery could not save that change." }
            finally { busy = false }
        }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { uris ->
        if (uris.isNotEmpty()) change {
            var imported = 0
            var failed = 0
            for (uri in uris) {
                try { store.importPhoto(target, uri); imported++ }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { failed++ }
            }
            filter = "roll"
            notice = "Processed $imported photos; $failed could not be imported. Duplicate copies are reused."
        }
    }

    val shown = when (filter) {
        "sent" -> messages.filter { it.attachment.speaker == Speaker.PERSONA }
        "received" -> messages.filter { it.attachment.speaker == Speaker.CONTACT }
        "favorites" -> saved.photos.filter { it.favorite }.map { GalleryItem.Saved(it) }
        "roll" -> saved.photos.map { GalleryItem.Saved(it) }
        else -> currentAlbum?.let { album -> saved.photos.filter { album.id in it.albums }.map { GalleryItem.Saved(it) } }.orEmpty()
    }

    Column(Modifier.fillMaxSize().testTag("phone_gallery_page")) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { importer.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                enabled = !busy, modifier = Modifier.weight(1f).testTag("phone_gallery_import")) { Text("Import photos") }
            OutlinedButton(onClick = { notice = null; albumName = ""; albumDialogId = "" }, enabled = !busy,
                modifier = Modifier.testTag("phone_gallery_new_album")) { Text("New album") }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (listOf("roll" to "Camera roll", "received" to "Received", "sent" to "Sent", "favorites" to "Favorites") +
                saved.albums.map { "album:" + it.id to it.name }).forEach { (id, name) ->
                FilterChip(selected = filter == id, onClick = { filter = id }, label = { Text(name, maxLines = 1) },
                    modifier = Modifier.testTag("phone_gallery_filter_$id"))
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${shown.size} photos", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            if (currentAlbum != null) {
                TextButton(onClick = {
                    notice = null
                    albumName = currentAlbum.name
                    albumDialogId = currentAlbum.id
                }, enabled = !busy) { Text("Rename") }
                TextButton(onClick = { deleteAlbum = currentAlbum }, enabled = !busy) { Text("Delete album") }
            }
            if (filter == "sent" || filter == "received") TextButton(onClick = { revision++ }, enabled = !busy) { Text("Refresh") }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        notice?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall) }
        if (loaded == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        else if (loaded?.isFailure == true) Column(Modifier.padding(20.dp)) {
            Text(loaded?.exceptionOrNull()?.message ?: "Gallery could not be opened.")
            TextButton(onClick = { revision++ }) { Text("Try again") }
        }
        else if (shown.isEmpty()) Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(when (filter) {
                "roll" -> "Import photos or save pictures from Messages to start your camera roll."
                "received" -> "No received photos in this Story yet."
                "sent" -> "No sent photos in this Story yet."
                "favorites" -> "Mark photos as favorites to find them here."
                else -> "Open a saved photo to add it to this album."
            }, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else LazyVerticalGrid(columns = GridCells.Fixed(3), modifier = Modifier.fillMaxSize().testTag("phone_gallery_grid"),
            contentPadding = PaddingValues(8.dp), horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)) {
            items(shown, key = { it.key }) { item ->
                Surface(onClick = { selectedKey = item.key }, shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.aspectRatio(1f).testTag("phone_gallery_item_${item.key}"),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Box {
                        val image by produceState<ImageBitmap?>(null, target, item.key, revision, inboxRevision) {
                            value = try {
                                val bytes = item.read(store, phone, target)
                                withContext(Dispatchers.Default) {
                                    bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size,
                                        BitmapFactory.Options().apply { inSampleSize = 4 })?.asImageBitmap() }
                                }
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { null }
                        }
                        if (image != null) Image(requireNotNull(image), item.title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        else Icon(Icons.Default.Image, item.title, Modifier.align(Alignment.Center).size(30.dp))
                        if (item is GalleryItem.Saved && item.photo.favorite) Icon(Icons.Default.Favorite,
                            "Favorite", Modifier.align(Alignment.TopEnd).padding(6.dp).size(18.dp),
                            tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }

    albumDialogId?.let { id ->
        val creating = id.isEmpty()
        AlertDialog(onDismissRequest = { if (!busy) albumDialogId = null },
            title = { Text(if (creating) "New album" else "Rename album") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(albumName, { albumName = it.take(60) }, label = { Text("Album name") },
                        enabled = !busy, singleLine = true, modifier = Modifier.testTag("phone_gallery_album_name"))
                    notice?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = {
                change(if (creating) "Album created." else "Album renamed.") {
                    if (creating) filter = "album:" + store.createAlbum(target, albumName)
                    else store.renameAlbum(target, id, albumName)
                    albumDialogId = null
                }
            }, enabled = !busy && albumName.isNotBlank()) { Text(if (creating) "Create" else "Save") } },
            dismissButton = { TextButton(enabled = !busy, onClick = { albumDialogId = null }) { Text("Cancel") } })
    }

    if (selected != null && shareBytes == null) key(selected.key) {
        val bytes by produceState<ByteArray?>(null, target, selected.key, inboxRevision) {
            value = try { selected.read(store, phone, target) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        }
        val photo = (selected as? GalleryItem.Saved)?.photo
        AlertDialog(onDismissRequest = { if (!busy) selectedKey = null }, title = { Text(selected.title) },
            text = {
                Column(Modifier.fillMaxWidth().heightIn(max = 540.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    notice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    bytes?.let { PhonePhotoView(it, selected.title, Modifier.fillMaxWidth().height(220.dp)) }
                        ?: Text("Photo is loading or unavailable.")
                    if (photo == null) Button(onClick = {
                        bytes?.let { image -> change("Saved to camera roll.") {
                            selectedKey = "saved:" + store.saveCopy(target, image, selected.title)
                            filter = "roll"
                        } }
                    }, enabled = bytes != null && !busy, modifier = Modifier.fillMaxWidth()) { Text("Save to camera roll") }
                    else {
                        OutlinedButton(onClick = { change { store.favorite(target, photo.id, !photo.favorite) } },
                            enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("phone_gallery_favorite")) {
                            Text(if (photo.favorite) "Remove from favorites" else "Add to favorites")
                        }
                        if (saved.albums.isNotEmpty()) Text("Albums", style = MaterialTheme.typography.titleSmall)
                        saved.albums.forEach { album ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = album.id in photo.albums, enabled = !busy,
                                    onCheckedChange = { include -> change { store.setMembership(target, photo.id, album.id, include) } })
                                Text(album.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    OutlinedButton(onClick = { bytes?.let { image -> change("Wallpaper updated.") { onWallpaper(image); selectedKey = null } } },
                        enabled = bytes != null && !busy, modifier = Modifier.fillMaxWidth()) { Text("Set as wallpaper") }
                    OutlinedButton(onClick = { shareBytes = bytes }, enabled = bytes != null && !busy && contacts.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth()) { Text("Share in Messages") }
                    if (photo != null) TextButton(onClick = { deletePhoto = photo; selectedKey = null }, enabled = !busy) { Text("Delete saved copy") }
                }
            }, confirmButton = { TextButton(onClick = { selectedKey = null }, enabled = !busy) { Text("Done") } })
    }

    shareBytes?.let { image ->
        AlertDialog(onDismissRequest = { shareBytes = null }, title = { Text("Share with…") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    Text("The photo will be attached to a draft. Nothing is sent until you tap Send.")
                    contacts.forEach { (id, name) ->
                        TextButton(onClick = { shareBytes = null; selectedKey = null; onShare(id, image) },
                            modifier = Modifier.fillMaxWidth()) { Text(name) }
                    }
                }
            }, confirmButton = { TextButton(onClick = { shareBytes = null }) { Text("Cancel") } })
    }

    deletePhoto?.let { photo ->
        AlertDialog(onDismissRequest = { deletePhoto = null }, title = { Text("Delete saved photo?") },
            text = { Text("This removes only your Gallery copy. Original device files and message attachments are not deleted.") },
            confirmButton = { TextButton(onClick = { deletePhoto = null; change("Saved copy deleted.") { store.remove(target, photo.id) } }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deletePhoto = null }) { Text("Cancel") } })
    }

    deleteAlbum?.let { album ->
        AlertDialog(onDismissRequest = { deleteAlbum = null }, title = { Text("Delete album?") },
            text = { Text("Photos remain in your camera roll.") },
            confirmButton = { TextButton(onClick = { deleteAlbum = null; change("Album deleted.") { store.removeAlbum(target, album.id); filter = "roll" } }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleteAlbum = null }) { Text("Cancel") } })
    }
}
