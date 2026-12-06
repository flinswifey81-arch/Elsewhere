package com.example.domain.world

import android.content.Context
import android.util.Base64
import com.example.phone.CharacterPhotoBank
import android.graphics.BitmapFactory
import com.example.phone.PhoneGalleryStore
import com.example.phone.StoryPhoneActions
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Selected World media belongs only to copied Stories/Personas and Characters. */
internal object WorldPhoneMediaArchive {
    // This section is inspected in memory like the existing Phone histories. Bound the
    // decoded image allocation separately from the outer encrypted archive limit.
    private const val MAX_MEDIA_BYTES = 24L * 1024 * 1024
    private const val MAX_ALBUM_ROWS = 8_000
    private val ownerKey = Regex("[a-f0-9]{64}")

    data class Projection(
        val gallery: PhoneGalleryStore.Archive,
        val banks: List<CharacterPhotoBank.ArchivedPhoto>,
        val galleryImages: Map<Pair<String, String>, ByteArray>,
        val bankImages: Map<Pair<String, String>, ByteArray>,
        val bytes: Long
    ) {
        val owners = (gallery.albums.map { it.owner } + gallery.photos.map { it.owner }).toSet()
        val characterIds = banks.mapTo(linkedSetOf()) { it.characterId }
        val empty get() = owners.isEmpty() && characterIds.isEmpty()

        suspend fun requireVacant(context: Context) {
            if (empty) return
            require(context.noBackupFilesDir.usableSpace >= bytes * 2) {
                "Not enough storage to safely copy the World’s Phone media."
            }
            require(!PhoneGalleryStore(context).hasArchiveOwners(owners)) {
                "This World import would overwrite an existing Gallery."
            }
            val store = CharacterPhotoBank(context)
            for (id in characterIds) require(store.archive(setOf(id)) { _, _ -> }.isEmpty()) {
                "This World import would overwrite an existing Character Photo Bank."
            }
        }

        suspend fun adopt(context: Context) {
            if (empty) return
            PhoneGalleryStore(context).appendArchive(gallery) {
                galleryImages.getValue(it.owner to it.photo.id)
            }
            CharacterPhotoBank(context).replaceArchive(characterIds, banks) {
                bankImages.getValue(it.characterId to it.entry.id)
            }
        }
    }

    suspend fun capture(context: Context, state: WorldArchiveStateV1): JSONObject? {
        val gallery = PhoneGalleryStore(context)
        val selected = state.chatPersonaParticipants.mapTo(linkedSetOf()) {
            gallery.ownerFor(StoryPhoneActions.Target(it.chatId, it.personaId))
        }
        val photos = JSONArray()
        val banks = JSONArray()
        var bytes = 0L
        fun encode(image: ByteArray): String {
            bytes += image.size
            require(bytes <= MAX_MEDIA_BYTES) { "The selected World’s Phone media exceeds 24 MiB." }
            return Base64.encodeToString(image, Base64.NO_WRAP)
        }
        val snapshot = gallery.archiveScope(selected) { (owner, photo), image ->
            photos.put(JSONObject().put("owner", owner).put("id", photo.id).put("title", photo.title)
                .put("stamp", photo.timestamp).put("favorite", photo.favorite)
                .put("albums", JSONArray(photo.albums.sorted())).put("jpeg", encode(image)))
        }
        val albums = JSONArray(snapshot.albums.map { (owner, album) ->
            JSONObject().put("owner", owner).put("id", album.id).put("name", album.name)
        })
        require(albums.length() <= MAX_ALBUM_ROWS) { "The selected World contains too many Gallery albums." }
        CharacterPhotoBank(context).archive(state.characters.mapTo(linkedSetOf()) { it.characterId }) { (owner, entry, stamp), image ->
            banks.put(JSONObject().put("owner", owner).put("id", entry.id).put("label", entry.label)
                .put("stamp", stamp).put("jpeg", encode(image)))
        }
        return if (albums.length() + photos.length() + banks.length() == 0) null
        else JSONObject().put("albums", albums).put("photos", photos).put("banks", banks)
    }

    fun remap(context: Context, source: WorldArchiveStateV1, plan: WorldArchiveIdRemapPlan, media: JSONObject): Projection {
        require(media.keys().asSequence().toSet() == setOf("albums", "photos", "banks")) { "Invalid World Phone media fields." }
        val gallery = PhoneGalleryStore(context)
        val galleryOwners = source.chatPersonaParticipants.associate { row ->
            gallery.ownerFor(StoryPhoneActions.Target(row.chatId, row.personaId)) to gallery.ownerFor(
                StoryPhoneActions.Target(plan.get(WorldArchiveIdKind.CHAT, row.chatId), plan.get(WorldArchiveIdKind.PERSONA, row.personaId)))
        }
        val characterOwners = source.characters.associate {
            it.characterId to plan.get(WorldArchiveIdKind.CHARACTER, it.characterId)
        }
        var bytes = 0L
        fun decode(row: JSONObject): ByteArray {
            val encoded = row.get("jpeg") as String
            require(encoded.length in 4..((CharacterPhotoBank.MAX_JPEG_BYTES + 2) / 3 * 4)) { "World Phone image is too large." }
            val image = Base64.decode(encoded, Base64.NO_WRAP)
            require(Base64.encodeToString(image, Base64.NO_WRAP) == encoded) { "Invalid World Phone image encoding." }
            bytes += image.size
            require(bytes <= MAX_MEDIA_BYTES) { "The selected World’s Phone media exceeds 24 MiB." }
            require(image.size in 4..CharacterPhotoBank.MAX_JPEG_BYTES &&
                image[0] == 0xFF.toByte() && image[1] == 0xD8.toByte() &&
                image[image.lastIndex - 1] == 0xFF.toByte() && image.last() == 0xD9.toByte()) {
                "World Phone media is not a valid JPEG."
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(image, 0, image.size, bounds)
            require(bounds.outMimeType == "image/jpeg" && bounds.outWidth in 1..2048 && bounds.outHeight in 1..2048) {
                "World Phone media image dimensions are invalid."
            }
            return image
        }
        fun owner(row: JSONObject, owners: Map<String, String>): String =
            requireNotNull(owners[row.get("owner") as String]) { "World Phone media has an unselected owner." }

        val albumIds = hashSetOf<Pair<String, String>>()
        val albumNames = hashSetOf<Pair<String, String>>()
        val albums = media.getJSONArray("albums").objects(MAX_ALBUM_ROWS) { row ->
            row.requireFields("owner", "id", "name")
            val target = owner(row, galleryOwners)
            val id = row.uuid()
            val name = row.text("name", 60)
            val sqliteName = name.map { if (it in 'A'..'Z') it.lowercaseChar() else it }.joinToString("")
            require(albumIds.add(target to id) && albumNames.add(target to sqliteName)) { "Duplicate Gallery album." }
            PhoneGalleryStore.ArchivedAlbum(target, PhoneGalleryStore.Album(id, name))
        }
        require(albums.groupingBy { it.owner }.eachCount().values.all { it <= PhoneGalleryStore.MAX_ALBUMS }) { "Too many Gallery albums." }
        val galleryImages = linkedMapOf<Pair<String, String>, ByteArray>()
        val photoDigests = hashSetOf<Pair<String, String>>()
        val photos = media.getJSONArray("photos").objects(PhoneGalleryStore.MAX_TOTAL_PHOTOS) { row ->
            row.requireFields("owner", "id", "title", "stamp", "favorite", "albums", "jpeg")
            val target = owner(row, galleryOwners)
            val id = row.uuid()
            val refs = row.getJSONArray("albums")
            require(refs.length() <= PhoneGalleryStore.MAX_ALBUMS) { "Too many album memberships." }
            val memberships = linkedSetOf<String>()
            repeat(refs.length()) { index ->
                val ref = refs.get(index) as String
                require(memberships.add(ref) && target to ref in albumIds) { "Invalid Gallery album membership." }
            }
            val image = decode(row)
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(image).joinToString("") { "%02x".format(it) }
            require(photoDigests.add(target to digest) && galleryImages.put(target to id, image) == null) {
                "Duplicate Gallery photo."
            }
            PhoneGalleryStore.ArchivedPhoto(target, PhoneGalleryStore.Photo(id, row.text("title", 80),
                row.stamp(), row.get("favorite") as Boolean, memberships))
        }
        require(photos.groupingBy { it.owner }.eachCount().values.all { it <= PhoneGalleryStore.MAX_PHOTOS }) { "Too many Gallery photos." }
        val bankImages = linkedMapOf<Pair<String, String>, ByteArray>()
        val banks = media.getJSONArray("banks").objects(8_000) { row ->
            row.requireFields("owner", "id", "label", "stamp", "jpeg")
            val target = owner(row, characterOwners)
            val id = row.uuid()
            require(bankImages.put(target to id, decode(row)) == null) { "Duplicate Character Photo Bank image." }
            CharacterPhotoBank.ArchivedPhoto(target, CharacterPhotoBank.Entry(id, row.text("label", CharacterPhotoBank.MAX_LABEL)), row.stamp())
        }
        require(banks.groupingBy { it.characterId }.eachCount().values.all { it <= CharacterPhotoBank.MAX_ENTRIES }) {
            "Too many Character Photo Bank images."
        }
        return Projection(PhoneGalleryStore.Archive(albums, photos), banks, galleryImages, bankImages, bytes)
    }

    suspend fun removeInterrupted(context: Context, receipt: JSONObject) {
        fun names(field: String, validate: (String) -> Boolean): Set<String> {
            val values = receipt.getJSONArray(field)
            require(values.length() <= MAX_ALBUM_ROWS)
            return (0 until values.length()).map { index ->
                (values.get(index) as String).also { require(validate(it)) }
            }.toSet()
        }
        val gallery = names("gallery", ownerKey::matches)
        val banks = names("banks") { runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false) }
        if (gallery.isNotEmpty()) PhoneGalleryStore(context).removeArchiveOwners(gallery)
        if (banks.isNotEmpty()) CharacterPhotoBank(context).replaceArchive(banks, emptyList()) { error("Unexpected bank data") }
    }

    private fun JSONObject.requireFields(vararg fields: String) {
        require(keys().asSequence().toSet() == fields.toSet()) { "Unexpected World Phone media fields." }
    }

    private fun JSONObject.text(name: String, max: Int) = (get(name) as String).also {
        require(it.isNotBlank() && it.length <= max && it.none(Char::isISOControl)) { "Invalid World Phone media label." }
    }

    private fun JSONObject.uuid(): String = text("id", 36).also { require(UUID.fromString(it).toString() == it) }

    private fun JSONObject.stamp(): Long {
        val value = get("stamp")
        require(value is Int || value is Long)
        return getLong("stamp").also { require(it >= 0) }
    }

    private fun <T> JSONArray.objects(limit: Int, read: (JSONObject) -> T): List<T> {
        require(length() <= limit) { "Too many World Phone media records." }
        return List(length()) { read(getJSONObject(it)) }
    }
}
