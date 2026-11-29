package com.example.domain.repository

import com.example.data.CharacterDao
import com.example.data.model.CharacterEntity
import com.example.data.model.ManualCharacterFields
import com.example.data.model.ManualCharacterFieldsCodec
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.flow.Flow
import java.util.UUID

class CharacterRepository(
    private val characterDao: CharacterDao,
    private val moshi: Moshi,
    private val profileImageRepository: ProfileImageRepository? = null,
    private val dataCoordinator: AppDataMaintenanceCoordinator = AppDataMaintenanceCoordinator.Global
) {
    private val mapAdapter = moshi.adapter<Map<String, Any?>>(
        Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
    )

    fun getAllCharacters(): Flow<List<CharacterEntity>> = characterDao.getAllCharacters()
    
    suspend fun getCharacterById(id: String): CharacterEntity? = characterDao.getCharacterById(id)

    suspend fun archiveCharacter(id: String) {
        dataCoordinator.withMutation { characterDao.archiveCharacter(id) }
    }

    suspend fun deleteCharacterPermanently(id: String): ProfileDeletionResult =
        dataCoordinator.withMutation {
        val result = characterDao.deleteCharacterPermanently(id).toProfileDeletionResult()
        if (result is ProfileDeletionResult.Deleted) {
            runCatching { profileImageRepository?.removeImage(ProfileImageKind.CHARACTER, id) }
        }
        result
    }

    fun getManualFields(character: CharacterEntity): ManualCharacterFields =
        ManualCharacterFieldsCodec.readStored(character)?.let { stored ->
            // Older app builds treated an empty overlay as “use imported opening.”
            if (stored.initialMessage.isBlank() && !ManualCharacterFieldsCodec.hasPrimaryGreetingEdit(character)) {
                stored.copy(initialMessage = openingSlots(character).firstOrNull().orEmpty())
            } else stored
        } ?: ManualCharacterFieldsCodec.importedFields(character).copy(
            initialMessage = openingSlots(character).firstOrNull().orEmpty()
        )

    fun getInitialMessage(character: CharacterEntity): String =
        getOpeningMessages(character).firstOrNull().orEmpty()

    /** The editor and picker share one primary greeting. The remaining imported choices stay available. */
    fun getOpeningMessages(character: CharacterEntity): List<String> {
        val imported = openingSlots(character)
        val stored = ManualCharacterFieldsCodec.readStored(character) ?: return imported.filter(String::isNotBlank).distinct()
        val hasExplicitBlank = ManualCharacterFieldsCodec.hasPrimaryGreetingEdit(character)
        if (stored.initialMessage.isBlank() && !hasExplicitBlank) return imported.filter(String::isNotBlank).distinct()
        return (listOf(stored.initialMessage) + imported.drop(1)).filter(String::isNotBlank).distinct()
    }

    // A canonical pair prevents an alternate from becoming the slot that a
    // cleared or replaced primary consumes. Legacy cards keep their old order.
    private fun openingSlots(character: CharacterEntity): List<String> {
        val canonical = character.extensionFieldsJson?.let { raw ->
            runCatching { mapAdapter.fromJson(raw)?.get(PROFILE_OPENINGS_KEY) as? Map<*, *> }.getOrNull()
        } ?: return importedOpenings(character)
        return listOf((canonical["primary"] as? String).orEmpty()) +
            (canonical["alternates"] as? List<*>).orEmpty().filterIsInstance<String>()
    }

    private fun greetingSlots(character: CharacterEntity): Pair<String, List<String>> =
        getManualFields(character).initialMessage to openingSlots(character).drop(1)

    private fun importedOpenings(character: CharacterEntity): List<String> {
        val values = mutableListOf<String>()
        fun collect(map: Map<*, *>) {
            listOf("initial_message", "first_message", "first_mes", "greeting", "opening_message").forEach { key ->
                (map[key] as? String)?.let(values::add)
            }
            listOf("alternate_greetings", "alternateGreetings", "greetings").forEach { key ->
                when (val value = map[key]) {
                    is String -> values += value
                    is List<*> -> value.filterIsInstance<String>().forEach(values::add)
                }
            }
            listOf("data", "character", "card").forEach { key -> (map[key] as? Map<*, *>)?.let(::collect) }
        }
        character.examplesJson?.let { json ->
            when (val parsed = runCatching { moshi.adapter(Any::class.java).fromJson(json) }.getOrNull()) {
                is String -> values += parsed
                is Map<*, *> -> collect(parsed)
            }
        }
        character.extensionFieldsJson?.let { json ->
            runCatching { mapAdapter.fromJson(json) }.getOrNull()?.let(::collect)
        }
        return values.filter(String::isNotBlank).distinct()
    }

    suspend fun createManualCharacter(fields: ManualCharacterFields): String =
        dataCoordinator.withMutation {
        val character = CharacterEntity(
            displayName = fields.name,
            characterName = fields.name,
            aliases = emptyList(),
            importSchemaVersion = 1,
            identityJson = null,
            appearanceJson = null,
            personalityJson = null,
            voiceJson = null,
            behaviorJson = null,
            backstoryJson = null,
            knowledgeJson = null,
            worldContextJson = null,
            writingRulesJson = null,
            examplesJson = null,
            authorNotesJson = null,
            extensionFieldsJson = ManualCharacterFieldsCodec.write(null, fields)
        )
        characterDao.insertCharacter(character)
        character.characterId
    }

    suspend fun updateManualCharacter(characterId: String, fields: ManualCharacterFields) =
        dataCoordinator.withMutation {
        val existing = getCharacterById(characterId)
            ?: throw IllegalArgumentException("Character not found")
        characterDao.updateCharacter(
            existing.copy(
                displayName = if (fields.name == existing.characterName) existing.displayName else fields.name,
                characterName = fields.name,
                extensionFieldsJson = ManualCharacterFieldsCodec.write(existing.extensionFieldsJson, fields,
                    primaryGreetingEdited = fields.initialMessage != getManualFields(existing).initialMessage ||
                        ManualCharacterFieldsCodec.hasPrimaryGreetingEdit(existing)),
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun duplicateCharacter(originalId: String, newDisplayName: String? = null): String =
        dataCoordinator.withMutation {
        val original = getCharacterById(originalId) ?: throw IllegalArgumentException("Character not found")
        val newId = UUID.randomUUID().toString()
        val duplicated = original.copy(
            characterId = newId,
            displayName = newDisplayName ?: "${original.displayName} (Copy)",
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis(),
            isArchived = false
        )
        characterDao.insertCharacter(duplicated)
        runCatching { profileImageRepository?.copyImage(ProfileImageKind.CHARACTER, originalId, newId) }
        newId
    }

    suspend fun importCharacterJson(jsonString: String, replaceExisting: Boolean = false, importAsNew: Boolean = false): String =
        dataCoordinator.withMutation {
        val rootMap = mapAdapter.fromJson(jsonString) ?: throw IllegalArgumentException("Invalid JSON format")
        
        val nestedData = rootMap["data"] as? Map<*, *>
        require(!replaceExisting || !importAsNew) {
            "Cannot replace an existing Character while importing it as a new copy."
        }
        val schemaVersion = (rootMap["schema_version"] as? Number)?.toInt() ?: 1
        val originalId = (rootMap["character_id"] as? String)
            ?: (nestedData?.get("character_id") as? String)
        if (replaceExisting) require(!originalId.isNullOrBlank()) {
            "Replacing a Character requires its original character_id in the JSON."
        }
        var characterId = originalId ?: UUID.randomUUID().toString()
        if (importAsNew) characterId = UUID.randomUUID().toString()
        // Under the same app-data mutation lease, the existing row is looked up
        // BEFORE a write. No REPLACE insert may ever delete its FK dependents.
        val existing = getCharacterById(characterId)
        if (replaceExisting) {
            requireNotNull(existing) {
                "The original Character no longer exists. Nothing was overwritten."
            }
        } else if (existing != null) {
            throw DuplicateIdException("Character ID already exists", characterId)
        }

        val displayName = (rootMap["display_name"] as? String)
            ?: (rootMap["name"] as? String)
            ?: (nestedData?.get("display_name") as? String)
            ?: (nestedData?.get("name") as? String)
            ?: throw IllegalArgumentException("Missing required character name")
        val characterName = (rootMap["character_name"] as? String)
            ?: (nestedData?.get("character_name") as? String)
            ?: (nestedData?.get("name") as? String)
            ?: displayName
        
        val aliases = (rootMap["aliases"] as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()
        
        val entity = profileEntity(rootMap, characterId, displayName, characterName, aliases, schemaVersion, existing.takeIf { replaceExisting })

        if (replaceExisting) {
            val original = requireNotNull(existing)
            // Room @Update changes the row in place; it DOES NOT execute SQLite
            // INSERT OR REPLACE (which could cascade-delete chat participants).
            // Preserve historical creation/archival state and local avatar assets.
            characterDao.updateCharacter(entity.copy(
                createdAt = original.createdAt,
                updatedAt = System.currentTimeMillis(),
                isArchived = original.isArchived
            ))
        } else {
            characterDao.insertCharacter(entity)
        }
        characterId
    }

    private fun profileEntity(
        rootMap: Map<String, Any?>, characterId: String, displayName: String, characterName: String,
        aliases: List<String>, schemaVersion: Int, existing: CharacterEntity? = null
    ): CharacterEntity {
        val knownKeys = setOf(
            "schema_version", "character_id", "display_name", "character_name", "aliases",
            "identity", "appearance", "personality", "voice", "behavior", "backstory",
            "knowledge", "world_context", "writing_rules", "examples", "author_notes"
        )
        
        val extensions = rootMap.filterKeys { it !in knownKeys }.toMutableMap()
        // The origin marker is app-owned identity metadata: an external JSON
        // must not forge it. Only keep a previously trusted same-ID link.
        extensions.remove("_elsewhere_promoted_npc_id")
        if (existing != null) {
            val oldOrigin = existing.extensionFieldsJson?.let { raw ->
                runCatching { mapAdapter.fromJson(raw) }.getOrNull()
            }?.get("_elsewhere_promoted_npc_id")
            if (oldOrigin == characterId) extensions["_elsewhere_promoted_npc_id"] = characterId
        }

        return CharacterEntity(
            characterId = characterId,
            displayName = displayName,
            characterName = characterName,
            aliases = aliases,
            importSchemaVersion = schemaVersion,
            identityJson = rootMap["identity"]?.let { moshi.adapter(Any::class.java).toJson(it) },
            appearanceJson = rootMap["appearance"]?.let { moshi.adapter(Any::class.java).toJson(it) },
            personalityJson = rootMap["personality"]?.let { moshi.adapter(Any::class.java).toJson(it) },
            voiceJson = rootMap["voice"]?.let { moshi.adapter(Any::class.java).toJson(it) },
            behaviorJson = rootMap["behavior"]?.let { moshi.adapter(Any::class.java).toJson(it) },
            backstoryJson = rootMap["backstory"]?.let { moshi.adapter(Any::class.java).toJson(it) },
            knowledgeJson = rootMap["knowledge"]?.let { moshi.adapter(Any::class.java).toJson(it) },
            worldContextJson = rootMap["world_context"]?.let { moshi.adapter(Any::class.java).toJson(it) },
            writingRulesJson = rootMap["writing_rules"]?.let { moshi.adapter(Any::class.java).toJson(it) },
            examplesJson = rootMap["examples"]?.let { moshi.adapter(Any::class.java).toJson(it) },
            authorNotesJson = rootMap["author_notes"]?.let { moshi.adapter(Any::class.java).toJson(it) },
            extensionFieldsJson = if (extensions.isNotEmpty()) moshi.adapter(Any::class.java).toJson(extensions) else null
        )
    }

    internal suspend fun reviewCharacterFieldUpdate(id: String, json: String): ProfileFieldUpdate =
        dataCoordinator.withMutation {
            val revision = dataCoordinator.captureRevision()
            val original = requireNotNull(getCharacterById(id)) { "The original Character no longer exists." }
            val input = requireNotNull(mapAdapter.fromJson(json)) { "Invalid JSON format." }
            val layers = input.profileLayers()
            val suppliedId = layers.firstNotNullOfOrNull { it["character_id"] as? String }
            require(suppliedId == id) { "The incoming JSON must match the existing Character ID." }
            val roots = setOf("identity", "appearance", "personality", "voice", "behavior", "backstory",
                "knowledge", "world_context", "writing_rules", "examples", "author_notes")
            val normalized = normalizeProfileSections(input, roots)
            val before = profileMap(original)
            val combined = mergeProfileFields(before, normalized - "_elsewhere_promoted_npc_id").toMutableMap()
            fun label(key: String, vararg aliases: String, existing: String): String =
                suppliedProfileName(layers, listOf(key) + aliases, existing)
            val displayName = label("display_name", "name", existing = original.displayName)
            val characterName = label("character_name", "name", existing = original.characterName)
            val aliases = readProfileAliases(normalized, original.aliases)
            val schemaVersion = readProfileVersion(normalized, original.importSchemaVersion)
            val anyAdapter = moshi.adapter(Any::class.java)
            val presence = ProfileFieldPresence(normalized)
            val suppliedManual = normalized[ManualCharacterFieldsCodec.EXTENSION_KEY] as? Map<*, *>
            val examples = normalized["examples"]
            val greetingLayers = listOfNotNull(examples as? Map<*, *>) + layers
            val canonical = normalized[PROFILE_OPENINGS_KEY] as? Map<*, *>
            val primarySource = findProfileValue(greetingLayers, primaryGreetingKeys)
            val alternateSource = findProfileValue(greetingLayers, alternateGreetingKeys)
            val oldGreetings = greetingSlots(original)
            val primary = when {
                suppliedManual?.containsKey("initial_message") == true -> readGreeting(suppliedManual["initial_message"])
                examples is String -> examples
                canonical?.containsKey("primary") == true -> readGreeting(canonical["primary"])
                primarySource != null -> readGreeting(primarySource.second)
                else -> oldGreetings.first
            }
            val alternates = when {
                canonical?.containsKey("alternates") == true -> readAlternateGreetings(canonical["alternates"])
                alternateSource != null -> readAlternateGreetings(alternateSource.second)
                else -> oldGreetings.second
            }
            val changesGreeting = examples is String || primarySource != null || alternateSource != null ||
                canonical != null || suppliedManual?.containsKey("initial_message") == true
            if (changesGreeting || normalized.containsKey("examples")) {
                val clean = withoutProfileGreetingAliases(combined)
                combined.clear()
                combined.putAll(clean)
                combined["initial_message"] = primary
                combined["alternate_greetings"] = alternates
                combined[PROFILE_OPENINGS_KEY] = mapOf("primary" to primary, "alternates" to alternates)
            }

            val supplied = profileEntity(normalized, id, displayName, characterName, aliases, schemaVersion)
            val mapped = ManualCharacterFieldsCodec.importedFields(supplied)
            val old = getManualFields(original)
            fun edit(key: String, present: Boolean, fromJson: String, fallback: String): String = when {
                suppliedManual?.containsKey(key) == true -> readGreeting(suppliedManual[key])
                present -> fromJson
                else -> fallback
            }
            fun present(section: String, vararg keys: String, plain: Boolean = false) =
                presence.slot(section, *keys, plain = plain)
            val textingKeys = ManualCharacterFieldsCodec.textingKeys.toTypedArray()
            val projected = old.copy(
                name = characterName,
                shortBackstory = edit("short_backstory", present("backstory", "short_backstory", "summary", "description", plain = true) ||
                    presence.root("short_backstory", "description"), mapped.shortBackstory, old.shortBackstory),
                initialMessage = primary,
                systemInstructions = edit("system_instructions", present("writing_rules", "system_instructions", "system_prompt", "instructions") ||
                    present("behavior", "system_instructions", "system_prompt", "instructions") ||
                    presence.root("system_instructions", "system_prompt"), mapped.systemInstructions, old.systemInstructions),
                personality = edit("personality", present("personality", "summary", "description", "personality", "traits", plain = true),
                    mapped.personality, old.personality),
                tone = edit("tone", present("voice", "tone", "summary", "style", plain = true) || presence.root("tone"), mapped.tone, old.tone),
                howToText = edit("how_to_text", presence.root(*textingKeys) || present("voice", *textingKeys) ||
                    present("writing_rules", *textingKeys) || present("behavior", *textingKeys), mapped.howToText, old.howToText),
                age = edit("age", present("identity", "age") || presence.root("age"), mapped.age, old.age),
                birthday = edit("birthday", present("identity", "birthday", "date_of_birth") || presence.root("birthday", "date_of_birth"),
                    mapped.birthday, old.birthday),
                story = edit("story", present("backstory", "story", "history") || presence.root("story", "scenario"), mapped.story, old.story),
                likes = edit("likes", present("personality", "likes") || presence.root("likes"), mapped.likes, old.likes),
                dislikes = edit("dislikes", present("personality", "dislikes") || presence.root("dislikes"), mapped.dislikes, old.dislikes),
                conversationalGoals = edit("conversational_goals", present("writing_rules", "conversational_goals", "goals") ||
                    presence.root("conversational_goals"), mapped.conversationalGoals, old.conversationalGoals),
                conversationalExamples = edit("conversational_examples", present("examples", "conversational_examples", "examples",
                    "mes_example", "dialogue_examples") || presence.root("conversational_examples", "mes_example"),
                    mapped.conversationalExamples, old.conversationalExamples),
                appearance = edit("appearance", presence.slot("appearance", "summary", "description", plain = true, structured = true),
                    mapped.appearance, old.appearance),
                knowledgeRelationships = edit("knowledge_relationships", present("knowledge", "relationships") ||
                    presence.root("knowledge_relationships"), mapped.knowledgeRelationships, old.knowledgeRelationships),
                knowledgeGeneral = edit("knowledge_general", present("knowledge", "general", plain = true) ||
                    presence.root("knowledge_general"), mapped.knowledgeGeneral, old.knowledgeGeneral)
            )
            val candidate = profileEntity(combined, id, displayName, characterName, aliases, schemaVersion, original)
            // Keep unrelated manual edits from masking a supplied JSON field.
            val proposed = if (projected != old || suppliedManual != null) {
                candidate.copy(extensionFieldsJson = ManualCharacterFieldsCodec.write(
                    candidate.extensionFieldsJson, projected,
                    primaryGreetingEdited = changesGreeting || ManualCharacterFieldsCodec.hasPrimaryGreetingEdit(original)
                ))
            } else candidate
            val after = proposed.copy(createdAt = original.createdAt, isArchived = original.isArchived)
            fun reviewMap(entity: CharacterEntity): Map<String, Any?> {
                val base = profileMap(entity).toMutableMap()
                val (currentPrimary, currentAlternates) = greetingSlots(entity)
                val fields = ManualCharacterFieldsCodec.write(null, getManualFields(entity))
                val stored = mapAdapter.fromJson(fields)?.get(ManualCharacterFieldsCodec.EXTENSION_KEY) as? Map<*, *>
                base.remove(ManualCharacterFieldsCodec.EXTENSION_KEY)
                base["editable_fields"] = stored?.stringKeys()?.minus(setOf("mapping_version", "initial_message_edited", "initial_message"))
                val compared = withoutProfileGreetingAliases(base).toMutableMap()
                compared.remove(PROFILE_OPENINGS_KEY)
                compared["primary_greeting"] = currentPrimary
                compared["alternate_greetings"] = currentAlternates
                return compared
            }
            ProfileFieldUpdate(profileFieldChanges(reviewMap(original), reviewMap(after), anyAdapter)) {
                dataCoordinator.withMutation(revision) {
                    if (getCharacterById(id) != original) throw StaleProfileFieldUpdate()
                    characterDao.updateCharacter(after.copy(updatedAt = System.currentTimeMillis()))
                }
            }
        }

    suspend fun exportCharacterJson(characterId: String): String {
        val entity = getCharacterById(characterId) ?: throw IllegalArgumentException("Character not found")
        return mapAdapter.indent("  ").toJson(profileMap(entity))
    }

    private fun profileMap(entity: CharacterEntity): Map<String, Any?> {
        val rootMap = mutableMapOf<String, Any?>()
        
        rootMap["schema_version"] = entity.importSchemaVersion
        rootMap["character_id"] = entity.characterId
        rootMap["display_name"] = entity.displayName
        rootMap["character_name"] = entity.characterName
        rootMap["aliases"] = entity.aliases
        
        val anyAdapter = moshi.adapter(Any::class.java)
        entity.identityJson?.let { rootMap["identity"] = anyAdapter.fromJson(it) }
        entity.appearanceJson?.let { rootMap["appearance"] = anyAdapter.fromJson(it) }
        entity.personalityJson?.let { rootMap["personality"] = anyAdapter.fromJson(it) }
        entity.voiceJson?.let { rootMap["voice"] = anyAdapter.fromJson(it) }
        entity.behaviorJson?.let { rootMap["behavior"] = anyAdapter.fromJson(it) }
        entity.backstoryJson?.let { rootMap["backstory"] = anyAdapter.fromJson(it) }
        entity.knowledgeJson?.let { rootMap["knowledge"] = anyAdapter.fromJson(it) }
        entity.worldContextJson?.let { rootMap["world_context"] = anyAdapter.fromJson(it) }
        entity.writingRulesJson?.let { rootMap["writing_rules"] = anyAdapter.fromJson(it) }
        entity.examplesJson?.let { rootMap["examples"] = anyAdapter.fromJson(it) }
        entity.authorNotesJson?.let { rootMap["author_notes"] = anyAdapter.fromJson(it) }
        
        entity.extensionFieldsJson?.let { extJson ->
            val extensions = mapAdapter.fromJson(extJson)
            extensions?.forEach { (k, v) -> rootMap[k] = v }
        }
        
        return rootMap
    }
}

class DuplicateIdException(message: String, val id: String) : Exception(message)
