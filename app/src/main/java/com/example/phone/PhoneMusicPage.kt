package com.example.phone

import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class LocalPlaybackActions(
    val toggle: () -> Unit = {},
    val previous: () -> Unit = {},
    val next: () -> Unit = {},
    val seek: (Long) -> Unit = {},
    val shuffle: () -> Unit = {},
    val repeat: () -> Unit = {},
    val stop: () -> Unit = {}
)

internal fun musicTime(ms: Long): String {
    val seconds = (ms.coerceAtLeast(0) / 1000)
    val hours = seconds / 3600
    val minutes = (seconds / 60) % 60
    val remainder = (seconds % 60).toString().padStart(2, '0')
    return if (hours > 0) "$hours:${minutes.toString().padStart(2, '0')}:$remainder" else "$minutes:$remainder"
}

@Composable
private fun TrackArtwork(track: LocalAudioTrack?, size: androidx.compose.ui.unit.Dp) {
    val context = LocalContext.current.applicationContext
    val art by produceState<ImageBitmap?>(null, context, track?.uri) {
        value = null
        val uri = track?.uri?.let(Uri::parse) ?: return@produceState
        value = withContext(Dispatchers.IO) {
            if (!hasLocalMusicGrant(context, uri)) return@withContext null
            val reader = MediaMetadataRetriever()
            try {
                reader.setDataSource(context, uri)
                val bytes = reader.embeddedPicture?.takeIf { it.size <= 8 * 1024 * 1024 }
                    ?: return@withContext null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                val side = maxOf(bounds.outWidth, bounds.outHeight)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || side > 16000) return@withContext null
                var sample = 1
                while (side / sample > 512) sample *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                    BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            finally { runCatching { reader.release() } }
        }
    }
    Surface(Modifier.size(size), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.primaryContainer) {
        Box(contentAlignment = Alignment.Center) {
            val image = art
            if (image != null) Image(image, contentDescription = "Album artwork",
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Icon(Icons.Default.MusicNote, null, modifier = Modifier.size(size / 2))
        }
    }
}

@Composable
internal fun LocalNowPlayingCard(
    state: LocalPlaybackState, track: LocalAudioTrack?, controls: LocalPlaybackActions,
    compact: Boolean = false, onOpen: (() -> Unit)? = null
) {
    if (!state.activeHere) return
    var dragging by remember(state.mediaId) { mutableStateOf<Float?>(null) }
    val progress = if (state.durationMs > 0) (state.positionMs.toDouble() / state.durationMs).toFloat().coerceIn(0f, 1f) else 0f
    Surface(Modifier.fillMaxWidth().testTag("phone_music_now_playing"),
        shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().then(if (onOpen != null) Modifier.clickable { onOpen() } else Modifier),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TrackArtwork(track, if (compact) 60.dp else 84.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(if (state.buffering) "Buffering" else "Now playing", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary)
                    Text(state.title.ifBlank { track?.title ?: "Audio track" }, style = MaterialTheme.typography.titleMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(state.artist.ifBlank { track?.artist.orEmpty().ifBlank { "Local music" } },
                        style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!compact && state.album.isNotBlank()) Text(state.album, style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (!compact) {
                Slider(value = dragging ?: progress, onValueChange = { dragging = it },
                    onValueChangeFinished = {
                        dragging?.let { controls.seek((it * state.durationMs.toDouble()).toLong()) }
                        dragging = null
                    }, enabled = state.canSeek && state.durationMs > 0,
                    modifier = Modifier.testTag("phone_music_seek"))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(musicTime(dragging?.let { (it * state.durationMs.toDouble()).toLong() } ?: state.positionMs),
                        style = MaterialTheme.typography.labelSmall)
                    Text(if (state.durationMs > 0) musicTime(state.durationMs) else "—", style = MaterialTheme.typography.labelSmall)
                }
            } else if (state.durationMs > 0) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(enabled = state.hasPrevious, onClick = controls.previous) { Icon(Icons.Default.SkipPrevious, "Previous track") }
                FilledIconButton(onClick = controls.toggle, modifier = Modifier.size(52.dp)) {
                    Icon(if (state.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                        if (state.playing) "Pause playback" else "Play")
                }
                IconButton(enabled = state.hasNext, onClick = controls.next) { Icon(Icons.Default.SkipNext, "Next track") }
            }
            if (!compact) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically) {
                IconToggleButton(checked = state.shuffle, onCheckedChange = { controls.shuffle() }) {
                    Icon(Icons.Default.Shuffle, if (state.shuffle) "Turn shuffle off" else "Turn shuffle on",
                        tint = if (state.shuffle) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val repeatLabel = when (state.repeatMode) {
                    Player.REPEAT_MODE_ALL -> "Repeat all"
                    Player.REPEAT_MODE_ONE -> "Repeat one"
                    else -> "Repeat off"
                }
                IconButton(onClick = controls.repeat) {
                    Icon(if (state.repeatMode == Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                        "$repeatLabel; change repeat mode",
                        tint = if (state.repeatMode != Player.REPEAT_MODE_OFF) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = controls.stop) { Icon(Icons.Default.Stop, "Stop playback") }
            }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

/** UI stays provider-independent at the action boundary. The current implementation is local only. */
@Composable
internal fun PhoneMusicPage(
    config: PhoneMusicConfig, state: LocalPlaybackState, onChange: (PhoneMusicConfig) -> Unit,
    onPlay: (List<LocalAudioTrack>, String?, Boolean) -> String?,
    controls: LocalPlaybackActions
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(config)
    var playlistId by rememberSaveable { mutableStateOf<String?>(null) }
    var importTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var relinkTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var editName by rememberSaveable { mutableStateOf<String?>(null) }
    var draftName by rememberSaveable { mutableStateOf("") }
    var manage by rememberSaveable { mutableStateOf(false) }
    var addExisting by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var pendingRemove by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = config.playlists.find { it.id == playlistId }
    val queue = config.queue(selected?.id)
    val track = config.tracks.find { state.mediaId?.substringAfter(':') == it.id }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty() && !busy) {
            val target = importTarget
            busy = true
            scope.launch {
                try {
                    val imported = importPhoneMusic(context, uris)
                    val before = latest
                    val next = before.importTracks(target, imported.tracks)
                    onChange(next)
                    val added = next.tracks.size - before.tracks.size
                    val membershipAdded = if (target == null) 0 else next.queue(target).size - before.queue(target).size
                    notice = buildList {
                        if (added > 0) add("Added $added new tracks.")
                        if (membershipAdded > 0) add("Added $membershipAdded tracks to this playlist.")
                        if (imported.skipped > 0) add("${imported.skipped} files could not be opened.")
                        if (isEmpty()) add("These tracks are already in your library or playlist.")
                    }.joinToString(" ")
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { notice = "The files could not be imported. Try selecting them again." }
                finally { busy = false }
            }
        }
    }
    val relinkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = relinkTarget
        relinkTarget = null
        if (id != null && uri != null && !busy) {
            busy = true
            scope.launch {
                try {
                    val file = importPhoneMusic(context, listOf(uri)).tracks.singleOrNull()
                        ?: error("The selected file could not be opened. Choose an accessible audio file.")
                    onChange(latest.relinkTrack(id, file.uri))
                    notice = "Audio file linked. Select the track to play it."
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { notice = e.message ?: "Could not link the selected file." }
                finally { busy = false }
            }
        }
    }
    fun play(id: String?, shuffle: Boolean) { notice = onPlay(queue, id, shuffle) }
    fun select(id: String?) {
        playlistId = id; manage = false; addExisting = false; confirmDelete = false; pendingRemove = null
    }

    LazyColumn(Modifier.fillMaxSize().testTag("phone_music_page"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item("now") {
            if (state.activeHere) LocalNowPlayingCard(state, track, controls)
            else Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Default.MusicNote, null, modifier = Modifier.size(36.dp))
                    Text("Your soundtrack", style = MaterialTheme.typography.headlineSmall)
                    Text(if (state.playingElsewhere) "Another world’s soundtrack is playing. Use Android media controls or start a playlist here."
                        else "Add your own audio files. Music can keep playing when you return to the story.",
                        style = MaterialTheme.typography.bodyMedium)
                    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        item("playlists") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Playlists", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                TextButton(enabled = !busy && config.playlists.size < PhoneMusicStore.MAX_PLAYLISTS,
                    onClick = { editName = ""; draftName = "" },
                    modifier = Modifier.testTag("phone_music_create_playlist")) { Text("New playlist") }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item("all") { FilterChip(selected = selected == null, onClick = { select(null) }, enabled = !busy,
                    label = { Text("All tracks") }, modifier = Modifier.testTag("phone_music_all_tracks")) }
                items(config.playlists, key = { it.id }) { list ->
                    FilterChip(selected = selected?.id == list.id, onClick = { select(list.id) }, enabled = !busy,
                        label = { Text(list.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.widthIn(max = 180.dp).testTag("phone_music_playlist_${list.id}"))
                }
            }
        }
        if (editName != null) item("editName") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = draftName, onValueChange = { draftName = it.take(100) },
                    singleLine = true, label = { Text("Playlist name") }, modifier = Modifier.fillMaxWidth()
                        .testTag("phone_music_playlist_name"))
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = { editName = null }) { Text("Cancel") }
                    TextButton(enabled = draftName.isNotBlank(), onClick = {
                        val id = editName
                        val next = if (id.isNullOrEmpty()) config.createPlaylist(draftName)
                            else config.renamePlaylist(id, draftName)
                        if (id.isNullOrEmpty() && next.playlists.size > config.playlists.size) select(next.playlists.last().id)
                        onChange(next); editName = null
                    }, modifier = Modifier.testTag("phone_music_save_playlist")) { Text("Save") }
                }
            }
        }
        item("queueControls") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(selected?.name ?: "All tracks", style = MaterialTheme.typography.titleLarge)
                        Text("${queue.size} tracks", style = MaterialTheme.typography.labelMedium)
                    }
                    IconButton(enabled = !busy, onClick = { manage = !manage },
                        modifier = Modifier.testTag("phone_music_manage")) {
                        Icon(Icons.Default.MoreVert, if (manage) "Close track management" else "Manage playlist")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = state.connected && queue.isNotEmpty() && !busy, onClick = { play(null, false) },
                        modifier = Modifier.weight(1f).testTag("phone_music_play_all")) {
                        Icon(Icons.Default.PlayArrow, null); Spacer(Modifier.width(4.dp)); Text("Play")
                    }
                    OutlinedButton(enabled = state.connected && queue.isNotEmpty() && !busy, onClick = { play(null, true) },
                        modifier = Modifier.weight(1f).testTag("phone_music_shuffle_all")) {
                        Icon(Icons.Default.Shuffle, null); Spacer(Modifier.width(4.dp)); Text("Shuffle")
                    }
                }
                OutlinedButton(enabled = !busy && config.tracks.size < PhoneMusicStore.MAX_TRACKS,
                    onClick = { importTarget = selected?.id; picker.launch(arrayOf("audio/*")) },
                    modifier = Modifier.fillMaxWidth().testTag("phone_music_import_files")) {
                    Icon(Icons.Default.Add, null); Spacer(Modifier.width(6.dp)); Text("Add audio files")
                }
                if (busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("Reading selected audio files…") }
                notice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (selected != null && manage) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(enabled = !busy, onClick = { addExisting = !addExisting }) {
                            Text(if (addExisting) "Done adding" else "Add from library")
                        }
                        TextButton(enabled = !busy, onClick = { editName = selected.id; draftName = selected.name }) { Text("Rename") }
                        TextButton(enabled = !busy, onClick = { confirmDelete = true }) { Text("Delete") }
                    }
                    if (confirmDelete) Column {
                        Text("Delete this playlist? The audio files and library will be kept.")
                        Row {
                            TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
                            TextButton(onClick = {
                                onChange(config.copy(playlists = config.playlists.filterNot { it.id == selected.id }))
                                select(null)
                            }) { Text("Delete playlist") }
                        }
                    }
                }
            }
        }
        if (addExisting && selected != null) {
            val available = config.tracks.filterNot { it.id in selected.trackIds }
            if (available.isEmpty()) item("nothingToAdd") { Text("All library tracks are already in this playlist.") }
            items(available, key = { "add:" + it.id }) { song ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(song.title, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { onChange(config.importTracks(selected.id, listOf(song))) }, enabled = !busy) {
                        Text("Add")
                    }
                }
            }
        } else {
            if (queue.isEmpty()) item("empty") { Text("No tracks here yet. Choose audio files to build your soundtrack.") }
            items(queue, key = { it.id }) { song ->
                val index = queue.indexOfFirst { it.id == song.id }
                val missingSource = song.uri.isEmpty()
                Column {
                    Row(Modifier.fillMaxWidth().clickable(enabled = state.connected && !busy && !manage && !missingSource) { play(song.id, false) }
                        .padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(if (state.activeHere && state.mediaId?.substringAfter(':') == song.id)
                            Icons.Default.Equalizer else Icons.Default.MusicNote, null,
                            tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f)) {
                            Text(song.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(if (missingSource) "Audio source needs relinking" else song.artist.ifBlank { "Local audio" },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (song.durationMs > 0) Text(musicTime(song.durationMs), style = MaterialTheme.typography.labelSmall)
                    }
                    if (manage || missingSource) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(enabled = !busy, onClick = {
                                relinkTarget = song.id
                                relinkPicker.launch(arrayOf("audio/*"))
                            }) { Text("Relink file") }
                            if (!manage) return@Row
                            IconButton(enabled = !busy && index > 0, onClick = { onChange(config.move(selected?.id, song.id, -1)) }) {
                                Icon(Icons.Default.KeyboardArrowUp, "Move ${song.title} up")
                            }
                            IconButton(enabled = !busy && index < queue.lastIndex, onClick = { onChange(config.move(selected?.id, song.id, 1)) }) {
                                Icon(Icons.Default.KeyboardArrowDown, "Move ${song.title} down")
                            }
                            IconButton(enabled = !busy, onClick = { pendingRemove = song.id }) {
                                Icon(Icons.Default.Delete, "Remove ${song.title}")
                            }
                        }
                        if (pendingRemove == song.id) Column {
                            Text(if (selected == null) "Remove from this world’s library and playlists? The original file stays on your device."
                                else "Remove from this playlist only?")
                            Row {
                                TextButton(onClick = { pendingRemove = null }) { Text("Cancel") }
                                TextButton(onClick = {
                                    onChange(config.removeTrack(selected?.id, song.id)); pendingRemove = null
                                }, modifier = Modifier.testTag("phone_music_confirm_remove")) { Text("Remove") }
                            }
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
        item("footer") {
            Text("Only files you choose are accessible. No streaming accounts, notification access, or AI calls.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
