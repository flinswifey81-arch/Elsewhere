package com.example.phone

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import com.example.domain.provider.ProviderImageLimits
import com.example.domain.repository.AppDataMaintenanceCoordinator
import com.example.domain.repository.AppDataRevision
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** A private, copied, device-local camera roll. Messages and character banks remain separate. */
internal class PhoneGalleryStore(context: Context) {
    data class Photo(val id: String, val title: String, val timestamp: Long, val favorite: Boolean, val albums: Set<String>)
    data class Album(val id: String, val name: String)
    data class Snapshot(val photos: List<Photo> = emptyList(), val albums: List<Album> = emptyList())
    data class ArchivedAlbum(val owner: String, val album: Album)
    data class ArchivedPhoto(val owner: String, val photo: Photo)
    data class Archive(val albums: List<ArchivedAlbum>, val photos: List<ArchivedPhoto>)

    private val app = context.applicationContext
    private val coordinator = AppDataMaintenanceCoordinator.Global
    private val path = File(app.noBackupFilesDir, "persona-phone-gallery-v1.db").absolutePath

    private class Database(context: Context, path: String) : SQLiteOpenHelper(context, path, null, 1) {
        override fun onConfigure(db: SQLiteDatabase) { db.setForeignKeyConstraintsEnabled(true) }
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE photo (owner TEXT NOT NULL,id TEXT NOT NULL,digest TEXT NOT NULL,title TEXT NOT NULL,stamp INTEGER NOT NULL,favorite INTEGER NOT NULL DEFAULT 0,jpeg BLOB NOT NULL CHECK(length(jpeg) BETWEEN 4 AND 262144),PRIMARY KEY(owner,id),UNIQUE(owner,digest))")
            db.execSQL("CREATE TABLE album (owner TEXT NOT NULL,id TEXT NOT NULL,name TEXT NOT NULL COLLATE NOCASE,PRIMARY KEY(owner,id),UNIQUE(owner,name))")
            db.execSQL("CREATE TABLE membership (owner TEXT NOT NULL,photo TEXT NOT NULL,album TEXT NOT NULL,PRIMARY KEY(owner,photo,album),FOREIGN KEY(owner,photo) REFERENCES photo(owner,id) ON DELETE CASCADE,FOREIGN KEY(owner,album) REFERENCES album(owner,id) ON DELETE CASCADE)")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            error("Unsupported Gallery database version")
        }
    }

    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private fun owner(target: StoryPhoneActions.Target): String {
        require(target.chatId.isNotBlank() && target.personaId.isNotBlank() &&
            '\u0000' !in target.chatId && '\u0000' !in target.personaId) { "Open a saved Persona phone first." }
        return hash((target.chatId + "\u0000" + target.personaId).toByteArray(Charsets.UTF_8))
    }

    private suspend fun <T> disk(
        revision: AppDataRevision = coordinator.captureRevision(),
        action: (SQLiteDatabase) -> T
    ): T = withContext(Dispatchers.IO) {
        coordinator.withMutation(revision) {
            Database(app, path).use { action(it.writableDatabase) }
        }
    }

    private fun SQLiteDatabase.count(sql: String, args: Array<String> = emptyArray()): Int =
        rawQuery(sql, args).use { it.moveToFirst(); it.getInt(0) }

    private fun <T> SQLiteDatabase.atomic(block: () -> T): T {
        beginTransaction()
        try { return block().also { setTransactionSuccessful() } }
        finally { endTransaction() }
    }

    suspend fun snapshot(target: StoryPhoneActions.Target): Snapshot = disk { db ->
        val key = owner(target)
        val albums = db.rawQuery("SELECT id,name FROM album WHERE owner=? ORDER BY name COLLATE NOCASE,id", arrayOf(key)).use { c ->
            buildList { while (c.moveToNext()) add(Album(c.getString(0), c.getString(1))) }
        }
        val memberships = mutableMapOf<String, MutableSet<String>>()
        db.rawQuery("SELECT photo,album FROM membership WHERE owner=?", arrayOf(key)).use { c ->
            while (c.moveToNext()) memberships.getOrPut(c.getString(0)) { mutableSetOf() }.add(c.getString(1))
        }
        val photos = db.rawQuery("SELECT id,title,stamp,favorite FROM photo WHERE owner=? ORDER BY stamp DESC,id", arrayOf(key)).use { c ->
            buildList {
                while (c.moveToNext()) add(Photo(c.getString(0), c.getString(1), c.getLong(2),
                    c.getInt(3) != 0, memberships[c.getString(0)]?.toSet().orEmpty()))
            }
        }
        Snapshot(photos, albums)
    }

    suspend fun read(target: StoryPhoneActions.Target, id: String): ByteArray? = disk { db ->
        db.rawQuery("SELECT jpeg FROM photo WHERE owner=? AND id=?", arrayOf(owner(target), id)).use { c ->
            if (c.moveToFirst()) c.getBlob(0) else null
        }
    }

    suspend fun importPhoto(target: StoryPhoneActions.Target, uri: Uri): String {
        val revision = coordinator.captureRevision()
        val bytes = CharacterPhotoBank.prepareJpeg(app, uri)
        return save(target, bytes, "Camera roll photo", revision)
    }

    suspend fun saveCopy(target: StoryPhoneActions.Target, jpeg: ByteArray, title: String): String =
        save(target, jpeg.copyOf(), title, coordinator.captureRevision())

    /** Save independent Gallery copies as one transaction, preserving input order. */
    suspend fun saveCopies(target: StoryPhoneActions.Target, images: List<ByteArray>, title: String): List<String> {
        require(images.size in 1..ProviderImageLimits.MAX_IMAGES) { "Choose up to four photos." }
        val revision = coordinator.captureRevision()
        val copies = images.map { it.copyOf().also(::requireJpeg) }
        val key = owner(target)
        val label = photoLabel(title)
        return disk(revision) { db -> db.atomic { copies.map { db.savePhoto(key, it, label) } } }
    }

    private suspend fun save(target: StoryPhoneActions.Target, jpeg: ByteArray, title: String, revision: AppDataRevision): String {
        requireJpeg(jpeg)
        val key = owner(target)
        val label = photoLabel(title)
        return disk(revision) { db -> db.atomic { db.savePhoto(key, jpeg, label) } }
    }

    private fun requireJpeg(jpeg: ByteArray) {
        require(jpeg.size in 4..CharacterPhotoBank.MAX_JPEG_BYTES &&
            jpeg[0] == 0xff.toByte() && jpeg[1] == 0xd8.toByte() &&
            jpeg[jpeg.size - 2] == 0xff.toByte() && jpeg.last() == 0xd9.toByte()) { "Choose a valid Phone photo." }
    }

    private fun photoLabel(title: String): String =
        title.filterNot(Char::isISOControl).trim().take(80).ifBlank { "Photo" }

    private fun SQLiteDatabase.savePhoto(key: String, jpeg: ByteArray, label: String): String {
        val digest = hash(jpeg)
        rawQuery("SELECT id FROM photo WHERE owner=? AND digest=?", arrayOf(key, digest)).use {
            if (it.moveToFirst()) return it.getString(0)
        }
        require(count("SELECT count(*) FROM photo WHERE owner=?", arrayOf(key)) < MAX_PHOTOS) {
            "This phone can save up to $MAX_PHOTOS photos. Remove a saved copy first."
        }
        require(count("SELECT count(*) FROM photo") < MAX_TOTAL_PHOTOS) {
            "Phone Gallery storage is full across your phones."
        }
        return UUID.randomUUID().toString().also { id ->
            insertOrThrow("photo", null, ContentValues().apply {
                put("owner", key); put("id", id); put("digest", digest); put("title", label)
                put("stamp", System.currentTimeMillis()); put("jpeg", jpeg)
            })
        }
    }

    suspend fun favorite(target: StoryPhoneActions.Target, id: String, value: Boolean) =
        favorite(target, listOf(id), value)

    suspend fun favorite(target: StoryPhoneActions.Target, ids: Collection<String>, value: Boolean) =
        editSelected(target, ids) { db, key, id ->
            check(db.update("photo", ContentValues().apply { put("favorite", if (value) 1 else 0) },
                "owner=? AND id=?", arrayOf(key, id)) == 1) { "This photo is no longer saved." }
        }

    suspend fun remove(target: StoryPhoneActions.Target, id: String) = disk { db ->
        db.delete("photo", "owner=? AND id=?", arrayOf(owner(target), id))
        Unit
    }

    suspend fun remove(target: StoryPhoneActions.Target, ids: Collection<String>) =
        editSelected(target, ids) { db, key, id ->
            check(db.delete("photo", "owner=? AND id=?", arrayOf(key, id)) == 1) { "This photo is no longer saved." }
        }

    private suspend fun editSelected(
        target: StoryPhoneActions.Target,
        ids: Collection<String>,
        action: (SQLiteDatabase, String, String) -> Unit
    ) {
        val selected = ids.distinct()
        require(selected.size in 1..MAX_PHOTOS) { "Select saved photos first." }
        disk { db ->
            val key = owner(target)
            db.atomic { selected.forEach { id -> action(db, key, id) } }
        }
    }

    suspend fun createAlbum(target: StoryPhoneActions.Target, name: String): String {
        val label = albumLabel(name)
        return disk { db ->
            val key = owner(target)
            db.atomic {
                require(db.count("SELECT count(*) FROM album WHERE owner=?", arrayOf(key)) < MAX_ALBUMS) { "This phone holds up to $MAX_ALBUMS albums." }
                require(db.count("SELECT count(*) FROM album WHERE owner=? AND name=? COLLATE NOCASE", arrayOf(key,label)) == 0) { "An album with that name already exists." }
                val id = UUID.randomUUID().toString()
                db.insertOrThrow("album", null, ContentValues().apply { put("owner", key); put("id", id); put("name", label) })
                id
            }
        }
    }

    suspend fun renameAlbum(target: StoryPhoneActions.Target, id: String, name: String) {
        val label = albumLabel(name)
        disk { db ->
            val key = owner(target)
            db.atomic {
                require(db.count("SELECT count(*) FROM album WHERE owner=? AND id<>? AND name=? COLLATE NOCASE",
                    arrayOf(key, id, label)) == 0) { "An album with that name already exists." }
                require(db.update("album", ContentValues().apply { put("name", label) }, "owner=? AND id=?",
                    arrayOf(key, id)) == 1) { "This album is no longer available on this phone." }
            }
        }
    }

    private fun albumLabel(name: String): String = name.trim().also { label ->
        require(label.isNotBlank() && label.length <= 60 && label.none(Char::isISOControl)) {
            "Use an album name of 1–60 characters."
        }
    }

    suspend fun removeAlbum(target: StoryPhoneActions.Target, id: String) = disk { db ->
        db.delete("album", "owner=? AND id=?", arrayOf(owner(target), id))
        Unit
    }

    suspend fun setMembership(target: StoryPhoneActions.Target, photo: String, album: String, include: Boolean) =
        setMembership(target, listOf(photo), album, include)

    suspend fun setMembership(
        target: StoryPhoneActions.Target, photos: Collection<String>, album: String, include: Boolean
    ) = editSelected(target, photos) { db, key, photo ->
        require(db.count("SELECT count(*) FROM photo WHERE owner=? AND id=?", arrayOf(key, photo)) == 1 &&
            db.count("SELECT count(*) FROM album WHERE owner=? AND id=?", arrayOf(key, album)) == 1) {
            "Photo or album is unavailable on this phone."
        }
        if (include) db.insertWithOnConflict("membership", null, ContentValues().apply {
            put("owner", key); put("photo", photo); put("album", album)
        }, SQLiteDatabase.CONFLICT_IGNORE)
        else db.delete("membership", "owner=? AND photo=? AND album=?", arrayOf(key, photo, album))
        Unit
    }

    /** Opaque owner keys are the existing exact Story-and-Persona namespace, including dormant phones. */
    fun ownerFor(target: StoryPhoneActions.Target): String = owner(target)

    suspend fun archive(saveImage: (ArchivedPhoto, ByteArray) -> Unit): Archive = archiveScope(null, saveImage)

    suspend fun archiveScope(allowedOwners: Set<String>?, saveImage: (ArchivedPhoto, ByteArray) -> Unit): Archive = disk { db ->
        val albums = db.rawQuery("SELECT owner,id,name FROM album ORDER BY owner,id", null).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    val key = rows.getString(0)
                    if (allowedOwners == null || key in allowedOwners) add(ArchivedAlbum(key, Album(rows.getString(1), rows.getString(2))))
                }
            }
        }
        val memberships = mutableMapOf<Pair<String, String>, MutableSet<String>>()
        db.rawQuery("SELECT owner,photo,album FROM membership ORDER BY owner,photo,album", null).use { rows ->
            while (rows.moveToNext()) {
                val key = rows.getString(0)
                if (allowedOwners == null || key in allowedOwners) {
                    memberships.getOrPut(key to rows.getString(1)) { linkedSetOf() }.add(rows.getString(2))
                }
            }
        }
        val photos = db.rawQuery("SELECT owner,id,title,stamp,favorite,jpeg FROM photo ORDER BY owner,id", null).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    val owner = rows.getString(0)
                    if (allowedOwners != null && owner !in allowedOwners) continue
                    val id = rows.getString(1)
                    val photo = ArchivedPhoto(owner, Photo(id, rows.getString(2), rows.getLong(3),
                        rows.getInt(4) != 0, memberships[owner to id].orEmpty()))
                    saveImage(photo, rows.getBlob(5))
                    add(photo)
                }
            }
        }
        Archive(albums, photos)
    }

    suspend fun replaceArchive(archive: Archive, image: (ArchivedPhoto) -> ByteArray) =
        writeArchive(archive, image, replace = true)

    suspend fun appendArchive(archive: Archive, image: (ArchivedPhoto) -> ByteArray) =
        writeArchive(archive, image, replace = false)

    suspend fun hasArchiveOwners(owners: Set<String>): Boolean = disk { db ->
        owners.any {
            db.count("SELECT count(*) FROM photo WHERE owner=?", arrayOf(it)) != 0 ||
                db.count("SELECT count(*) FROM album WHERE owner=?", arrayOf(it)) != 0
        }
    }

    suspend fun removeArchiveOwners(owners: Set<String>) = disk { db ->
        db.atomic {
            owners.forEach {
                db.delete("photo", "owner=?", arrayOf(it))
                db.delete("album", "owner=?", arrayOf(it))
            }
        }
    }

    private suspend fun writeArchive(archive: Archive, image: (ArchivedPhoto) -> ByteArray, replace: Boolean) = disk { db ->
        db.atomic {
            if (replace) {
                db.delete("photo", null, null)
                db.delete("album", null, null)
            } else {
                val owners = (archive.albums.map { it.owner } + archive.photos.map { it.owner }).toSet()
                require(owners.none {
                    db.count("SELECT count(*) FROM photo WHERE owner=?", arrayOf(it)) != 0 ||
                        db.count("SELECT count(*) FROM album WHERE owner=?", arrayOf(it)) != 0
                }) { "A selected World Gallery would overwrite existing photos or albums." }
                require(db.count("SELECT count(*) FROM photo") + archive.photos.size <= MAX_TOTAL_PHOTOS) {
                    "Free space in Gallery before importing this World."
                }
            }
            for ((owner, album) in archive.albums) db.insertOrThrow("album", null, ContentValues().apply {
                put("owner", owner); put("id", album.id); put("name", album.name)
            })
            for (record in archive.photos) {
                val (owner, photo) = record
                val jpeg = image(record)
                db.insertOrThrow("photo", null, ContentValues().apply {
                    put("owner", owner); put("id", photo.id); put("digest", hash(jpeg)); put("title", photo.title)
                    put("stamp", photo.timestamp); put("favorite", if (photo.favorite) 1 else 0); put("jpeg", jpeg)
                })
                for (album in photo.albums) db.insertOrThrow("membership", null, ContentValues().apply {
                    put("owner", owner); put("photo", photo.id); put("album", album)
                })
            }
            Unit
        }
    }

    companion object {
        const val MAX_PHOTOS = 240
        const val MAX_TOTAL_PHOTOS = 1200
        const val MAX_ALBUMS = 32
    }
}
