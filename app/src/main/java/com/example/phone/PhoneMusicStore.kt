package com.example.phone

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.example.domain.repository.AppDataMaintenanceCoordinator
import com.example.domain.repository.AppDataRevision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

internal data class LocalAudioTrack(
    val id: String, val uri: String, val title: String,
    val artist: String = "", val album: String = "", val durationMs: Long = 0
)
internal data class LocalMusicPlaylist(val id: String, val name: String, val trackIds: List<String> = emptyList())

internal data class PhoneMusicConfig(
    val visible: Boolean = true,
    val tracks: List<LocalAudioTrack> = emptyList(),
    val playlists: List<LocalMusicPlaylist> = emptyList()
) {
    fun queue(playlistId: String?): List<LocalAudioTrack> {
        if (playlistId == null) return tracks
        val index = tracks.associateBy { it.id }
        return playlists.find { it.id == playlistId }?.trackIds.orEmpty().mapNotNull(index::get)
    }

    fun importTracks(playlistId: String?, additions: List<LocalAudioTrack>): PhoneMusicConfig {
        val byId = tracks.associateByTo(linkedMapOf()) { it.id }
        val byUri = tracks.filter { it.uri.isNotEmpty() }.associateByTo(linkedMapOf()) { it.uri }
        val resolved = additions.map { track ->
            if (track.uri.isEmpty()) return@map byId.getValue(track.id)
            byUri.getOrPut(track.uri) {
                val added = if (track.id !in byId) track else track.copy(id = phoneMusicHash(UUID.randomUUID().toString()))
                byId[added.id] = added
                added
            }
        }
        val all = byId.values.take(PhoneMusicStore.MAX_TRACKS)
        val allowed = all.mapTo(hashSetOf()) { it.id }
        return copy(tracks = all, playlists = playlists.map { list ->
            if (list.id != playlistId) list else list.copy(
                trackIds = (list.trackIds + resolved.map { it.id }).distinct().filter { it in allowed })
        })
    }

    fun relinkTrack(id: String, uri: String): PhoneMusicConfig {
        require(isLocalMusicUri(Uri.parse(uri))) { "Choose an audio file with the system picker." }
        require(tracks.any { it.id == id }) { "This track is no longer in the library." }
        require(tracks.none { it.id != id && it.uri == uri }) { "This file is already linked to another track." }
        return copy(tracks = tracks.map { if (it.id == id) it.copy(uri = uri) else it })
    }

    fun createPlaylist(raw: String): PhoneMusicConfig {
        val name = raw.trim()
        if (name.length !in 1..100 || playlists.size >= PhoneMusicStore.MAX_PLAYLISTS) return this
        return copy(playlists = playlists + LocalMusicPlaylist(UUID.randomUUID().toString(), name))
    }

    fun renamePlaylist(id: String, raw: String): PhoneMusicConfig {
        val name = raw.trim()
        if (name.length !in 1..100) return this
        return copy(playlists = playlists.map { if (it.id == id) it.copy(name = name) else it })
    }

    fun removeTrack(playlistId: String?, id: String): PhoneMusicConfig = copy(
        tracks = if (playlistId == null) tracks.filterNot { it.id == id } else tracks,
        playlists = playlists.map { list ->
            if (playlistId == null || list.id == playlistId) list.copy(trackIds = list.trackIds.filterNot { it == id })
            else list
        }
    )

    fun move(playlistId: String?, id: String, delta: Int): PhoneMusicConfig {
        fun <T> reorder(items: List<T>, index: Int): List<T> {
            val to = index + delta
            if (index !in items.indices || to !in items.indices) return items
            return items.toMutableList().apply { add(to, removeAt(index)) }
        }
        return if (playlistId == null) copy(tracks = reorder(tracks, tracks.indexOfFirst { it.id == id }))
        else copy(playlists = playlists.map { list ->
            if (list.id == playlistId) list.copy(trackIds = reorder(list.trackIds, list.trackIds.indexOf(id))) else list
        })
    }
}

internal fun phoneMusicHash(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

internal fun localMusicScope(worldId: String): String = phoneMusicHash(worldId) + ":"

internal fun isLocalMusicUri(uri: Uri): Boolean = uri.scheme == "content" && !uri.authority.isNullOrBlank()

internal fun hasLocalMusicGrant(context: Context, uri: Uri): Boolean =
    isLocalMusicUri(uri) && runCatching {
        context.contentResolver.persistedUriPermissions.any { it.isReadPermission && it.uri == uri }
    }.getOrDefault(false)

/** Local, world-scoped music catalog. Original audio files are never copied, edited or deleted. */
internal class PhoneMusicStore(
    context: Context,
    private val coordinator: AppDataMaintenanceCoordinator = AppDataMaintenanceCoordinator.Global
) {
    private val prefs = context.applicationContext.getSharedPreferences("phone_music_files_v1", Context.MODE_PRIVATE)
    private fun key(worldId: String): String {
        require(worldId.isNotBlank())
        return phoneMusicHash(worldId)
    }

    fun read(worldId: String): PhoneMusicConfig = runCatching {
        decode(JSONObject(prefs.getString(key(worldId), "{}") ?: "{}"))
    }.getOrDefault(PhoneMusicConfig())

    private fun decode(root: JSONObject): PhoneMusicConfig {
        val songs = root.optJSONArray("tracks") ?: JSONArray()
        val tracks = (0 until minOf(songs.length(), MAX_TRACKS)).mapNotNull { i ->
            val item = songs.optJSONObject(i) ?: return@mapNotNull null
            val uri = item.optString("uri")
            val savedId = item.optString("id").takeIf(TRACK_ID::matches)
            if (uri.isEmpty() && savedId == null || uri.isNotEmpty() && !isLocalMusicUri(Uri.parse(uri))) return@mapNotNull null
            val id = savedId ?: phoneMusicHash(uri)
            LocalAudioTrack(id, uri, item.optString("title").take(250).ifBlank { "Audio track" },
                item.optString("artist").take(250), item.optString("album").take(250),
                item.optLong("durationMs", 0).coerceAtLeast(0))
        }.distinctBy { it.id }
        val allowed = tracks.mapTo(hashSetOf()) { it.id }
        val lists = root.optJSONArray("playlists") ?: JSONArray()
        val playlists = (0 until minOf(lists.length(), MAX_PLAYLISTS)).mapNotNull { i ->
            val item = lists.optJSONObject(i) ?: return@mapNotNull null
            val id = item.optString("id")
            val name = item.optString("name").trim()
            if (id.isBlank() || name.length !in 1..100) return@mapNotNull null
            val ids = item.optJSONArray("tracks") ?: JSONArray()
            LocalMusicPlaylist(id, name, (0 until minOf(ids.length(), MAX_TRACKS))
                .map { ids.optString(it) }.distinct().filter { it in allowed })
        }.distinctBy { it.id }
        return PhoneMusicConfig(root.optBoolean("visible", true), tracks, playlists)
    }

    suspend fun write(worldId: String, config: PhoneMusicConfig, revision: AppDataRevision = coordinator.captureRevision()) {
        coordinator.withMutation(revision) {
            withContext(Dispatchers.IO) {
                check(prefs.edit().putString(key(worldId), encode(config, includeSources = true).toString()).commit()) {
                    "Could not save the music library."
                }
            }
        }
    }

    private fun encode(config: PhoneMusicConfig, includeSources: Boolean): JSONObject {
        require(config.tracks.size <= MAX_TRACKS && config.playlists.size <= MAX_PLAYLISTS)
        val tracks = JSONArray()
        config.tracks.forEach { t ->
            require((t.uri.isEmpty() || isLocalMusicUri(Uri.parse(t.uri))) && TRACK_ID.matches(t.id))
            tracks.put(JSONObject().put("id", t.id).put("uri", if (includeSources) t.uri else "").put("title", t.title).put("artist", t.artist)
                .put("album", t.album).put("durationMs", t.durationMs))
        }
        val lists = JSONArray()
        config.playlists.forEach { list ->
            lists.put(JSONObject().put("id", list.id).put("name", list.name)
                .put("tracks", JSONArray(list.trackIds)))
        }
        return JSONObject().put("visible", config.visible).put("tracks", tracks).put("playlists", lists)
    }

    fun backupSnapshot(includeDeviceSources: Boolean): JSONObject = JSONObject().apply {
        prefs.all.toSortedMap().forEach { (scope, serialized) ->
            require(TRACK_ID.matches(scope) && serialized is String) { "Invalid saved music library identity." }
            put(scope, encode(decode(JSONObject(serialized)), includeDeviceSources))
        }
    }

    fun validateBackup(state: JSONObject, allowDeviceSources: Boolean): Map<String, PhoneMusicConfig> =
        state.keys().asSequence().associateWith { scope ->
            require(TRACK_ID.matches(scope)) { "Invalid archived music library identity." }
            val root = state.getJSONObject(scope)
            require(root.keys().asSequence().toSet() == setOf("visible", "tracks", "playlists") && root.get("visible") is Boolean)
            val tracks = root.getJSONArray("tracks")
            val playlists = root.getJSONArray("playlists")
            require(tracks.length() <= MAX_TRACKS && playlists.length() <= MAX_PLAYLISTS)
            val trackIds = linkedSetOf<String>()
            repeat(tracks.length()) { index ->
                val row = tracks.getJSONObject(index)
                require(row.keys().asSequence().toSet() == setOf("id", "uri", "title", "artist", "album", "durationMs"))
                val id = row.get("id") as String
                val uri = row.get("uri") as String
                require(TRACK_ID.matches(id) && trackIds.add(id) && (uri.isEmpty() ||
                    (allowDeviceSources && isLocalMusicUri(Uri.parse(uri))))) { "Invalid archived track or device-local audio reference." }
                require(listOf("title", "artist", "album").all { (row.get(it) as String).length <= 250 } &&
                    row.getString("title").isNotBlank() && row.get("durationMs") is Number && row.getLong("durationMs") >= 0)
            }
            val listIds = linkedSetOf<String>()
            repeat(playlists.length()) { index ->
                val row = playlists.getJSONObject(index)
                require(row.keys().asSequence().toSet() == setOf("id", "name", "tracks"))
                val id = row.get("id") as String
                val name = row.get("name") as String
                require(id.isNotBlank() && id.length <= 200 && listIds.add(id) && name.length in 1..100 && name == name.trim())
                val members = row.getJSONArray("tracks")
                require(members.length() <= MAX_TRACKS)
                val seen = mutableSetOf<String>()
                repeat(members.length()) { member ->
                    val trackId = members.get(member) as String
                    require(trackId in trackIds && seen.add(trackId)) { "A playlist has a missing or duplicate track." }
                }
            }
            decode(root)
        }

    fun replaceBackup(libraries: Map<String, PhoneMusicConfig>) {
        val editor = prefs.edit().clear()
        libraries.forEach { (scope, config) -> editor.putString(scope, encode(config, includeSources = true).toString()) }
        check(editor.commit()) { "Could not restore the music libraries." }
    }

    companion object {
        const val MAX_TRACKS = 1000
        const val MAX_PLAYLISTS = 32
        // Leave headroom below Android's per-app persisted-grant limit, including other features.
        const val MAX_DOCUMENT_GRANTS = 400
        private val TRACK_ID = Regex("[a-f0-9]{64}")
    }
}

internal data class MusicImportResult(val tracks: List<LocalAudioTrack>, val skipped: Int)

internal suspend fun importPhoneMusic(context: Context, uris: List<Uri>): MusicImportResult = withContext(Dispatchers.IO) {
    val app = context.applicationContext
    val resolver = app.contentResolver
    val tracks = mutableListOf<LocalAudioTrack>()
    var skipped = 0
    val unique = uris.distinct()
    skipped += (unique.size - PhoneMusicStore.MAX_TRACKS).coerceAtLeast(0)
    for (uri in unique.take(PhoneMusicStore.MAX_TRACKS)) {
        try {
            require(isLocalMusicUri(uri))
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }.orEmpty()
            val type = resolver.getType(uri).orEmpty()
            val extension = name.substringAfterLast('.', "").lowercase()
            require(type.startsWith("audio/") || extension in setOf("mp3", "flac", "m4a", "aac", "wav", "ogg", "opus", "aiff", "alac", "amr"))
            // Confirm a durable READ grant. Do not take write access or scan other files.
            if (!hasLocalMusicGrant(app, uri)) {
                require(resolver.persistedUriPermissions.size < PhoneMusicStore.MAX_DOCUMENT_GRANTS)
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            require(hasLocalMusicGrant(app, uri))
            resolver.openAssetFileDescriptor(uri, "r")?.use { } ?: error("Audio file cannot be opened")
            var title = name.substringBeforeLast('.').ifBlank { "Audio track" }
            var artist = ""
            var album = ""
            var duration = 0L
            // Some valid audio formats lack retrievable tags; retain a filename fallback.
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(app, uri)
                title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                    ?.takeIf { it.isNotBlank() } ?: title
                artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty()
                album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty()
                duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()?.coerceAtLeast(0) ?: 0
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            } finally {
                runCatching { retriever.release() }
            }
            val value = uri.toString()
            tracks += LocalAudioTrack(phoneMusicHash(value), value, title.take(250), artist.take(250), album.take(250), duration)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            skipped++
        }
    }
    MusicImportResult(tracks, skipped)
}
