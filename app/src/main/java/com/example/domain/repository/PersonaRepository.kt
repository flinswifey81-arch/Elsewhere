package com.example.domain.repository

import com.example.data.PersonaDao
import com.example.data.model.ManualPersonaFields
import com.example.data.model.ManualPersonaFieldsCodec
import com.example.data.model.PersonaEntity
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.flow.Flow
import java.util.UUID

class PersonaRepository(
    private val personaDao: PersonaDao,
    private val moshi: Moshi,
    private val profileImageRepository: ProfileImageRepository? = null,
    private val dataCoordinator: AppDataMaintenanceCoordinator = AppDataMaintenanceCoordinator.Global
) {
    private val mapAdapter = moshi.adapter<Map<String, Any?>>(
        Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
    )

    fun getAllPersonas(): Flow<List<PersonaEntity>> = personaDao.getAllPersonas()
    
    suspend fun getPersonaById(id: String): PersonaEntity? = personaDao.getPersonaById(id)

    suspend fun archivePersona(id: String) {
        dataCoordinator.withMutation { personaDao.archivePersona(id) }
    }

    suspend fun deletePersonaPermanently(id: String): ProfileDeletionResult =
        dataCoordinator.withMutation {
        val result = personaDao.deletePersonaPermanently(id).toProfileDeletionResult()
        if (result is ProfileDeletionResult.Deleted) {
            runCatching { profileImageRepository?.removeImage(ProfileImageKind.PERSONA, id) }
        }
        result
    }

    fun getManualFields(persona: PersonaEntity): ManualPersonaFields =
        ManualPersonaFieldsCodec.toEditableFields(persona)

    suspend fun createManualPersona(fields: ManualPersonaFields): String =
        dataCoordinator.withMutation {
        val persona = PersonaEntity(
            displayName = fields.name,
            personaName = fields.name,
            aliases = emptyList(),
            importSchemaVersion = 1,
            identityJson = null,
            appearanceJson = null,
            personalityJson = null,
            roleplayProfileJson = null,
            backgroundJson = null,
            worldContextJson = null,
            privateNotesJson = null,
            extensionFieldsJson = ManualPersonaFieldsCodec.write(null, fields)
        )
        personaDao.insertPersona(persona)
        persona.personaId
    }

    suspend fun updateManualPersona(personaId: String, fields: ManualPersonaFields) =
        dataCoordinator.withMutation {
        val existing = getPersonaById(personaId)
            ?: throw IllegalArgumentException("Persona not found")
        personaDao.updatePersona(
            existing.copy(
                displayName = if (fields.name == existing.personaName) existing.displayName else fields.name,
                personaName = fields.name,
                extensionFieldsJson = ManualPersonaFieldsCodec.write(existing.extensionFieldsJson, fields),
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun duplicatePersona(originalId: String, newDisplayName: String? = null): String =
        dataCoordinator.withMutation {
        val original = getPersonaById(originalId) ?: throw IllegalArgumentException("Persona not found")
        val newId = UUID.randomUUID().toString()
        val duplicated = original.copy(
            personaId = newId,
            displayName = newDisplayName ?: "${original.displayName} (Copy)",
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis(),
            isArchived = false
        )
        personaDao.insertPersona(duplicated)
        runCatching { profileImageRepository?.copyImage(ProfileImageKind.PERSONA, originalId, newId) }
        newId
    }

    suspend fun importPersonaJson(jsonString: String, replaceExisting: Boolean = false, importAsNew: Boolean = false): String =
        dataCoordinator.withMutation {
        val rootMap = mapAdapter.fromJson(jsonString) ?: throw IllegalArgumentException("Invalid JSON format")
        
        require(!replaceExisting || !importAsNew) {
            "Cannot replace an existing Persona while importing it as a new copy."
        }
        var personaId = rootMap["persona_id"] as? String
            ?: throw IllegalArgumentException("Missing required field: persona_id")
        if (importAsNew) personaId = UUID.randomUUID().toString()
        // Under the same app-data mutation lease, the existing row is looked up
        // BEFORE a write. No REPLACE insert may ever delete its FK dependents.
        val existing = getPersonaById(personaId)
        if (replaceExisting) {
            requireNotNull(existing) {
                "The original Persona no longer exists. Nothing was overwritten."
            }
        } else if (existing != null) {
            throw DuplicateIdException("Persona ID already exists", personaId)
        }

        val schemaVersion = (rootMap["schema_version"] as? Number)?.toInt()
            ?: throw IllegalArgumentException("Missing required field: schema_version")
        val displayName = rootMap["display_name"] as? String
            ?: throw IllegalArgumentException("Missing required field: display_name")
        val personaName = rootMap["persona_name"] as? String
            ?: throw IllegalArgumentException("Missing required field: persona_name")

        val aliases = (rootMap["aliases"] as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()

        val entity = profileEntity(rootMap, personaId, displayName, personaName, aliases, schemaVersion)

        if (replaceExisting) {
            val original = requireNotNull(existing)
            // Room @Update changes the row in place; it DOES NOT execute SQLite
            // INSERT OR REPLACE (which could cascade-delete chat participants).
            // Preserve historical creation/archival state and local avatar assets.
            personaDao.updatePersona(entity.copy(
                createdAt = original.createdAt,
                updatedAt = System.currentTimeMillis(),
                isArchived = original.isArchived
            ))
        } else {
            personaDao.insertPersona(entity)
        }
        personaId
    }

    private fun profileEntity(
        rootMap: Map<String, Any?>, personaId: String, displayName: String, personaName: String,
        aliases: List<String>, schemaVersion: Int
    ): PersonaEntity {
        val knownKeys = setOf(
            "schema_version", "persona_id", "display_name", "persona_name", "aliases",
            "identity", "appearance", "personality", "roleplay_profile", "background",
            "world_context", "private_notes"
        )
        
        val extensions = rootMap.filterKeys { it !in knownKeys }
        
        return PersonaEntity(
            personaId = personaId,
            displayName = displayName,
            personaName = personaName,
            aliases = aliases,
            importSchemaVersion = schemaVersion,
            identityJson = rootMap["identity"]?.let { moshi.adapter(Any::class.java).toJson(it) },
            appearanceJson = rootMap["appearance"]?.let { moshi.adapter(Any::class.java).toJson(it) },
            personalityJson = rootMap["personality"]?.let { moshi.adapter(Any::class.java).toJson(it) },
            roleplayProfileJson = rootMap["roleplay_profile"]?.let { moshi.adapter(Any::class.java).toJson(it) },
            backgroundJson = rootMap["background"]?.let { moshi.adapter(Any::class.java).toJson(it) },
            worldContextJson = rootMap["world_context"]?.let { moshi.adapter(Any::class.java).toJson(it) },
            privateNotesJson = rootMap["private_notes"]?.let { moshi.adapter(Any::class.java).toJson(it) },
            extensionFieldsJson = if (extensions.isNotEmpty()) moshi.adapter(Any::class.java).toJson(extensions) else null
        )
    }

    internal suspend fun reviewPersonaFieldUpdate(id: String, json: String): ProfileFieldUpdate =
        dataCoordinator.withMutation {
            val revision = dataCoordinator.captureRevision()
            val original = requireNotNull(getPersonaById(id)) { "The original Persona no longer exists." }
            val input = requireNotNull(mapAdapter.fromJson(json)) { "Invalid JSON format." }
            require(input["persona_id"] == id) { "The incoming JSON must match the existing Persona ID." }
            val layers = input.profileLayers()
            val display = suppliedProfileName(layers, listOf("display_name"), original.displayName)
            val name = suppliedProfileName(layers, listOf("persona_name"), original.personaName)
            val aliases = readProfileAliases(input, original.aliases)
            val version = readProfileVersion(input, original.importSchemaVersion)
            val normalized = normalizeProfileSections(input, setOf("identity", "appearance", "personality",
                "roleplay_profile", "background", "world_context", "private_notes"))
            val combined = mergeProfileFields(profileMap(original), normalized)
            val candidate = profileEntity(combined, id, display, name, aliases, version)
            val incoming = profileEntity(normalized - ManualPersonaFieldsCodec.EXTENSION_KEY,
                id, display, name, aliases, version)
            val manual = input[ManualPersonaFieldsCodec.EXTENSION_KEY] as? Map<*, *>
            val presence = ProfileFieldPresence(normalized)
            val old = getManualFields(original)
            val desired = old.copy(name = name, backstoryInstructions = when {
                manual?.containsKey("backstory_instructions") == true -> readGreeting(manual["backstory_instructions"])
                presence.slot("roleplay_profile", "persona_instructions", "backstory_instructions", "instructions", "summary", plain = true) ||
                    presence.slot("background", "backstory", "summary", "description", plain = true) ||
                    presence.root("backstory_instructions", "persona_instructions", "instructions", "description") ->
                    getManualFields(incoming).backstoryInstructions
                else -> old.backstoryInstructions
            })
            val proposed = if (desired != old || manual != null) {
                candidate.copy(extensionFieldsJson = ManualPersonaFieldsCodec.write(candidate.extensionFieldsJson, desired))
            } else candidate
            val after = proposed.copy(createdAt = original.createdAt, isArchived = original.isArchived)
            fun reviewMap(entity: PersonaEntity) = profileMap(entity) - ManualPersonaFieldsCodec.EXTENSION_KEY +
                ("editable_backstory_instructions" to getManualFields(entity).backstoryInstructions)
            ProfileFieldUpdate(profileFieldChanges(reviewMap(original), reviewMap(after), moshi.adapter(Any::class.java))) {
                dataCoordinator.withMutation(revision) {
                    if (getPersonaById(id) != original) throw StaleProfileFieldUpdate()
                    personaDao.updatePersona(after.copy(updatedAt = System.currentTimeMillis()))
                }
            }
        }

    suspend fun exportPersonaJson(personaId: String): String {
        val entity = getPersonaById(personaId) ?: throw IllegalArgumentException("Persona not found")
        return mapAdapter.indent("  ").toJson(profileMap(entity))
    }

    private fun profileMap(entity: PersonaEntity): Map<String, Any?> {
        val rootMap = mutableMapOf<String, Any?>()
        
        rootMap["schema_version"] = entity.importSchemaVersion
        rootMap["persona_id"] = entity.personaId
        rootMap["display_name"] = entity.displayName
        rootMap["persona_name"] = entity.personaName
        rootMap["aliases"] = entity.aliases
        
        val anyAdapter = moshi.adapter(Any::class.java)
        entity.identityJson?.let { rootMap["identity"] = anyAdapter.fromJson(it) }
        entity.appearanceJson?.let { rootMap["appearance"] = anyAdapter.fromJson(it) }
        entity.personalityJson?.let { rootMap["personality"] = anyAdapter.fromJson(it) }
        entity.roleplayProfileJson?.let { rootMap["roleplay_profile"] = anyAdapter.fromJson(it) }
        entity.backgroundJson?.let { rootMap["background"] = anyAdapter.fromJson(it) }
        entity.worldContextJson?.let { rootMap["world_context"] = anyAdapter.fromJson(it) }
        entity.privateNotesJson?.let { rootMap["private_notes"] = anyAdapter.fromJson(it) }
        
        entity.extensionFieldsJson?.let { extJson ->
            val extensions = mapAdapter.fromJson(extJson)
            extensions?.forEach { (k, v) -> rootMap[k] = v }
        }
        
        return rootMap
    }
}
