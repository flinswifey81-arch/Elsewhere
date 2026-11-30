package com.example.phone

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService

/**
 * Android requires an enabled notification listener to discover other apps' media sessions.
 * This service intentionally has no notification callbacks, notification reads or background work.
 * All session queries happen only from the visible, opted-in Phone UI.
 */
class PhoneMediaAccessService : NotificationListenerService()

internal enum class PhoneTransport(val action: Long) {
    PLAY(PlaybackState.ACTION_PLAY), PAUSE(PlaybackState.ACTION_PAUSE),
    PREVIOUS(PlaybackState.ACTION_SKIP_TO_PREVIOUS), NEXT(PlaybackState.ACTION_SKIP_TO_NEXT)
}

internal data class PhoneMediaSource(val packageName: String, val label: String)

internal data class PhoneNowPlaying(
    val source: PhoneMediaSource,
    val token: MediaSession.Token,
    val title: String,
    val artist: String,
    val playing: Boolean,
    val actions: Long
) {
    fun supports(command: PhoneTransport): Boolean = (actions and command.action) != 0L ||
        ((command == PhoneTransport.PLAY || command == PhoneTransport.PAUSE) &&
            (actions and PlaybackState.ACTION_PLAY_PAUSE) != 0L)
}

internal data class PhoneMediaState(
    val granted: Boolean = false,
    val sources: List<PhoneMediaSource> = emptyList(),
    val nowPlaying: PhoneNowPlaying? = null
)

/** No provider SDK. Keep metadata in transient memory and re-check access on every command. */
internal class PhoneMediaBridge(context: Context) {
    private val app = context.applicationContext
    private val listener = ComponentName(app, PhoneMediaAccessService::class.java)

    fun granted(): Boolean = runCatching {
        app.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(listener)
    }.getOrDefault(false)

    private fun sessions(): List<MediaController> {
        if (!granted()) return emptyList()
        return runCatching {
            app.getSystemService(MediaSessionManager::class.java).getActiveSessions(listener)
        }.getOrDefault(emptyList())
    }

    private fun source(packageName: String): PhoneMediaSource {
        val label = runCatching {
            val pm = app.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
        }.getOrDefault(packageName)
        return PhoneMediaSource(packageName, label.take(100))
    }

    fun snapshot(config: PhoneMusicConfig): PhoneMediaState {
        if (!config.visible || !config.controlsEnabled) return PhoneMediaState()
        if (!granted()) return PhoneMediaState()
        val controllers = sessions()
        val sources = controllers.map { it.packageName }.distinct().map(::source)
        // Never read track metadata from a source the user has not selected.
        val candidates = controllers.filter { it.packageName == config.sourcePackage }
        val controller = candidates.firstOrNull {
            runCatching { it.playbackState?.state == PlaybackState.STATE_PLAYING }.getOrDefault(false)
        } ?: candidates.firstOrNull()
        val now = controller?.let { c ->
            runCatching {
                val state = c.playbackState
                val metadata = c.metadata
                val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
                    ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                PhoneNowPlaying(
                    source(c.packageName), c.sessionToken, title?.take(250).orEmpty(),
                    metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.take(250).orEmpty(),
                    state?.state == PlaybackState.STATE_PLAYING, state?.actions ?: 0L
                )
            }.getOrNull()
        }
        return if (granted()) PhoneMediaState(true, sources, now) else PhoneMediaState()
    }

    fun send(config: PhoneMusicConfig, expected: PhoneNowPlaying, command: PhoneTransport): Boolean {
        if (!config.visible || !config.controlsEnabled || config.sourcePackage != expected.source.packageName ||
            !expected.supports(command) || !granted()) return false
        return runCatching {
            // Don't accidentally send a command to a replacement session or another app.
            val controller = sessions().firstOrNull {
                it.packageName == config.sourcePackage && it.sessionToken == expected.token
            } ?: return false
            val flags = controller.playbackState?.actions ?: 0L
            if (!expected.copy(actions = flags).supports(command) || !granted()) return false
            when (command) {
                PhoneTransport.PLAY -> controller.transportControls.play()
                PhoneTransport.PAUSE -> controller.transportControls.pause()
                PhoneTransport.PREVIOUS -> controller.transportControls.skipToPrevious()
                PhoneTransport.NEXT -> controller.transportControls.skipToNext()
            }
            true
        }.getOrDefault(false)
    }
}
