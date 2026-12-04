package com.example.phone

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.DocumentsContract
import android.graphics.BitmapFactory
import android.util.Base64
import com.example.domain.repository.AppDataMaintenanceCoordinator
import com.example.domain.repository.AppDataRevision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

internal data class LocalAudioTrack(
    val id: String, val uri: String, val title: String,
    val artist: String = "", val album: String = "", val durationMs: Long = 0
)
internal data class LocalMusicPlaylist(
    val id: String, val name: String, val trackIds: List<String> = emptyList(), val coverJpeg: String? = null
)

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

    fun setPlaylistCover(id: String, coverJpeg: String?): PhoneMusicConfig {
        coverJpeg?.let { PhoneMusicStore.validateCover(it) }
        require(playlists.any { it.id == id }) { "This playlist no longer exists." }
        return copy(playlists = playlists.map { if (it.id == id) it.copy(coverJpeg = coverJpeg) else it })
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

/** A tree descendant is authorized by its exact SAF tree grant (never by a textual URI prefix). */
internal fun localMusicTreeFor(uri: Uri): Uri? {
    if (!isLocalMusicUri(uri) || uri.query != null || uri.fragment != null) return null
    val parts = uri.pathSegments
    if (parts.size != 4 || parts[0] != "tree" || parts[2] != "document" ||
        parts[1].isBlank() || parts[3].isBlank()) return null
    return DocumentsContract.buildTreeDocumentUri(requireNotNull(uri.authority), parts[1]).takeIf {
        DocumentsContract.buildDocumentUriUsingTree(it, parts[3]) == uri
    }
}

internal fun localMusicReadGrants(context: Context): Set<Uri> = runCatching {
    context.contentResolver.persistedUriPermissions.filter { it.isReadPermission }.mapTo(hashSetOf()) { it.uri }
}.getOrDefault(emptySet())

internal fun hasLocalMusicGrant(uri: Uri, grants: Set<Uri>): Boolean =
    isLocalMusicUri(uri) && (uri in grants || localMusicTreeFor(uri)?.let { it in grants } == true)

internal fun hasLocalMusicGrant(context: Context, uri: Uri): Boolean =
    hasLocalMusicGrant(uri, localMusicReadGrants(context))

internal fun readableLocalMusicSource(context: Context, uri: Uri, grants: Set<Uri> = localMusicReadGrants(context)): Boolean =
    hasLocalMusicGrant(uri, grants) &&
        runCatching { context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false }.getOrDefault(false)

/** Local, world-scoped music catalog. Original audio files are never copied, edited or deleted. */
internal class PhoneMusicStore(
    context: Context,
    private val coordinator: AppDataMaintenanceCoordinator = AppDataMaintenanceCoordinator.Global
) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("phone_music_files_v1", Context.MODE_PRIVATE)
    private fun key(worldId: String): String {
        require(worldId.isNotBlank())
        return phoneMusicHash(worldId)
    }

    fun read(worldId: String): PhoneMusicConfig = readOwnedWorld(worldId) ?: PhoneMusicConfig()
    internal fun containsHashedScope(scope: String): Boolean = TRACK_ID.matches(scope) && prefs.contains(scope)

    /** Null denotes an absent library, distinct from a deliberately saved empty/hidden library. */
    fun readOwnedWorld(worldId: String): PhoneMusicConfig? = prefs.getString(key(worldId), null)?.let {
        runCatching { decode(JSONObject(it)) }.getOrNull()
    }

    fun portableWorldSnapshot(worldId: String): JSONObject? =
        readOwnedWorld(worldId)?.let { encode(it, includeSources = false) }

    fun validatePortableWorld(state: JSONObject): PhoneMusicConfig =
        validateMusicConfig(state, allowDeviceSources = false)

    fun requireVacantWorld(worldId: String) {
        require(!prefs.contains(key(worldId))) { "This World import would overwrite an existing Music library." }
    }

    /** Called under the World archive maintenance lease, after all included sections preflight. */
    fun adoptPortableWorld(worldId: String, config: PhoneMusicConfig) {
        requireVacantWorld(worldId)
        require(config.tracks.all { it.uri.isEmpty() }) { "World Music cannot include local audio references." }
        replaceOwnedWorld(worldId, config)
    }

    /** Clear only the deleted Story's standalone library; linked World libraries remain shareable. */
    fun removeStandaloneStory(storyId: String) {
        require(storyId.isNotBlank())
        val scope = "story-only:" + phoneMusicHash(storyId)
        val previous = readOwnedWorld(scope)
        replaceOwnedWorld(scope, null)
        PhoneMusicPlaybackJournal(app).clear(scope)
        cleanMusicGrants(app, this, previous?.tracks.orEmpty().mapNotNull { it.uri.takeIf(String::isNotEmpty)?.let(Uri::parse) }
            .flatMapTo(hashSetOf()) { listOfNotNull(it, localMusicTreeFor(it)) })
    }

    /** Caller owns the enclosing archive maintenance lease and can use null to roll back a new scope. */
    fun replaceOwnedWorld(worldId: String, config: PhoneMusicConfig?) {
        val editor = prefs.edit()
        if (config == null) editor.remove(key(worldId))
        else editor.putString(key(worldId), encode(config, includeSources = true).toString())
        check(editor.commit()) { "Could not save the music library." }
    }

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
                .map { ids.optString(it) }.distinct().filter { it in allowed },
                item.optString("coverJpeg").takeIf { value -> value.isNotEmpty() && validCoverEncoding(value) })
        }.distinctBy { it.id }
        return PhoneMusicConfig(root.optBoolean("visible", true), tracks, playlists)
    }

    suspend fun write(worldId: String, config: PhoneMusicConfig, revision: AppDataRevision = coordinator.captureRevision()) {
        coordinator.withMutation(revision) {
            withContext(Dispatchers.IO) {
                val previous = read(worldId).tracks.mapNotNull { it.uri.takeIf(String::isNotEmpty)?.let(Uri::parse) }
                replaceOwnedWorld(worldId, config)
                cleanMusicGrants(app, this@PhoneMusicStore, previous.flatMap { listOfNotNull(it, localMusicTreeFor(it)) }.toSet())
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
                .put("tracks", JSONArray(list.trackIds)).apply {
                    list.coverJpeg?.also { require(validCoverEncoding(it)) }?.let { put("coverJpeg", it) }
                })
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
            validateMusicConfig(state.getJSONObject(scope), allowDeviceSources)
        }

    private fun validateMusicConfig(root: JSONObject, allowDeviceSources: Boolean): PhoneMusicConfig {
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
            val fields = row.keys().asSequence().toSet()
            require(fields == setOf("id", "name", "tracks") || fields == setOf("id", "name", "tracks", "coverJpeg"))
            if ("coverJpeg" in fields) validateCover(row.get("coverJpeg") as String)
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
        return decode(root)
    }

    internal fun activeSourceUris(): Set<Uri>? = runCatching {
        // Do not release any grant if a library cannot be read reliably.
        prefs.all.values.flatMap { value ->
            val tracks = JSONObject(value as String).optJSONArray("tracks") ?: JSONArray()
            (0 until tracks.length()).mapNotNull { i ->
                tracks.getJSONObject(i).optString("uri").takeIf(String::isNotEmpty)?.let(Uri::parse)
            }
        }.flatMapTo(hashSetOf()) { listOfNotNull(it, localMusicTreeFor(it)) }
    }.getOrNull()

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
        internal const val MAX_COVER_BYTES = 48 * 1024
        internal const val MAX_COVER_SIDE = 384
        private val TRACK_ID = Regex("[a-f0-9]{64}")
        private val BASE64 = Regex("[A-Za-z0-9+/]+={0,2}")

        private fun validCoverEncoding(value: String): Boolean =
            value.length in 8..((MAX_COVER_BYTES + 2) / 3 * 4) &&
                value.length % 4 == 0 && BASE64.matches(value)

        fun validateCover(value: String) {
            require(validCoverEncoding(value)) { "Playlist cover is too large or invalid." }
            val bytes = Base64.decode(value, Base64.NO_WRAP)
            require(bytes.size in 4..MAX_COVER_BYTES &&
                Base64.encodeToString(bytes, Base64.NO_WRAP) == value &&
                bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() &&
                bytes[bytes.lastIndex - 1] == 0xFF.toByte() && bytes.last() == 0xD9.toByte()) {
                "Playlist cover must be a bounded JPEG."
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            require(bounds.outMimeType == "image/jpeg" && bounds.outWidth in 1..MAX_COVER_SIDE &&
                bounds.outHeight in 1..MAX_COVER_SIDE) { "Playlist cover dimensions are invalid." }
        }
    }
}

internal data class MusicImportResult(val tracks: List<LocalAudioTrack>, val skipped: Int, val scanLimited: Boolean = false)

/** Only grants taken by Music are registered here. Other app features' pre-existing grants are never released. */
private const val GRANTS = "phone_music_managed_grants_v1"
private val grantLock = Any()
@Volatile internal var musicPlaybackSources: Set<Uri> = emptySet()

private fun acquireMusicGrant(app: Context, uri: Uri): Boolean = synchronized(grantLock) {
    val resolver = app.contentResolver
    require(isLocalMusicUri(uri))
    if (resolver.persistedUriPermissions.any { it.isReadPermission && it.uri == uri }) return@synchronized false
    val prefs = app.getSharedPreferences(GRANTS, Context.MODE_PRIVATE)
    if (resolver.persistedUriPermissions.size >= PhoneMusicStore.MAX_DOCUMENT_GRANTS) {
        val oldest = System.currentTimeMillis() - 10 * 60 * 1000
        val stale = prefs.all.filterValues { (it as? Long ?: Long.MAX_VALUE) < oldest }.keys.mapTo(hashSetOf(), Uri::parse)
        cleanMusicGrants(app, PhoneMusicStore(app), stale)
    }
    require(resolver.persistedUriPermissions.size < PhoneMusicStore.MAX_DOCUMENT_GRANTS) {
        "Too many selected files. Remove unused audio references first."
    }
    // Track ownership only when no pre-existing permission exists.
    val manage = resolver.persistedUriPermissions.none { it.uri == uri }
    resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    val acquired = resolver.persistedUriPermissions.any { it.isReadPermission && it.uri == uri }
    check(acquired) { "Android did not retain read access to the selected audio source." }
    if (manage && !prefs.edit().putLong(uri.toString(), System.currentTimeMillis()).commit()) {
        runCatching { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        error("Could not save the Music access record.")
    }
    manage
}

internal fun cleanMusicGrants(app: Context, store: PhoneMusicStore, candidates: Set<Uri>) = synchronized(grantLock) {
    if (candidates.isEmpty() || AppDataMaintenanceCoordinator.Global.state.value.isReplacingData) return@synchronized
    val referenced = store.activeSourceUris() ?: return@synchronized
    val active = musicPlaybackSources.flatMapTo(hashSetOf()) { listOfNotNull(it, localMusicTreeFor(it)) }
    val prefs = app.getSharedPreferences(GRANTS, Context.MODE_PRIVATE)
    val permissions = runCatching { app.contentResolver.persistedUriPermissions.associateBy { it.uri } }.getOrNull()
        ?: return@synchronized
    for (uri in candidates - referenced - active) {
        val key = uri.toString()
        if (!prefs.contains(key)) continue
        val permission = permissions[uri]
        // Another feature may since have asked for write access. Do not touch that grant.
        if (permission?.isWritePermission == true) continue
        val released = permission == null || runCatching {
            app.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.isSuccess
        if (released) prefs.edit().remove(key).commit()
    }
}

private val AUDIO_EXTENSIONS = setOf("mp3", "flac", "m4a", "aac", "wav", "ogg", "opus", "aiff", "alac", "amr")

private fun audioMetadata(app: Context, uri: Uri, name: String, mimeType: String,
    grants: Set<Uri> = localMusicReadGrants(app)): LocalAudioTrack {
    require(mimeType.startsWith("audio/") || name.substringAfterLast('.', "").lowercase() in AUDIO_EXTENSIONS)
    require(readableLocalMusicSource(app, uri, grants)) { "Audio file cannot be opened." }
    var title = name.substringBeforeLast('.').ifBlank { "Audio track" }
    var artist = ""
    var album = ""
    var duration = 0L
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(app, uri)
        title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            ?.takeIf { it.isNotBlank() } ?: title
        artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty()
        album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty()
        duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull()?.coerceAtLeast(0) ?: 0L
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { /* Valid files without readable tags keep their filename. */ }
    finally { runCatching { retriever.release() } }
    val value = uri.toString()
    return LocalAudioTrack(phoneMusicHash(value), value, title.take(250), artist.take(250), album.take(250), duration)
}

internal suspend fun importPhoneMusic(context: Context, uris: List<Uri>): MusicImportResult = withContext(Dispatchers.IO) {
    val app = context.applicationContext
    val resolver = app.contentResolver
    val tracks = mutableListOf<LocalAudioTrack>()
    val acquiredUris = hashSetOf<Uri>()
    val unique = uris.distinct()
    var skipped = (unique.size - PhoneMusicStore.MAX_TRACKS).coerceAtLeast(0)
    for (uri in unique.take(PhoneMusicStore.MAX_TRACKS)) {
        var acquired = false
        try {
            currentCoroutineContext().ensureActive()
            require(isLocalMusicUri(uri))
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }.orEmpty()
            val type = resolver.getType(uri).orEmpty()
            require(type.startsWith("audio/") || name.substringAfterLast('.', "").lowercase() in AUDIO_EXTENSIONS)
            if (!hasLocalMusicGrant(app, uri)) {
                acquired = acquireMusicGrant(app, uri)
                if (acquired) acquiredUris += uri
            }
            tracks += audioMetadata(app, uri, name, type)
        } catch (e: CancellationException) {
            cleanMusicGrants(app, PhoneMusicStore(app), acquiredUris)
            throw e
        } catch (_: Exception) {
            if (acquired) cleanMusicGrants(app, PhoneMusicStore(app), setOf(uri))
            skipped++
        }
    }
    MusicImportResult(tracks, skipped)
}

internal suspend fun importPhoneMusicFolder(context: Context, tree: Uri): MusicImportResult = withContext(Dispatchers.IO) {
    val app = context.applicationContext
    require(isLocalMusicUri(tree) && tree.pathSegments.size == 2 && tree.pathSegments.first() == "tree" &&
        tree.query == null && tree.fragment == null) { "Choose a folder in Android’s file picker." }
    val treeId = DocumentsContract.getTreeDocumentId(tree)
    require(DocumentsContract.buildTreeDocumentUri(requireNotNull(tree.authority), treeId) == tree)
    val newlyAcquired = acquireMusicGrant(app, tree)
    val grants = localMusicReadGrants(app)
    val folders = ArrayDeque<String>().apply { add(treeId) }
    val visited = hashSetOf<String>()
    val tracks = mutableListOf<LocalAudioTrack>()
    var scanned = 0
    var skipped = 0
    var completed = false
    try {
        while (folders.isNotEmpty() && tracks.size < PhoneMusicStore.MAX_TRACKS && scanned < 10_000) {
            currentCoroutineContext().ensureActive()
            val directory = folders.removeFirst()
            if (!visited.add(directory)) continue
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, directory)
            val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
            val rows = app.contentResolver.query(children, columns, null, null, null)
                ?: error("Android could not list the selected folder.")
            rows.use {
                while (scanned < 10_000 && tracks.size < PhoneMusicStore.MAX_TRACKS && it.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    scanned++
                    val id = it.getString(0)?.takeIf(String::isNotBlank) ?: continue
                    val name = it.getString(1).orEmpty()
                    val mime = it.getString(2).orEmpty()
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (id !in visited) folders.addLast(id)
                        continue
                    }
                    if (!visited.add(id) || !(mime.startsWith("audio/") ||
                            name.substringAfterLast('.', "").lowercase() in AUDIO_EXTENSIONS)) continue
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                    try {
                        tracks += audioMetadata(app, uri, name, mime, grants)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { skipped++ }
                }
            }
        }
        completed = true
        MusicImportResult(tracks, skipped, scanned >= 10_000 || tracks.size >= PhoneMusicStore.MAX_TRACKS)
    } finally {
        if ((!completed || tracks.isEmpty()) && newlyAcquired) cleanMusicGrants(app, PhoneMusicStore(app), setOf(tree))
    }
}
