package com.example.phone

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ContentDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * Owns playback independently of the Phone composable. System/BT transport controls work
 * through the media session. Only this application can supply a playback queue, and
 * only user-granted content URIs are accepted. No network audio source is installed.
 */
@OptIn(markerClass = [UnstableApi::class])
class PhoneLocalPlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private val handler = Handler(Looper.getMainLooper())
    private val sourceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val journal by lazy { PhoneMusicPlaybackJournal(this) }
    private val musicStore by lazy { PhoneMusicStore(this) }
    private val positionTick = object : Runnable {
        override fun run() {
            val player = session?.player ?: return
            if (player.isPlaying) checkpoint(player)
            handler.postDelayed(this, 5_000)
        }
    }

    private fun checkpoint(player: Player) {
        val now = player.currentMediaItem?.mediaId ?: return
        val scope = now.substringBefore(':')
        val prefix = "$scope:"
        if (!musicStore.containsHashedScope(scope)) return
        val items = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        if (items.isEmpty() || items.any { !it.startsWith(prefix) }) return
        runCatching {
            journal.writeHashed(scope, MusicPlaybackCheckpoint(items.map { it.removePrefix(prefix) },
                now.removePrefix(prefix), player.currentPosition.coerceAtLeast(0),
                player.shuffleModeEnabled, player.repeatMode))
        }
    }

    private fun refreshSources(player: Player?) {
        val previous = musicPlaybackSources
        val next = player?.let { p ->
            (0 until p.mediaItemCount).mapNotNullTo(hashSetOf()) { p.getMediaItemAt(it).localConfiguration?.uri }
        }.orEmpty()
        musicPlaybackSources = next
        val released = (previous - next).flatMapTo(hashSetOf()) { listOfNotNull(it, localMusicTreeFor(it)) }
        if (released.isNotEmpty()) sourceScope.launch {
            cleanMusicGrants(applicationContext, PhoneMusicStore(applicationContext), released)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DataSource.Factory { ContentDataSource(this) }))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_TIMELINE_CHANGED)) refreshSources(player)
                if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED)) checkpoint(player)
            }
        })
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, com.example.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, player).setSessionActivity(open)
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo):
                    MediaSession.ConnectionResult {
                    if (controller.packageName == packageName) return super.onConnect(session, controller)
                    if (!controller.isTrusted) return MediaSession.ConnectionResult.reject()
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailablePlayerCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                            .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                            .remove(Player.COMMAND_SET_MEDIA_ITEM).build())
                        .build()
                }

                override fun onAddMediaItems(session: MediaSession, controller: MediaSession.ControllerInfo,
                    mediaItems: List<MediaItem>): ListenableFuture<List<MediaItem>> {
                    fun denied(): ListenableFuture<List<MediaItem>> =
                        Futures.immediateFailedFuture(SecurityException("Only selected local audio files may be played"))
                    if (controller.packageName != packageName || mediaItems.size > PhoneMusicStore.MAX_TRACKS) return denied()
                    val grants = localMusicReadGrants(this@PhoneLocalPlaybackService)
                    if (mediaItems.any { item ->
                            item.localConfiguration?.uri?.let { hasLocalMusicGrant(it, grants) } != true
                        }) return denied()
                    return Futures.immediateFuture(mediaItems)
                }
            }).build()
        handler.postDelayed(positionTick, 5_000)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        session.takeIf { controllerInfo.packageName == packageName || controllerInfo.isTrusted }

    override fun onDestroy() {
        handler.removeCallbacks(positionTick)
        session?.let {
            checkpoint(it.player)
            it.player.release()
            it.release()
        }
        session = null
        // On a future removal the saved catalog is the authority, never a dead player lease.
        musicPlaybackSources = emptySet()
        sourceScope.cancel()
        super.onDestroy()
    }
}

internal data class LocalPlaybackState(
    val connected: Boolean = false,
    val activeHere: Boolean = false,
    val playingElsewhere: Boolean = false,
    val mediaId: String? = null,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val shuffle: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val canSeek: Boolean = false,
    val hasNext: Boolean = false,
    val hasPrevious: Boolean = false,
    val error: String? = null
)

internal fun localMediaItems(worldId: String, tracks: List<LocalAudioTrack>): List<MediaItem> =
    tracks.map { track ->
        MediaItem.Builder().setMediaId(localMusicScope(worldId) + track.id)
            .setUri(android.net.Uri.parse(track.uri))
            .setMediaMetadata(MediaMetadata.Builder().setTitle(track.title)
                .setArtist(track.artist).setAlbumTitle(track.album).build())
            .build()
    }

/** The UI owns this controller, never the player or service. Closing the Phone does not stop playback. */
internal class LocalPlaybackHandle(private val context: Context) {
    var controller by mutableStateOf<MediaController?>(null)
        private set
    var connectionError by mutableStateOf<String?>(null)
        private set
    private val journal = PhoneMusicPlaybackJournal(context)

    /** Rehydrate only an empty controller, paused; never replace another world's active queue. */
    suspend fun recoverPaused(worldId: String) {
        val c = controller?.takeIf { it.isConnected && it.mediaItemCount == 0 } ?: return
        val recovery = withContext(Dispatchers.IO) {
            val grants = localMusicReadGrants(context)
            journal.read(worldId)?.recover(PhoneMusicStore(context).read(worldId)) {
                readableLocalMusicSource(context, Uri.parse(it.uri), grants)
            }
        } ?: return
        if (controller !== c || !c.isConnected || c.mediaItemCount != 0) return
        runCatching {
            c.pause()
            c.setMediaItems(localMediaItems(worldId, recovery.tracks), recovery.index, recovery.positionMs)
            c.shuffleModeEnabled = recovery.shuffle
            c.repeatMode = recovery.repeatMode
            c.prepare()
        }
    }

    fun attach(value: MediaController?) { controller = value; connectionError = null }
    fun fail() { controller = null; connectionError = "The local player could not connect. Reopen Music to retry." }

    fun snapshot(worldId: String?): LocalPlaybackState {
        val c = controller ?: return LocalPlaybackState(error = connectionError)
        if (!c.isConnected) return LocalPlaybackState(error = "The player disconnected. Reopen Music to retry.")
        val id = c.currentMediaItem?.mediaId
        val here = worldId != null && id?.startsWith(localMusicScope(worldId)) == true
        if (!here) return LocalPlaybackState(connected = true,
            playingElsewhere = id != null && (c.isPlaying || c.playWhenReady))
        return LocalPlaybackState(connected = true, activeHere = true, mediaId = id,
            title = c.mediaMetadata.title?.toString().orEmpty(), artist = c.mediaMetadata.artist?.toString().orEmpty(),
            album = c.mediaMetadata.albumTitle?.toString().orEmpty(),
            positionMs = c.currentPosition.coerceAtLeast(0), durationMs = c.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0,
            playing = c.playWhenReady && c.playbackState != Player.STATE_ENDED && c.playerError == null,
            buffering = c.playbackState == Player.STATE_BUFFERING,
            shuffle = c.shuffleModeEnabled, repeatMode = c.repeatMode,
            canSeek = c.isCurrentMediaItemSeekable, hasNext = c.hasNextMediaItem(),
            hasPrevious = c.hasPreviousMediaItem() || c.currentPosition > 0,
            error = c.playerError?.let { "This track could not be played. Use Manage playlist to relink its file." })
    }

    fun playQueue(worldId: String, queue: List<LocalAudioTrack>, startId: String?, shuffle: Boolean): String? {
        val c = controller?.takeIf { it.isConnected } ?: return "Music is still connecting."
        if (queue.isEmpty()) return "Add audio files first."
        val grants = localMusicReadGrants(context)
        val valid = queue.filter { hasLocalMusicGrant(Uri.parse(it.uri), grants) }
        if (valid.isEmpty()) return "These files are unavailable. Use Manage playlist to relink them."
        if (startId != null && valid.none { it.id == startId }) return "This file is unavailable. Use Manage playlist to relink it."
        val index = if (shuffle && startId == null) Random.nextInt(valid.size)
            else valid.indexOfFirst { it.id == startId }.coerceAtLeast(0)
        return try {
            c.setMediaItems(localMediaItems(worldId, valid), index, 0)
            c.shuffleModeEnabled = shuffle
            c.repeatMode = Player.REPEAT_MODE_OFF
            c.prepare()
            c.play()
            if (valid.size != queue.size) "${queue.size - valid.size} unavailable files were skipped." else null
        } catch (_: Exception) {
            "Unable to start this playlist."
        }
    }

    private inline fun inWorld(worldId: String, action: (MediaController) -> Unit) {
        val c = controller?.takeIf { it.isConnected &&
            it.currentMediaItem?.mediaId?.startsWith(localMusicScope(worldId)) == true } ?: return
        runCatching { action(c) }
    }
    fun toggle(worldId: String) = inWorld(worldId) { c ->
        when {
            c.playerError != null -> { c.prepare(); c.play() }
            c.playbackState == Player.STATE_ENDED -> { c.seekToDefaultPosition(); c.play() }
            c.playWhenReady -> c.pause()
            else -> c.play()
        }
    }
    fun previous(worldId: String) = inWorld(worldId) { it.seekToPrevious() }
    fun next(worldId: String) = inWorld(worldId) { it.seekToNextMediaItem() }
    fun seek(worldId: String, ms: Long) = inWorld(worldId) {
        if (it.isCurrentMediaItemSeekable && it.duration > 0) it.seekTo(ms.coerceIn(0, it.duration))
    }
    fun shuffle(worldId: String) = inWorld(worldId) { it.shuffleModeEnabled = !it.shuffleModeEnabled }
    fun repeat(worldId: String) = inWorld(worldId) {
        it.repeatMode = when (it.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }
    fun stop(worldId: String) = inWorld(worldId) { it.stop(); it.clearMediaItems(); journal.clear(worldId) }
}

@Composable
internal fun rememberLocalPlayback(enabled: Boolean): LocalPlaybackHandle {
    val context = LocalContext.current.applicationContext
    val handle = remember(context) { LocalPlaybackHandle(context) }
    DisposableEffect(context, enabled) {
        if (!enabled) {
            handle.attach(null)
            onDispose { }
        } else {
            val future = MediaController.Builder(context,
                SessionToken(context, ComponentName(context, PhoneLocalPlaybackService::class.java))).buildAsync()
            var disposed = false
            future.addListener({
                if (!disposed) {
                    try { handle.attach(future.get()) } catch (_: Exception) { handle.fail() }
                }
            }, ContextCompat.getMainExecutor(context))
            onDispose {
                disposed = true
                handle.attach(null)
                MediaController.releaseFuture(future)
            }
        }
    }
    return handle
}

@Composable
internal fun rememberLocalPlaybackState(handle: LocalPlaybackHandle, worldId: String?, active: Boolean): LocalPlaybackState {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val controller = handle.controller
    val error = handle.connectionError
    val state by produceState(LocalPlaybackState(), handle, controller, error, worldId, active, lifecycle) {
        value = if (active) handle.snapshot(worldId) else LocalPlaybackState()
        if (!active || controller == null) return@produceState
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (worldId != null) handle.recoverPaused(worldId)
            val listener = object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) { value = handle.snapshot(worldId) }
            }
            controller.addListener(listener)
            try {
                while (true) {
                    value = handle.snapshot(worldId)
                    delay(500)
                }
            } finally { controller.removeListener(listener) }
        }
    }
    return if (active && controller != null &&
        state.mediaId?.let { worldId != null && it.startsWith(localMusicScope(worldId)) } != false) state
        else if (active && controller == null) LocalPlaybackState(error = error) else LocalPlaybackState()
}
