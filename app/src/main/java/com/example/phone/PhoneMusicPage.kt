package com.example.phone

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

internal fun openPhonePlaylist(context: Context, url: String): Boolean {
    val safe = validatedPlaylistLink(url) ?: return false
    return runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safe)))
        true
    }.getOrDefault(false)
}

internal fun openPhoneMediaAccessSettings(context: Context): Boolean = runCatching {
    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    true
}.getOrDefault(false)

/** Refresh only while the phone's Music screen/launcher is foregrounded and opted in. */
@Composable
internal fun rememberPhoneMediaState(
    bridge: PhoneMediaBridge, worldId: String?, config: PhoneMusicConfig, active: Boolean
): PhoneMediaState {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by produceState(PhoneMediaState(), bridge, worldId, config, active, lifecycle) {
        value = PhoneMediaState()
        if (worldId == null || !active || !config.visible || !config.controlsEnabled) return@produceState
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                while (true) {
                    value = bridge.snapshot(config)
                    delay(1500)
                }
            } finally {
                value = PhoneMediaState()
            }
        }
    }
    // Never render an old source on a disabled or newly selected connection.
    return if (active && config.visible && config.controlsEnabled) {
        state.copy(nowPlaying = state.nowPlaying?.takeIf { it.source.packageName == config.sourcePackage })
    } else PhoneMediaState()
}

@Composable
internal fun PhoneNowPlayingCard(
    now: PhoneNowPlaying,
    onTransport: (PhoneNowPlaying, PhoneTransport) -> Boolean,
    modifier: Modifier = Modifier
) {
    var error by remember(now.token) { mutableStateOf(false) }
    val playAction = if (now.playing) PhoneTransport.PAUSE else PhoneTransport.PLAY
    fun send(command: PhoneTransport) { error = !onTransport(now, command) }
    Surface(modifier = modifier.fillMaxWidth().testTag("phone_music_now_playing"),
        color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(58.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.MusicNote, contentDescription = null, modifier = Modifier.size(30.dp))
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("Now playing · " + now.source.label, style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(now.title.ifBlank { "Track unavailable" }, style = MaterialTheme.typography.titleMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (now.artist.isNotBlank()) Text(now.artist, style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(enabled = now.supports(PhoneTransport.PREVIOUS), onClick = { send(PhoneTransport.PREVIOUS) }) {
                    Icon(Icons.Default.SkipPrevious, "Previous track")
                }
                FilledIconButton(enabled = now.supports(playAction), onClick = { send(playAction) }) {
                    Icon(if (now.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                        if (now.playing) "Pause playback" else "Play")
                }
                IconButton(enabled = now.supports(PhoneTransport.NEXT), onClick = { send(PhoneTransport.NEXT) }) {
                    Icon(Icons.Default.SkipNext, "Next track")
                }
            }
            if (error) Text("This playback session changed or no longer accepts that command.",
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun PhoneMusicPage(
    config: PhoneMusicConfig,
    media: PhoneMediaState,
    onChange: (PhoneMusicConfig) -> Unit,
    onOpenPlaylist: (String) -> Boolean,
    onOpenMediaSettings: () -> Boolean,
    onTransport: (PhoneNowPlaying, PhoneTransport) -> Boolean
) {
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    fun edit(playlist: PhonePlaylist?) {
        editing = playlist?.id ?: ""
        name = playlist?.name.orEmpty()
        url = playlist?.url.orEmpty()
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(horizontal = 16.dp, vertical = 12.dp).testTag("phone_music_page"),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Music", style = MaterialTheme.typography.headlineLarge)
        Text("Soundtrack", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        media.nowPlaying?.let { PhoneNowPlayingCard(it, onTransport) }
        if (media.nowPlaying == null) Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.MusicNote, contentDescription = null, modifier = Modifier.size(34.dp))
                Text("Nothing connected", style = MaterialTheme.typography.titleMedium)
                Text("Open a playlist in your music app. Playback stays in that app when you return to your story.",
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Playlists", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            TextButton(enabled = config.playlists.size < PhoneMusicStore.MAX_PLAYLISTS,
                onClick = { edit(null) }, modifier = Modifier.testTag("phone_music_add_playlist")) {
                Text("Add playlist")
            }
        }
        if (config.playlists.isEmpty()) Text("Save a playlist link for this world, or for this standalone story.",
            style = MaterialTheme.typography.bodyMedium)
        config.playlists.forEach { playlist ->
            Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Default.MusicNote, contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                        Column(Modifier.weight(1f)) {
                            Text(playlist.name, style = MaterialTheme.typography.titleMedium,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(runCatching { Uri.parse(playlist.url).host }.getOrNull().orEmpty(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { edit(playlist) }) { Text("Edit") }
                        TextButton(onClick = { deleting = playlist.id }) { Text("Remove") }
                        TextButton(onClick = {
                            notice = if (onOpenPlaylist(playlist.url)) null else "No app could open that playlist link."
                        }, modifier = Modifier.testTag("phone_music_open_${playlist.id}")) { Text("Open") }
                    }
                }
            }
        }
        HorizontalDivider()
        Text("Playback connection", style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Android media controls")
                Text("Optional. Choose an active music app below.", style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = config.controlsEnabled, onCheckedChange = {
                onChange(config.copy(controlsEnabled = it, sourcePackage = if (it) config.sourcePackage else null))
            }, modifier = Modifier.testTag("phone_music_enable_controls"))
        }
        Text("Android requires notification access to find other apps' media sessions. This is broad system access; Phone Lab does not read, save or send notification contents. You can revoke it at any time. Music is not story context.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = {
            notice = if (onOpenMediaSettings()) null else "Android notification access settings could not be opened."
        }, modifier = Modifier.testTag("phone_music_access_settings")) {
            Text("Manage Android notification access")
        }
        if (config.controlsEnabled) {
            if (!media.granted) Text("Notification access has not been granted.", style = MaterialTheme.typography.bodyMedium)
            else {
                Text("Choose a playback source", style = MaterialTheme.typography.titleSmall)
                if (media.sources.isEmpty()) Text("Start music in your player, then return here.", style = MaterialTheme.typography.bodyMedium)
                media.sources.forEach { source ->
                    val selected = config.sourcePackage == source.packageName
                    FilterChip(selected = selected, onClick = { onChange(config.copy(sourcePackage = source.packageName)) },
                        label = { Text(source.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.testTag("phone_music_source_${source.packageName}"))
                }
                if (config.sourcePackage != null) {
                    if (media.nowPlaying == null) Text("The selected app has no active playback session.",
                        style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { onChange(config.copy(sourcePackage = null)) }) { Text("Disconnect source") }
                }
            }
        }
        notice?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Spacer(Modifier.height(16.dp))
    }
    editing?.let { id ->
        val validName = name.trim().length in 1..100
        val validUrl = validatedPlaylistLink(url)
        AlertDialog(onDismissRequest = { editing = null },
            title = { Text(if (id.isEmpty()) "Add playlist" else "Edit playlist") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it.take(100) },
                        label = { Text("Playlist name") }, singleLine = true,
                        modifier = Modifier.testTag("phone_music_playlist_name"))
                    OutlinedTextField(value = url, onValueChange = { url = it.take(2048) },
                        label = { Text("HTTPS playlist link") }, singleLine = true,
                        modifier = Modifier.testTag("phone_music_playlist_url"),
                        isError = url.isNotBlank() && validUrl == null)
                    if (url.isNotBlank() && validUrl == null) Text("Paste a valid HTTPS share link.",
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(enabled = validName && validUrl != null &&
                    (if (id.isEmpty()) config.playlists.size < PhoneMusicStore.MAX_PLAYLISTS
                     else config.playlists.any { it.id == id }),
                    onClick = {
                        val item = newPhonePlaylist(name, url)
                        if (item != null) {
                            val next = if (id.isEmpty()) config.playlists + item
                                else config.playlists.map { if (it.id == id) item.copy(id = id) else it }
                            onChange(config.copy(playlists = next))
                            editing = null
                        }
                    }, modifier = Modifier.testTag("phone_music_save_playlist")) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } })
    }
    deleting?.let { id ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Remove playlist?") },
            text = { Text("Only the saved link is removed. Your music app's playlist is unchanged.") },
            confirmButton = { TextButton(onClick = {
                onChange(config.copy(playlists = config.playlists.filterNot { it.id == id }))
                deleting = null
            }, modifier = Modifier.testTag("phone_music_confirm_remove")) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } })
    }
}
