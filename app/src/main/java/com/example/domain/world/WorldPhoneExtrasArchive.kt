package com.example.domain.world

import android.content.Context
import android.util.Base64
import com.example.phone.CharacterPhotoBank
import com.example.phone.LOCK_SCREEN_APPEARANCE_ID
import com.example.phone.PhoneContactMediaStore
import com.example.phone.PhoneMusicConfig
import com.example.phone.PhoneMusicStore
import org.json.JSONArray
import org.json.JSONObject

/** Extra additive data only for the selected World and the exact included Stories and Persona identities. */
internal object WorldPhoneExtrasArchive {
    private const val MAX_BYTES = 12L * 1024 * 1024
    private const val MAX_IMAGES = 1_000

    fun capture(
        context: Context, source: WorldArchiveStateV1,
        allowedAppearance: (PhoneContactMediaStore.Scope) -> Boolean
    ): JSONObject? {
        var bytes = 0L
        val images = JSONArray()
        PhoneContactMediaStore(context).archive(allowedAppearance) { scope, kind, file ->
            if (scope.contactId == LOCK_SCREEN_APPEARANCE_ID && kind != PhoneContactMediaStore.Kind.WALLPAPER) return@archive
            bytes += file.length()
            require(bytes <= MAX_BYTES && images.length() < MAX_IMAGES) { "Selected World conversation appearance is too large." }
            images.put(encodeRecord(PhoneContactMediaStore.Archived(scope, kind))
                .put("image", Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)))
        }
        val music = PhoneMusicStore(context).portableWorldSnapshot(source.worldId)
        return if (images.length() == 0 && music == null) null
        else JSONObject().put("appearance", images).put("music", music ?: JSONObject.NULL)
    }

    fun remap(
        context: Context, raw: JSONObject, targetWorldId: String,
        remapScope: (PhoneContactMediaStore.Scope) -> PhoneContactMediaStore.Scope?
    ): Projection {
        require(raw.keys().asSequence().toSet() == setOf("appearance", "music"))
        val rows = raw.getJSONArray("appearance")
        require(rows.length() <= MAX_IMAGES)
        var bytes = 0L
        val images = linkedMapOf<PhoneContactMediaStore.Archived, ByteArray>()
        repeat(rows.length()) { idx ->
            val row = rows.getJSONObject(idx)
            require(row.keys().asSequence().toSet() == setOf("story", "persona", "contact", "kind", "image"))
            val asset = decodeRecord(row)
            val scope = requireNotNull(remapScope(asset.scope)) { "Conversation appearance has an unselected owner." }
            val encoded = row.get("image") as String
            require(encoded.length in 4..((CharacterPhotoBank.MAX_JPEG_BYTES + 2) / 3 * 4))
            val jpeg = Base64.decode(encoded, Base64.NO_WRAP)
            require(Base64.encodeToString(jpeg, Base64.NO_WRAP) == encoded)
            PhoneContactMediaStore.validateJpeg(jpeg)
            bytes += jpeg.size
            require(bytes <= MAX_BYTES && images.put(asset.copy(scope = scope), jpeg) == null) {
                "Duplicate or oversized conversation appearance."
            }
        }
        val musicObject = if (raw.isNull("music")) null else raw.getJSONObject("music")
        val music = musicObject?.let { PhoneMusicStore(context).validatePortableWorld(it) }
        return Projection(targetWorldId, images, music, bytes + (musicObject?.toString()?.toByteArray(Charsets.UTF_8)?.size ?: 0))
    }

    data class Projection(
        val worldId: String, val images: Map<PhoneContactMediaStore.Archived, ByteArray>,
        val music: PhoneMusicConfig?, val photoBytes: Long
    ) {
        fun requireVacant(context: Context) {
            require(context.noBackupFilesDir.usableSpace >= photoBytes * 2)
            PhoneContactMediaStore(context).requireVacant(images.keys.toList())
            if (music != null) PhoneMusicStore(context).requireVacantWorld(worldId)
        }

        fun receipt() = JSONObject().put("appearance", JSONArray(images.keys.map(::encodeRecord)))
            .put("music", music != null)

        fun adopt(context: Context) {
            requireVacant(context)
            PhoneContactMediaStore(context).appendArchive(images.keys.toList(), images::getValue)
            music?.let { PhoneMusicStore(context).adoptPortableWorld(worldId, it) }
        }
    }

    fun removeInterrupted(context: Context, receipt: JSONObject, expectedWorldId: String) {
        require(receipt.keys().asSequence().toSet() == setOf("appearance", "music"))
        val array = receipt.getJSONArray("appearance")
        require(array.length() <= MAX_IMAGES)
        val records = List(array.length()) { index ->
            val row = array.getJSONObject(index)
            require(row.keys().asSequence().toSet() == setOf("story", "persona", "contact", "kind"))
            decodeRecord(row).also {
                require(java.util.UUID.fromString(it.scope.storyId).toString() == it.scope.storyId)
                require(java.util.UUID.fromString(it.scope.personaId).toString() == it.scope.personaId)
            }
        }
        PhoneContactMediaStore(context).removeInterrupted(records)
        if (receipt.get("music") as Boolean) PhoneMusicStore(context).replaceOwnedWorld(expectedWorldId, null)
    }

    private fun encodeRecord(asset: PhoneContactMediaStore.Archived) = JSONObject()
        .put("story", asset.scope.storyId).put("persona", asset.scope.personaId)
        .put("contact", asset.scope.contactId).put("kind", asset.kind.name)

    private fun decodeRecord(row: JSONObject): PhoneContactMediaStore.Archived {
        val asset = PhoneContactMediaStore.Archived(PhoneContactMediaStore.Scope(row.get("story") as String,
            row.get("persona") as String, row.get("contact") as String),
            PhoneContactMediaStore.Kind.valueOf(row.get("kind") as String))
        require(!asset.scope.contactId.startsWith("group:"))
        require(asset.scope.contactId != LOCK_SCREEN_APPEARANCE_ID || asset.kind == PhoneContactMediaStore.Kind.WALLPAPER)
        return asset
    }
}
