package com.example.phone

import android.content.Context
import android.util.AtomicFile
import com.example.phonelab.systems.PhoneStore
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest

internal data class PhoneGroupDraftUi(val text: String = "", val images: List<ByteArray> = emptyList())

/** Unsent group drafts are device-local and never exposed to members or portable archives. */
internal class PhoneGroupDraftStore(context: Context) {
    private val directory = File(context.noBackupFilesDir, "phone-group-drafts")

    fun read(target: StoryPhoneActions.Target, groupId: String): PhoneGroupDraftUi {
        val file = file(target, groupId)
        if (!file.baseFile.exists()) return PhoneGroupDraftUi()
        return synchronized(lock) {
            if (!file.baseFile.exists()) return@synchronized PhoneGroupDraftUi()
            DataInputStream(file.openRead()).use { input ->
                require(input.readInt() == FORMAT) { "This group draft could not be read." }
                val bytes = input.readInt()
                require(bytes in 0..MAX_TEXT_BYTES) { "This group draft text could not be read." }
                val text = ByteArray(bytes).also(input::readFully).decodeToString(throwOnInvalidSequence = true)
                require(text.length <= MAX_TEXT_CHARS) { "This group draft text could not be read." }
                val count = input.readInt()
                require(count in 0..PhoneStore.MAX_ATTACHMENTS) { "This group draft could not be read." }
                val images = List(count) {
                    val size = input.readInt()
                    require(size in 4..CharacterPhotoBank.MAX_JPEG_BYTES) { "A group draft photo could not be read." }
                    ByteArray(size).also(input::readFully).also(::validatePhoto)
                }
                require(input.read() == -1) { "This group draft could not be read." }
                PhoneGroupDraftUi(text, images)
            }
        }
    }

    fun write(target: StoryPhoneActions.Target, groupId: String, draft: PhoneGroupDraftUi) {
        require(draft.text.length <= MAX_TEXT_CHARS) { "Group texts can be up to $MAX_TEXT_CHARS characters." }
        require(draft.images.size <= PhoneStore.MAX_ATTACHMENTS) { "Attach up to four photos per message." }
        val text = draft.text.encodeToByteArray()
        require(text.size <= MAX_TEXT_BYTES)
        val images = draft.images.map { it.copyOf().also(::validatePhoto) }
        synchronized(lock) {
            val file = file(target, groupId)
            if (text.isEmpty() && images.isEmpty()) {
                file.delete()
                check(!file.baseFile.exists()) { "This group draft could not be cleared." }
                return@synchronized
            }
            check(file.baseFile.parentFile?.let { it.isDirectory || it.mkdirs() } == true) {
                "This group draft could not be saved."
            }
            val stream = file.startWrite()
            try {
                DataOutputStream(stream).apply {
                    writeInt(FORMAT)
                    writeInt(text.size)
                    write(text)
                    writeInt(images.size)
                    images.forEach { writeInt(it.size); write(it) }
                    flush()
                }
                file.finishWrite(stream)
            } catch (failure: Throwable) {
                file.failWrite(stream)
                throw failure
            }
        }
    }

    fun removeStory(storyId: String) {
        synchronized(lock) { File(directory, digest(storyId)).deleteRecursively() }
    }

    private fun validatePhoto(bytes: ByteArray) {
        require(bytes.size in 4..CharacterPhotoBank.MAX_JPEG_BYTES &&
            bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() &&
            bytes[bytes.lastIndex - 1] == 0xff.toByte() && bytes.last() == 0xd9.toByte()) {
            "A group draft photo is not a supported Phone JPEG."
        }
    }

    private fun file(target: StoryPhoneActions.Target, groupId: String): AtomicFile {
        require(target.chatId.isNotBlank() && target.personaId.isNotBlank() && groupId.isNotBlank())
        // Hash separately so IDs containing a delimiter cannot alias another owner.
        val story = File(directory, digest(target.chatId))
        return AtomicFile(File(File(story, digest(target.personaId)), digest(groupId)))
    }

    private fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        .joinToString("") { "%02x".format(it) }

    companion object {
        internal const val MAX_TEXT_CHARS = 4000
        private const val MAX_TEXT_BYTES = MAX_TEXT_CHARS * 4
        private const val FORMAT = 1
        private val lock = Any()
    }
}
