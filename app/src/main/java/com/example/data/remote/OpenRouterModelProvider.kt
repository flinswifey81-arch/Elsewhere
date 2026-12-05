package com.example.data.remote

import com.example.data.model.GenerationMetadataEntity
import com.example.data.model.ProviderRoutingMode
import com.example.domain.provider.*
import com.example.domain.repository.SettingsRepository
import com.squareup.moshi.Moshi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.io.IOException
import java.util.UUID
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

class OpenRouterModelProvider(
    private val client: OkHttpClient,
    private val moshi: Moshi,
    private val apiKeyProvider: suspend () -> String?
) : ModelProvider {

    constructor(
        client: OkHttpClient,
        moshi: Moshi,
        settingsRepository: SettingsRepository
    ) : this(client, moshi, settingsRepository::getApiKey)

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private data class ImageCapabilitySnapshot(
        val fetchedAtNanos: Long,
        val values: Map<String, Boolean>
    )
    private val catalogMutex = Mutex()
    // Only accessed while holding catalogMutex. A complete refresh replaces the
    // snapshot, so missing metadata can never inherit an old positive/negative.
    private var imageCapabilities: ImageCapabilitySnapshot? = null
    private val imageCapabilityTtlNanos = 15L * 60 * 1_000_000_000
    private val cachedContextLengths = ConcurrentHashMap<String, Int>()

    override fun cachedContextLength(modelId: String): Int? = cachedContextLengths[modelId]

    override suspend fun getModels(): List<OpenRouterModel> = catalogMutex.withLock {
        fetchModelCatalog()
    }

    private suspend fun fetchModelCatalog(): List<OpenRouterModel> = withContext(Dispatchers.IO) {
        val apiKey = apiKeyProvider() ?: throw IllegalStateException("API key not configured")

        val request = Request.Builder()
            .url("https://openrouter.ai/api/v1/models")
            .header("Authorization", "Bearer $apiKey")
            .header("HTTP-Referer", "https://github.com/google/ai-studio")
            .header("X-Title", "Elsewhere")
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Unexpected code ${response.code}")
            }
            val body = response.body?.string() ?: ""
            val adapter = moshi.adapter(Map::class.java)
            val parsed = adapter.fromJson(body)
            val data = parsed?.get("data") as? List<Map<String, Any>> ?: emptyList()
            
            val models = data.map { item ->
                val pricing = item["pricing"] as? Map<String, Any>
                val architecture = item["architecture"] as? Map<*, *>
                val inputModalities = (architecture?.get("input_modalities") as? List<*>)
                    ?.mapNotNull { it?.toString()?.lowercase() }
                    .orEmpty()
                OpenRouterModel(
                    id = item["id"]?.toString() ?: "",
                    name = item["name"]?.toString() ?: "",
                    contextLength = (item["context_length"] as? Number)?.toInt() ?: 0,
                    pricingPrompt = pricing?.get("prompt")?.toString() ?: "0",
                    pricingCompletion = pricing?.get("completion")?.toString() ?: "0",
                    inputModalities = inputModalities
                ).also { model ->
                    if (model.id.isNotBlank() && model.contextLength > 0) {
                        cachedContextLengths[model.id] = model.contextLength
                    }
                }
            }
            imageCapabilities = ImageCapabilitySnapshot(
                System.nanoTime(),
                models.filter { it.id.isNotBlank() && it.inputModalities.isNotEmpty() }
                    .associate { it.id to ("image" in it.inputModalities) }
            )
            models
        }
    }

    override suspend fun supportsImageInput(modelId: String): Boolean? = catalogMutex.withLock {
        val snapshot = imageCapabilities
        if (snapshot != null && System.nanoTime() - snapshot.fetchedAtNanos < imageCapabilityTtlNanos) {
            return@withLock snapshot.values[modelId]
        }
        // A cold launch has no snapshot. Refresh catalog metadata before making
        // a decision; this is a GET, never a completion or image-analysis call.
        try {
            fetchModelCatalog()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Catalog failure is UNKNOWN, not unsupported, and stale data must
            // not be used to deny or authorize a new image request.
            return@withLock null
        }
        imageCapabilities?.values?.get(modelId)
    }

    override suspend fun getEndpoints(modelId: String): List<ProviderEndpoint> = withContext(Dispatchers.IO) {
        val apiKey = apiKeyProvider() ?: throw IllegalStateException("API key not configured")
            
        val request = Request.Builder()
            .url(
                HttpUrl.Builder()
                    .scheme("https")
                    .host("openrouter.ai")
                    .addPathSegments("api/v1/models")
                    .addPathSegments(modelId)
                    .addPathSegment("endpoints")
                    .build()
            )
            .header("Authorization", "Bearer $apiKey")
            .header("HTTP-Referer", "https://github.com/google/ai-studio")
            .header("X-Title", "Elsewhere")
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                // If it 404s, some models might not support this API endpoint.
                if (response.code == 404) return@use emptyList()
                throw IOException("Unexpected code ${response.code}")
            }
            val body = response.body?.string() ?: ""
            val adapter = moshi.adapter(Map::class.java)
            val parsed = adapter.fromJson(body)
            val data = parsed?.get("data") as? Map<*, *> ?: return@use emptyList()
            val endpoints = data["endpoints"] as? List<*> ?: return@use emptyList()

            endpoints.mapNotNull { endpoint ->
                val item = endpoint as? Map<*, *> ?: return@mapNotNull null
                val tag = (item["tag"] ?: item["identifier"])
                    ?.toString()
                    ?.takeIf(String::isNotBlank)
                    ?: return@mapNotNull null
                ProviderEndpoint(
                    name = item["provider_name"]?.toString()
                        ?: item["name"]?.toString()
                        ?: tag,
                    identifier = tag
                )
            }.distinctBy(ProviderEndpoint::identifier)
        }
    }

    override fun streamResponse(
        messages: List<RoleplayMessage>,
        options: GenerationOptions
    ): Flow<StreamEvent> = callbackFlow {
        runCatching { ProviderImageLimits.validate(messages.flatMap { it.images }) }.exceptionOrNull()?.let { error ->
            trySend(StreamEvent.Error(error))
            close()
            return@callbackFlow
        }
        if (messages.any { it.images.isNotEmpty() }) {
            when (supportsImageInput(options.modelId)) {
                false -> {
                    trySend(StreamEvent.Error(UnsupportedImageModelException(options.modelId)))
                    close()
                    return@callbackFlow
                }
                null -> {
                    trySend(StreamEvent.Error(UnconfirmedImageCapabilityException(options.modelId)))
                    close()
                    return@callbackFlow
                }
                true -> Unit
            }
        }
        val apiKey = apiKeyProvider()
        if (apiKey.isNullOrEmpty()) {
            trySend(StreamEvent.Error(IllegalStateException("API key not configured")))
            close()
            return@callbackFlow
        }

        val requestBodyMap = mutableMapOf<String, Any>(
            "model" to options.modelId,
            "stream" to true,
            "messages" to messages.map { msg ->
                val content: Any = if (msg.images.isEmpty()) {
                    msg.content
                } else {
                    buildList<Map<String, Any>> {
                        add(
                            mapOf(
                                "type" to "text",
                                "text" to msg.content.ifBlank { "Please respond to the attached image(s)." }
                            )
                        )
                        msg.images.forEach { image ->
                            val base64 = Base64.getEncoder().encodeToString(image.bytes)
                            add(
                                mapOf(
                                    "type" to "image_url",
                                    "image_url" to mapOf(
                                        "url" to "data:${image.mimeType};base64,$base64"
                                    )
                                )
                            )
                        }
                    }
                }
                val m = mutableMapOf<String, Any>("role" to msg.role.name.lowercase(), "content" to content)
                if (msg.name != null) m["name"] = msg.name
                m
            }
        )

        options.maxTokens?.let { requestBodyMap["max_tokens"] = it }
        options.temperature?.let { requestBodyMap["temperature"] = it }
        options.topP?.let { requestBodyMap["top_p"] = it }
        if (options.stopSequences.isNotEmpty()) {
            requestBodyMap["stop"] = options.stopSequences
        }

        if (options.routing.mode != ProviderRoutingMode.AUTO) {
            val providerConfig = mutableMapOf<String, Any>()
            providerConfig["allow_fallbacks"] = options.routing.allowFallback
            if (options.routing.preferredEndpoints.isNotEmpty()) {
                providerConfig["order"] = options.routing.preferredEndpoints
            }
            requestBodyMap["provider"] = providerConfig
        }

        val jsonBody = moshi.adapter(Map::class.java).toJson(requestBodyMap)

        val request = Request.Builder()
            .url("https://openrouter.ai/api/v1/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .header("HTTP-Referer", "https://github.com/google/ai-studio")
            .header("X-Title", "Elsewhere")
            .post(jsonBody.toRequestBody(jsonMediaType))
            .build()

        val startTime = System.currentTimeMillis()
        var finalMetadata: GenerationMetadataEntity? = null
        val currentMessageId = UUID.randomUUID().toString() // Generate a dummy ID, UI should map it
        var resolvedModelId: String? = null
        var providerName: String? = null
        var promptTokens: Int? = null
        var completionTokens: Int? = null
        var totalTokens: Int? = null
        var reasoningTokens: Int? = null
        var cachedTokens: Int? = null
        var reportedCost: Double? = null
        var finishReason: String? = null
        var receivedDoneMarker = false

        // An SSE socket can fail after the model has already finished. Confirm completion
        // using provider terminal evidence, not merely whether the transport stayed open.
        fun hasTerminalEvidence(): Boolean =
            receivedDoneMarker || finishReason?.lowercase() in setOf(
                "stop", "length", "content_filter", "tool_calls"
            )

        fun completedMetadata(): GenerationMetadataEntity? =
            finalMetadata?.copy(generationTimeMs = System.currentTimeMillis() - startTime)

        val listener = object : EventSourceListener() {
            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                if (data.trim() == "[DONE]") {
                    receivedDoneMarker = true
                    return
                }
                try {
                    val parsed = moshi.adapter(Map::class.java).fromJson(data)

                    parsed?.get("error")?.let { rawError ->
                        val error = rawError as? Map<*, *>
                        val message = error?.get("message")?.toString()
                            ?.takeIf(String::isNotBlank)
                            ?: rawError.toString().takeIf(String::isNotBlank)
                            ?: "Unknown OpenRouter streaming error"
                        val code = error?.get("code")?.toString()?.takeIf(String::isNotBlank)
                        val prefix = code?.let { "OpenRouter error $it" } ?: "OpenRouter error"
                        trySend(StreamEvent.Error(IOException("$prefix: $message")))
                        eventSource.cancel()
                        close()
                        return
                    }

                    val choices = parsed?.get("choices") as? List<*>
                    val firstChoice = choices?.firstOrNull() as? Map<*, *>
                    val delta = firstChoice?.get("delta") as? Map<*, *>
                    val content = delta?.get("content")?.toString()
                    
                    if (!content.isNullOrEmpty()) {
                        // Emit each delta exactly once so cancellation can retain the text already received.
                        trySendBlocking(StreamEvent.Content(content))
                    }
                    
                    (firstChoice?.get("finish_reason") as? String)?.let { finishReason = it }
                    (parsed?.get("model") as? String)?.let { resolvedModelId = it }
                    parsed?.get("provider")?.toString()?.let { providerName = it }

                    val usage = parsed?.get("usage") as? Map<String, Any>
                    if (usage != null) {
                        (usage["prompt_tokens"] as? Number)?.toInt()?.let { promptTokens = it }
                        (usage["completion_tokens"] as? Number)?.toInt()?.let { completionTokens = it }
                        (usage["total_tokens"] as? Number)?.toInt()?.let { totalTokens = it }
                        val completionDetails = usage["completion_tokens_details"] as? Map<String, Any>
                        val promptDetails = usage["prompt_tokens_details"] as? Map<String, Any>
                        (completionDetails?.get("reasoning_tokens") as? Number)?.toInt()?.let { reasoningTokens = it }
                        (promptDetails?.get("cached_tokens") as? Number)?.toInt()?.let { cachedTokens = it }
                        (usage["cost"] as? Number)?.toDouble()?.let { reportedCost = it }
                    }

                    if (finishReason != null || usage != null || resolvedModelId != null || providerName != null) {
                        finalMetadata = GenerationMetadataEntity(
                            messageId = currentMessageId, // Will be updated by caller
                            requestedModelId = options.modelId,
                            resolvedModelId = resolvedModelId,
                            promptTokens = promptTokens,
                            completionTokens = completionTokens,
                            totalTokens = totalTokens,
                            reasoningTokens = reasoningTokens,
                            cachedTokens = cachedTokens,
                            reportedCost = reportedCost,
                            finishReason = finishReason,
                            provider = providerName,
                            generationTimeMs = System.currentTimeMillis() - startTime
                        )
                        // Preserve identity/routing details already reported even if the user stops before Done.
                        finalMetadata?.let { trySendBlocking(StreamEvent.Metadata(it)) }
                    }
                } catch (e: Exception) {
                    // Ignore malformed chunks
                }
            }

            override fun onClosed(eventSource: EventSource) {
                if (hasTerminalEvidence()) {
                    trySend(StreamEvent.Done(completedMetadata()))
                } else {
                    trySend(StreamEvent.Error(IOException(
                        "The stream ended before the provider confirmed completion. You can keep or discard the partial reply."
                    )))
                }
                close()
            }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                if (hasTerminalEvidence()) {
                    // A late SSE transport failure is not an incomplete model answer.
                    trySend(StreamEvent.Done(completedMetadata()))
                } else if (t != null) {
                    trySend(StreamEvent.Error(t))
                } else if (response != null && !response.isSuccessful) {
                    val err = runCatching { response.body?.string() }
                        .getOrNull()
                        ?.takeIf(String::isNotBlank)
                        ?: "Unknown error"
                    trySend(StreamEvent.Error(IOException("HTTP ${response.code}: $err")))
                } else {
                    trySend(StreamEvent.Error(IOException("Unknown streaming failure")))
                }
                close()
            }
        }

        val eventSource = EventSources.createFactory(client).newEventSource(request, listener)

        awaitClose {
            eventSource.cancel()
        }
    }
}
