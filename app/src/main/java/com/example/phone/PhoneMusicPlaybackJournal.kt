package com.example.phone

import android.content.Context
import androidx.media3.common.Player
import org.json.JSONArray
import org.json.JSONObject

internal data class MusicPlaybackCheckpoint(
    val trackIds: List<String>, val currentId: String, val positionMs: Long,
    val shuffle: Boolean, val repeatMode: Int
) {
    internal fun recover(library: PhoneMusicConfig, readable: (LocalAudioTrack) -> Boolean): MusicQueueRecovery? {
        val byId = library.tracks.associateBy(LocalAudioTrack::id)
        val queue = trackIds.mapNotNull(byId::get).filter(readable)
        if (queue.isEmpty()) return null
        // Keep order even after some files were removed; never seek a different file to the old offset.
        val current = queue.indexOfFirst { it.id == currentId }
        val fallback = if (current >= 0) current else {
            val original = trackIds.indexOf(currentId)
            queue.indexOfFirst { trackIds.indexOf(it.id) > original }.coerceAtLeast(0)
        }
        val length = queue[fallback].durationMs.takeIf { it > 0 }
        return MusicQueueRecovery(queue, fallback,
            if (current < 0) 0L else length?.let { positionMs.coerceAtMost(it) } ?: positionMs,
            shuffle, repeatMode)
    }
}

internal data class MusicQueueRecovery(
    val tracks: List<LocalAudioTrack>, val index: Int, val positionMs: Long,
    val shuffle: Boolean, val repeatMode: Int
)

/** Device-only checkpoint. No audio paths, grants, or autostart intent are serialized. */
internal class PhoneMusicPlaybackJournal(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("phone_music_playback_v1", Context.MODE_PRIVATE)
    fun read(worldId: String): MusicPlaybackCheckpoint? = readHash(phoneMusicHash(worldId))
    private fun readHash(scope: String): MusicPlaybackCheckpoint? = runCatching {
        val obj = JSONObject(prefs.getString(scope, null) ?: return null)
        val rows = obj.getJSONArray("ids")
        require(rows.length() in 1..PhoneMusicStore.MAX_TRACKS)
        val value = MusicPlaybackCheckpoint(List(rows.length()) { rows.getString(it) }, obj.getString("current"),
            obj.getLong("position"), obj.getBoolean("shuffle"), obj.getInt("repeat"))
        validate(value)
        value
    }.getOrNull()

    fun writeHashed(scope: String, value: MusicPlaybackCheckpoint) {
        require(HASH.matches(scope))
        validate(value)
        // Positions can be checkpointed while playing. SharedPreferences.apply is nonblocking on Media3's looper.
        prefs.edit().putString(scope, JSONObject().put("ids", JSONArray(value.trackIds))
            .put("current", value.currentId).put("position", value.positionMs)
            .put("shuffle", value.shuffle).put("repeat", value.repeatMode).toString()).apply()
    }

    fun clear(worldId: String) { prefs.edit().remove(phoneMusicHash(worldId)).apply() }

    private fun validate(value: MusicPlaybackCheckpoint) {
        require(value.trackIds.size in 1..PhoneMusicStore.MAX_TRACKS && value.trackIds.distinct() == value.trackIds &&
            value.trackIds.all(HASH::matches) && value.currentId in value.trackIds &&
            value.positionMs in 0..(30L * 24 * 60 * 60 * 1000) &&
            value.repeatMode in Player.REPEAT_MODE_OFF..Player.REPEAT_MODE_ALL)
    }

    companion object { private val HASH = Regex("[a-f0-9]{64}") }
}
