package com.example.phone

import android.content.Context
import com.example.domain.repository.AppDataMaintenanceCoordinator
import com.example.domain.repository.AppDataRevision
import com.example.phonelab.systems.PhoneStore
import com.example.phonelab.systems.Speaker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.security.MessageDigest

internal data class PhoneContactPreferences(
    val alias: String = "",
    val pinned: Boolean = false,
    val readThrough: PhoneStore.MessagePosition? = null
) {
    fun displayName(canonicalName: String): String = alias.ifBlank { canonicalName }

    // The count in the launcher is a count of conversations, never a claim
    // about the number of individual unseen messages in a paginated history.
    fun unread(contact: StoryPhoneActions.Contact): Boolean {
        val latest = contact.latestPosition ?: return false
        if (contact.latest?.speaker != Speaker.CONTACT) return false
        val marker = readThrough ?: return true
        return latest > marker
    }

    fun markRead(position: PhoneStore.MessagePosition): PhoneContactPreferences =
        if (readThrough == null || position > readThrough) copy(readThrough = position) else this
}

/**
 * UI preferences for one exact Story, Persona and stable contact.
 * Never alter the authored Character/NPC name, role, provider prompt, or thread ID.
 * Full backups keep the original scope key and preserve the stored text sequence.
 */
internal class PhoneContactPreferencesStore(context: Context) {
    private val coordinator = AppDataMaintenanceCoordinator.Global
    private val prefs = context.applicationContext.getSharedPreferences(
        "persona_phone_contact_preferences_v1", Context.MODE_PRIVATE
    )

    private fun key(target: StoryPhoneActions.Target, contactId: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(listOf(target.chatId, target.personaId, contactId).joinToString("\u0000").toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    fun read(target: StoryPhoneActions.Target, contactId: String): PhoneContactPreferences = runCatching {
        decode(JSONObject(prefs.getString(key(target, contactId), "{}") ?: "{}"))
    }.getOrDefault(PhoneContactPreferences())

    private fun decode(root: JSONObject): PhoneContactPreferences {
        val chapter = root.optInt("chapter", 0)
        val seq = root.optLong("sequence", 0)
        return PhoneContactPreferences(
            alias = root.optString("alias").trim().take(80),
            pinned = root.optBoolean("pinned", false),
            readThrough = if (chapter > 0 && seq > 0) PhoneStore.MessagePosition(chapter, seq) else null
        )
    }

    private fun encode(value: PhoneContactPreferences): JSONObject =
        JSONObject().put("alias", value.alias).put("pinned", value.pinned).apply {
            value.readThrough?.let { put("chapter", it.chapter).put("sequence", it.sequence) }
        }

    fun captureRevision(): AppDataRevision = coordinator.captureRevision()

    suspend fun update(
        target: StoryPhoneActions.Target,
        contactId: String,
        revision: AppDataRevision = captureRevision(),
        change: (PhoneContactPreferences) -> PhoneContactPreferences,
    ): PhoneContactPreferences = withContext(Dispatchers.IO) {
        coordinator.withMutation(revision) {
            val current = read(target, contactId)
            val result = change(current)
            val safe = result.copy(alias = result.alias.trim().take(80))
            if (safe != current) {
                check(prefs.edit().putString(key(target, contactId), encode(safe).toString()).commit()) {
                    "Could not save contact preferences."
                }
            }
            safe
        }
    }

    // The backup coordinator holds the maintenance lease during snapshot and replacement.
    fun backupSnapshot(): JSONObject {
        val entries = prefs.all
        require(entries.size <= MAX_BACKUP_CONTACTS) { "Too many saved contact preferences for backup." }
        return JSONObject().apply {
            entries.entries.sortedBy { it.key }.forEach { (key, raw) ->
                put(key, JSONObject(raw as String))
            }
        }
    }

    fun validateBackup(snapshot: JSONObject): Map<String, PhoneContactPreferences> {
        require(snapshot.length() <= MAX_BACKUP_CONTACTS) { "Too many saved contact preferences for backup." }
        return snapshot.keys().asSequence().associateWith { key ->
            require(SCOPE_KEY.matches(key)) { "Invalid Phone contact preference scope." }
            val row = snapshot.getJSONObject(key)
            val fields = row.keys().asSequence().toSet()
            require(fields == BASE_FIELDS || fields == BASE_FIELDS + READ_FIELDS) {
                "Invalid Phone contact preference fields."
            }
            val alias = row.get("alias")
            require(alias is String && alias.length <= 80 && row.get("pinned") is Boolean) {
                "Invalid Phone contact presentation."
            }
            if (fields.containsAll(READ_FIELDS)) {
                val chapter = row.get("chapter")
                val sequence = row.get("sequence")
                require((chapter is Int || chapter is Long) && (chapter as Number).toLong() in 1..Int.MAX_VALUE.toLong() &&
                    (sequence is Int || sequence is Long) && (sequence as Number).toLong() > 0) {
                    "Invalid Phone read position."
                }
            }
            decode(row)
        }
    }

    fun replaceBackup(contacts: Map<String, PhoneContactPreferences>) {
        val edit = prefs.edit().clear()
        contacts.forEach { (key, value) -> edit.putString(key, encode(value).toString()) }
        check(edit.commit()) { "Could not restore Phone contact preferences." }
    }

    private companion object {
        const val MAX_BACKUP_CONTACTS = 100_000
        val SCOPE_KEY = Regex("[a-f0-9]{64}")
        val BASE_FIELDS = setOf("alias", "pinned")
        val READ_FIELDS = setOf("chapter", "sequence")
    }
}
