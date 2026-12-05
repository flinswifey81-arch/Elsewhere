package com.example.phone

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

internal enum class PhoneNotificationPrivacy { HIDDEN, TITLE_ONLY, PREVIEW }
internal enum class PhoneActivityKind { TEXT, GROUP_TEXT, PULSE, CALENDAR }

/** A navigation target is data, not an Android intent; it is rechecked in the current Phone scope. */
internal data class PhoneActivityLink(val kind: PhoneActivityKind, val destination: String, val itemId: String)
internal data class PhoneActivityNotice(
    val id: String, val time: Long, val title: String, val preview: String, val link: PhoneActivityLink
)
internal data class PhoneNotificationOptions(
    val lockOnOpen: Boolean = false,
    val privacy: PhoneNotificationPrivacy = PhoneNotificationPrivacy.TITLE_ONLY,
    val storyBanners: Boolean = false
)
internal data class PhoneNoticeRow(val notice: PhoneActivityNotice, val unread: Boolean)

internal class PhoneNotificationState(context: Context) {
    private val directory = File(context.applicationContext.noBackupFilesDir, "persona-phone-notifications")
    private data class State(val options: PhoneNotificationOptions, val read: Set<String>, val dismissed: Set<String>)
    private companion object {
        val lock = Any()
        const val LIMIT = 30_000
    }

    fun options(owner: StoryPhoneActions.Target): PhoneNotificationOptions = synchronized(lock) { read(owner).options }

    fun options(owner: StoryPhoneActions.Target, options: PhoneNotificationOptions) = mutate(owner) {
        it.copy(options = options)
    }

    fun rows(owner: StoryPhoneActions.Target, current: List<PhoneActivityNotice>): List<PhoneNoticeRow> = synchronized(lock) {
        val state = read(owner)
        current.distinctBy { it.id }.filterNot { it.id in state.dismissed }
            .sortedWith(compareByDescending<PhoneActivityNotice> { it.time }.thenBy { it.id })
            .map { PhoneNoticeRow(it, it.id !in state.read) }
    }

    fun markRead(owner: StoryPhoneActions.Target, item: PhoneActivityNotice) = markRead(owner, listOf(item))

    fun markRead(owner: StoryPhoneActions.Target, items: List<PhoneActivityNotice>) = mutate(owner) {
        it.copy(read = it.read + (items.map(PhoneActivityNotice::id).toSet() - it.dismissed))
    }

    fun dismiss(owner: StoryPhoneActions.Target, item: PhoneActivityNotice) = clear(owner, listOf(item))

    fun clear(owner: StoryPhoneActions.Target, current: List<PhoneActivityNotice>) = mutate(owner) {
        val ids = current.map { it.id }.toSet()
        it.copy(read = it.read - ids, dismissed = it.dismissed + ids)
    }

    private fun file(owner: StoryPhoneActions.Target): File {
        fun digest(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(File(directory, digest(owner.chatId)), digest(owner.personaId) + ".json")
    }

    fun deleteStory(storyId: String) = synchronized(lock) {
        file(StoryPhoneActions.Target(storyId, "")).parentFile?.deleteRecursively()
        Unit
    }

    fun backupSnapshot(owners: Set<Pair<String, String>>): JSONArray = synchronized(lock) {
        JSONArray(owners.sortedWith(compareBy({ it.first }, { it.second })).mapNotNull { (story, persona) ->
            val owner = StoryPhoneActions.Target(story, persona)
            if (!file(owner).isFile) return@mapNotNull null
            encode(read(owner)).put("story", story).put("persona", persona)
        })
    }

    fun validateBackup(snapshot: JSONArray, owners: Set<Pair<String, String>>) {
        decodeBackup(snapshot, owners)
    }

    fun replaceBackup(snapshot: JSONArray, owners: Set<Pair<String, String>>) = synchronized(lock) {
        val items = decodeBackup(snapshot, owners)
        val stage = java.nio.file.Files.createTempDirectory(directory.parentFile!!.toPath(), "phone-notice-stage-").toFile()
        val previous = File(directory.parentFile, "persona-phone-notifications-previous")
        check(!previous.exists() || directory.exists() || previous.renameTo(directory)) { "Cannot recover Phone notices." }
        check(!previous.exists() || previous.deleteRecursively()) { "Cannot clear old Phone notices." }
        try {
            for ((owner, item) in items) {
                val relative = file(owner).relativeTo(directory)
                val destination = File(stage, relative.path)
                check(destination.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
                destination.outputStream().use { it.write(encode(item).toString().toByteArray(Charsets.UTF_8)); it.fd.sync() }
            }
            if (directory.exists()) check(directory.renameTo(previous)) { "Cannot stage old Phone notices." }
            if (!stage.renameTo(directory)) {
                if (previous.exists()) check(previous.renameTo(directory)) { "Cannot recover Phone notices." }
                error("Cannot apply restored Phone notices.")
            }
        } finally {
            stage.deleteRecursively()
            if (directory.exists()) previous.deleteRecursively()
        }
    }

    private fun decodeBackup(snapshot: JSONArray, owners: Set<Pair<String, String>>): Map<StoryPhoneActions.Target, State> {
        require(snapshot.length() <= minOf(owners.size, LIMIT)) { "Too many Phone notification owners." }
        val result = linkedMapOf<StoryPhoneActions.Target, State>()
        repeat(snapshot.length()) { index ->
            val row = snapshot.getJSONObject(index)
            require(row.keys().asSequence().toSet() == setOf("story", "persona", "lock", "privacy", "banners", "read", "dismissed"))
            val story = row.get("story") as String
            val persona = row.get("persona") as String
            require(story to persona in owners) { "Notification history is outside the backup's Story or Persona." }
            fun ids(field: String): Set<String> {
                val array = row.getJSONArray(field)
                require(array.length() <= LIMIT)
                return (0 until array.length()).map { (array.get(it) as String).also { id ->
                    require(id.matches(Regex("[a-f0-9]{64}")))
                } }.toSet().also { require(it.size == array.length()) }
            }
            val read = ids("read")
            val dismissed = ids("dismissed")
            require(read.intersect(dismissed).isEmpty())
            val item = State(PhoneNotificationOptions(row.get("lock") as Boolean,
                PhoneNotificationPrivacy.valueOf(row.get("privacy") as String), row.get("banners") as Boolean), read, dismissed)
            require(result.put(StoryPhoneActions.Target(story, persona), item) == null)
        }
        return result
    }

    private fun encode(state: State) = JSONObject().put("lock", state.options.lockOnOpen)
        .put("privacy", state.options.privacy.name).put("banners", state.options.storyBanners)
        .put("read", JSONArray(state.read.toList())).put("dismissed", JSONArray(state.dismissed.toList()))

    private fun read(owner: StoryPhoneActions.Target): State {
        val path = file(owner)
        val source = runCatching {
            AtomicFile(path).openRead().bufferedReader().use { JSONObject(it.readText()) }
        }.getOrNull() ?: JSONObject()
        fun set(key: String): Set<String> {
            val a = source.optJSONArray(key) ?: return emptySet()
            return (0 until minOf(a.length(), LIMIT)).mapNotNull { a.optString(it).takeIf(String::isNotBlank) }.toSet()
        }
        return State(
            PhoneNotificationOptions(
                source.optBoolean("lock"),
                PhoneNotificationPrivacy.entries.firstOrNull { it.name == source.optString("privacy") }
                    ?: PhoneNotificationPrivacy.TITLE_ONLY,
                source.optBoolean("banners")
            ), set("read"), set("dismissed")
        )
    }

    private fun mutate(owner: StoryPhoneActions.Target, block: (State) -> State) = synchronized(lock) {
        val old = read(owner)
        val state = block(old)
        if (state == old) return@synchronized
        require(state.read.size <= LIMIT && state.dismissed.size <= LIMIT) { "Phone notification history is full." }
        val path = file(owner)
        check(path.parentFile?.let { it.isDirectory || it.mkdirs() } == true) { "Could not open notification storage." }
        val json = encode(state)
        val target = AtomicFile(path)
        val output = target.startWrite()
        try {
            output.write(json.toString().toByteArray(Charsets.UTF_8))
            target.finishWrite(output)
        } catch (error: Throwable) {
            target.failWrite(output)
            throw error
        }
    }
}

internal fun phoneNoticeId(link: PhoneActivityLink): String = MessageDigest.getInstance("SHA-256")
    .digest(listOf(link.kind.name, link.destination, link.itemId).joinToString("") { "${it.length}:$it" }.toByteArray())
    .joinToString("") { "%02x".format(it) }
