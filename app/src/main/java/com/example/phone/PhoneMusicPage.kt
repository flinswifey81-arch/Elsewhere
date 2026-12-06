package com.example.phone

import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
private fun TrackArtwork(track: LocalAudioTrack?, size: androidx.compose.ui.unit.Dp, cover: String? = null) {
    val context = LocalContext.current.applicationContext
    val art by produceState<ImageBitmap?>(null, context, track?.uri, cover) {
        value = null
        if (cover != null) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    PhoneMusicStore.validateCover(cover)
                    val bytes = Base64.decode(cover, Base64.NO_WRAP)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                }.getOrNull()
            }
            if (value != null) return@produceState
        }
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
            if (image != null) Image(image, contentDescription = if (cover == null) "Album artwork" else "Playlist cover",
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Icon(Icons.Default.MusicNote, null, modifier = Modifier.size(size / 2))
        }
    }
}

@Composable
internal fun LocalNowPlayingCard(
    state: LocalPlaybackState, track: LocalAudioTrack?, controls: LocalPlaybackActions,
    compact: Boolean = false, onOpen: (() -> Unit)? = null, expanded: Boolean = false
) {
    if (!state.activeHere) return
    var dragging by remember(state.mediaId) { mutableStateOf<Float?>(null) }
    val progress = if (state.durationMs > 0) (state.positionMs.toDouble() / state.durationMs).toFloat().coerceIn(0f, 1f) else 0f
    Surface(Modifier.fillMaxWidth().testTag("phone_music_now_playing"),
        shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (expanded) BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                TrackArtwork(track, minOf(maxWidth, 360.dp))
            }
            Row(Modifier.fillMaxWidth().then(if (onOpen != null) Modifier.clickable { onOpen() } else Modifier),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!expanded) TrackArtwork(track, if (compact) 60.dp else 84.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(if (state.buffering) "Buffering" else "Now playing", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary)
                    Text(state.title.ifBlank { track?.title ?: "Audio track" },
                        style = if (expanded) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleMedium,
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

@Composable
private fun PhoneMusicNowPlaying(
    state: LocalPlaybackState, track: LocalAudioTrack?, controls: LocalPlaybackActions,
    onClose: () -> Unit, onRelink: (() -> Unit)?
) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().testTag("phone_music_full_player"), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to Music") }
                    Text("Now Playing", style = MaterialTheme.typography.titleLarge)
                }
                if (state.activeHere) LocalNowPlayingCard(state, track, controls, expanded = true)
                else Text("No track is playing.")
                if (state.error != null && onRelink != null) TextButton(onClick = onRelink) {
                    Text("Relink current track")
                }
            }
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
    var coverTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var fullPlayer by rememberSaveable { mutableStateOf(false) }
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
    fun importSelection(load: suspend () -> MusicImportResult) {
        if (!busy) {
            val target = importTarget
            importTarget = null
            busy = true
            scope.launch {
                try {
                    val imported = load()
                    val before = latest
                    val next = before.importTracks(target, imported.tracks)
                    onChange(next)
                    val added = next.tracks.size - before.tracks.size
                    val membershipAdded = if (target == null) 0 else next.queue(target).size - before.queue(target).size
                    notice = buildList {
                        if (added > 0) add("Added $added new tracks.")
                        if (membershipAdded > 0) add("Added $membershipAdded tracks to this playlist.")
                        if (imported.skipped > 0) add("${imported.skipped} audio files could not be opened.")
                        if (imported.scanLimited) add("This folder reached the scan limit. Choose a smaller folder for more files.")
                        else if (imported.tracks.isEmpty() && imported.skipped == 0) add("No supported audio files were found.")
                        if (isEmpty()) add("These tracks are already in your library or the library is full.")
                    }.joinToString(" ")
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { notice = e.message ?: "The audio could not be imported. Try selecting it again." }
                finally { busy = false }
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) importSelection { importPhoneMusic(context, uris) }
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) importSelection { importPhoneMusicFolder(context, uri) }
    }
    val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = coverTarget
        coverTarget = null
        if (uri != null && id != null && !busy) {
            busy = true
            scope.launch {
                try {
                    val cover = prepareMusicCover(context, uri)
                    onChange(latest.setPlaylistCover(id, cover))
                    notice = "Playlist cover saved."
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { notice = e.message ?: "The playlist cover could not be imported." }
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
    fun openRelink(id: String) {
        relinkTarget = id
        relinkPicker.launch(arrayOf("audio/*"))
    }
    fun play(id: String?, shuffle: Boolean) { notice = onPlay(queue, id, shuffle) }
    fun select(id: String?) {
        playlistId = id; manage = false; addExisting = false; confirmDelete = false; pendingRemove = null
    }

    if (fullPlayer) PhoneMusicNowPlaying(state, track, controls, onClose = { fullPlayer = false },
        onRelink = track?.id?.let { id -> { fullPlayer = false; openRelink(id) } })

    LazyColumn(Modifier.fillMaxSize().testTag("phone_music_page"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item("now") {
            if (state.activeHere) Column {
                LocalNowPlayingCard(state, track, controls, compact = true, onOpen = { fullPlayer = true })
                TextButton(onClick = { fullPlayer = true }, modifier = Modifier
                    .align(Alignment.End).testTag("phone_music_open_player")) {
                    Text("Open Now Playing")
                }
            } else Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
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
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (selected != null) TrackArtwork(null, 52.dp, selected.coverJpeg)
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
                OutlinedButton(enabled = !busy && config.tracks.size < PhoneMusicStore.MAX_TRACKS,
                    onClick = { importTarget = selected?.id; folderPicker.launch(null) },
                    modifier = Modifier.fillMaxWidth().testTag("phone_music_import_folder")) {
                    Icon(Icons.Default.Folder, null); Spacer(Modifier.width(6.dp)); Text("Add audio folder")
                }
                if (busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("Reading selected files…") }
                notice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (selected != null && manage) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(enabled = !busy, onClick = { addExisting = !addExisting }) {
                            Text(if (addExisting) "Done adding" else "Add from library")
                        }
                        TextButton(enabled = !busy, onClick = { editName = selected.id; draftName = selected.name }) { Text("Rename") }
                        TextButton(enabled = !busy, onClick = { confirmDelete = true }) { Text("Delete") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(enabled = !busy, onClick = {
                            coverTarget = selected.id; coverPicker.launch(arrayOf("image/*"))
                        }, modifier = Modifier.testTag("phone_music_choose_cover")) { Text("Choose cover") }
                        if (selected.coverJpeg != null) TextButton(enabled = !busy,
                            onClick = { onChange(latest.setPlaylistCover(selected.id, null)) },
                            modifier = Modifier.testTag("phone_music_reset_cover")) { Text("Reset cover") }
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
                val missingSource by produceState(song.uri.isEmpty(), song.uri) {
                    value = song.uri.isEmpty() || withContext(Dispatchers.IO) {
                        !readableLocalMusicSource(context, Uri.parse(song.uri))
                    }
                }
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
                            TextButton(enabled = !busy, onClick = { openRelink(song.id) }) { Text("Relink file") }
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
