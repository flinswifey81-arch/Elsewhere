package com.example.domain.backup

import android.content.Context
import com.example.phone.CharacterPhotoBank
import com.example.phone.PhoneGalleryStore
import com.example.phone.PhoneMusicConfig
import com.example.phone.PhoneMusicStore
import com.example.phone.phoneMusicHash
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Logical rows and separately checksummed JPEG assets in the existing encrypted backup. */
internal class PhoneMediaBackupSection(context: Context) {
    private val gallery = PhoneGalleryStore(context)
    private val photoBank = CharacterPhotoBank(context)
    private val music = PhoneMusicStore(context)

    data class Snapshot(val metadata: JSONObject, val files: List<BackupBinarySource>)
    data class Media(
        val gallery: PhoneGalleryStore.Archive,
        val bank: List<CharacterPhotoBank.ArchivedPhoto>,
        val music: Map<String, PhoneMusicConfig>
    )

    suspend fun snapshot(payload: BackupPayload, staging: File, includeDeviceSources: Boolean): Snapshot {
        val files = mutableListOf<BackupBinarySource>()
        fun stage(kind: BackupFileKind, owner: String, id: String, image: ByteArray) {
            val path = assetPath(kind, owner, id)
            val file = File(staging, phoneMusicHash(path) + ".jpg").apply { writeBytes(image) }
            files += BackupBinarySource(
                BackupFileManifest(path, kind, owner, file.length(), BackupArchiveIO.sha256(file), "image/jpeg"), file
            )
        }
        val roll = gallery.archive { record, image ->
            stage(BackupFileKind.PHONE_GALLERY_PHOTO, record.owner, record.photo.id, image)
        }
        val bank = photoBank.archive(payload.characters.map { it.characterId }.toSet()) { record, image ->
            stage(BackupFileKind.CHARACTER_PHOTO_BANK, record.characterId, record.entry.id, image)
        }
        val albums = JSONArray(roll.albums.map { (owner, album) ->
            JSONObject().put("owner", owner).put("id", album.id).put("name", album.name)
        })
        val photos = JSONArray(roll.photos.map { (owner, photo) ->
            JSONObject().put("owner", owner).put("id", photo.id).put("title", photo.title)
                .put("timestamp", photo.timestamp).put("favorite", photo.favorite).put("albums", JSONArray(photo.albums))
        })
        val bankRows = JSONArray(bank.map { (owner, entry, timestamp) ->
            JSONObject().put("character", owner).put("id", entry.id).put("label", entry.label).put("timestamp", timestamp)
        })
        return Snapshot(JSONObject().put("albums", albums).put("photos", photos).put("banks", bankRows)
            .put("music", music.backupSnapshot(includeDeviceSources)), files)
    }

    fun read(metadata: JSONObject, backup: ValidatedBackup, allowDeviceSources: Boolean): Media {
        require(metadata.keys().asSequence().toSet() == setOf("albums", "photos", "banks", "music"))
        val assets = backup.manifest.files.filter { it.kind.isPhoneMedia() }.associateBy { it.entryName }.toMutableMap()
        val characterIds = backup.payload.characters.mapTo(hashSetOf()) { it.characterId }

        fun matchAsset(kind: BackupFileKind, owner: String, id: String): BackupFileManifest {
            val path = assetPath(kind, owner, id)
            val record = requireNotNull(assets.remove(path)) { "A Phone media entry has a missing or duplicated image." }
            require(record.kind == kind && record.ownerId == owner && record.mimeType == "image/jpeg" &&
                record.byteSize in 4..CharacterPhotoBank.MAX_JPEG_BYTES.toLong()) { "Invalid Phone media image metadata." }
            return record
        }

        val albumKeys = hashSetOf<Pair<String, String>>()
        val albumNames = hashSetOf<Pair<String, String>>()
        val albums = metadata.getJSONArray("albums").objects(8_000) { row ->
            row.requireFields("owner", "id", "name")
            val owner = row.text("owner", 64).also { require(OWNER.matches(it)) }
            val id = row.uuid("id")
            val name = row.text("name", 60)
            val sqliteName = name.map { if (it in 'A'..'Z') it.lowercaseChar() else it }.joinToString("")
            require(albumKeys.add(owner to id) && albumNames.add(owner to sqliteName)) { "A phone has duplicate albums." }
            PhoneGalleryStore.ArchivedAlbum(owner, PhoneGalleryStore.Album(id, name))
        }
        require(albums.groupingBy { it.owner }.eachCount().values.all { it <= PhoneGalleryStore.MAX_ALBUMS })
        val imageDigests = hashSetOf<Pair<String, String>>()
        val photos = metadata.getJSONArray("photos").objects(PhoneGalleryStore.MAX_TOTAL_PHOTOS) { row ->
            row.requireFields("owner", "id", "title", "timestamp", "favorite", "albums")
            val owner = row.text("owner", 64).also { require(OWNER.matches(it)) }
            val id = row.uuid("id")
            val memberships = row.getJSONArray("albums")
            require(memberships.length() <= PhoneGalleryStore.MAX_ALBUMS)
            val ids = linkedSetOf<String>()
            repeat(memberships.length()) {
                val album = memberships.get(it) as String
                require(ids.add(album) && (owner to album) in albumKeys) { "A Gallery photo references an unknown or repeated album." }
            }
            val asset = matchAsset(BackupFileKind.PHONE_GALLERY_PHOTO, owner, id)
            require(imageDigests.add(owner to asset.sha256)) { "A Gallery has duplicate image data." }
            PhoneGalleryStore.ArchivedPhoto(owner, PhoneGalleryStore.Photo(
                id, row.text("title", 80), row.timestamp(), row.get("favorite") as Boolean, ids
            ))
        }
        require(photos.groupingBy { it.owner }.eachCount().values.all { it <= PhoneGalleryStore.MAX_PHOTOS })
        val bank = metadata.getJSONArray("banks").objects(BackupArchiveIO.MAX_ENTRY_COUNT) { row ->
            row.requireFields("character", "id", "label", "timestamp")
            val owner = row.get("character") as String
            require(owner in characterIds) { "A Photo Bank references an unknown Character." }
            val id = row.uuid("id")
            matchAsset(BackupFileKind.CHARACTER_PHOTO_BANK, owner, id)
            CharacterPhotoBank.ArchivedPhoto(owner, CharacterPhotoBank.Entry(id,
                row.text("label", CharacterPhotoBank.MAX_LABEL)), row.timestamp())
        }
        require(bank.groupingBy { it.characterId }.eachCount().values.all { it <= CharacterPhotoBank.MAX_ENTRIES })
        require(assets.isEmpty()) { "The backup lists Phone media images without matching records." }
        return Media(PhoneGalleryStore.Archive(albums, photos), bank,
            music.validateBackup(metadata.getJSONObject("music"), allowDeviceSources))
    }

    suspend fun apply(media: Media, backup: ValidatedBackup, replacedCharacterIds: Set<String>) {
        gallery.replaceArchive(media.gallery) {
            backup.extractedFiles.getValue(assetPath(BackupFileKind.PHONE_GALLERY_PHOTO, it.owner, it.photo.id)).readBytes()
        }
        photoBank.replaceArchive(replacedCharacterIds + backup.payload.characters.map { it.characterId }, media.bank) {
            backup.extractedFiles.getValue(assetPath(BackupFileKind.CHARACTER_PHOTO_BANK, it.characterId, it.entry.id)).readBytes()
        }
        music.replaceBackup(media.music)
    }

    private fun JSONObject.requireFields(vararg names: String) {
        require(keys().asSequence().toSet() == names.toSet()) { "Unexpected Phone media fields." }
    }

    private fun JSONObject.text(field: String, maxLength: Int): String =
        (get(field) as String).also { require(it.length in 1..maxLength && it.isNotBlank() && it.none(Char::isISOControl)) }

    private fun JSONObject.uuid(field: String): String = text(field, 36).also { require(UUID.fromString(it).toString() == it) }

    private fun JSONObject.timestamp(): Long {
        val value = get("timestamp")
        require(value is Int || value is Long)
        return getLong("timestamp").also { require(it >= 0) }
    }

    private fun <T> JSONArray.objects(limit: Int, read: (JSONObject) -> T): List<T> {
        require(length() <= limit) { "The backup contains too many Phone media records." }
        return List(length()) { read(getJSONObject(it)) }
    }

    companion object {
        private val OWNER = Regex("[a-f0-9]{64}")
        fun BackupFileKind.isPhoneMedia() =
            this == BackupFileKind.PHONE_GALLERY_PHOTO || this == BackupFileKind.CHARACTER_PHOTO_BANK

        private fun assetPath(kind: BackupFileKind, owner: String, id: String): String = when (kind) {
            BackupFileKind.PHONE_GALLERY_PHOTO -> "files/phone/gallery/$owner/$id.jpg"
            BackupFileKind.CHARACTER_PHOTO_BANK -> "files/phone/photo-banks/${phoneMusicHash(owner)}/$id.jpg"
            else -> error("Unsupported Phone media asset.")
        }
    }
}
