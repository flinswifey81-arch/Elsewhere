@file:android.annotation.SuppressLint("ExifInterface")

package com.example.phone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import com.example.domain.repository.AppDataMaintenanceCoordinator
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Private, Character-owned, user-uploaded artwork. No gallery indexing or network access. */
internal class CharacterPhotoBank(context: Context) {
    data class Entry(val id: String, val label: String)
    data class ArchivedPhoto(val characterId: String, val entry: Entry, val timestamp: Long)

    private val app = context.applicationContext
    private val root = File(app.noBackupFilesDir, "character-photo-bank")
    private val coordinator = AppDataMaintenanceCoordinator.Global

    suspend fun entries(characterId: String): List<Entry> = onDisk {
        files(owner(characterId)).mapNotNull { file ->
            runCatching { readRecord(file, includeImage = false)?.entry }.getOrNull()
        }
    }

    /** Returns its own bounded copy, independent of deletion or edits in the bank. */
    suspend fun read(characterId: String, photoId: String): ByteArray? = onDisk {
        val file = locate(characterId, photoId) ?: return@onDisk null
        runCatching { readRecord(file, includeImage = true)?.data }.getOrNull()
    }

    suspend fun add(characterId: String, uri: Uri): Entry {
        val revision = coordinator.captureRevision()
        val jpeg = prepareJpeg(app, uri)
        return coordinator.withMutation(revision) {
            onDisk {
                val directory = owner(characterId)
                val existing = files(directory)
                require(existing.size < MAX_ENTRIES) { "This Character’s Photo Bank holds up to $MAX_ENTRIES photos." }
                require(directory.isDirectory || directory.mkdirs()) { "Could not open private Photo Bank storage." }
                val labels = existing.mapNotNull { runCatching { readRecord(it, includeImage = false)?.entry?.label }.getOrNull() }.toSet()
                val label = (1..MAX_ENTRIES).map { "Photo $it" }.first { it !in labels }
                val entry = Entry(UUID.randomUUID().toString(), label)
                val destination = File(directory, "${entry.id}.photo")
                check(!destination.exists())
                writeRecord(destination, entry.label, jpeg)
                entry
            }
        }
    }

    suspend fun rename(characterId: String, photoId: String, label: String): Entry = coordinator.withMutation {
        onDisk {
            val name = label.trim()
            require(name.isNotBlank() && name.length <= MAX_LABEL && name.none(Char::isISOControl)) {
                "Use a label of 1 to $MAX_LABEL characters."
            }
            val file = requireNotNull(locate(characterId, photoId)) { "This photo is no longer in the bank." }
            val data = requireNotNull(readRecord(file, includeImage = true)?.data) { "This photo is unavailable." }
            val originalTimestamp = file.lastModified()
            writeRecord(file, name, data)
            if (originalTimestamp > 0L) file.setLastModified(originalTimestamp)
            Entry(photoId, name)
        }
    }

    suspend fun remove(characterId: String, photoId: String): Boolean = coordinator.withMutation {
        onDisk {
            val file = locate(characterId, photoId) ?: return@onDisk false
            if (!file.exists()) return@onDisk false
            check(file.delete()) { "Could not remove this photo." }
            true
        }
    }

    suspend fun archive(characterIds: Set<String>, saveImage: (ArchivedPhoto, ByteArray) -> Unit): List<ArchivedPhoto> = onDisk {
        characterIds.sorted().flatMap { id ->
            files(owner(id)).map { file ->
                val record = requireNotNull(readRecord(file, includeImage = true)) { "A saved Character Photo Bank image is unreadable." }
                ArchivedPhoto(id, record.entry, file.lastModified()).also { saveImage(it, checkNotNull(record.data)) }
            }
        }
    }

    /** Only managed files belonging to the archived Character identities are replaced. */
    suspend fun replaceArchive(
        characters: Set<String>, photos: List<ArchivedPhoto>, image: (ArchivedPhoto) -> ByteArray
    ) = onDisk {
        val byCharacter = photos.groupBy { it.characterId }
        for (characterId in characters) {
            val directory = owner(characterId)
            val rows = byCharacter[characterId].orEmpty()
            if (rows.isNotEmpty()) require(directory.isDirectory || directory.mkdirs()) { "Could not restore a Character Photo Bank." }
            rows.forEach { record ->
                val file = requireNotNull(locate(characterId, record.entry.id))
                writeRecord(file, record.entry.label, image(record))
                if (record.timestamp > 0) check(file.setLastModified(record.timestamp)) { "Could not restore a Photo Bank timestamp." }
            }
            val expected = rows.mapTo(hashSetOf()) { it.entry.id }
            files(directory).filter { it.nameWithoutExtension !in expected }.forEach {
                check(it.delete()) { "Could not remove a replaced Photo Bank entry." }
            }
        }
    }

    private fun owner(characterId: String): File {
        require(characterId.isNotBlank() && characterId.length <= 1024 && '\u0000' !in characterId &&
            Charsets.UTF_8.newEncoder().canEncode(characterId)) {
            "This Character does not have a valid saved identity."
        }
        val hash = MessageDigest.getInstance("SHA-256").digest(characterId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val folder = File(root, hash).canonicalFile
        require(folder.parentFile == root.canonicalFile) { "Photo Bank path is unavailable." }
        return folder
    }

    private fun files(directory: File): List<File> = directory.listFiles().orEmpty().filter {
        validId(it.nameWithoutExtension) && it.extension == "photo" && it.isFile &&
            it.canonicalFile.parentFile == directory
    }.sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.name }).take(MAX_ENTRIES)

    private fun locate(characterId: String, photoId: String): File? {
        if (!validId(photoId)) return null
        val directory = owner(characterId)
        return File(directory, "$photoId.photo").canonicalFile.takeIf { it.parentFile == directory }
    }

    private data class Record(val entry: Entry, val data: ByteArray?)

    private fun readRecord(file: File, includeImage: Boolean): Record? {
        if (!file.isFile || file.length() !in 8..(MAX_JPEG_BYTES + 256).toLong()) return null
        return DataInputStream(file.inputStream().buffered()).use { input ->
            if (input.readInt() != RECORD_VERSION) return null
            val name = input.readUTF()
            if (name.isBlank() || name.length > MAX_LABEL || name.any(Char::isISOControl)) return null
            val size = input.readInt()
            if (size !in 4..MAX_JPEG_BYTES) return null
            if (!includeImage) return@use Record(Entry(file.nameWithoutExtension, name), null)
            val bytes = ByteArray(size)
            input.readFully(bytes)
            if (input.read() != -1 || bytes[0] != 0xFF.toByte() || bytes[1] != 0xD8.toByte() ||
                bytes[size - 2] != 0xFF.toByte() || bytes[size - 1] != 0xD9.toByte()) return null
            Record(Entry(file.nameWithoutExtension, name), bytes)
        }
    }

    private fun writeRecord(file: File, label: String, bytes: ByteArray) {
        require(bytes.size in 4..MAX_JPEG_BYTES)
        val temp = File.createTempFile(".bank-", ".tmp", file.parentFile)
        try {
            temp.outputStream().use { stream ->
                val output = DataOutputStream(stream)
                output.writeInt(RECORD_VERSION)
                output.writeUTF(label)
                output.writeInt(bytes.size)
                output.write(bytes)
                output.flush()
                stream.fd.sync()
            }
            try {
                Files.move(temp.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), file.toPath(), REPLACE_EXISTING)
            }
        } finally { temp.delete() }
    }

    private fun normalize(uri: Uri): ByteArray {
        val input = requireNotNull(app.contentResolver.openInputStream(uri)) { "The chosen photo could not be opened." }
        val bytes = input.use {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val read = it.read(buffer)
                if (read < 0) break
                require(output.size() + read <= MAX_SOURCE_BYTES) { "Choose a photo no larger than 8 MB." }
                if (read > 0) output.write(buffer, 0, read)
            }
            output.toByteArray()
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth in 1..8192 && bounds.outHeight in 1..8192 &&
            bounds.outWidth.toLong() * bounds.outHeight <= 32_000_000L) { "Choose a readable photo up to 32 megapixels." }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_EDGE * 2) sample *= 2
        val decoded = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        })) { "The chosen photo could not be read." }
        var current = decoded
        try {
            val exif = runCatching {
                ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            val orientation = Matrix().apply {
                when (exif) {
                    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
                    ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
                    ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
                    ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
                    ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(270f)
                    ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
                    ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
                }
            }
            if (!orientation.isIdentity) {
                current = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, orientation, true)
                if (current !== decoded) decoded.recycle()
            }
            fun scale(maxEdge: Int) {
                val longest = maxOf(current.width, current.height)
                if (longest <= maxEdge) return
                val next = Bitmap.createScaledBitmap(current, maxOf(1, current.width * maxEdge / longest),
                    maxOf(1, current.height * maxEdge / longest), true)
                if (next !== current) current.recycle()
                current = next
            }
            scale(MAX_EDGE)
            repeat(6) {
                for (quality in listOf(86, 74, 62)) {
                    val output = ByteArrayOutputStream()
                    check(current.compress(Bitmap.CompressFormat.JPEG, quality, output)) { "The photo could not be normalized." }
                    if (output.size() in 4..MAX_JPEG_BYTES) return output.toByteArray()
                }
                scale((maxOf(current.width, current.height) * 3 / 4).coerceAtLeast(1))
            }
            throw IllegalArgumentException("This photo could not be reduced to the 256 KB Phone limit.")
        } finally { current.recycle() }
    }

    private suspend fun <T> onDisk(block: () -> T): T = withContext(Dispatchers.IO) { gate.withLock { block() } }

    internal companion object {
        /** Same metadata-free, bounded normalization used for a Persona's one-off attachment. */
        suspend fun prepareJpeg(context: Context, uri: Uri): ByteArray =
            withContext(Dispatchers.IO) { CharacterPhotoBank(context).normalize(uri) }

        const val MAX_JPEG_BYTES = 256 * 1024
        const val MAX_ENTRIES = 12
        const val MAX_LABEL = 64
        private const val MAX_SOURCE_BYTES = 8 * 1024 * 1024
        private const val MAX_EDGE = 960
        private const val RECORD_VERSION = 1
        private val UUID_PATTERN = Regex("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")
        private val gate = Mutex()
        private fun validId(id: String) = UUID_PATTERN.matches(id)
    }
}
