package com.example.phone

import androidx.room.withTransaction
import com.example.data.AppDatabase
import com.example.data.model.CharacterEntity
import com.example.data.model.ManualCharacterFieldsCodec
import com.example.data.model.ManualPersonaFieldsCodec
import com.example.data.model.NpcDossierEntity
import com.example.data.model.PersonaEntity
import com.example.data.model.ProfileEditorJson
import com.example.data.model.ScenarioCodec
import com.example.data.model.ScenarioNpc
import com.example.domain.compiler.IdentityMacroResolver
import kotlinx.coroutines.flow.first
import java.security.MessageDigest
import java.util.Locale

/** Authored portrayal only. No transcript, world lore, generated NPC changes, or other chats' memories. */
internal class PhoneTextIdentity(private val database: AppDatabase) {
    suspend fun forContact(chatId: String, personaId: String, contactId: String, historical: Boolean): List<String> {
        // Cards and authored Scenario definitions can be edited without retaining historical revisions.
        // Then the request must use the Phone thread's historical identity, not a modern profile.
        if (historical) return emptyList()
        return database.withTransaction {
            if (!hasPersona(chatId, personaId)) return@withTransaction emptyList()
            val persona = database.personaDao().getPersonaById(personaId) ?: return@withTransaction emptyList()
            val contact = when {
                contactId.startsWith("character:") -> {
                    val id = contactId.removePrefix("character:")
                    if (id.isBlank() || database.chatDao().getParticipantsForChatOnce(chatId)
                            .none { it.isActive && it.characterId == id }) return@withTransaction emptyList()
                    val card = database.characterDao().getCharacterById(id) ?: return@withTransaction emptyList()
                    ContactDetails(card.characterName.ifBlank { card.displayName },
                        characterFields(card), characterRelationship(card, personaId), id)
                }
                contactId.startsWith("npc:") -> {
                    val npc = database.npcDao().getDossier(contactId.removePrefix("npc:"))
                        ?: return@withTransaction emptyList()
                    if (!npcAvailableInChapter(npc, chatId, personaId)) return@withTransaction emptyList()
                    val authored = if (npc.isManualBase) listOf(
                        "personality" to safe(npc.personality),
                        "role" to safe(npc.role),
                        "appearance" to safe(npc.appearance),
                        "own goals" to safe(npc.goals),
                    ) else emptyList()
                    val pair = if (npc.isManualBase) exact(ProfileEditorJson.decode(npc.personaRelationshipsJson), personaId) else null
                    ContactDetails(npc.displayName, authored, pair)
                }
                contactId.startsWith("scenario:") -> {
                    val session = database.scenarioDao().session(chatId) ?: return@withTransaction emptyList()
                    val definition = runCatching { ScenarioCodec.decode(session.definitionJson) }.getOrNull()
                        ?: return@withTransaction emptyList()
                    val card = definition.npcs.firstOrNull { scenarioId(chatId, it.npcId) == contactId }
                        ?: return@withTransaction emptyList()
                    val linked = card.sourceCharacterId?.let { database.characterDao().getCharacterById(it) }
                    ContactDetails(card.name, scenarioFields(card) + linked?.let(::characterFields).orEmpty(),
                        exact(ProfileEditorJson.decode(card.relationships), personaId))
                }
                else -> return@withTransaction emptyList()
            }
            val personaName = persona.personaName.ifBlank { persona.displayName }
            val sections = buildList {
                add("Text contact (the only reply speaker):" to contact.name)
                add("Player Persona (reference only; never write their reply):" to personaName)
                add("Contact's authored relationship to this Persona:" to contact.pairRelationship)
                add("Persona's authored relationship to this contact:" to personaRelationship(persona, contactId, contact.characterId))
                contact.fields.firstOrNull { it.first == "How to text" }?.second?.let {
                    add(HOW_TO_TEXT_LABEL to it)
                }
                val contactFields = contact.fields.filterNot { it.first == "How to text" }
                val playerFields = personaFields(persona)
                for (index in 0 until maxOf(contactFields.size, playerFields.size)) {
                    contactFields.getOrNull(index)?.let { (key, value) -> add("Contact $key:" to value) }
                    playerFields.getOrNull(index)?.let { (key, value) ->
                        add("Persona $key (portrayal reference, not automatic knowledge):" to value)
                    }
                }
            }
            bounded(sections, contact.name, personaName)
        }
    }

    private data class ContactDetails(
        val name: String,
        val fields: List<Pair<String, String?>>,
        val pairRelationship: String?,
        val characterId: String? = null,
    )

    private suspend fun hasPersona(chatId: String, personaId: String): Boolean =
        database.chatDao().getPersonaParticipantsForChat(chatId).first()
            .any { it.isActive && it.personaId == personaId }

    private suspend fun npcAvailableInChapter(npc: NpcDossierEntity, chatId: String, personaId: String): Boolean {
        if (npc.chatId == chatId) return true
        val campaigns = database.campaignDao()
        val target = campaigns.chapterForChat(chatId) ?: return false
        val source = campaigns.chapterForChat(npc.chatId) ?: return false
        return source.campaignId == target.campaignId && source.ordinal < target.ordinal && hasPersona(npc.chatId, personaId)
    }

    private fun characterFields(card: CharacterEntity): List<Pair<String, String?>> {
        val manual = ManualCharacterFieldsCodec.toEditableFields(card)
        val remainder = ManualCharacterFieldsCodec.importedRemainderForPrompt(card)
        return listOf(
            "How to text" to safe(manual.howToText),
            "authored portrayal instructions" to safe(manual.systemInstructions),
            "texting tone" to safe(manual.tone),
            "authored voice" to json(remainder.voiceJson),
            "personality" to safe(manual.personality),
            "authored identity" to json(remainder.identityJson),
            "authored behavior" to json(remainder.behaviorJson),
            "short backstory" to safe(manual.shortBackstory),
            "authored backstory" to json(remainder.backstoryJson),
            "story" to safe(manual.story),
            "authored personality" to json(remainder.personalityJson),
            "own conversational goals" to safe(manual.conversationalGoals),
            "appearance" to safe(manual.appearance),
            "authored appearance" to json(remainder.appearanceJson),
            "authored writing style" to json(remainder.writingRulesJson),
        )
    }

    private fun scenarioFields(card: ScenarioNpc): List<Pair<String, String?>> = listOf(
        "authored portrayal instructions" to safe(card.instructions),
        "personality" to safe(card.personality),
        "narrative role" to safe(card.narrativeRole),
        "background" to safe(card.background),
        "own motivations" to safe(card.motivations),
        "appearance" to safe(card.appearance),
    )

    private fun personaFields(persona: PersonaEntity): List<Pair<String, String?>> {
        val remainder = ManualPersonaFieldsCodec.importedRemainderForPrompt(persona)
        // Persona background and manual author instructions can be private even without
        // structured secret keys. Surface traits are useful; a private biography is not consent.
        return listOf(
            "identity" to json(remainder.identityJson),
            "personality" to json(remainder.personalityJson),
            "appearance" to json(remainder.appearanceJson),
        )
    }

    // Unassigned prose and name matching are deliberately not treated as pair relationships.
    private fun exact(value: Any?, id: String): String? = (value as? Map<*, *>)?.get(id)?.let { render(it) }
        ?.takeIf(String::isNotBlank)

    private fun characterRelationship(character: CharacterEntity, personaId: String): String? {
        val knowledge = ProfileEditorJson.decode(character.knowledgeJson) as? Map<*, *>
        val manual = ManualCharacterFieldsCodec.toEditableFields(character).knowledgeRelationships
        val authoredScopes = listOf(
            ProfileEditorJson.decode(manual), knowledge?.get("persona_relationships"), knowledge?.get("relationships"),
            ProfileEditorJson.nestedSection(ProfileEditorJson.rootLayers(character.extensionFieldsJson), "persona_relationships")
        )
        return authoredScopes.firstNotNullOfOrNull { exact(it, personaId) }
    }

    private fun personaRelationship(persona: PersonaEntity, contactId: String, characterId: String?): String? {
        val profile = ProfileEditorJson.decode(persona.roleplayProfileJson) as? Map<*, *>
        val layers = ProfileEditorJson.rootLayers(persona.extensionFieldsJson)
        val exactContacts = listOf(profile?.get("contact_relationships"),
            ProfileEditorJson.nestedSection(layers, "contact_relationships"))
        return exactContacts.firstNotNullOfOrNull { exact(it, contactId) }
            ?: characterId?.let { id ->
                listOf(profile?.get("character_relationships"), profile?.get("relationships"))
                    .firstNotNullOfOrNull { exact(it, id) }
            }
    }

    private fun safe(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val parsed = ProfileEditorJson.decode(text)
        return if (parsed != null) render(parsed) else text
    }

    private fun json(text: String?): String? = ProfileEditorJson.decode(text)?.let(::render)

    /**
     * Authored cards may nest metadata inside an otherwise allowed field. Don't
     * forward known private/knowledge namespaces, greetings, extensions or keys,
     * or treat an unselected relationship map as facts. Free-form creator prose
     * remains creator-authored and is not a separate privacy classification.
     */
    private fun render(value: Any?, depth: Int = 0): String? {
        if (depth > 4) return null
        return when (value) {
            is String -> value.clip(FIELD_LIMIT)
            is Boolean -> value.toString()
            is Number -> value.toString()
            is List<*> -> value.take(12).mapNotNull { render(it, depth + 1) }.joinToString("; ")
            is Map<*, *> -> value.entries.asSequence().filter {
                val key = it.key as? String ?: return@filter false
                val folded = key.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)
                folded.isNotEmpty() && OMIT_KEY_PARTS.none(folded::contains)
            }.take(16).mapNotNull {
                val text = render(it.value, depth + 1)?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                "${it.key.toString().clip(60)}: $text"
            }.joinToString("; ")
            else -> null
        }?.takeIf(String::isNotBlank)?.clip(FIELD_LIMIT)
    }

    private fun bounded(parts: List<Pair<String, String?>>, contact: String, persona: String): List<String> {
        var remaining = TOTAL_LIMIT
        val seen = hashSetOf<String>()
        return buildList {
            for ((label, raw) in parts) {
                val value = raw?.trim()?.takeIf(String::isNotBlank) ?: continue
                val resolved = IdentityMacroResolver.resolve(value.clip(FIELD_LIMIT), contact.clip(120), persona.clip(120))
                    .clip(FIELD_LIMIT)
                if (!seen.add(resolved)) continue
                val allowance = remaining - label.length - 3
                if (allowance < 20) break
                val section = "$label ${resolved.clip(allowance)}"
                add(section)
                remaining -= section.length + 2
            }
        }
    }

    private fun scenarioId(chatId: String, npcId: String): String = "scenario:" +
        MessageDigest.getInstance("SHA-256").digest("$chatId\u0000$npcId".toByteArray()).joinToString("") { "%02x".format(it) }

    private fun String.clip(limit: Int): String {
        if (length <= limit) return this
        val length = if (this[limit - 1].isHighSurrogate()) limit - 1 else limit
        return take(length).trimEnd()
    }

    companion object {
        const val HOW_TO_TEXT_LABEL = "How to text:"
        const val FIELD_LIMIT = 650
        const val TOTAL_LIMIT = 5_600
        val OMIT_KEY_PARTS = setOf(
            "private", "authornote", "secret", "hidden", "spoiler", "omniscien", "knowledge",
            "relationship", "extension", "credential", "apikey", "accesstoken", "password",
            "opening", "greeting", "firstmes", "initialmessage", "transcript", "worldcontext",
        )
    }
}
