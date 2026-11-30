package com.example.phone

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.security.MessageDigest
import java.util.UUID

internal data class PhonePlaylist(val id: String, val name: String, val url: String)

internal data class PhoneMusicConfig(
    val visible: Boolean = true,
    val controlsEnabled: Boolean = false,
    val sourcePackage: String? = null,
    val playlists: List<PhonePlaylist> = emptyList()
)

/** User-selected HTTPS links only. No embedded website, arbitrary intent, or provider credentials. */
internal fun validatedPlaylistLink(raw: String): String? {
    val text = raw.trim()
    if (text.length !in 1..2048 || text.any { it.isWhitespace() || it.isISOControl() }) return null
    val uri = runCatching { URI(text) }.getOrNull() ?: return null
    if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank() ||
        uri.rawUserInfo != null || (uri.port != -1 && uri.port != 443)) return null
    return uri.toASCIIString()
}

internal fun newPhonePlaylist(name: String, url: String): PhonePlaylist? {
    val title = name.trim()
    if (title.length !in 1..100) return null
    return PhonePlaylist(UUID.randomUUID().toString(), title, validatedPlaylistLink(url) ?: return null)
}

/**
 * World-level user soundtrack settings; a standalone story supplies its own synthetic world ID.
 * Never used as story context, sent to providers, or included in current manual backup formats.
 * Android Auto Backup is already disabled for shared preferences.
 */
internal class PhoneMusicStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("phone_music_local_v1", Context.MODE_PRIVATE)
    private fun key(worldId: String): String {
        require(worldId.isNotBlank())
        return MessageDigest.getInstance("SHA-256").digest(worldId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    fun read(worldId: String): PhoneMusicConfig {
        val k = key(worldId)
        val lists = runCatching {
            val array = JSONArray(prefs.getString("$k.playlists", "[]") ?: "[]")
            (0 until minOf(array.length(), MAX_PLAYLISTS)).mapNotNull { i ->
                val item = array.optJSONObject(i) ?: return@mapNotNull null
                val id = item.optString("id")
                val name = item.optString("name").trim()
                val url = validatedPlaylistLink(item.optString("url")) ?: return@mapNotNull null
                if (id.isBlank() || name.length !in 1..100) null else PhonePlaylist(id, name, url)
            }.distinctBy { it.id }
        }.getOrDefault(emptyList())
        return PhoneMusicConfig(
            visible = prefs.getBoolean("$k.visible", true),
            controlsEnabled = prefs.getBoolean("$k.controls", false),
            sourcePackage = prefs.getString("$k.source", null)?.takeIf { it.isNotBlank() },
            playlists = lists
        )
    }

    fun write(worldId: String, config: PhoneMusicConfig) {
        require(config.playlists.size <= MAX_PLAYLISTS)
        require(config.playlists.map { it.id }.distinct().size == config.playlists.size)
        val array = JSONArray()
        config.playlists.forEach { item ->
            require(item.id.isNotBlank() && item.name.trim().length in 1..100)
            val url = requireNotNull(validatedPlaylistLink(item.url))
            array.put(JSONObject().put("id", item.id).put("name", item.name.trim()).put("url", url))
        }
        val k = key(worldId)
        prefs.edit().putBoolean("$k.visible", config.visible)
            .putBoolean("$k.controls", config.controlsEnabled)
            .putString("$k.source", config.sourcePackage?.takeIf { config.controlsEnabled })
            .putString("$k.playlists", array.toString()).apply()
    }

    companion object { const val MAX_PLAYLISTS = 24 }
}
