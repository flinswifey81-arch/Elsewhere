package com.example.domain.imports

import androidx.room.withTransaction
import com.example.data.AppDatabase
import com.example.data.model.ScenarioCodec
import com.example.domain.repository.AppDataMaintenanceCoordinator
import com.example.domain.repository.AppDataRevision
import com.example.domain.repository.CharacterRepository
import com.example.domain.repository.DuplicateIdException
import com.example.domain.repository.LorebookImportMode
import com.example.domain.repository.LorebookRepository
import com.example.domain.repository.NpcRepository
import com.example.domain.repository.PersonaRepository
import com.example.domain.repository.ScenarioRepository
import com.example.domain.repository.WorldRepository
import com.example.domain.world.WorldDefinitionCodec
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/** Additive library imports. No backup restore, in-progress story state, or file-backed resources. */
class CombinedResourceImport(
    private val database: AppDatabase,
    private val coordinator: AppDataMaintenanceCoordinator,
    private val characters: CharacterRepository,
    private val personas: PersonaRepository,
    private val lorebooks: LorebookRepository,
    private val scenarios: ScenarioRepository,
    private val npc: NpcRepository,
    private val worlds: WorldRepository,
    moshi: Moshi,
) {
    enum class Kind(val wire: String, val label: String) {
        CHARACTER("character", "Character"),
        PERSONA("persona", "Persona"),
        LOREBOOK("lorebook", "Lorebook"),
        NPC_LIBRARY("npc_library", "NPC Library"),
        SCENARIO("scenario", "Scenario"),
        WORLD("world", "World Definition"),
    }

    data class Source(val filename: String, val json: String)
    data class Entry(val source: String, val kind: Kind, val label: String)
    data class Imported(val entry: Entry, val id: String)

    class Preview internal constructor(
        internal val owner: CombinedResourceImport,
        internal val revision: AppDataRevision,
        internal val resources: List<Resource>,
    ) {
        val entries: List<Entry> get() = resources.map(Resource::entry)
    }

    internal data class Resource(val entry: Entry, val json: String, val scenarioId: String? = null)

    private class RollBackPreview : Exception()
    private val objects = moshi.adapter<Map<String, Any?>>(
        Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
    ).serializeNulls()

    /**
     * Run actual DB-only readers/validators/writers against a transaction that is never
     * committed. This tests foreign keys, cross-item references and collisions the same
     * way Apply does, without publishing a single Room change. Never add file/network work
     * to [applyOne] without revisiting this boundary.
     */
    suspend fun preview(sources: List<Source>): Preview {
        val revision = coordinator.captureRevision()
        val resources = withContext(Dispatchers.Default) {
            decode(sources).sortedBy { it.entry.kind.ordinal }
        }
        coordinator.withMutation(revision) {
            try {
                database.withTransaction {
                    resources.forEach { applyOne(it) }
                    throw RollBackPreview()
                }
            } catch (_: RollBackPreview) {
                // A thrown exception leaves the outer Room transaction uncommitted.
            }
        }
        return Preview(this, revision, resources)
    }

    /** Revalidates conflicts in one transaction even when other writes happened after review. */
    suspend fun apply(preview: Preview): List<Imported> {
        require(preview.owner === this) { "Preview this import again before applying." }
        return coordinator.withMutation(preview.revision) {
            database.withTransaction { preview.resources.map { applyOne(it) } }
        }
    }

    private suspend fun applyOne(resource: Resource): Imported = entryError(resource.entry.source) {
        val id = when (resource.entry.kind) {
            Kind.CHARACTER -> characters.importCharacterJson(resource.json)
            Kind.PERSONA -> personas.importPersonaJson(resource.json)
            Kind.LOREBOOK -> lorebooks.importJson(resource.json, LorebookImportMode.REJECT_DUPLICATE)
            Kind.NPC_LIBRARY -> npc.importLibraryBank(resource.entry.label, resource.json)
            Kind.SCENARIO -> {
                val scenarioId = requireNotNull(resource.scenarioId)
                if (scenarios.get(scenarioId) != null) throw DuplicateIdException("Scenario ID already exists", scenarioId)
                scenarios.save(scenarioId, ScenarioCodec.decode(resource.json))
                scenarioId
            }
            Kind.WORLD -> worlds.importDefinition(resource.json).worldId
        }
        Imported(resource.entry, id)
    }

    private fun decode(sources: List<Source>): List<Resource> {
        require(sources.size in 1..MAX_RESOURCES) { "Choose 1–$MAX_RESOURCES JSON files." }
        val bytes = sources.sumOf { it.json.toByteArray(Charsets.UTF_8).size.toLong() }
        require(bytes <= MAX_BYTES_TOTAL) { "The selected JSON files exceed the 8 MB combined limit." }
        val result = mutableListOf<Resource>()
        for (source in sources) {
            val name = source.filename.lineSequence().firstOrNull()?.take(150)?.ifBlank { null } ?: "JSON file"
            entryError(name) {
                require(source.json.toByteArray(Charsets.UTF_8).size <= MAX_SOURCE_BYTES) {
                    "A JSON file may be at most 2 MB."
                }
                val raw = source.json.removePrefix("\uFEFF")
                val obj = objects.fromJson(raw) ?: error("Expected a JSON object.")
                if (obj["format"] == FORMAT) {
                    require(obj.keys == setOf("format", "version", "resources") && obj["version"] == 1.0) {
                        "Unsupported resource bundle. Expected version 1."
                    }
                    val items = obj["resources"] as? List<*> ?: error("A resource bundle needs a resources array.")
                    require(items.isNotEmpty() && result.size + items.size <= MAX_RESOURCES) {
                        "Choose a total of 1–$MAX_RESOURCES resources."
                    }
                    items.forEachIndexed { index, raw ->
                        val itemName = "$name, item ${index + 1}"
                        entryError(itemName) {
                            val item = jsonMap(raw)
                            require(item.keys == setOf("kind", "data") || item.keys == setOf("kind", "data", "name")) {
                                "Each resource must contain kind, data and an optional name."
                            }
                            val kind = Kind.entries.firstOrNull { it.wire == item["kind"] }
                                ?: error("Unknown resource kind. Use a supported Elsewhere definition.")
                            val data = jsonMap(item["data"])
                            val detected = detect(data)
                            require((detected == null && kind == Kind.CHARACTER) || detected == kind) {
                                "The JSON data does not match the selected ${kind.label} kind."
                            }
                            result += resource(kind, itemName, data, objects.toJson(data), item["name"] as? String)
                        }
                    }
                } else {
                    val kind = detect(obj) ?: error(
                        "Unrecognized JSON. Use an Elsewhere export, or put a legacy Character card in a typed resource bundle."
                    )
                    result += resource(kind, name, obj, raw, null)
                }
                require(result.size <= MAX_RESOURCES) { "Choose a total of 1–$MAX_RESOURCES resources." }
            }
        }
        return result
    }

    private fun resource(kind: Kind, source: String, data: Map<String, Any?>, raw: String, labelOverride: String?): Resource {
        fun label(value: Any?): String? = (value as? String)?.lineSequence()?.firstOrNull()?.trim()?.take(150)?.ifBlank { null }
        val guessed = when (kind) {
            Kind.CHARACTER -> data["display_name"] ?: data["name"] ?: (data["data"] as? Map<*, *>)?.get("name")
            Kind.PERSONA -> data["display_name"] ?: data["persona_name"]
            Kind.LOREBOOK, Kind.NPC_LIBRARY -> data["name"]
            Kind.SCENARIO -> data["title"]
            Kind.WORLD -> (data["world"] as? Map<*, *>)?.get("title")
        }
        val name = label(labelOverride) ?: label(guessed) ?: source.substringBefore(", item ").removeSuffix(".json").take(150)
        val typedId = when (kind) {
            Kind.CHARACTER -> data["character_id"] ?: (data["data"] as? Map<*, *>)?.get("character_id")
            Kind.PERSONA -> data["persona_id"]
            else -> null
        }
        if (typedId != null) require(typedId is String && typedId.isNotBlank() && typedId.length <= 200) {
            "Give this resource a non-empty text identifier."
        }
        val id = if (kind == Kind.SCENARIO) {
            when (val value = data["scenario_id"]) {
                null -> UUID.randomUUID().toString()
                is String -> value.also { require(it.isNotBlank() && it.length <= 200) { "Invalid Scenario ID." } }
                else -> error("Scenario ID must be text.")
            }
        } else null
        return Resource(Entry(source, kind, name), raw, id)
    }

    private fun detect(obj: Map<String, Any?>): Kind? {
        if (obj["format"] == "elsewhere.world-pulse.feed-pack") {
            error("Import a World Pulse Feed Pack from Persona’s Phone, where you can choose its World and playthrough.")
        }
        if (obj["format"] == WorldDefinitionCodec.FORMAT) return Kind.WORLD
        val matches = buildList {
            if (obj.containsKey("character_id") || obj.containsKey("character_name") ||
                (obj["data"] as? Map<*, *>)?.containsKey("character_id") == true) add(Kind.CHARACTER)
            if (obj.containsKey("persona_id") || obj.containsKey("persona_name")) add(Kind.PERSONA)
            if (obj["type"] == "elsewhere_lorebook") add(Kind.LOREBOOK)
            val scenario = obj.containsKey("scenario_id") || (obj.containsKey("title") && obj.containsKey("premise"))
            if (scenario) add(Kind.SCENARIO)
            if (!scenario && obj.containsKey("npcs")) add(Kind.NPC_LIBRARY)
        }
        require(matches.size <= 1) { "This document looks like more than one resource. Use separate JSON objects." }
        return matches.firstOrNull()
    }

    @Suppress("UNCHECKED_CAST")
    private fun jsonMap(value: Any?): Map<String, Any?> =
        value as? Map<String, Any?> ?: error("Expected a JSON object.")

    private inline fun <T> entryError(source: String, operation: () -> T): T = try {
        operation()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: EntryFailure) {
        throw failure
    } catch (failure: Exception) {
        val reason = if (failure is com.squareup.moshi.JsonDataException || failure is java.io.IOException)
            "The JSON could not be read in its expected format."
        else failure.message?.lineSequence()?.firstOrNull()?.take(200) ?: "This resource could not be imported."
        throw EntryFailure("$source: $reason", failure)
    }

    private class EntryFailure(message: String, cause: Throwable) : IllegalArgumentException(message, cause)

    companion object {
        const val MAX_RESOURCES = 32
        const val MAX_SOURCE_BYTES = 2_000_000
        private const val MAX_BYTES_TOTAL = 8_000_000
        private const val FORMAT = "elsewhere.resource-bundle"
    }
}
