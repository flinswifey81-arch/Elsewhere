package com.example.domain.compiler

import com.example.domain.provider.ModelProvider
import com.example.domain.provider.ProviderImage
import com.example.domain.provider.ProviderImageLimits
import com.example.domain.provider.Role
import com.example.domain.provider.RoleplayMessage
import com.example.domain.provider.UnconfirmedImageCapabilityException
import com.example.domain.provider.UnsupportedImageModelException
import com.example.domain.repository.MessageAttachmentRepository
import kotlinx.coroutines.CancellationException

/** Image admission for the same eligible Persona turns used by Story generation and inspection. */
internal class StoryPromptImages private constructor(
    private val repository: MessageAttachmentRepository?,
    private val counts: Map<String, Int>,
    private val sourceId: String?,
    private val required: List<ProviderImage>,
    private val vision: Boolean
) {
    fun attachRequired(messages: List<RoleplayMessage>): List<RoleplayMessage> {
        if (required.isEmpty()) return messages
        check(messages.any { it.sourceMessageId == sourceId && it.role == Role.USER }) {
            "The attached image's original Story turn is outside this request. No generation was sent."
        }
        return messages.map {
            if (it.sourceMessageId == sourceId && it.role == Role.USER) it.copy(images = required) else it
        }
    }

    /** Older images are optional and cannot displace the text or required attachments. */
    suspend fun addHistory(fit: PromptOptionalContextFit, modelWindow: Int?): PromptOptionalContextFit {
        if (counts.isEmpty()) return fit
        val messages = fit.messages.toMutableList()
        var decision = fit.decision
        if (vision && decision.allowed && repository != null) {
            val candidates = messages.indices.reversed().asSequence().filter { index ->
                val message = messages[index]
                message.role == Role.USER && message.sourceMessageId?.let(counts::containsKey) == true &&
                    message.sourceMessageId != sourceId
            }.take(2)
            for (index in candidates) {
                val message = messages[index]
                val images = try {
                    repository.providerImagesForMessage(checkNotNull(message.sourceMessageId))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    continue
                }
                if (images.isEmpty() || runCatching {
                    ProviderImageLimits.validate(messages.flatMap { it.images } + images)
                }.isFailure) continue
                messages[index] = message.copy(images = images)
                val candidate = PromptPreflight.inspect(messages, modelWindow, modelWindowOnly = true)
                if (candidate.allowed) decision = candidate else messages[index] = message
            }
        }
        val included = messages.sumOf { it.images.size }
        return fit.copy(messages = messages, decision = decision, imagesOmitted = (counts.values.sum() - included).coerceAtLeast(0))
    }

    companion object {
        suspend fun prepare(
            repository: MessageAttachmentRepository?, provider: ModelProvider, chatId: String,
            modelId: String, eligiblePersonaTurns: Set<String>, sourceId: String?, draft: Boolean = false
        ): StoryPromptImages {
            val counts = repository?.getForChat(chatId).orEmpty().mapNotNull { attachment ->
                val turn = attachment.messageId ?: sourceId.takeIf { draft }
                turn?.takeIf { it in eligiblePersonaTurns }
            }.groupingBy { it }.eachCount()
            val hasRequired = sourceId?.let(counts::containsKey) == true
            val capability = if (counts.isEmpty()) null else provider.supportsImageInput(modelId)
            val images = if (hasRequired) {
                when (capability) {
                    true -> Unit
                    false -> throw UnsupportedImageModelException(modelId)
                    null -> throw UnconfirmedImageCapabilityException(modelId)
                }
                checkNotNull(repository)
                if (draft) repository.providerImagesForDraft(chatId)
                else repository.providerImagesForMessage(checkNotNull(sourceId))
            } else emptyList()
            check(!hasRequired || images.size == counts.getValue(checkNotNull(sourceId))) {
                "An attached Story image is unavailable. No generation was sent."
            }
            return StoryPromptImages(repository, counts, sourceId, images, capability == true)
        }
    }
}
