package com.example.domain.world

import android.content.Context
import com.example.data.model.ScenarioCodec
import com.example.phone.PhoneContactMediaStore
import com.example.phone.LOCK_SCREEN_APPEARANCE_ID
import com.example.phonelab.PulseJson
import com.example.phonelab.PulseImportStore
import com.example.phonelab.systems.PhoneScope
import com.example.phonelab.systems.PhoneStore
import com.example.phonelab.systems.ThreadKey
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** The encrypted World carries selected phone histories, not device-global Phone preferences. */
internal object WorldPhoneArchive {
    const val PATH = "assets/phone/history.json"
    private val identityFields = setOf("world", "campaign", "persona", "contact")
    private val rowTables = listOf("phone_contact", "phone_text", "phone_carry", "phone_source", "phone_generation", "phone_photo")

    suspend fun capture(context: Context, state: WorldArchiveStateV1): String? {
        val scope = Scopes(state)
        val rows = PhoneStore(context).use { it.exportBackupRows { thread -> scope.accepts(thread) } }
        filterPhotos(rows, scope, strict = false)
        val pulse = JSONObject()
        scope.pulseWorlds.forEach { (oldWorld, oldCampaigns) ->
            val saved = pulseFile(context, oldWorld)
            if (saved.isFile) {
                require(saved.length() in 1..WorldArchiveManifestCodec.MAX_ENTRY_BYTES) { "Selected World Pulse is too large." }
                val sliced = projectPulse(saved.readText(), oldCampaigns.associateWith { it },
                    state.personas.associate { it.personaId to it.personaId }, strictScope = false)
                if (sliced != "{}") pulse.put(oldWorld, sliced)
            }
        }
        val media = WorldPhoneMediaArchive.capture(context, state)
        val extras = WorldPhoneExtrasArchive.capture(context, state, scope::acceptsAppearance)
        if (rows.getJSONArray("phone_contact").length() == 0 && pulse.length() == 0 && media == null && extras == null) return null
        return JSONObject().put("version", if (extras == null) 2 else 3).put("rows", rows).put("pulse", pulse)
            .put("media", media ?: JSONObject.NULL).apply { if (extras != null) put("extras", extras) }.toString()
    }

    data class Projection(
        val rows: JSONObject, val keys: Set<ThreadKey>, val pulse: Map<String, String>,
        val media: WorldPhoneMediaArchive.Projection?,
        val extras: WorldPhoneExtrasArchive.Projection? = null
    )

    fun validateAndRemap(
        context: Context,
        raw: String,
        source: WorldArchiveStateV1,
        target: WorldArchiveStateV1,
        plan: WorldArchiveIdRemapPlan
    ): Projection {
        require(PulseJson.parse(raw) is Map<*, *>) { "Invalid World Phone history." }
        val payload = JSONObject(raw)
        val version = payload.get("version")
        val fields = setOf("version", "rows", "pulse")
        require(when (version) {
            1 -> payload.keys().asSequence().toSet() == fields
            2 -> payload.keys().asSequence().toSet() == fields + "media"
            3 -> payload.keys().asSequence().toSet() == fields + setOf("media", "extras")
            else -> false
        }) { "Unsupported World Phone archive version." }
        val scopes = Scopes(source)
        val oldRows = payload.getJSONObject("rows")
        PhoneStore(context).use { it.validateBackupRows(oldRows) { key -> scopes.accepts(key) } }
        filterPhotos(oldRows, scopes, strict = true)
        val remappedScopes = Scopes(target)
        val remapped = JSONObject()
        val keys = linkedSetOf<ThreadKey>()
        // Before replay provenance existed, the shipped app identified a second bubble
        // by the exact first-ID + "-2" relation. Preserve only that checked relation when
        // IDs are regenerated for an additive World, including references from other tables.
        val lastInChapter = mutableMapOf<Pair<ThreadKey, Int>, JSONObject>()
        val oldSecondToFirst = mutableMapOf<Pair<ThreadKey, String>, String>()
        val orderedTexts = oldRows.getJSONArray("phone_text").let { texts ->
            (0 until texts.length()).map(texts::getJSONObject).sortedBy { it.getLong("seq") }
        }
        orderedTexts.forEach { row ->
            val key = keyFrom(row)
            val previous = lastInChapter.put(key to row.getInt("chapter"), row)
            if (row.isNull("replay_kind") && row.getString("speaker") == "CONTACT" && previous != null &&
                previous.getString("speaker") == "CONTACT" && previous.getLong("stamp") == row.getLong("stamp")
            ) {
                val first = previous.getString("id")
                val second = row.getString("id")
                if (second == "$first-2" && (key to first) !in oldSecondToFirst) {
                    oldSecondToFirst[key to second] = first
                }
            }
        }
        fun newTextId(key: ThreadKey, old: String): String {
            val first = oldSecondToFirst[key to old]
            val base = UUID.nameUUIDFromBytes(
                listOf(plan.namespace, "phone-record", key.scope.worldId, key.scope.campaignId,
                    key.scope.personaId, key.contactId, first ?: old).joinToString("\u0000").toByteArray()
            ).toString()
            return if (first == null) base else "$base-2"
        }
        for (table in rowTables) {
            val list = if (table == "phone_photo" && !oldRows.has(table)) JSONArray() else oldRows.getJSONArray(table)
            val result = JSONArray()
            for (i in 0 until list.length()) {
                val row = JSONObject((if (table == "phone_text") orderedTexts[i] else list.getJSONObject(i)).toString())
                val sourceKey = keyFrom(row)
                val targetKey = scopes.remap(sourceKey, plan)
                require(remappedScopes.accepts(targetKey)) { "Remapped Phone row is outside the new World." }
                row.put("world", targetKey.scope.worldId).put("campaign", targetKey.scope.campaignId)
                    .put("persona", targetKey.scope.personaId).put("contact", targetKey.contactId)
                val idFields = when (table) {
                    "phone_text" -> listOf("id", "replay_source", "replay_previous").filterNot(row::isNull)
                    "phone_carry" -> listOf("id")
                    "phone_source" -> listOf("carry", "message")
                    "phone_generation", "phone_photo" -> listOf("message")
                    else -> emptyList()
                }
                idFields.forEach { id -> row.put(id, newTextId(sourceKey, row.getString(id))) }
                if (table == "phone_contact") keys += targetKey
                result.put(row)
            }
            remapped.put(table, result)
        }
        PhoneStore(context).use { it.validateBackupRows(remapped) { key -> remappedScopes.accepts(key) } }
        filterPhotos(remapped, remappedScopes, strict = true)
        val personaMap = source.personas.associate { it.personaId to plan.get(WorldArchiveIdKind.PERSONA, it.personaId) }
        val archivedPulse = payload.getJSONObject("pulse")
        val pulse = archivedPulse.keys().asSequence().associate { oldScope ->
            val allowedCampaigns = requireNotNull(scopes.pulseWorlds[oldScope]) { "Pulse archive belongs to another World." }
            val newScope = scopes.newWorldScope(oldScope, plan)
            val newCampaigns = allowedCampaigns.associateWith { old ->
                if (old == oldScope && oldScope != source.worldId) newScope
                else plan.get(WorldArchiveIdKind.CAMPAIGN, old)
            }
            newScope to projectPulse(archivedPulse.get(oldScope) as String, newCampaigns, personaMap, strictScope = true)
        }
        val media = if ((version == 2 || version == 3) && !payload.isNull("media"))
            WorldPhoneMediaArchive.remap(context, source, plan, payload.getJSONObject("media")) else null
        val extras = if (version == 3) WorldPhoneExtrasArchive.remap(context, payload.getJSONObject("extras"), target.worldId) {
            old -> scopes.remapAppearance(old, plan)?.takeIf(remappedScopes::acceptsAppearance)
        } else null
        return Projection(remapped, keys, pulse, media, extras)
    }

    /** A matching contact alone does not admit pictures sent in an unselected/deleted chapter. */
    private fun filterPhotos(rows: JSONObject, scopes: Scopes, strict: Boolean) {
        val serialized = rows.optJSONArray("phone_photo") ?: return // Legacy photo-less World archive.
        if (serialized.length() == 0) return
        val texts = rows.getJSONArray("phone_text")
        val chapters = (0 until texts.length()).associate { index ->
            val row = texts.getJSONObject(index)
            (keyFrom(row) to row.getString("id")) to row.getInt("chapter")
        }
        val filtered = JSONArray()
        repeat(serialized.length()) { index ->
            val row = serialized.getJSONObject(index)
            val thread = keyFrom(row)
            val chapter = chapters[thread to row.getString("message")]
            val allowed = chapter != null && scopes.acceptsPhotoChapter(thread, chapter)
            if (strict) require(allowed) { "Phone photo belongs to an unselected Story chapter." }
            if (allowed) filtered.put(row)
        }
        rows.put("phone_photo", filtered)
    }

    fun rowKeys(rows: JSONObject): Set<ThreadKey> {
        val contacts = rows.getJSONArray("phone_contact")
        return (0 until contacts.length()).map { keyFrom(contacts.getJSONObject(it)) }.toSet()
    }

    private fun keyFrom(row: JSONObject): ThreadKey {
        require(identityFields.all { row.get(it) is String })
        return ThreadKey(PhoneScope(row.getString("world"), row.getString("campaign"), row.getString("persona")), row.getString("contact"))
    }

    fun pulseFile(context: Context, scopedWorld: String) =
        File(context.noBackupFilesDir, "phone-pulse/${hash(scopedWorld)}.json")

    private fun localId(chatId: String) = "story-only:" + hash(chatId)
    private fun authoredId(chatId: String, npcId: String) = "scenario:" + hash(chatId + "\u0000" + npcId)
    private fun hash(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        .joinToString("") { "%02x".format(it) }

    private class Scopes(private val state: WorldArchiveStateV1) {
        private val localChats = state.chats.associate { localId(it.chatId) to it.chatId }
        private val memberIds = state.chatPersonaParticipants.groupBy({ it.chatId }, { it.personaId })
        private val characterIds = state.chatParticipants.groupBy({ it.chatId }, { "character:${it.characterId}" })
        private val npcIds = state.npcDossiers.groupBy({ it.chatId }, { "npc:${it.npcId}" })
        private val sessions = state.scenarioSessions.associateBy { it.chatId }
        private val authored = state.scenarioSessions.associate { session -> session.chatId to
            ScenarioCodec.decode(session.definitionJson).npcs.associateBy { authoredId(session.chatId, it.npcId) } }
        private val campaigns = state.campaigns.map { it.campaignId }.toSet()
        private val chapterIds = state.campaignChapters.groupBy({ it.campaignId }, { it.chatId })
        val pulseWorlds = localChats.keys.associateWith { setOf(it) } + (state.worldId to campaigns)

        fun accepts(key: ThreadKey): Boolean {
            val scope = key.scope
            val relevant = if (scope.worldId == state.worldId && scope.campaignId in campaigns)
                chapterIds[scope.campaignId].orEmpty()
            else if (scope.worldId == scope.campaignId) listOfNotNull(localChats[scope.worldId])
            else emptyList()
            return relevant.any { chat -> scope.personaId in memberIds[chat].orEmpty() &&
                (key.contactId in characterIds[chat].orEmpty() || key.contactId in npcIds[chat].orEmpty() ||
                    key.contactId in authored[chat].orEmpty()) }
        }

        fun acceptsAppearance(scope: PhoneContactMediaStore.Scope): Boolean {
            val story = scope.storyId
            val contact = scope.contactId
            return scope.personaId in memberIds[story].orEmpty() &&
                (contact == LOCK_SCREEN_APPEARANCE_ID || contact in characterIds[story].orEmpty() ||
                    contact in npcIds[story].orEmpty() || contact in authored[story].orEmpty())
        }

        fun remapAppearance(old: PhoneContactMediaStore.Scope, plan: WorldArchiveIdRemapPlan): PhoneContactMediaStore.Scope? {
            if (!acceptsAppearance(old)) return null
            val story = plan.get(WorldArchiveIdKind.CHAT, old.storyId)
            val persona = plan.get(WorldArchiveIdKind.PERSONA, old.personaId)
            val contact = when (old.contactId.substringBefore(':')) {
                "phone" -> LOCK_SCREEN_APPEARANCE_ID
                "character" -> "character:" + plan.get(WorldArchiveIdKind.CHARACTER, old.contactId.substringAfter(':'))
                "npc" -> "npc:" + plan.get(WorldArchiveIdKind.NPC_DOSSIER, old.contactId.substringAfter(':'))
                else -> {
                    val npc = authored.getValue(old.storyId).getValue(old.contactId)
                    authoredId(story, plan.scenarioNpcId(sessions.getValue(old.storyId).scenarioId, npc.npcId))
                }
            }
            return PhoneContactMediaStore.Scope(story, persona, contact)
        }

        fun acceptsPhotoChapter(key: ThreadKey, ordinal: Int): Boolean {
            if (!accepts(key)) return false
            val scope = key.scope
            if (scope.worldId == scope.campaignId && scope.worldId in localChats) return ordinal == 1
            return state.campaignChapters.any { chapter ->
                chapter.campaignId == scope.campaignId && chapter.ordinal == ordinal.toLong() &&
                    scope.personaId in memberIds[chapter.chatId].orEmpty()
            }
        }

        fun newWorldScope(old: String, plan: WorldArchiveIdRemapPlan): String =
            if (old == state.worldId) plan.get(WorldArchiveIdKind.WORLD, old)
            else localId(plan.get(WorldArchiveIdKind.CHAT, localChats.getValue(old)))

        fun remap(key: ThreadKey, plan: WorldArchiveIdRemapPlan): ThreadKey {
            val scope = key.scope
            val world = newWorldScope(scope.worldId, plan)
            val campaign = if (scope.worldId == state.worldId) plan.get(WorldArchiveIdKind.CAMPAIGN, scope.campaignId) else world
            val persona = plan.get(WorldArchiveIdKind.PERSONA, scope.personaId)
            val contact = when {
                key.contactId.startsWith("character:") -> "character:" +
                    plan.get(WorldArchiveIdKind.CHARACTER, key.contactId.substringAfter(':'))
                key.contactId.startsWith("npc:") -> "npc:" +
                    plan.get(WorldArchiveIdKind.NPC_DOSSIER, key.contactId.substringAfter(':'))
                else -> {
                    val oldChat = authored.entries.single { key.contactId in it.value }.key
                    val oldNpc = authored.getValue(oldChat).getValue(key.contactId)
                    authoredId(plan.get(WorldArchiveIdKind.CHAT, oldChat),
                        plan.scenarioNpcId(sessions.getValue(oldChat).scenarioId, oldNpc.npcId))
                }
            }
            return ThreadKey(PhoneScope(world, campaign, persona), contact)
        }
    }

    /** Template/account and public event IDs are local to the copied feed, not Room identities. */
    private fun projectPulse(raw: String, campaigns: Map<String, String>, personas: Map<String, String>,
                             strictScope: Boolean): String {
        PulseImportStore.validateArchivedDefinitions(raw)
        val root = PulseJson.parse(raw) as? Map<*, *> ?: error("Invalid archived Pulse state.")
        require(root.keys.all { it in setOf("templates", "templateRevisions", "campaigns", "social") }) { "Unknown Pulse archive section." }
        fun fields(value: Any?): Map<String, Any?> = (value as? Map<*, *>)?.entries?.associate { (k, v) ->
            (k as? String ?: error("Invalid Pulse key.")) to v
        } ?: error("Invalid Pulse state section.")
        fun optional(value: Any?): Map<String, Any?> = if (value == null) emptyMap() else fields(value)
        val templates = optional(root["templates"])
        templates.values.forEach { require(it is String && PulseJson.parse(it) is Map<*, *>) { "Invalid Pulse template." } }
        fun select(value: Any?): Map<String, Any?> = optional(value).entries.mapNotNull { (k, v) ->
            val new = campaigns[k]
            if (strictScope) require(new != null) { "Pulse data belongs to an unselected Campaign." }
            new?.let { it to v }
        }.toMap()
        fun author(raw: Any?): String = fields(raw)["persona"] as? String
            ?: error("Invalid Pulse Persona author.")
        val archivedSocial = select(root["social"])
        // A reaction or edit of a filtered Persona post can itself carry that
        // post's words. Drop its whole derived thread, not just its author row.
        val excludedPostIds = archivedSocial.mapValues { (_, rawCampaign) ->
            fields(rawCampaign).mapValues { (_, rawFeed) ->
                fields(rawFeed).values.flatMap { rawPlatform ->
                    optional(fields(rawPlatform)["posts"]).filterValues { author(it) !in personas }.keys
                }.toSet()
            }
        }
        val starters = select(root["campaigns"]).mapValues { (campaign, rawCampaign) ->
            fields(rawCampaign).mapValues { (feed, rawFeed) ->
                val row = fields(rawFeed)
                if ("generated" !in row) row else row + (
                    "generated" to optional(row["generated"]).filterValues {
                        (fields(it)["eventId"] as? String) !in excludedPostIds[campaign]?.get(feed).orEmpty()
                    }
                )
            }
        }
        val social = archivedSocial.mapValues { (campaign, rawCampaign) ->
            fields(rawCampaign).mapValues { (feed, rawFeed) -> fields(rawFeed).mapValues { (_, rawPlatform) ->
                val platform = fields(rawPlatform)
                val excludedPosts = excludedPostIds[campaign]?.get(feed).orEmpty()
                val excludedReplies = optional(platform["replies"]).flatMap { (postId, rawRows) ->
                    fields(rawRows).filterValues { author(it) !in personas }.keys.map { "$postId:$it" }
                }.toSet()
                fun participants(rawRows: Any?) = optional(rawRows).entries.mapNotNull { (id, rawRow) ->
                    val row = fields(rawRow)
                    val old = author(rawRow)
                    val actor = personas[old]
                    if (strictScope) require(actor != null) { "Pulse author belongs to an unselected Persona." }
                    actor?.let { id to (row + ("persona" to it)) }
                }.toMap()
                fun remapPersonaKeys(rawOwners: Any?) = optional(rawOwners).entries.mapNotNull { (id, value) ->
                    val owner = personas[id]
                    if (strictScope) require(owner != null) { "Pulse participation belongs to an unselected Persona." }
                    owner?.let { it to value }
                }.toMap()
                require(platform.keys.all { it in setOf("posts", "replies", "likes", "revisions", "generated", "follows") })
                platform.mapValues { (field, data) ->
                    when (field) {
                        "posts" -> participants(data)
                        "replies" -> fields(data).filterKeys { it !in excludedPosts }.mapValues { (_, rows) -> participants(rows) }
                        "likes" -> fields(data).filterKeys { it !in excludedPosts }.mapValues { (_, owners) -> remapPersonaKeys(owners) }
                        "follows" -> remapPersonaKeys(data)
                        "revisions" -> fields(data).filterKeys { it.substringBefore(':') !in excludedPosts && it !in excludedReplies }
                        "generated" -> fields(data).filterValues { (fields(it)["eventId"] as? String) !in excludedPosts }
                        else -> data
                    }
                }
            } }
        }
        return PulseJson.canonical(linkedMapOf<String, Any?>().apply {
            if (templates.isNotEmpty()) put("templates", templates)
            optional(root["templateRevisions"]).takeIf { it.isNotEmpty() }?.let { put("templateRevisions", it) }
            if (starters.isNotEmpty()) put("campaigns", starters)
            if (social.isNotEmpty()) put("social", social)
        })
    }
}
