package com.example.domain.imports

import android.content.Context
import androidx.room.withTransaction
import com.example.data.AppDatabase
import com.example.data.CombinedImportReceipt
import com.example.data.model.ScenarioCodec
import com.example.domain.repository.AppDataMaintenanceCoordinator
import com.example.domain.repository.AppDataRevision
import com.example.domain.repository.CharacterRepository
import com.example.domain.repository.LorebookImportMode
import com.example.domain.repository.LorebookRepository
import com.example.domain.repository.NpcRepository
import com.example.domain.repository.PersonaRepository
import com.example.domain.repository.ScenarioRepository
import com.example.domain.repository.WorldRepository
import com.example.domain.world.WorldDefinitionCodec
import com.example.phonelab.PulseFeedPack
import com.example.phonelab.PulseImportStore
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Reviewed library definitions and public Feed Pack starters. */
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
    context: Context? = null,
) {
    private val pulseJournal = context?.let { CombinedPulseJournal(it.noBackupFilesDir) }

    enum class Kind(val wire: String, val label: String) {
        CHARACTER("character", "Character"),
        PERSONA("persona", "Persona"),
        LOREBOOK("lorebook", "Lorebook"),
        NPC_LIBRARY("npc_library", "NPC Library"),
        SCENARIO("scenario", "Scenario"),
        WORLD("world", "World Definition"),
        PULSE_FEED_PACK("pulse_feed_pack", "World Pulse Feed Pack"),
    }

    data class Source(val filename: String, val json: String)
    data class Entry(val source: String, val kind: Kind, val label: String)
    data class Imported(val entry: Entry, val id: String, val replaced: Boolean = false, val alreadyPresent: Boolean = false)
    data class Target(val kind: Kind, val id: String)
    data class Collision(val target: Target, val entry: Entry, val existingLabel: String)
    data class PulseDestination(val worldId: String, val worldTitle: String, val campaignId: String? = null,
                                val campaignTitle: String? = null) {
        val label: String get() = "$worldTitle · ${campaignTitle ?: "World templates only"}"
    }
    class PulseDestinationRequired : IllegalArgumentException("Choose a saved World or Campaign for the World Pulse Feed Packs.")

    class Preview internal constructor(
        internal val owner: CombinedResourceImport,
        internal val revision: AppDataRevision,
        internal val resources: List<Resource>,
        internal val existing: Map<Target, Existing>,
        val pulseDestination: PulseDestination?,
    ) {
        val entries: List<Entry> get() = resources.map(Resource::entry)
        val feedPacks: List<PulseFeedPack> get() = resources.mapNotNull(Resource::feedPack)
        val collisions: List<Collision> get() = resources.mapNotNull { resource ->
            val target = resource.target ?: return@mapNotNull null
            existing[target]?.let { Collision(target, resource.entry, it.label) }
        }
    }

    internal data class Resource(val entry: Entry, val json: String, val target: Target? = null,
                                 val feedPack: PulseFeedPack? = null)

    // Full data-class snapshots avert same-millisecond races and detect a Lorebook-entry edit
    // even when the parent book timestamp did not change. These never leave the process.
    internal data class Existing(val label: String, val definition: Any)
    private class RollBackPreview : Exception()
    private val objects = moshi.adapter<Map<String, Any?>>(
        Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
    ).serializeNulls()

    /**
     * Run DB-only readers/validators in a transaction that always rolls back. Existing
     * targets use the approved-in-principle replacement path for validation only.
     * Feed Packs are validated without opening their destination store.
     */
    suspend fun preview(sources: List<Source>, pulseDestination: PulseDestination? = null): Preview {
        val revision = coordinator.captureRevision()
        val resources = withContext(Dispatchers.Default) {
            val seen = mutableSetOf<Target>()
            decode(sources).sortedBy { it.entry.kind.ordinal }.onEach { resource ->
                resource.target?.let { target ->
                    require(seen.add(target)) {
                        "${resource.entry.source}: More than one selected ${target.kind.label} uses ID '${target.id}'. Keep one file for this ID."
                    }
                }
            }
        }
        val destination = if (resources.any { it.feedPack != null }) {
            requireNotNull(pulseJournal) { "World Pulse import is unavailable in this installation." }
            pulseDestination ?: throw PulseDestinationRequired()
        } else null
        var existing = emptyMap<Target, Existing>()
        coordinator.withMutation(revision) {
            try {
                database.withTransaction {
                    destination?.let { requireDestination(it) }
                    existing = resources.mapNotNull { resource ->
                        val target = resource.target ?: return@mapNotNull null
                        currentDefinition(target)?.let { target to it }
                    }.toMap()
                    resources.filter { it.feedPack == null }.forEach {
                        applyOne(it, it.target?.let(existing::containsKey) == true)
                    }
                    throw RollBackPreview()
                }
            } catch (_: RollBackPreview) {
                // A thrown exception leaves the outer Room transaction uncommitted.
            }
        }
        return Preview(this, revision, resources, existing, destination)
    }

    suspend fun pulseDestinations(): List<PulseDestination> {
        if (pulseJournal == null) return emptyList()
        val campaigns = database.campaignDao().getAllCampaigns().groupBy { it.worldId }
        return database.worldDao().getWorlds().flatMap { world ->
            listOf(PulseDestination(world.worldId, world.title)) + campaigns[world.worldId].orEmpty().map {
                PulseDestination(world.worldId, world.title, it.campaignId, it.title)
            }
        }
    }

    private suspend fun requireDestination(destination: PulseDestination) {
        val world = database.worldDao().getWorld(destination.worldId)
        val campaign = destination.campaignId?.let { database.campaignDao().getCampaign(it) }
        require(world != null && world.title == destination.worldTitle &&
            (destination.campaignId == null || campaign != null &&
                campaign.worldId == world.worldId && campaign.title == destination.campaignTitle)) {
            "The selected World or Campaign changed after review. Choose its destination and review again."
        }
    }

    /** Exact, explicit per-target consent; all preflight rechecks run before any committed write. */
    suspend fun apply(
        preview: Preview, confirmedReplacements: Set<Target> = emptySet(), approvedPublicStarters: Boolean = false
    ): List<Imported> = withContext(Dispatchers.IO) {
        require(preview.owner === this@CombinedResourceImport) { "Preview this import again before applying." }
        require(confirmedReplacements.toSet() == preview.existing.keys) {
            "Confirm each existing resource you want to replace before importing the batch."
        }
        val destination = preview.pulseDestination
        require(!approvedPublicStarters || (destination?.campaignId != null && preview.feedPacks.any { it.starterId != null })) {
            "Choose a Campaign and review public starter content before importing it."
        }
        coordinator.withMutation(preview.revision) {
            recoverPulseImport()
            val imported = try { database.withTransaction {
                destination?.let { requireDestination(it) }
                preview.resources.forEach { resource ->
                    val target = resource.target ?: return@forEach
                    val current = currentDefinition(target)
                    val reviewed = preview.existing[target]
                    require(current == reviewed) {
                        "${resource.entry.source}: The existing ${target.kind.label} changed after review. Review the entire batch again."
                    }
                }
                val results = preview.resources.filter { it.feedPack == null }
                    .map { applyOne(it, it.target?.let(preview.existing::containsKey) == true) }
                if (destination == null) results else results + applyFeedPacks(preview, destination, approvedPublicStarters)
            } } catch (failure: Throwable) {
                try { recoverPulseImport() } catch (recovery: Exception) { failure.addSuppressed(recovery) }
                throw failure
            }
            recoverPulseImport()
            imported
        }
    }

    private suspend fun applyFeedPacks(preview: Preview, destination: PulseDestination, useStarter: Boolean): List<Imported> {
        val journal = checkNotNull(pulseJournal)
        val results = mutableListOf<Imported>()
        val record = journal.stage(destination.worldId) { staging: File ->
            val store = PulseImportStore(staging.toPath(), object : PulseImportStore.Membership {
                override fun worldExists(worldId: String) = worldId == destination.worldId
                override fun campaignBelongsToWorld(worldId: String, campaignId: String) =
                    worldExists(worldId) && campaignId == destination.campaignId
            })
            for (resource in preview.resources.filter { it.feedPack != null }) entryError(resource.entry.source) {
                val feed = store.preview(resource.json.toByteArray(Charsets.UTF_8), destination.worldId, destination.campaignId)
                val receipt = store.apply(feed, useStarter && resource.feedPack?.starterId != null)
                results += Imported(resource.entry, receipt.templateId, alreadyPresent = !receipt.addedTemplate && !receipt.addedStarter)
            }
        }
        if (record != null) {
            database.combinedImportReceiptDao().commit(CombinedImportReceipt(record.id))
            journal.promote(record)
        }
        return results
    }

    private suspend fun recoverPulseImport() = withContext(NonCancellable) {
        val journal = pulseJournal ?: return@withContext
        val record = journal.pending() ?: return@withContext
        val receipts = database.combinedImportReceiptDao()
        journal.finish(record, receipts.committed(record.id))
        receipts.clear(record.id)
    }

    private suspend fun currentDefinition(target: Target): Existing? = when (target.kind) {
        Kind.CHARACTER -> characters.getCharacterById(target.id)?.let { Existing(it.displayName, it) }
        Kind.PERSONA -> personas.getPersonaById(target.id)?.let { Existing(it.displayName, it) }
        Kind.LOREBOOK -> database.lorebookDao().getLorebook(target.id)?.let { book ->
            val rows = database.lorebookDao().getEntries(target.id).sortedBy { it.entryId }
            Existing(book.name, book to rows)
        }
        Kind.SCENARIO -> scenarios.get(target.id)?.let {
            Existing(runCatching { ScenarioCodec.decode(it.definitionJson).title }.getOrDefault("Scenario"), it)
        }
        Kind.NPC_LIBRARY, Kind.WORLD, Kind.PULSE_FEED_PACK -> null
    }

    private suspend fun applyOne(resource: Resource, replace: Boolean): Imported = entryError(resource.entry.source) {
        val id = when (resource.entry.kind) {
            Kind.CHARACTER -> characters.importCharacterJson(resource.json, replaceExisting = replace)
            Kind.PERSONA -> personas.importPersonaJson(resource.json, replaceExisting = replace)
            Kind.LOREBOOK -> lorebooks.importJson(
                resource.json, if (replace) LorebookImportMode.REPLACE_EXISTING else LorebookImportMode.REJECT_DUPLICATE
            )
            Kind.NPC_LIBRARY -> npc.importLibraryBank(resource.entry.label, resource.json)
            Kind.SCENARIO -> {
                val scenarioId = requireNotNull(resource.target).id
                scenarios.save(scenarioId, ScenarioCodec.decode(resource.json))
                scenarioId
            }
            Kind.WORLD -> worlds.importDefinition(resource.json).worldId
            Kind.PULSE_FEED_PACK -> error("A Feed Pack must be staged with its selected destination.")
        }
        Imported(resource.entry, id, replace)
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
        val feedPack = if (kind == Kind.PULSE_FEED_PACK) PulseFeedPack.parse(raw.toByteArray(Charsets.UTF_8)) else null
        fun label(value: Any?): String? = (value as? String)?.lineSequence()?.firstOrNull()?.trim()?.take(150)?.ifBlank { null }
        val guessed = when (kind) {
            Kind.CHARACTER -> data["display_name"] ?: data["name"] ?: (data["data"] as? Map<*, *>)?.get("name")
            Kind.PERSONA -> data["display_name"] ?: data["persona_name"]
            Kind.LOREBOOK, Kind.NPC_LIBRARY -> data["name"]
            Kind.SCENARIO -> data["title"]
            Kind.WORLD -> (data["world"] as? Map<*, *>)?.get("title")
            Kind.PULSE_FEED_PACK -> feedPack?.name
        }
        val name = label(labelOverride) ?: label(guessed) ?: source.substringBefore(", item ").removeSuffix(".json").take(150)
        val typedId = when (kind) {
            Kind.CHARACTER -> data["character_id"] ?: (data["data"] as? Map<*, *>)?.get("character_id")
            Kind.PERSONA -> data["persona_id"]
            Kind.LOREBOOK -> data["id"]
            Kind.SCENARIO -> data["scenario_id"] ?: UUID.randomUUID().toString()
            Kind.NPC_LIBRARY, Kind.WORLD -> null
            Kind.PULSE_FEED_PACK -> feedPack?.templateId
        }
        val target = typedId?.let {
            require(it is String && it.isNotBlank() && it.length <= 200) {
                "Give this resource a non-empty text identifier."
            }
            Target(kind, it)
        }
        return Resource(Entry(source, kind, name), raw, target, feedPack)
    }

    private fun detect(obj: Map<String, Any?>): Kind? {
        if (obj["format"] == "elsewhere.world-pulse.feed-pack") return Kind.PULSE_FEED_PACK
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
