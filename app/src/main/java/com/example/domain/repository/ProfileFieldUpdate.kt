package com.example.domain.repository

import com.squareup.moshi.JsonAdapter

internal data class ProfileFieldChange(val field: String, val current: String, val incoming: String)

internal class ProfileFieldUpdate(
    val changes: List<ProfileFieldChange>,
    val apply: suspend () -> Unit
)

internal class StaleProfileFieldUpdate : IllegalStateException(
    "This card changed while you were reviewing it. Review the refreshed changes before applying."
)

internal val profileCardContainers = listOf("data", "character", "card")
internal val primaryGreetingKeys = listOf("initial_message", "first_message", "first_mes", "greeting", "opening_message")
internal val alternateGreetingKeys = listOf("alternate_greetings", "alternateGreetings", "greetings")
internal const val PROFILE_OPENINGS_KEY = "elsewhere_openings"

internal fun Map<String, Any?>.profileLayers(): List<Map<*, *>> =
    listOf(this) + profileCardContainers.mapNotNull { this[it] as? Map<*, *> }

internal fun Map<*, *>.stringKeys(): Map<String, Any?> = entries.associate { (key, value) -> key as String to value }

/** JSON objects patch recursively; arrays and scalars are supplied as one value. */
internal fun mergeProfileFields(current: Map<String, Any?>, incoming: Map<String, Any?>): Map<String, Any?> =
    current.toMutableMap().apply {
        incoming.forEach { (key, value) ->
            val old = this[key]
            this[key] = if (old is Map<*, *> && value is Map<*, *>) {
                mergeProfileFields(old.stringKeys(), value.stringKeys())
            } else value
        }
    }

internal fun profileFieldChanges(
    before: Map<String, Any?>,
    after: Map<String, Any?>,
    adapter: JsonAdapter<Any>,
    parent: String = ""
): List<ProfileFieldChange> = (before.keys + after.keys).flatMap { key ->
    val old = before[key]
    val new = after[key]
    val label = parent + key.replace('_', ' ').replaceFirstChar { it.uppercaseChar() }
    when {
        old == new -> emptyList()
        old is Map<*, *> && new is Map<*, *> ->
            profileFieldChanges(old.stringKeys(), new.stringKeys(), adapter, "$label / ")
        else -> {
            fun pretty(value: Any?) = when (value) {
                null -> "(not set)"
                "" -> "(blank)"
                is String -> value
                else -> adapter.toJson(value)
            }
            listOf(ProfileFieldChange(label, pretty(old), pretty(new)))
        }
    }
}

/** Detect presence separately from the editor projection, which turns missing and blank into "". */
internal class ProfileFieldPresence(incoming: Map<String, Any?>) {
    private val layers = incoming.profileLayers()

    fun root(vararg aliases: String): Boolean = layers.any { layer -> aliases.any(layer::containsKey) }

    fun slot(section: String, vararg aliases: String, plain: Boolean = false, structured: Boolean = false): Boolean =
        layers.any { layer ->
            if (!layer.containsKey(section)) false else when (val value = layer[section]) {
                null -> true
                is Map<*, *> -> structured || aliases.any(value::containsKey)
                else -> plain
            }
        }
}

/** A common-card section must update the same effective slot as the native shape. */
internal fun normalizeProfileSections(incoming: Map<String, Any?>, sections: Set<String>): Map<String, Any?> =
    incoming.toMutableMap().apply {
        for (key in sections) {
            if (!containsKey(key)) {
                incoming.profileLayers().drop(1).firstOrNull { it.containsKey(key) }?.let { put(key, it[key]) }
            }
        }
    }

internal fun findProfileValue(layers: List<Map<*, *>>, keys: List<String>): Pair<String, Any?>? {
    for (layer in layers) for (key in keys) if (layer.containsKey(key)) return key to layer[key]
    return null
}

internal fun suppliedProfileName(layers: List<Map<*, *>>, aliases: List<String>, existing: String): String {
    val found = findProfileValue(layers, aliases) ?: return existing
    return (found.second as? String)?.takeIf(String::isNotBlank)
        ?: throw IllegalArgumentException("${found.first} must be a non-blank name.")
}

internal fun readProfileAliases(incoming: Map<String, Any?>, existing: List<String>): List<String> {
    if (!incoming.containsKey("aliases")) return existing
    val aliases = incoming["aliases"] ?: return emptyList()
    require(aliases is List<*> && aliases.all { it is String }) { "aliases must be a list of text values." }
    return aliases.filterIsInstance<String>()
}

internal fun readProfileVersion(incoming: Map<String, Any?>, existing: Int): Int {
    if (!incoming.containsKey("schema_version")) return existing
    val version = incoming["schema_version"] as? Number
    require(version != null && version.toInt() > 0 && version.toInt().toDouble() == version.toDouble()) {
        "schema_version must be a positive whole number."
    }
    return version.toInt()
}

internal fun readGreeting(value: Any?): String = when (value) {
    null -> ""
    is String -> value
    else -> throw IllegalArgumentException("Expected text or null.")
}

internal fun readAlternateGreetings(value: Any?): List<String> = when (value) {
    null -> emptyList()
    is String -> listOf(value).filter(String::isNotBlank)
    is List<*> -> value.map { require(it is String) { "Each alternate greeting must be text." }; it }
        .filter(String::isNotBlank).distinct()
    else -> throw IllegalArgumentException("Alternate greetings must be a list of text values.")
}

internal fun withoutProfileGreetingAliases(fields: Map<String, Any?>): Map<String, Any?> = buildMap {
    fields.forEach { (key, value) ->
        when {
            key in primaryGreetingKeys || key in alternateGreetingKeys -> Unit
            key == "examples" && value is String -> Unit
            key in profileCardContainers + "examples" && value is Map<*, *> -> {
                val clean = withoutProfileGreetingAliases(value.stringKeys())
                if (clean.isNotEmpty() || value.isEmpty()) put(key, clean)
            }
            else -> put(key, value)
        }
    }
}
