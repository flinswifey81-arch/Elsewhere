package com.example.phone

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.example.domain.repository.AppDataMaintenanceCoordinator
import com.example.domain.repository.AppDataRevision
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Local appearance copies, never provider inputs or refs into another image store. */
internal class PhoneContactMediaStore(context: Context) {
    private val app = context.applicationContext
    private val root = File(app.noBackupFilesDir, "phone-contact-media")
    private val recovery = File(app.noBackupFilesDir, "phone-contact-media-previous")
    private val coordinator = AppDataMaintenanceCoordinator.Global

    enum class Kind(val fileName: String) { PORTRAIT("portrait.jpg"), WALLPAPER("wallpaper.jpg") }

    data class Scope(val storyId: String, val personaId: String, val contactId: String) {
        init {
            require(validId(storyId) && validId(personaId) && contactId.length <= 210) {
                "Invalid conversation appearance owner."
            }
            val kind = contactId.substringBefore(':')
            val id = contactId.substringAfter(':', "")
            require(when (kind) {
                "character", "npc" -> validId(id)
                "scenario" -> HASH.matches(id)
                "group" -> validId(id)
                "phone" -> contactId == LOCK_SCREEN_APPEARANCE_ID
                else -> false
            }) { "Invalid contact appearance owner." }
        }
        val key: String get() = phoneMusicHash(listOf(storyId, personaId, contactId).joinToString("\u0000"))
        internal val storyKey: String get() = phoneMusicHash(storyId)
    }

    data class Archived(val scope: Scope, val kind: Kind)

    fun captureRevision(): AppDataRevision = coordinator.captureRevision()

    fun portrait(target: StoryPhoneActions.Target, contactId: String): File? = find(target, contactId, Kind.PORTRAIT)

    fun wallpaper(target: StoryPhoneActions.Target, contactId: String): File? = find(target, contactId, Kind.WALLPAPER)

    private fun find(target: StoryPhoneActions.Target, contactId: String, kind: Kind): File? = runCatching {
        val active = if (!root.exists() && recovery.isDirectory) recovery else root
        File(scopeDir(active, Scope(target.chatId, target.personaId, contactId)), kind.fileName)
            .takeIf { it.isFile && it.length() in 4..CharacterPhotoBank.MAX_JPEG_BYTES.toLong() }
    }.getOrNull()

    suspend fun importPhoto(
        target: StoryPhoneActions.Target, contactId: String, kind: Kind, uri: Uri,
        revision: AppDataRevision = captureRevision()
    ) = setJpeg(target, contactId, kind, CharacterPhotoBank.prepareJpeg(app, uri), revision)

    internal suspend fun setJpeg(
        target: StoryPhoneActions.Target, contactId: String, kind: Kind, bytes: ByteArray,
        revision: AppDataRevision = captureRevision()
    ) = withContext(Dispatchers.IO) {
        val image = bytes.copyOf()
        validateJpeg(image)
        coordinator.withMutation(revision) {
            recoverIfNeeded()
            install(root, Scope(target.chatId, target.personaId, contactId), kind, image)
        }
    }

    suspend fun reset(
        target: StoryPhoneActions.Target, contactId: String, kind: Kind,
        revision: AppDataRevision = captureRevision()
    ) = withContext(Dispatchers.IO) {
        coordinator.withMutation(revision) {
            recoverIfNeeded()
            val dir = scopeDir(root, Scope(target.chatId, target.personaId, contactId))
            val file = File(dir, kind.fileName)
            check(!file.exists() || file.delete()) { "Could not reset this conversation image." }
            if (Kind.entries.none { File(dir, it.fileName).exists() }) {
                File(dir, SCOPE_FILE).delete()
                dir.delete()
                dir.parentFile?.delete()
            }
        }
    }

    /** Call only as part of the successful removal of this exact Story. */
    suspend fun removeStory(storyId: String) = withContext(Dispatchers.IO) {
        require(validId(storyId))
        coordinator.withMutation {
            recoverIfNeeded()
            val path = File(root, phoneMusicHash(storyId))
            check(!path.exists() || path.deleteRecursively()) { "Could not remove deleted Story appearance." }
        }
    }

    /** The full backup already holds the maintenance lease. */
    fun archive(allowed: (Scope) -> Boolean, stage: (Scope, Kind, File) -> Unit) {
        recoverIfNeeded()
        var count = 0
        for (story in root.listFiles().orEmpty().filter { it.isDirectory && HASH.matches(it.name) }.sortedBy { it.name }) {
            for (dir in story.listFiles().orEmpty().filter { it.isDirectory && HASH.matches(it.name) }.sortedBy { it.name }) {
                val kinds = Kind.entries.filter { File(dir, it.fileName).isFile }
                if (kinds.isEmpty()) continue
                val scope = readScope(dir)
                require(scope.storyKey == story.name && scope.key == dir.name) { "Conversation appearance owner doesn't match its storage." }
                if (!allowed(scope)) continue
                for (kind in kinds) {
                    require(++count <= MAX_ARCHIVE_IMAGES) { "Too many conversation images for backup." }
                    val file = File(dir, kind.fileName)
                    require(file.length() in 4..CharacterPhotoBank.MAX_JPEG_BYTES.toLong())
                    validateJpeg(file.readBytes())
                    stage(scope, kind, file)
                }
            }
        }
    }

    /** Validate and stage all data before replacing any files. The enclosing backup handles cross-store rollback. */
    fun replaceArchive(records: List<Archived>, read: (Archived) -> ByteArray) {
        require(records.size <= MAX_ARCHIVE_IMAGES && records.distinct().size == records.size) {
            "Too many or duplicate conversation appearance images."
        }
        recoverIfNeeded()
        val staged = Files.createTempDirectory(app.noBackupFilesDir.toPath(), "phone-contact-media-stage-").toFile()
        var promoted = false
        try {
            for (record in records) {
                val bytes = read(record)
                validateJpeg(bytes)
                install(staged, record.scope, record.kind, bytes)
            }
            if (root.exists()) Files.move(root.toPath(), recovery.toPath(), ATOMIC_MOVE)
            Files.move(staged.toPath(), root.toPath(), ATOMIC_MOVE)
            promoted = true
        } finally {
            staged.deleteRecursively()
            if (promoted) recovery.deleteRecursively() else recoverIfNeeded()
        }
    }

    fun requireVacant(records: List<Archived>) {
        recoverIfNeeded()
        require(records.distinct().size == records.size && records.size <= MAX_ARCHIVE_IMAGES)
        records.forEach { asset ->
            val dir = scopeDir(root, asset.scope)
            require(!File(dir, asset.kind.fileName).exists()) { "The World already has this conversation image." }
        }
    }

    fun appendArchive(records: List<Archived>, read: (Archived) -> ByteArray) {
        requireVacant(records)
        records.forEach { asset ->
            val jpeg = read(asset)
            validateJpeg(jpeg)
            install(root, asset.scope, asset.kind, jpeg)
        }
    }

    /** Recovery removes only the exact previously-vacant files named in its own private journal. */
    fun removeInterrupted(records: List<Archived>) {
        require(records.distinct().size == records.size && records.size <= MAX_ARCHIVE_IMAGES)
        recoverIfNeeded()
        records.forEach { asset ->
            val dir = scopeDir(root, asset.scope)
            if (dir.isDirectory) {
                if (File(dir, SCOPE_FILE).exists()) require(readScope(dir) == asset.scope)
                val file = File(dir, asset.kind.fileName)
                check(!file.exists() || file.delete()) { "Could not roll back imported conversation appearance." }
                if (Kind.entries.none { File(dir, it.fileName).isFile }) {
                    File(dir, SCOPE_FILE).delete()
                    dir.delete()
                    dir.parentFile?.delete()
                }
            }
        }
    }

    private fun recoverIfNeeded() {
        if (!recovery.exists()) return
        if (root.exists()) {
            check(recovery.deleteRecursively()) { "Could not clear the previous conversation appearance files." }
        } else Files.move(recovery.toPath(), root.toPath(), ATOMIC_MOVE)
    }

    private fun install(base: File, scope: Scope, kind: Kind, bytes: ByteArray) {
        val dir = scopeDir(base, scope)
        check(dir.isDirectory || dir.mkdirs()) { "Could not open conversation appearance storage." }
        val scopeFile = File(dir, SCOPE_FILE)
        if (!scopeFile.exists()) atomicWrite(scopeFile, JSONObject()
            .put("story", scope.storyId).put("persona", scope.personaId).put("contact", scope.contactId)
            .toString().toByteArray(Charsets.UTF_8))
        else require(readScope(dir) == scope) { "Conversation appearance owner does not match." }
        atomicWrite(File(dir, kind.fileName), bytes)
    }

    private fun atomicWrite(file: File, bytes: ByteArray) {
        val temp = File.createTempFile("contact-install-", ".tmp", file.parentFile)
        try {
            temp.outputStream().use {
                it.write(bytes)
                it.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally { temp.delete() }
    }

    private fun scopeDir(base: File, scope: Scope) = File(File(base, scope.storyKey), scope.key)

    private fun readScope(dir: File): Scope {
        val file = File(dir, SCOPE_FILE)
        require(file.length() in 1..4_096) { "Missing conversation appearance owner." }
        val saved = JSONObject(file.readText())
        require(saved.keys().asSequence().toSet() == setOf("story", "persona", "contact"))
        return Scope(saved.get("story") as String, saved.get("persona") as String, saved.get("contact") as String)
    }

    companion object {
        private const val SCOPE_FILE = "scope.json"
        private val HASH = Regex("[a-f0-9]{64}")
        const val MAX_ARCHIVE_IMAGES = 8_000
        private fun validId(value: String) = value.isNotBlank() && value.length <= 200 && value.none(Char::isISOControl)

        fun validateJpeg(bytes: ByteArray) {
            require(bytes.size in 4..CharacterPhotoBank.MAX_JPEG_BYTES && bytes[0] == 0xff.toByte() &&
                bytes[1] == 0xd8.toByte() && bytes[bytes.lastIndex - 1] == 0xff.toByte() &&
                bytes.last() == 0xd9.toByte()) { "Invalid conversation JPEG." }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            require(bounds.outMimeType == "image/jpeg" && bounds.outWidth in 1..960 && bounds.outHeight in 1..960) {
                "Invalid conversation image dimensions."
            }
        }
    }
}

@Composable
internal fun PhoneConversationBackdrop(file: File, modifier: Modifier = Modifier, revision: Long? = file.lastModified()) {
    Box(modifier.testTag("phone_conversation_wallpaper")) {
        PhoneLocalImage(file, Modifier.fillMaxSize(), revision)
        // Keep text and the composer readable in either Phone theme.
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background.copy(alpha = .62f)))
    }
}
