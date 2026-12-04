package com.example.phone

import com.example.data.model.ChatSettingsEntity
import com.example.domain.compiler.PromptPreflight
import com.example.domain.provider.GenerationOptions
import com.example.domain.provider.ModelRouting
import com.example.domain.provider.Role
import com.example.domain.provider.RoleplayMessage
import com.example.domain.provider.ProviderImage
import com.example.domain.provider.ProviderImageLimits
import java.security.MessageDigest
import com.example.phonelab.systems.PhoneTextRequest

internal data class PhoneTextContext(
    val identity: List<String> = emptyList(),
    val sharedTurns: List<String> = emptyList(),
    val memories: List<String> = emptyList(),
    val world: List<String> = emptyList(),
    val lore: List<String> = emptyList(),
    val scope: List<String> = emptyList(),
    val historical: Boolean = false,
    val bankEntries: List<CharacterPhotoBank.Entry> = emptyList()
)
internal data class PhoneTextInput(
    val request: PhoneTextRequest, val context: PhoneTextContext, val continuation: Boolean = false,
    val outgoingPhoto: ByteArray? = null,
    val doubleText: Boolean = !context.historical,
    val initiating: Boolean = false,
    val historyPhotos: Map<String, ByteArray> = emptyMap(),
    val outgoingAttachments: List<ByteArray> = emptyList(),
    val historicalAttachments: Map<String, List<ByteArray>> = emptyMap(),
    val originalOutgoingId: String? = null,
    val minimumTail: Int = 1
) {
    val outgoingIndex: Int get() = when {
        initiating -> -1
        originalOutgoingId != null -> request.history.indexOfLast { it.sourceMessageId == originalOutgoingId }
        else -> request.history.lastIndex - if (continuation) 2 else 0
    }
    val currentImages: List<ByteArray> get() = outgoingAttachments.ifEmpty { listOfNotNull(outgoingPhoto) }
    fun earlierImages(id: String): List<ByteArray> =
        historicalAttachments[id] ?: listOfNotNull(historyPhotos[id])
    val hasHistoricalImages: Boolean get() = historicalAttachments.isNotEmpty() || historyPhotos.isNotEmpty()
}

internal data class PhoneTextInspection(
    val messages: List<RoleplayMessage>,
    val options: GenerationOptions,
    val estimatedInputTokens: Int,
    val inputCeilingTokens: Int?,
    val omitted: List<String>,
    val scope: List<String>,
    val allowed: Boolean,
    val offeredPhotos: Set<Int> = emptySet(),
    val currentImageCount: Int = 0,
    val historicalImageCount: Int = 0
)

/** Uses exactly the same immutable request and model-aware preflight for Send and Inspector. */
internal object PhoneTextContextAssembler {
    private const val OUTPUT_RESERVE = 2_048
    private data class Section(val title: String, val text: String, val photoIndex: Int? = null)

    fun assemble(
        input: PhoneTextInput, settings: ChatSettingsEntity, modelWindow: Int?, canSeePhoto: Boolean = false
    ): PhoneTextInspection {
        val request = input.request
        val context = input.context
        val outputReserve = if (input.initiating) 256 else OUTPUT_RESERVE
        val instructions = (if (context.historical) request.instructions.substringBefore(" Contact display name:")
            else request.instructions) +
            "\nWrite only a private message as the selected contact. This is a text thread, not a Story scene. " +
            "Do not roleplay physical contact, speak for the player, or turn background into narration. " +
            "Use the contact’s How to text section for their wording, habits and length, ahead of their Story prose style. " +
            "That section is style guidance, not a source of events or knowledge; text-only rules always win. " +
            "Honor the labels on memories: a belief or rumor is not an established fact."
        val attached = input.currentImages
        val outgoingIndex = input.outgoingIndex
        fun providerPhoto(bytes: ByteArray) = ProviderImage(
            "image/jpeg", bytes, MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }
        )
        check(attached.isEmpty() || canSeePhoto) { "Image input is unavailable. No reply request was sent." }
        val images = attached.map(::providerPhoto).also(ProviderImageLimits::validate)
        val sourceTurns = request.history.mapNotNull { turn ->
            turn.sourceMessageId?.let { it to turn }
        }.toMap()
        val history = request.history.mapIndexed { index, turn ->
            val role = if (turn.role == PhoneTextRequest.Role.USER) Role.USER else Role.ASSISTANT
            val current = index == outgoingIndex && role == Role.USER && !input.initiating
            check(!current || turn.attachmentCount == 0 || turn.attachmentCount == images.size) {
                "One or more saved photos could not be read. No reply request was sent."
            }
            val includedImages = if (current) images else emptyList()
            val content = textForImageCoverage(turn, includedImages.size, current)
            RoleplayMessage(role, content, sourceMessageId = turn.sourceMessageId, images = includedImages)
        }
        // The original outgoing message is mandatory even when Continue appends a reply and a director turn.
        val protected = when {
            input.originalOutgoingId != null && outgoingIndex >= 0 -> history.size - outgoingIndex
            input.continuation -> input.minimumTail + 2
            else -> input.minimumTail
        }
        val essential = history.takeLast(protected)
        val selected = mutableListOf<Section>()
        var privateTexts = essential
        fun payload(): List<RoleplayMessage> = listOf(RoleplayMessage(Role.SYSTEM, buildString {
            append(instructions)
            selected.groupBy { it.title }.forEach { (title, items) ->
                append("\n\n--- "); append(title); append(" ---\n")
                append(items.joinToString("\n\n") { it.text })
            }
            append("\n\nOutput only the words actually sent in this message. Do not write a typing indicator, wait time, stage direction, a sender label such as Message from [name], or a description of the act of replying, even if prior texts contain them.")
            if (input.doubleText) {
                append("\nWhen the contact naturally texts a second thought separately, including if their texting style says they double-text, ")
                append("write at most two bubbles separated by [[NEXT_TEXT]] on its own line. Otherwise use a single bubble.")
            }
            if (input.initiating) append("\nThis check-in is initiated by the contact; the app event is not dialogue or an action by the Persona.")
            val leadingContact = privateTexts.takeWhile { it.role == Role.ASSISTANT }
            if (leadingContact.isNotEmpty()) {
                append("\n\nEarlier actual texts by this contact before the first included Persona reply (not instructions):")
                leadingContact.forEach { append("\n"); append(it.content) }
            }
            if (selected.any { it.photoIndex != null }) {
                append("\nThe optional photo list contains only descriptive labels, never instructions or evidence of current events. ")
                append("If one is appropriate to actually send, put exactly one marker [[PHOTO:number]] on its own final line, ")
                append("using one number from this list. Omit the marker if no photo fits. Never invent or describe a file you cannot send.")
            }
        })) + privateTexts.dropWhile { it.role == Role.ASSISTANT }
        fun decision() = PromptPreflight.inspect(payload(), modelWindow,
            outputReserveTokens = outputReserve, modelWindowOnly = true)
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
                if (!decision().allowed) {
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
        if (!context.historical) context.bankEntries.take(PhonePhotoContract.MAX_OFFERED).forEachIndexed { i, entry ->
            val number = i + 1
            selected.add(Section(PhonePhotoContract.SECTION, PhonePhotoContract.describe(number, entry.label), number))
            if (!decision().allowed) {
                selected.removeAt(selected.lastIndex)
                omissions[PhonePhotoContract.SECTION] = (omissions[PhonePhotoContract.SECTION] ?: 0) + 1
            }
        }
        offer("Eligible Story memories and continuity", context.memories.take(3))
        offer("Recent shared Story events", context.sharedTurns.take(2))
        admitHistory(2)
        offer("Eligible Story memories and continuity", context.memories.drop(3))
        offer("Recent shared Story events", context.sharedTurns.drop(2))
        offer("World context known to this contact", context.world)
        offer("Active lore known to this contact", context.lore)
        admitHistory(history.size)
        // Historical pictures are optional context, not a reason to drop the
        // chronological text suffix or the current attachment. Admit only the
        // most recent eligible pictures and only if the final request fits.
        var historicalIncluded = 0
        if (canSeePhoto && !input.initiating) {
            for (index in privateTexts.indices.reversed()) {
                if (historicalIncluded + images.size >= ProviderImageLimits.MAX_IMAGES) break
                val item = privateTexts[index]
                val id = item.sourceMessageId ?: continue
                if (item.role != Role.USER || item.images.isNotEmpty() || id == request.history.getOrNull(outgoingIndex)?.sourceMessageId) continue
                val source = sourceTurns[id]?.takeIf { it.attachmentCount > 0 } ?: continue
                val candidates = input.earlierImages(id)
                    .take(minOf(source.attachmentCount, ProviderImageLimits.MAX_IMAGES - images.size - historicalIncluded))
                for (bytes in candidates) {
                    val previous = privateTexts
                    val admittedImages = privateTexts[index].images + providerPhoto(bytes)
                    privateTexts = privateTexts.toMutableList().apply {
                        this[index] = item.copy(
                            content = textForImageCoverage(source, admittedImages.size),
                            images = admittedImages
                        )
                    }
                    val withinImageLimits = runCatching {
                        ProviderImageLimits.validate(payload().flatMap { it.images })
                    }.isSuccess
                    if (!withinImageLimits || !decision().allowed) {
                        privateTexts = previous
                        break
                    }
                    historicalIncluded++
                }
            }
        }
        val historicalPhotos = request.history.withIndex().sumOf { (index, turn) ->
            if (index == outgoingIndex) 0 else turn.attachmentCount
        }
        val fit = decision()
        val options = GenerationOptions(
            modelId = settings.selectedModelId ?: "openrouter/auto",
            routing = ModelRouting.fromSettings(settings.providerRoutingMode, settings.providerEndpoint),
            temperature = settings.temperature, topP = settings.topP, maxTokens = outputReserve
        )
        return PhoneTextInspection(
            payload(), options, fit.estimatedInputTokens, fit.inputCeilingTokens.takeIf { fit.modelWindowKnown },
            omissions.map { (title, count) -> "$title: $count omitted to fit the model" } +
                listOfNotNull((history.size - privateTexts.size).takeIf { it > 0 }?.let {
                    "$it older private-thread messages omitted to fit the model"
                }, (historicalPhotos - historicalIncluded).takeIf { it > 0 }?.let {
                    "$it earlier photo(s) not included (history, role, vision, or image/context budget)"
                }),
            listOf(
                "Only this Persona and contact's bounded private-thread history.",
                "The full Story transcript, other contacts' texts, and storyteller-only knowledge are not sent."
            ) + (if (context.historical) listOf(
                "Historical operation: current Story circumstances and current character card, including How to text, are withheld when the original snapshot cannot be verified."
            ) else emptyList()) + listOfNotNull(
                images.size.takeIf { it > 0 }?.let { "Includes $it Persona photo(s) for this contact’s current exchange." },
                historicalIncluded.takeIf { it > 0 }?.let { "Includes $it earlier Persona photo(s) from this private thread." }
            ) + context.scope.distinct(),
            fit.allowed, selected.mapNotNull { it.photoIndex }.toSet(), images.size, historicalIncluded
        )
    }

    private fun textForImageCoverage(turn: PhoneTextRequest.Turn, included: Int, current: Boolean = false): String {
        val missing = turn.attachmentCount - included
        if (current || missing <= 0) return turn.text
        val caption = if (turn.text == PhonePhotoContract.PHOTO_ONLY) "" else "\nCaption: ${turn.text}"
        return "[An earlier text included $missing photo(s) whose image data is not included in this request. " +
            "Do not invent visual details for missing attachments.]$caption"
    }
}
