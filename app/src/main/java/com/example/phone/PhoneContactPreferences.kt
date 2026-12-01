package com.example.phone

import android.content.Context
import com.example.phonelab.systems.PhoneStore
import com.example.phonelab.systems.Speaker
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
 * Device-local UI preferences for one exact Story, Persona and stable contact.
 * Never alter the authored Character/NPC name, role, provider prompt, or thread ID.
 * Deliberately separate from archive data: restoring a backup does not import
 * nicknames, pins or read positions from another device.
 */
internal class PhoneContactPreferencesStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        "persona_phone_contact_preferences_v1", Context.MODE_PRIVATE
    )

    private fun key(target: StoryPhoneActions.Target, contactId: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(listOf(target.chatId, target.personaId, contactId).joinToString("\u0000").toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    fun read(target: StoryPhoneActions.Target, contactId: String): PhoneContactPreferences = runCatching {
        val root = JSONObject(prefs.getString(key(target, contactId), "{}") ?: "{}")
        val chapter = root.optInt("chapter", 0)
        val seq = root.optLong("sequence", 0)
        PhoneContactPreferences(
            alias = root.optString("alias").trim().take(80),
            pinned = root.optBoolean("pinned", false),
            readThrough = if (chapter > 0 && seq > 0) PhoneStore.MessagePosition(chapter, seq) else null
        )
    }.getOrDefault(PhoneContactPreferences())

    @Synchronized
    fun update(target: StoryPhoneActions.Target, contactId: String,
        change: (PhoneContactPreferences) -> PhoneContactPreferences): PhoneContactPreferences {
        val result = change(read(target, contactId))
        val safe = result.copy(alias = result.alias.trim().take(80))
        val json = JSONObject().put("alias", safe.alias).put("pinned", safe.pinned)
        safe.readThrough?.let { json.put("chapter", it.chapter).put("sequence", it.sequence) }
        prefs.edit().putString(key(target, contactId), json.toString()).apply()
        return safe
    }
}
