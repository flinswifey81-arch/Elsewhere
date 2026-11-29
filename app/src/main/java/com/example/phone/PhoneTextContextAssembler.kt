package com.example.phone

import com.example.data.model.ChatSettingsEntity
import com.example.domain.compiler.PromptPreflight
import com.example.domain.provider.GenerationOptions
import com.example.domain.provider.ModelRouting
import com.example.domain.provider.Role
import com.example.domain.provider.RoleplayMessage
import com.example.phonelab.systems.PhoneTextRequest

internal data class PhoneTextContext(
    val identity: List<String> = emptyList(),
    val sharedTurns: List<String> = emptyList(),
    val memories: List<String> = emptyList(),
    val world: List<String> = emptyList(),
    val lore: List<String> = emptyList(),
    val scope: List<String> = emptyList(),
    val historical: Boolean = false
)
internal data class PhoneTextInput(
    val request: PhoneTextRequest, val context: PhoneTextContext, val continuation: Boolean = false
)

internal data class PhoneTextInspection(
    val messages: List<RoleplayMessage>,
    val options: GenerationOptions,
    val estimatedInputTokens: Int,
    val inputCeilingTokens: Int?,
    val omitted: List<String>,
    val scope: List<String>,
    val allowed: Boolean
)

/** Uses exactly the same immutable request and model-aware preflight for Send and Inspector. */
internal object PhoneTextContextAssembler {
    private const val OUTPUT_RESERVE = 2_048
    private data class Section(val title: String, val text: String)

    fun assemble(input: PhoneTextInput, settings: ChatSettingsEntity, modelWindow: Int?): PhoneTextInspection {
        val request = input.request
        val context = input.context
        val instructions = (if (context.historical) request.instructions.substringBefore(" Contact display name:")
            else request.instructions) +
            "\nWrite only a private message as the selected contact. This is a text thread, not a Story scene. " +
            "Do not roleplay physical contact, speak for the player, or turn background into narration. " +
            "Use the contact’s How to text section for their wording, habits and length, ahead of their Story prose style. " +
            "That section is style guidance, not a source of events or knowledge; text-only rules always win. " +
            "Honor the labels on memories: a belief or rumor is not an established fact."
        val history = request.history.map { turn ->
            RoleplayMessage(if (turn.role == PhoneTextRequest.Role.USER) Role.USER else Role.ASSISTANT, turn.text)
        }
        // The original outgoing message is mandatory even when Continue appends a reply and a director turn.
        val protected = if (input.continuation) 3 else 1
        val essential = history.takeLast(protected)
        val selected = mutableListOf<Section>()
        var privateTexts = essential
        fun payload(): List<RoleplayMessage> = listOf(RoleplayMessage(Role.SYSTEM, buildString {
            append(instructions)
            selected.groupBy { it.title }.forEach { (title, items) ->
                append("\n\n--- "); append(title); append(" ---\n")
                append(items.joinToString("\n\n") { it.text })
            }
            append("\n\nOutput only the words actually sent in this message. Do not write a typing indicator, wait time, stage direction, or a description of the act of replying, even if prior texts contain them.")
        })) + privateTexts
        fun decision() = PromptPreflight.inspect(payload(), modelWindow,
            outputReserveTokens = OUTPUT_RESERVE, modelWindowOnly = true)
        val omissions = linkedMapOf<String, Int>()
        fun offer(title: String, entries: List<String>) {
            for (value in entries.filter(String::isNotBlank)) {
                selected.add(Section(title, value))
                if (!decision().allowed) {
                    selected.removeAt(selected.lastIndex)
                    omissions[title] = (omissions[title] ?: 0) + 1
                }
            }
        }
        fun admitHistory(maxExtra: Int) {
            var admitted = 0
            // Expand only a chronological suffix. Do not splice an older exchange around a missing turn.
            while (privateTexts.size < history.size && admitted < maxExtra) {
                val previous = privateTexts
                var start = history.size - privateTexts.size - 1
                while (start > 0 && history[start].role == Role.ASSISTANT) start--
                privateTexts = history.subList(start, history.size)
                if (privateTexts.first().role == Role.ASSISTANT || !decision().allowed) {
                    privateTexts = previous
                    return
                }
                admitted += privateTexts.size - previous.size
            }
        }
        val label = PhoneTextIdentity.HOW_TO_TEXT_LABEL
        offer("How to text (this contact only)", context.identity.filter { it.startsWith(label) }
            .map { it.removePrefix(label).trim() })
        offer("Contact, Persona and authored relationship", context.identity.filterNot { it.startsWith(label) })
        offer("Eligible Story memories and continuity", context.memories.take(3))
        offer("Recent shared Story events", context.sharedTurns.take(2))
        admitHistory(2)
        offer("Eligible Story memories and continuity", context.memories.drop(3))
        offer("Recent shared Story events", context.sharedTurns.drop(2))
        offer("World context known to this contact", context.world)
        offer("Active lore known to this contact", context.lore)
        admitHistory(history.size)
        val fit = decision()
        val options = GenerationOptions(
            modelId = settings.selectedModelId ?: "openrouter/auto",
            routing = ModelRouting.fromSettings(settings.providerRoutingMode, settings.providerEndpoint),
            temperature = settings.temperature, topP = settings.topP, maxTokens = OUTPUT_RESERVE
        )
        return PhoneTextInspection(
            payload(), options, fit.estimatedInputTokens, fit.inputCeilingTokens.takeIf { fit.modelWindowKnown },
            omissions.map { (title, count) -> "$title: $count omitted to fit the model" } +
                listOfNotNull((history.size - privateTexts.size).takeIf { it > 0 }?.let {
                    "$it older private-thread messages omitted to fit the model"
                }),
            listOf(
                "Only this Persona and contact's bounded private-thread history.",
                "The full Story transcript, other contacts' texts, and storyteller-only knowledge are not sent."
            ) + (if (context.historical) listOf(
                "Historical operation: current Story circumstances and current character card, including How to text, are withheld when the original snapshot cannot be verified."
            ) else emptyList()) + context.scope.distinct(),
            fit.allowed
        )
    }

}
