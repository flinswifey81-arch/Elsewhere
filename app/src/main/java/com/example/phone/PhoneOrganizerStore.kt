package com.example.phone

import android.content.Context
import com.example.domain.repository.AppDataMaintenanceCoordinator
import com.example.domain.repository.AppDataRevision
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale
import java.util.UUID

internal data class PhoneOrganizerScope(val storyId: String, val personaId: String)
internal data class PhoneNoteCheck(val text: String, val checked: Boolean = false)
internal data class PhonePersonaNote(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val body: String = "",
    val checklist: List<PhoneNoteCheck> = emptyList(),
    val pinned: Boolean = false,
    val createdAt: Long = 0,
    val modifiedAt: Long = 0
) {
    fun matches(raw: String): Boolean {
        val query = raw.trim().lowercase(Locale.ROOT)
        return query.isEmpty() || sequenceOf(title, body).plus(checklist.asSequence().map { it.text })
            .any { query in it.lowercase(Locale.ROOT) }
    }

    fun reviewedStoryText(): String = buildString {
        appendLine(title.ifBlank { "Persona note" })
        if (body.isNotBlank()) appendLine(body)
        checklist.forEach { item ->
            appendLine((if (item.checked) "[x] " else "[ ] ") + item.text)
        }
    }.trim()
}

internal data class PhoneCalendarEvent(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val description: String = "",
    val location: String = "",
    val participants: String = "",
    val date: LocalDate,
    // Missing start time means all-day. End is optional and must be on the same fictional day.
    val start: LocalTime? = null,
    val end: LocalTime? = null,
    val reminderMinutes: Int? = null
) {
    val startDateTime: LocalDateTime get() = date.atTime(start ?: LocalTime.MIDNIGHT)
}

internal data class PhoneCalendarReminder(
    val sourceId: String,
    val scope: PhoneOrganizerScope,
    val eventId: String,
    val title: String,
    val dueAt: LocalDateTime,
    val eventAt: LocalDateTime
)

internal data class PhoneOrganizerData(
    val scope: PhoneOrganizerScope,
    val notes: List<PhonePersonaNote> = emptyList(),
    val events: List<PhoneCalendarEvent> = emptyList(),
    val fictionalNow: LocalDateTime? = null
)

internal class PhoneOrganizerStore(
    context: Context,
    private val now: () -> Long = System::currentTimeMillis
) {
    private val coordinator = AppDataMaintenanceCoordinator.Global
    private val prefs = context.applicationContext.getSharedPreferences("persona_phone_organizer_v1", Context.MODE_PRIVATE)

    val changes: StateFlow<Long> = globalChanges.asStateFlow()

    fun captureRevision(): AppDataRevision = coordinator.captureRevision()

    fun read(scope: PhoneOrganizerScope): PhoneOrganizerData {
        checkScope(scope)
        val raw = prefs.getString(scope.persistentKey(), null) ?: return PhoneOrganizerData(scope)
        return decodeData(JSONObject(raw)).also { check(it.scope == scope) { "Organizer scope mismatch." } }
    }

    suspend fun saveNote(
        scope: PhoneOrganizerScope,
        note: PhonePersonaNote,
        revision: AppDataRevision = captureRevision()
    ): PhoneOrganizerData = mutate(scope, revision) { data ->
        val previous = data.notes.firstOrNull { it.id == note.id }
        val stamp = maxOf(1, now(), previous?.modifiedAt ?: 0)
        val saved = note.copy(title = note.title.trim(), createdAt = previous?.createdAt ?: stamp, modifiedAt = stamp)
        validateNote(saved)
        data.copy(notes = data.notes.filterNot { it.id == saved.id } + saved)
    }

    suspend fun deleteNote(
        scope: PhoneOrganizerScope,
        id: String,
        revision: AppDataRevision = captureRevision()
    ): PhoneOrganizerData = mutate(scope, revision) { it.copy(notes = it.notes.filterNot { note -> note.id == id }) }

    suspend fun saveEvent(
        scope: PhoneOrganizerScope,
        event: PhoneCalendarEvent,
        revision: AppDataRevision = captureRevision()
    ): PhoneOrganizerData = mutate(scope, revision) { data ->
        val saved = event.copy(title = event.title.trim())
        validateEvent(saved)
        data.copy(events = data.events.filterNot { it.id == saved.id } + saved)
    }

    suspend fun deleteEvent(
        scope: PhoneOrganizerScope,
        id: String,
        revision: AppDataRevision = captureRevision()
    ): PhoneOrganizerData = mutate(scope, revision) { it.copy(events = it.events.filterNot { event -> event.id == id }) }

    suspend fun setFictionalNow(
        scope: PhoneOrganizerScope,
        fictionalNow: LocalDateTime?,
        revision: AppDataRevision = captureRevision()
    ): PhoneOrganizerData = mutate(scope, revision) { it.copy(fictionalNow = fictionalNow) }

    /** Only an explicitly authored narrative clock can make a reminder due. */
    fun reminders(scope: PhoneOrganizerScope, narrativeNow: LocalDateTime? = null): List<PhoneCalendarReminder> {
        val data = read(scope)
        val effectiveNow = narrativeNow ?: data.fictionalNow ?: return emptyList()
        return data.events.mapNotNull { event ->
            val lead = event.reminderMinutes ?: return@mapNotNull null
            val starts = event.startDateTime
            val due = starts.minusMinutes(lead.toLong())
            val ends = event.end?.let(event.date::atTime) ?: if (event.start == null) {
                event.date.atTime(LocalTime.MAX)
            } else {
                starts.plusHours(1)
            }
            if (effectiveNow.isBefore(due) || effectiveNow.isAfter(ends)) return@mapNotNull null
            PhoneCalendarReminder(
                sourceId = "calendar:${scope.persistentKey()}:${event.id}:$due",
                scope = scope, eventId = event.id, title = event.title, dueAt = due, eventAt = starts
            )
        }.sortedWith(compareBy({ it.dueAt }, { it.eventId }))
    }

    /** Call under the enclosing maintenance lease when part of an app or World archive. */
    fun backupSnapshot(scope: PhoneOrganizerScope? = null): JSONObject {
        val rows = if (scope == null) allData() else listOf(read(scope)).filterNot { it.isEmpty() }
        return encodeSnapshot(rows)
    }

    fun backupSnapshotForStories(storyIds: Set<String>): JSONObject =
        encodeSnapshot(allData().filter { it.scope.storyId in storyIds })

    fun backupSnapshotForOwners(owners: Set<Pair<String, String>>): JSONObject =
        encodeSnapshot(owners.sortedWith(compareBy({ it.first }, { it.second })).map { (story, persona) ->
            read(PhoneOrganizerScope(story, persona))
        }.filterNot { it.isEmpty() })

    private fun encodeSnapshot(rows: List<PhoneOrganizerData>): JSONObject =
        JSONObject().put("version", 1).put("scopes", JSONArray().apply {
            rows.forEach { put(encodeData(it)) }
        }).also(::validateBackup)

    fun validateBackup(snapshot: JSONObject): List<PhoneOrganizerData> {
        require(snapshot.toString().toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "Organizer archive exceeds 4 MiB." }
        require(snapshot.getInt("version") == 1) { "Unsupported organizer archive version." }
        val rows = snapshot.getJSONArray("scopes").decode(MAX_SCOPES, ::decodeData)
        require(rows.map { it.scope }.distinct().size == rows.size) { "Duplicate organizer owners in archive." }
        return rows
    }

    /** Atomic SharedPreferences write after complete validation. Outer backup owns its rollback. */
    fun replaceBackup(snapshot: JSONObject) = replaceRows(validateBackup(snapshot))

    /** Merge by explicitly remapped owner, never by display name; reject different same-ID contents. */
    fun mergeBackup(snapshot: JSONObject, remap: (PhoneOrganizerScope) -> PhoneOrganizerScope?) {
        val incoming = validateBackup(snapshot)
        val mapped = incoming.map { row ->
            row.copy(scope = requireNotNull(remap(row.scope)) { "Organizer owner is outside the imported World." })
        }
        require(mapped.map { it.scope }.distinct().size == mapped.size) { "Organizer owners collide after import." }
        val result = allData().associateBy { it.scope }.toMutableMap()
        mapped.forEach { row ->
            val existing = result[row.scope] ?: PhoneOrganizerData(row.scope)
            result[row.scope] = existing.copy(
                notes = mergeDistinct(existing.notes, row.notes, PhonePersonaNote::id),
                events = mergeDistinct(existing.events, row.events, PhoneCalendarEvent::id),
                fictionalNow = existing.fictionalNow ?: row.fictionalNow
            )
        }
        replaceRows(result.values.toList())
    }

    /** Caller holds the Story deletion maintenance lease. */
    fun deleteStory(storyId: String) = replaceRows(allData().filterNot { it.scope.storyId == storyId })

    private fun allData(): List<PhoneOrganizerData> = prefs.all.map { (key, raw) ->
        decodeData(JSONObject(raw as String)).also { check(key == it.scope.persistentKey()) }
    }.sortedWith(compareBy({ it.scope.storyId }, { it.scope.personaId }))

    private fun replaceRows(rows: List<PhoneOrganizerData>) {
        val prepared = rows.filterNot { it.isEmpty() }.associate { data ->
            validateData(data)
            data.scope.persistentKey() to encodeData(data).toString()
        }
        require(prepared.size <= MAX_SCOPES && prepared.values.sumOf { it.toByteArray().size + 1 } <= MAX_BYTES - 256) {
            "Persona Phone organizer storage is full."
        }
        val editor = prefs.edit().clear()
        prepared.forEach { (key, raw) -> editor.putString(key, raw) }
        check(editor.commit()) { "Could not save Persona Phone organizer data." }
        globalChanges.update { it + 1 }
    }

    private suspend fun mutate(
        scope: PhoneOrganizerScope,
        revision: AppDataRevision,
        update: (PhoneOrganizerData) -> PhoneOrganizerData
    ): PhoneOrganizerData = withContext(Dispatchers.IO) {
        coordinator.withMutation(revision) {
            val current = read(scope)
            val changed = update(current)
            validateData(changed)
            val raw = encodeData(changed).toString()
            val key = scope.persistentKey()
            val otherRows = prefs.all.filterKeys { it != key }
            require(otherRows.size < MAX_SCOPES &&
                otherRows.values.sumOf { (it as String).toByteArray().size + 1 } + raw.toByteArray().size < MAX_BYTES - 256) {
                "Persona Phone organizer storage is full."
            }
            val editor = prefs.edit()
            if (changed.isEmpty()) editor.remove(key) else editor.putString(key, raw)
            check(editor.commit()) { "Could not save Persona Phone organizer data." }
            globalChanges.update { it + 1 }
            changed
        }
    }

    private fun validateData(data: PhoneOrganizerData) {
        checkScope(data.scope)
        require(data.fictionalNow == null || data.fictionalNow.year in 1..9999) { "Invalid fictional clock year." }
        require(data.notes.size <= MAX_ENTRIES && data.events.size <= MAX_ENTRIES) { "Too many organizer entries." }
        require(data.notes.distinctBy { it.id }.size == data.notes.size &&
            data.events.distinctBy { it.id }.size == data.events.size) { "Duplicate organizer entry IDs." }
        data.notes.forEach(::validateNote)
        data.events.forEach(::validateEvent)
    }

    private fun validateNote(value: PhonePersonaNote) {
        requireId(value.id)
        require(value.title.length <= MAX_TITLE && value.body.length <= MAX_BODY) { "Note title or body is too long." }
        require(value.checklist.size <= MAX_CHECK_ITEMS &&
            value.checklist.all { it.text.isNotBlank() && it.text.length <= MAX_CHECK_TEXT }) { "Invalid note checklist." }
        require(value.title.isNotBlank() || value.body.isNotBlank() || value.checklist.isNotEmpty()) { "Enter a note first." }
        require(value.createdAt > 0 && value.modifiedAt >= value.createdAt) { "Invalid note timestamps." }
    }

    private fun validateEvent(value: PhoneCalendarEvent) {
        requireId(value.id)
        require(value.title.isNotBlank() && value.title.length <= MAX_TITLE) { "Enter a valid event title." }
        require(value.description.length <= MAX_BODY && value.location.length <= 240 && value.participants.length <= 500) {
            "Event details are too long."
        }
        require(value.date.year in 1..9999) { "Event date must use a year from 0001 to 9999." }
        require(value.end == null || value.start != null && !value.end.isBefore(value.start)) {
            "End time cannot be earlier than start time."
        }
        require(value.reminderMinutes == null || value.reminderMinutes in 0..10080) { "Invalid reminder lead time." }
    }

    private fun decodeData(json: JSONObject): PhoneOrganizerData {
        val scope = PhoneOrganizerScope(json.getString("story"), json.getString("persona"))
        val notes = json.getJSONArray("notes").decode(MAX_ENTRIES) { note ->
            PhonePersonaNote(note.getString("id"), note.getString("title"), note.getString("body"),
                note.getJSONArray("checklist").decode(MAX_CHECK_ITEMS) {
                    PhoneNoteCheck(it.getString("text"), it.getBoolean("checked"))
                }, note.getBoolean("pinned"), note.getLong("createdAt"), note.getLong("modifiedAt"))
        }
        val events = json.getJSONArray("events").decode(MAX_ENTRIES) { event ->
            PhoneCalendarEvent(event.getString("id"), event.getString("title"), event.getString("description"),
                event.getString("location"), event.getString("participants"), LocalDate.parse(event.getString("date")),
                event.takeIf { it.has("start") }?.getString("start")?.let(LocalTime::parse),
                event.takeIf { it.has("end") }?.getString("end")?.let(LocalTime::parse),
                event.takeIf { it.has("reminderMinutes") }?.getInt("reminderMinutes"))
        }
        val fictionalNow = json.takeIf { it.has("fictionalNow") }?.getString("fictionalNow")?.let(LocalDateTime::parse)
        return PhoneOrganizerData(scope, notes, events, fictionalNow).also(::validateData)
    }

    private fun encodeData(data: PhoneOrganizerData): JSONObject = JSONObject()
        .put("story", data.scope.storyId).put("persona", data.scope.personaId)
        .apply { data.fictionalNow?.let { put("fictionalNow", it.toString()) } }
        .put("notes", JSONArray().apply { data.notes.sortedBy { it.id }.forEach { note ->
            put(JSONObject().put("id", note.id).put("title", note.title).put("body", note.body)
                .put("createdAt", note.createdAt).put("modifiedAt", note.modifiedAt).put("pinned", note.pinned)
                .put("checklist", JSONArray().apply { note.checklist.forEach {
                    put(JSONObject().put("text", it.text).put("checked", it.checked))
                } }))
        } })
        .put("events", JSONArray().apply { data.events.sortedBy { it.id }.forEach { event ->
            put(JSONObject().put("id", event.id).put("title", event.title).put("description", event.description)
                .put("location", event.location).put("participants", event.participants).put("date", event.date.toString())
                .apply {
                    event.start?.let { put("start", it.toString()) }
                    event.end?.let { put("end", it.toString()) }
                    event.reminderMinutes?.let { put("reminderMinutes", it) }
                })
        } })

    companion object {
        private val globalChanges = MutableStateFlow(0L)

        const val MAX_TITLE = 120
        const val MAX_BODY = 12_000
        const val MAX_CHECK_ITEMS = 100
        const val MAX_CHECK_TEXT = 500
        private const val MAX_ENTRIES = 500
        private const val MAX_SCOPES = 512
        private const val MAX_BYTES = 4 * 1024 * 1024

        private fun requireId(value: String) {
            require(value.isNotBlank() && value.length <= 200 && value.none(Char::isISOControl)) { "Invalid organizer identity." }
        }
        private fun checkScope(scope: PhoneOrganizerScope) {
            requireId(scope.storyId)
            requireId(scope.personaId)
        }

        private fun PhoneOrganizerScope.persistentKey(): String = MessageDigest.getInstance("SHA-256")
            .digest("$storyId\u0000$personaId".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

        private fun PhoneOrganizerData.isEmpty(): Boolean = notes.isEmpty() && events.isEmpty() && fictionalNow == null

        private fun <T> JSONArray.decode(limit: Int, item: (JSONObject) -> T): List<T> {
            require(length() <= limit) { "Organizer archive has too many records." }
            return List(length()) { item(getJSONObject(it)) }
        }

        private fun <T> mergeDistinct(base: List<T>, added: List<T>, id: (T) -> String): List<T> {
            val merged = base.associateBy(id).toMutableMap()
            added.forEach { item ->
                val old = merged[id(item)]
                require(old == null || old == item) { "An organizer entry with the same ID has different contents." }
                merged[id(item)] = item
            }
            return merged.values.toList()
        }
    }
}
