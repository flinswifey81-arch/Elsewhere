package com.example.phone

import android.os.SystemClock
import com.example.data.model.GenerationMetadataEntity
import com.example.data.model.ProviderRoutingMode
import com.example.domain.provider.*
import com.example.domain.repository.ChatRepository
import com.example.phonelab.systems.PhoneGenerationDetails
import kotlinx.coroutines.flow.collect
import java.util.UUID

/** Explicit send/retry only. Never forwards the Story transcript or appends a Story turn. */
internal class PhoneReplyEngine(
    private val chats: ChatRepository,
    private val provider: ModelProvider,
    private val phone: StoryPhoneActions
) {
    suspend fun inspectDraft(
        target: StoryPhoneActions.Target, contactId: String, text: String, photo: ByteArray? = null
    ): PhoneTextInspection = inspect(target, phone.previewText(target, contactId, text, photo))

    suspend fun inspectDraft(
        target: StoryPhoneActions.Target, contactId: String, text: String, photos: List<ByteArray>
    ): PhoneTextInspection = inspect(target, phone.previewText(target, contactId, text, photos))

    suspend fun inspectRetry(target: StoryPhoneActions.Target, contactId: String, pendingId: String): PhoneTextInspection =
        inspectPending(phone.retryText(target, contactId, pendingId))

    suspend fun inspectHistorical(
        target: StoryPhoneActions.Target, contactId: String, replyId: String, continuation: Boolean = false
    ): PhoneTextInspection = inspectPending(phone.prepareRegeneration(target, contactId, replyId, continuation))

    private suspend fun inspectPending(pending: StoryPhoneActions.PendingText): PhoneTextInspection =
        inspect(pending.target, PhoneTextInput(pending.request, pending.textContext,
            pending.regeneration?.continuation == true,
            doubleText = !pending.textContext.historical,
            initiating = pending.initiation != null || pending.regeneration?.initiated == true,
            outgoingAttachments = pending.outgoingAttachments, historicalAttachments = pending.historicalAttachments,
            originalOutgoingId = pending.regeneration?.originalPersonaText?.id,
            minimumTail = if (pending.regeneration?.precedingBubble != null) 2 else 1))

    internal suspend fun inspect(target: StoryPhoneActions.Target, input: PhoneTextInput): PhoneTextInspection {
        val settings = requireNotNull(chats.getEffectiveChatSettings(target.chatId)) {
            "Story engine settings are unavailable."
        }
        require(settings.providerRoutingMode != ProviderRoutingMode.LOCK || !settings.providerEndpoint.isNullOrBlank()) {
            "Choose a provider endpoint in Story settings before retrying."
        }
        val model = settings.selectedModelId ?: "openrouter/auto"
        val outgoingIndex = input.outgoingIndex
        val attached = input.currentImages.isNotEmpty()
        val expectedCount = if (input.initiating) 0 else input.request.history.getOrNull(outgoingIndex)?.attachmentCount ?: 0
        check(expectedCount == input.currentImages.size) {
            "One or more saved photos could not be read. No reply request was sent. Check the attachments before retrying."
        }
        val capability = if (attached || input.hasHistoricalImages) provider.supportsImageInput(model) else null
        if (attached) when (capability) {
            true -> Unit
            false -> throw UnsupportedImageModelException(model)
            null -> throw UnconfirmedImageCapabilityException(model)
        }
        return PhoneTextContextAssembler.assemble(input, settings, provider.cachedContextLength(model), capability == true)
    }

    suspend fun reply(pending: StoryPhoneActions.PendingText): String {
        val assembled = inspectPending(pending)
        val (result, details) = generate(assembled, pending.contactName, doubleText = !pending.textContext.historical) {
            pending.initiation?.let {
                check(phone.proactiveSettings.stillEnabled(it.rule, pending.timestamp)) { "Check-ins were turned off or reassigned." }
            }
        }
        val replyId = pending.regeneration?.previousReply?.id ?: UUID.randomUUID().toString()
        phone.storeContactReply(pending, replyId, result.text, System.currentTimeMillis(),
            details, photoSelection = result.selection, secondText = result.secondText)
        return replyId
    }

    internal suspend fun generateGroup(pending: StoryPhoneActions.PendingGroupReply): String {
        val assembled = inspect(pending.target, pending.input)
        val (result, details) = generate(assembled, pending.snapshot.speaker.name, pending.input.doubleText) {
            phone.validateGroupSend(pending)
        }
        val replyId = pending.snapshot.original?.message?.id ?: UUID.randomUUID().toString()
        phone.storeGroupReply(pending, replyId, result, details)
        return replyId
    }

    /** Identical budgeting, request count, failure policy, and usage recording for all private text. */
    private suspend fun generate(
        assembled: PhoneTextInspection, contactName: String?, doubleText: Boolean,
        beforeRequest: suspend () -> Unit = {}
    ): Pair<PhonePhotoContract.Reply, PhoneGenerationDetails> {
        check(assembled.allowed) {
            "This text and required context do not fit the selected Story model. No request was sent. Try a shorter text or a model with a larger context window."
        }
        val (messages, options) = assembled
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
        beforeRequest()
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
        val result = PhonePhotoContract.parse(out.toString(), assembled.offeredPhotos, contactName, doubleText = doubleText)
        val metadata = latestMetadata
        val finishReason = metadata?.finishReason
        check(finishReason !in setOf("length", "max_tokens")) {
            "The Story engine ran out of room before finishing this text. Try a shorter text or another Story engine, then tap Retry reply."
        }
        check(finishReason != "content_filter") { "The Story engine filtered this reply. Edit your next text or choose another Story engine." }
        check(ended && (result.text.isNotBlank() || result.selection != null)) {
            "No complete text came back. Tap Retry reply, or choose another Story engine in Story settings."
        }
        return result to PhoneGenerationDetails(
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
            durationMs = metadata?.generationTimeMs ?: (SystemClock.elapsedRealtime() - started),
            currentImageCount = assembled.currentImageCount,
            historicalImageCount = assembled.historicalImageCount
        )
    }
}


/** Provider response bodies can contain story or credential details; never display them here. */
internal fun phoneReplyError(error: Throwable): String {
    if (error is UnsupportedImageModelException || error is UnconfirmedImageCapabilityException) {
        return error.message ?: "The image request could not be prepared. Retry the saved text."
    }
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
