package com.example.phone

import android.content.Context
import android.util.AtomicFile
import com.example.phonelab.systems.PhoneStore
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest

/** Device-local composer images, not delivered texts or portable archive data. */
internal class PhoneAttachmentDrafts(context: Context) {
    private val directory = File(context.noBackupFilesDir, "phone-attachment-drafts")

    fun read(target: StoryPhoneActions.Target, contactId: String): List<ByteArray> {
        val file = file(target, contactId)
        if (!file.baseFile.exists()) return emptyList()
        return file.openRead().use { stream ->
            DataInputStream(stream).use { input ->
                val count = input.readInt()
                require(count in 1..PhoneStore.MAX_ATTACHMENTS) { "This draft could not be read." }
                List(count) {
                    val size = input.readInt()
                    require(size in 1..CharacterPhotoBank.MAX_JPEG_BYTES) { "This draft attachment could not be read." }
                    validated(ByteArray(size).also(input::readFully))
                }.also { require(input.read() == -1) { "This draft attachment could not be read." } }
            }
        }
    }

    fun write(target: StoryPhoneActions.Target, contactId: String, images: List<ByteArray>) {
        require(images.size <= PhoneStore.MAX_ATTACHMENTS) { "Attach up to four photos per text." }
        val safe = images.map(::validated)
        val file = file(target, contactId)
        if (safe.isEmpty()) {
            file.delete()
            check(!file.baseFile.exists()) { "The draft attachments could not be cleared." }
            return
        }
        check(file.baseFile.parentFile?.let { it.isDirectory || it.mkdirs() } == true) { "The draft could not be saved." }
        val stream = file.startWrite()
        try {
            DataOutputStream(stream).apply {
                writeInt(safe.size)
                safe.forEach { writeInt(it.size); write(it) }
                flush()
            }
            file.finishWrite(stream)
        } catch (failure: Throwable) {
            file.failWrite(stream)
            throw failure
        }
    }

    private fun validated(bytes: ByteArray): ByteArray {
        require(bytes.size in 4..CharacterPhotoBank.MAX_JPEG_BYTES &&
            bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() &&
            bytes[bytes.lastIndex - 1] == 0xff.toByte() && bytes.last() == 0xd9.toByte()) {
            "This draft attachment is not a supported Phone JPEG."
        }
        return bytes.copyOf()
    }

    private fun file(target: StoryPhoneActions.Target, contactId: String): AtomicFile {
        fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val story = File(directory, digest(target.chatId))
        return AtomicFile(File(story, digest(target.personaId + "\u0000" + contactId)))
    }

    fun removeStory(chatId: String) {
        val id = MessageDigest.getInstance("SHA-256").digest(chatId.toByteArray())
            .joinToString("") { "%02x".format(it) }
        File(directory, id).deleteRecursively()
    }
}
