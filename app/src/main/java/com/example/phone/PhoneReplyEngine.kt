package com.example.phone

import android.os.SystemClock
import com.example.data.model.GenerationMetadataEntity
import com.example.data.model.ProviderRoutingMode
import com.example.domain.provider.*
import com.example.domain.repository.ChatRepository
import com.example.phonelab.systems.PhoneGenerationDetails
import com.example.phonelab.systems.PhoneTextRequest
import kotlinx.coroutines.flow.collect
import java.util.UUID

/** Explicit send/retry only. Never forwards the Story transcript or appends a Story turn. */
internal class PhoneReplyEngine(
    private val chats: ChatRepository,
    private val provider: ModelProvider,
    private val phone: StoryPhoneActions
) {
    suspend fun reply(pending: StoryPhoneActions.PendingText): String {
        val settings = requireNotNull(chats.getEffectiveChatSettings(pending.target.chatId)) {
            "Story engine settings are unavailable."
        }
        require(settings.providerRoutingMode != ProviderRoutingMode.LOCK || !settings.providerEndpoint.isNullOrBlank()) {
            "Choose a provider endpoint in Story settings before retrying."
        }
        val messages = listOf(RoleplayMessage(Role.SYSTEM, pending.request.instructions +
            pending.portrayal.takeIf(String::isNotBlank)?.let { "\n\nContact portrayal notes:\n$it" }.orEmpty())) +
            pending.request.history.map {
                RoleplayMessage(if (it.role == PhoneTextRequest.Role.USER) Role.USER else Role.ASSISTANT, it.text)
            }
        val options = GenerationOptions(
            modelId = settings.selectedModelId ?: "openrouter/auto",
            routing = ModelRouting.fromSettings(settings.providerRoutingMode, settings.providerEndpoint),
            // The limit includes hidden reasoning on some Story engines; 450
            // could end the request before it produced a visible text.
            temperature = settings.temperature, topP = settings.topP, maxTokens = 2048
        )
        val out = StringBuilder()
        var ended = false
        var latestMetadata: GenerationMetadataEntity? = null
        // Some adapters emit incremental usage and finish events. Keep a reported
        // field if a later event does not populate it.
        fun mergeMetadata(new: GenerationMetadataEntity?) {
            if (new == null) return
            val previous = latestMetadata
            latestMetadata = new.copy(
                resolvedModelId = new.resolvedModelId ?: previous?.resolvedModelId,
                provider = new.provider ?: previous?.provider,
                promptTokens = new.promptTokens ?: previous?.promptTokens,
                completionTokens = new.completionTokens ?: previous?.completionTokens,
                totalTokens = new.totalTokens ?: previous?.totalTokens,
                reasoningTokens = new.reasoningTokens ?: previous?.reasoningTokens,
                cachedTokens = new.cachedTokens ?: previous?.cachedTokens,
                reportedCost = new.reportedCost ?: previous?.reportedCost,
                finishReason = new.finishReason ?: previous?.finishReason,
                generationTimeMs = new.generationTimeMs ?: previous?.generationTimeMs
            )
        }
        val started = SystemClock.elapsedRealtime()
        provider.streamResponse(messages, options).collect {
            when (it) {
                is StreamEvent.Content -> if (!ended) {
                    require(out.length + it.text.length <= 4000) { "The reply exceeded the phone's 4,000-character limit." }
                    out.append(it.text)
                }
                is StreamEvent.Done -> {
                    ended = true
                    mergeMetadata(it.metadata)
                }
                is StreamEvent.Error -> error(phoneReplyError(it.exception))
                is StreamEvent.Metadata -> mergeMetadata(it.metadata)
            }
        }
        val text = out.toString().trim()
        val metadata = latestMetadata
        val finishReason = metadata?.finishReason
        check(finishReason !in setOf("length", "max_tokens")) {
            "The Story engine ran out of room before finishing this text. Try a shorter text or another Story engine, then tap Retry reply."
        }
        check(finishReason != "content_filter") { "The Story engine filtered this reply. Edit your next text or choose another Story engine." }
        check(ended && text.isNotBlank()) {
            "No complete text came back. Tap Retry reply, or choose another Story engine in Story settings."
        }
        val replyId = pending.regeneration?.previousReply?.id ?: UUID.randomUUID().toString()
        phone.storeContactReply(pending, replyId, text, System.currentTimeMillis(),
            PhoneGenerationDetails(
                requestedModel = options.modelId,
                resolvedModel = metadata?.resolvedModelId,
                provider = metadata?.provider,
                promptTokens = metadata?.promptTokens,
                completionTokens = metadata?.completionTokens,
                totalTokens = metadata?.totalTokens,
                reasoningTokens = metadata?.reasoningTokens,
                cachedTokens = metadata?.cachedTokens,
                reportedCost = metadata?.reportedCost,
                finishReason = finishReason,
                durationMs = metadata?.generationTimeMs ?: (SystemClock.elapsedRealtime() - started)
            )
        )
        return replyId
    }
}


/** Provider response bodies can contain story or credential details; never display them here. */
internal fun phoneReplyError(error: Throwable): String {
    val message = error.message.orEmpty()
    return when {
        message == "API key not configured" || message.startsWith("HTTP 401:") ->
            "Check your OpenRouter API key in Elsewhere Test Settings, then tap Retry reply."
        message.startsWith("HTTP 402:") ->
            "OpenRouter could not fund this reply. Check your credits or choose another Story engine, then tap Retry reply."
        message.startsWith("HTTP 429:") ->
            "The Story engine is busy or rate-limited. Wait a moment, then tap Retry reply."
        message.startsWith("HTTP 403:") ->
            "The Story engine refused this request. Check your OpenRouter access or choose another Story engine."
        else -> "The Story engine could not complete this reply. Your text is saved. Tap Retry reply."
    }
}
