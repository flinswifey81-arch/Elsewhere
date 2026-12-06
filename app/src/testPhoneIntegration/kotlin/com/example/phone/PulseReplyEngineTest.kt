package com.example.phone

import com.example.domain.provider.*
import com.example.phonelab.PulseJson
import com.example.phonelab.PulseRefreshPlanner
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PulseReplyEngineTest {
    @Test fun explicitModelAndSelectedEventsOnlyWithNoFallback() = runBlocking {
        val requests = mutableListOf<Pair<List<RoleplayMessage>, GenerationOptions>>()
        val result = """{"posts":[{"accountId":"garage","eventId":"meet","kind":"rumor","text":"I heard someone might bring coffee."}]}"""
        var reply: List<StreamEvent> = listOf(
            StreamEvent.Content("```json\n"), StreamEvent.Content(result), StreamEvent.Content("\n```"), StreamEvent.Done(
                com.example.data.model.GenerationMetadataEntity("synthetic", resolvedModelId = "fake/resolved",
                    provider = "Fake provider", completionTokens = 24, reportedCost = 0.002)
            )
        )
        val provider = object : ModelProvider {
            override suspend fun getModels() = emptyList<OpenRouterModel>()
            override suspend fun getEndpoints(modelId: String) = emptyList<ProviderEndpoint>()
            override fun streamResponse(messages: List<RoleplayMessage>, options: GenerationOptions) =
                flowOf(*reply.toTypedArray()).also { requests.add(messages to options) }
        }
        val preview = PulseRefreshPlanner.RequestPreview("Board",
            listOf(PulseRefreshPlanner.PublicEvent("meet", "The meeting was publicly announced.")), 4,
            listOf(PulseRefreshPlanner.PublicAccount("garage", "The Garage",
                publicBio = "Neighborhood volunteer repair shop.", voice = "Dry, clipped sentences.")))
        val engine = PulseReplyEngine(provider)
        assertTrue(runCatching { engine.generate(null, preview) }.isFailure)
        assertTrue(runCatching { engine.generate("openrouter/auto", preview) }.isFailure)
        assertTrue(requests.isEmpty())
        val generated = engine.generateWithDetails("example/cheap-pulse", preview)
        assertEquals("rumor", generated.posts.single().kind)
        assertEquals("Fake provider", generated.details["Provider"])
        assertEquals("24", generated.details["Output tokens"])
        assertEquals("fake/resolved", generated.details["Resolved model"])
        assertFalse(generated.details.containsKey("Input tokens"))
        val (messages, options) = requests.single()
        assertEquals("example/cheap-pulse", options.modelId)
        assertFalse(options.routing.allowFallback)
        assertEquals(listOf(Role.SYSTEM, Role.USER), messages.map { it.role })
        assertTrue(messages.last().content.contains("The meeting was publicly announced."))
        val source = PulseJson.parse(messages.last().content) as Map<*, *>
        assertEquals(
            listOf(mapOf("id" to "garage", "name" to "The Garage",
                "publicBio" to "Neighborhood volunteer repair shop.", "voice" to "Dry, clipped sentences.")),
            source["accounts"]
        )
        reply = listOf(StreamEvent.Content("Here are your posts: $result"), StreamEvent.Done(null))
        val error = runCatching { engine.generate("example/cheap-pulse", preview) }.exceptionOrNull()
        assertTrue(error?.message?.contains("Nothing was added") == true)
        reply = listOf(StreamEvent.Error(IllegalArgumentException("Unavailable")))
        assertTrue(runCatching { engine.generate("example/missing", preview) }.isFailure)
        assertEquals(listOf("example/cheap-pulse", "example/cheap-pulse", "example/missing"), requests.map { it.second.modelId })
    }
    @Test fun contextInspectorAndProviderSharePreparedRequestWithExplicitPulseControls() = runBlocking {
        val requests = mutableListOf<Pair<List<RoleplayMessage>, GenerationOptions>>()
        val provider = object : ModelProvider {
            override suspend fun getModels() = error("No extra model lookup")
            override suspend fun getEndpoints(modelId: String) = error("No extra endpoint lookup")
            override fun cachedContextLength(modelId: String) = if (modelId == "pulse/small") 10 else 16_384
            override fun streamResponse(messages: List<RoleplayMessage>, options: GenerationOptions) =
                flowOf(StreamEvent.Content("""{"posts":[{"accountId":"market","eventId":"fair","kind":"reaction","text":"See you there."}]}"""),
                    StreamEvent.Done(null)).also { requests += messages to options }
        }
        val preview = PulseRefreshPlanner.RequestPreview("Timeline",
            listOf(PulseRefreshPlanner.PublicEvent("fair", "The festival opens Sunday.")), 4,
            listOf(PulseRefreshPlanner.PublicAccount("market", "Market")))
        val engine = PulseReplyEngine(provider)
        val controls = PulseModelSettings.Controls("pulse/selected", "mock/provider", true, 2, 955, 0.25f)
        val inspected = engine.prepare(controls, preview, "Earlier public words.")
        assertTrue(requests.isEmpty())
        assertEquals(2, inspected.publicPreview.maxPosts)
        assertTrue(inspected.approximateInputTokens > 0)
        engine.generatePrepared(inspected)
        assertEquals(inspected.messages to inspected.options, requests.single())
        assertEquals(com.example.data.model.ProviderRoutingMode.LOCK, inspected.options.routing.mode)
        assertFalse(inspected.options.routing.allowFallback)
        assertEquals(listOf("mock/provider"), inspected.options.routing.preferredEndpoints)
        assertTrue(inspected.messages.none { it.images.isNotEmpty() })
        assertTrue(inspected.messages.last().content.contains("Earlier public words."))
        assertTrue(runCatching { engine.generatePrepared(engine.prepare(controls.copy(modelId = "pulse/small"), preview)) }.isFailure)
        assertEquals(1, requests.size)
    }

}
