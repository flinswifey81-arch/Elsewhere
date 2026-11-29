package com.example.domain.compiler

import com.example.data.model.*
import com.example.domain.memory.AutomaticMemoryManager
import com.example.domain.memory.ContextResetPolicy
import com.example.domain.memory.LegacyMemoryEligibilityFilter
import com.example.domain.memory.StoryActorKind
import com.example.domain.memory.StoryActorRef
import com.example.domain.memory.StoryMemoryPromptBudget
import com.example.domain.memory.StoryMemoryRecord
import com.example.domain.provider.*
import com.example.domain.repository.*
import com.example.domain.story.StoryResponseCodec
import com.example.domain.story.StorySpeakerIdentity

internal class ScenarioRequestBlocked(message: String) : IllegalStateException(message)

internal data class ScenarioRequest(
    val fit: PromptOptionalContextFit,
    val options: GenerationOptions,
    val personaId: String,
    val speakers: List<StorySpeakerIdentity>,
    val admittedLegacyMemories: List<RoleplayMemoryEntity>,
    val admittedStoryMemoryCount: Int,
    val summaryIncluded: Boolean
)

/** Locally assembles the actual Scenario request. No writes or provider calls. */
internal class ScenarioRequestAssembler(
    private val scenarioRepository: ScenarioRepository?,
    private val personaRepository: PersonaRepository,
    private val characterRepository: CharacterRepository,
    private val memoryRepository: MemoryRepository,
    private val messageRepository: MessageRepository,
    private val storyMemoryRepository: StoryMemoryRepository?,
    private val lorebookRepository: LorebookRepository?,
    private val messageAttachmentRepository: MessageAttachmentRepository?,
    private val modelProvider: ModelProvider
) {
    suspend fun prepare(
        chat: ChatSummary,
        settings: ChatSettingsEntity,
        current: MessageEntity,
        history: List<MessageEntity>,
        continuation: Boolean,
        includePlaythrough: Boolean,
        historicalReplay: Boolean,
        modelWindowOnly: Boolean,
        draftImages: List<ProviderImage>? = null,
        captureDiagnostics: Boolean = false
    ): ScenarioRequest {
        val chatId = chat.chat.chatId
        val repository = scenarioRepository
            ?: blocked("This playthrough's scenario configuration is unavailable.")
        val session = repository.session(chatId)
            ?: blocked("This playthrough's scenario configuration is unavailable.")
        val latestPersonaMessage = current.takeIf { it.speakerType == SpeakerType.PERSONA }
            ?: history.lastOrNull { it.speakerType == SpeakerType.PERSONA }
        val personaId = latestPersonaMessage?.speakerId
            ?: chat.personas.firstOrNull()?.personaId ?: blocked("This Scenario has no active Persona.")
        val persona = personaRepository.getPersonaById(personaId) ?: blocked("This Scenario’s Persona is unavailable.")
        if (settings.providerRoutingMode == com.example.data.model.ProviderRoutingMode.LOCK && settings.providerEndpoint.isNullOrBlank()) {
            blocked("Locked routing requires a selected provider endpoint.")
        }
        val modelId = settings.selectedModelId ?: "openrouter/auto"
        val source = latestPersonaMessage?.takeUnless { continuation }
        val images = if (source?.messageId == current.messageId && draftImages != null) draftImages
            else source?.let { messageAttachmentRepository?.providerImagesForMessage(it.messageId) }.orEmpty()
        if (images.isNotEmpty() && modelProvider.supportsImageInput(modelId) != true) {
            blocked("Choose a model with confirmed image input support, then retry.")
        }
        val summary = ContextResetPolicy.eligibleSummary(memoryRepository.getSummaryOnce(chatId), chat.chat.contextResetOrderIndex)
            ?.takeIf { it.summarizedThroughOrderIndex < current.orderIndex }?.summary
        val selectedStoryMemories = storyMemoryRepository?.retrieveForGeneration(
            chatId = chatId,
            recipient = StoryActorRef(StoryActorKind.NARRATOR, "narrator:$chatId"),
            sceneText = (history.takeLast(6) + current).joinToString(" ") {
                if (it.speakerType == SpeakerType.NARRATOR) StoryResponseCodec.visibleText(it.content) else it.content
            }.takeLast(4_000)
        )?.selected.orEmpty()
        val scenarioLegacyCandidates = memoryRepository.getMemoriesOnce(chatId, "narrator:$chatId")
        val legacyMemories = LegacyMemoryEligibilityFilter.eligible(
            memories = scenarioLegacyCandidates,
            chatId = chatId,
            recipient = StoryActorRef(StoryActorKind.NARRATOR, "narrator:$chatId"),
            boundary = chat.chat.contextResetOrderIndex,
            archivedMessages = messageRepository.getLegacyMemoryProvenance(chatId, scenarioLegacyCandidates)
        )
        val activeLore = lorebookRepository?.resolveActiveLore(
            chatId, history, current, AutomaticMemoryManager.DEFAULT_RECENT_MESSAGE_LIMIT
        ).orEmpty()
        val worldContext = repository.worldContextForChat(chatId)
        // A replay is tied to the preceding player turn, never the later
        // narration/variant timestamp or the current clock. A scripted opening
        // with no eligible player turn has no historical playthrough context.
        val playthroughEntries = if (includePlaythrough) latestPersonaMessage?.let { playerTurn ->
            repository.approvedPlaythroughEntries(chatId, playerTurn.createdAt, historicalReplay)
        }.orEmpty() else emptyList()
        val scenarioDefinition = com.example.data.model.ScenarioCodec.decode(session.definitionJson)
        // The link is a stable authored Character ID, NOT a name match and never a
        // license to pull history or knowledge from that Character's other chats.
        val linkedCharacters = mutableMapOf<String, com.example.data.model.CharacterEntity>()
        for (linkedId in scenarioDefinition.npcs.mapNotNull { it.sourceCharacterId }.distinct()) {
            val definition = characterRepository.getCharacterById(linkedId)
            if (definition == null) {
                val npcName = scenarioDefinition.npcs.first { it.sourceCharacterId == linkedId }.name
                blocked("Scenario NPC $npcName links a Character that no longer exists. " +
                    "Edit this playthrough to replace or unlink that Character. No model request was sent.")
            }
            linkedCharacters[linkedId] = definition
        }
        val scenarioCompiler = ScenarioContextCompiler()
        fun compileWithMemories(
            story: List<StoryMemoryRecord>,
            includeLegacy: Boolean = true,
            includeSummary: Boolean = true,
            playthroughContext: String? = null,
            detail: ScenarioPromptDetail = ScenarioPromptDetail.FULL
        ) = scenarioCompiler.compile(
            scenarioDefinition, persona, settings, history, current,
            summary = if (includeSummary) summary else null,
            memories = if (includeLegacy) legacyMemories else emptyList(),
            lore = activeLore,
            continuation = continuation, worldContext = worldContext,
            storyMemories = story,
            linkedCharacters = linkedCharacters,
            playthroughContext = playthroughContext,
            detail = detail
        )
        fun attachCurrentImages(messages: List<RoleplayMessage>) = messages.map {
            if (it.sourceMessageId == source?.messageId && images.isNotEmpty()) {
                it.copy(images = images)
            } else it
        }
        // The full authored prompt may admit no memories even when a shorter
        // Scenario tier has room. Budget the same pre-screened records once
        // per tried tier, against that tier's actual authored baseline.
        // Diagnostics are needed only by the Inspector; Send should not retain
        // the text from every attempted budget tier.
        val storyCountByPrompt = if (captureDiagnostics)
            java.util.IdentityHashMap<RoleplayMessage, Int>() else null
        val memoryByDetail = mutableMapOf<ScenarioPromptDetail, List<StoryMemoryRecord>>()
        val window = modelProvider.cachedContextLength(modelId)
        fun admittedMemories(detail: ScenarioPromptDetail): List<StoryMemoryRecord> {
            if (selectedStoryMemories.isEmpty()) return emptyList()
            return memoryByDetail.getOrPut(detail) {
                val baseline = attachCurrentImages(compileWithMemories(
                    emptyList(), includeLegacy = false, includeSummary = false, detail = detail
                ))
                StoryMemoryPromptBudget.select(
                    baseline, selectedStoryMemories, window,
                    modelWindowOnly = modelWindowOnly
                ).selected
            }
        }
        val fitted = ScenarioPromptBudget.fit(
            available = PromptOptionalContextChoices(
                includeLegacyMemories = legacyMemories.isNotEmpty(),
                includeStoryMemories = selectedStoryMemories.isNotEmpty(),
                includeSummary = !summary.isNullOrBlank()
            ),
            entries = playthroughEntries,
            modelWindow = window,
            modelWindowOnly = modelWindowOnly
        ) { choices, continuity, detail ->
            val admitted = if (choices.includeStoryMemories) admittedMemories(detail) else emptyList()
            attachCurrentImages(compileWithMemories(
                admitted,
                includeLegacy = choices.includeLegacyMemories,
                includeSummary = choices.includeSummary,
                playthroughContext = continuity,
                detail = detail
            )).also { storyCountByPrompt?.put(it.first(), admitted.size) }
        }
        return ScenarioRequest(
            fitted,
            GenerationOptions(
                modelId = modelId,
                routing = ModelRouting.fromSettings(settings.providerRoutingMode, settings.providerEndpoint),
                temperature = settings.temperature, topP = settings.topP, maxTokens = null
            ),
            personaId,
            scenarioDefinition.npcs.map { StorySpeakerIdentity(it.npcId, it.name.trim()) },
            if (fitted.legacyMemoriesOmitted) emptyList() else legacyMemories,
            storyCountByPrompt?.get(fitted.messages.first()) ?: 0,
            !summary.isNullOrBlank() && !fitted.summaryOmitted
        )
    }

    /**
     * Separate operation selection from compilation. Saved drafts model Send;
     * with no draft the selected tail models Retry or Continue. No draft or
     * fake player line is persisted by opening the Inspector.
     */
    suspend fun inspect(
        chat: ChatSummary,
        settings: ChatSettingsEntity,
        modelWindowOnly: Boolean,
        now: Long = System.currentTimeMillis()
    ): ScenarioInspection {
        val chatId = chat.chat.chatId
        val boundary = chat.chat.contextResetOrderIndex
        val recent = ContextResetPolicy.eligiblePrimaryMessages(
            messageRepository.getLatestPrimaryWindow(chatId), boundary
        )
        val total = messageRepository.countPrimaryThrough(chatId)
        val excluded = boundary?.let { messageRepository.countPrimaryThrough(chatId, it) } ?: 0
        val draft = settings.draftMessage.orEmpty()
        val draftImages = messageAttachmentRepository?.providerImagesForDraft(chatId).orEmpty()
        val result = when {
            draft.isNotBlank() || draftImages.isNotEmpty() -> {
                val persona = chat.personas.firstOrNull() ?: blocked("This Scenario has no active Persona.")
                val order = maxOf(now, boundary?.let { if (it == Long.MAX_VALUE) it else it + 1 } ?: now)
                val current = MessageEntity(
                    chatId = chatId, speakerType = SpeakerType.PERSONA, speakerId = persona.personaId,
                    speakerDisplayNameSnapshot = persona.displayName, content = draft, createdAt = now,
                    orderIndex = order
                )
                val request = prepare(
                    chat, settings, current, recent.takeLast(24), continuation = false,
                    includePlaythrough = true, historicalReplay = false,
                    modelWindowOnly = modelWindowOnly, draftImages = draftImages, captureDiagnostics = true
                )
                ScenarioInspection("Send saved draft", request, current.messageId, total, excluded)
            }
            recent.lastOrNull()?.speakerType == SpeakerType.PERSONA -> {
                val request = prepare(
                    chat, settings, recent.last(), recent.dropLast(1), continuation = false,
                    includePlaythrough = true, historicalReplay = false, modelWindowOnly = modelWindowOnly,
                    captureDiagnostics = true
                )
                ScenarioInspection("Retry latest player turn", request, null, total, excluded)
            }
            recent.lastOrNull()?.speakerType in setOf(SpeakerType.CHARACTER, SpeakerType.NARRATOR) -> {
                val selection = messageRepository.selectHistoricalAction(
                    chatId, recent.last().messageId, isGroup = false,
                    isContinuation = true, resetBoundary = boundary
                ) ?: blocked("No eligible narration to continue.")
                val request = prepare(
                    chat, settings, selection.current,
                    ContextResetPolicy.eligiblePrimaryMessages(selection.history, boundary), continuation = true,
                    includePlaythrough = true, historicalReplay = true, modelWindowOnly = modelWindowOnly,
                    captureDiagnostics = true
                )
                ScenarioInspection("Continue latest narration", request, null, total, excluded)
            }
            else -> ScenarioInspection("Write a draft to inspect the next Scenario request.", null, null, total, excluded)
        }
        return result
    }

    private fun blocked(message: String): Nothing = throw ScenarioRequestBlocked(message)
}

internal data class ScenarioInspection(
    val operation: String,
    val request: ScenarioRequest?,
    val draftId: String?,
    val totalTurns: Int,
    val preResetTurns: Int
) {
    val includedSavedTurns: Int
        get() = request?.fit?.messages.orEmpty()
            .count { it.sourceMessageId != null && it.sourceMessageId != draftId }
}
