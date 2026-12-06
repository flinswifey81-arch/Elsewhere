package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.example.di.AppContainer
import com.example.data.model.ChatType
import com.example.data.model.MessageEntity
import com.example.data.model.SpeakerType
import com.example.domain.compiler.ContextCompilerV1
import com.example.domain.compiler.NaturalSoloCast
import com.example.domain.compiler.ScenarioRequestAssembler
import com.example.domain.compiler.PromptPreflightDecision
import com.example.domain.compiler.PromptOptionalContextChoices
import com.example.domain.compiler.PromptOptionalContextFitter
import com.example.domain.compiler.StoryPromptImages
import kotlinx.coroutines.CancellationException
import com.example.domain.repository.NpcRepository
import com.example.domain.memory.ContextResetPolicy
import com.example.domain.memory.StoryMemoryPromptBudget
import com.example.domain.memory.StoryMemoryRecord
import com.example.domain.memory.LegacyMemoryEligibilityFilter
import com.example.domain.memory.StoryActorKind
import com.example.domain.memory.StoryActorRef
import com.example.domain.provider.RoleplayMessage
import com.example.ui.components.elsewhereCardBorder
import com.example.ui.components.elsewhereDestructiveButtonColors
import com.example.ui.components.elsewhereTopAppBarColors
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContextInspectorScreen(
    chatId: String,
    characterId: String? = null,
    appContainer: AppContainer,
    onNavigateBack: () -> Unit
) {
    var compiledMessages by remember { mutableStateOf<List<RoleplayMessage>>(emptyList()) }
    var totalMessages by remember { mutableStateOf(0) }
    var includedMessages by remember { mutableStateOf(0) }
    var preResetMessagesExcluded by remember { mutableStateOf(0) }
    var hasContextReset by remember { mutableStateOf(false) }
    var modelId by remember { mutableStateOf("") }
    var routingMode by remember { mutableStateOf("") }
    var durableMemoryCount by remember { mutableStateOf(0) }
    var selectedStoryMemoryCount by remember { mutableStateOf(0) }
    var durableMemories by remember { mutableStateOf<List<com.example.data.model.RoleplayMemoryEntity>>(emptyList()) }
    var hasRollingSummary by remember { mutableStateOf(false) }
    var inspectedCharacterName by remember { mutableStateOf<String?>(null) }

    var scenarioOperation by remember { mutableStateOf<String?>(null) }
    var scenarioBudget by remember { mutableStateOf<PromptPreflightDecision?>(null) }
    var scenarioNotice by remember { mutableStateOf<String?>(null) }
    var imagesOmitted by remember { mutableStateOf(0) }

    var isLoading by remember { mutableStateOf(true) }
    var inspectionFailure by remember { mutableStateOf<String?>(null) }
    var refreshVersion by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(chatId, characterId, refreshVersion) {
        try {
            inspectionFailure = null
            val summary = appContainer.chatRepository.getChatSummaryById(chatId)
            val settings = appContainer.chatRepository.getEffectiveChatSettings(chatId)
                ?: com.example.data.model.ChatSettingsEntity(chatId = chatId)
            scenarioOperation = null
            scenarioBudget = null
            scenarioNotice = null
            imagesOmitted = 0
            if (summary?.chat?.chatType == ChatType.SCENARIO) {
                inspectedCharacterName = "Scenario Narrator"
                compiledMessages = emptyList()
                includedMessages = 0
                totalMessages = 0
                preResetMessagesExcluded = 0
                durableMemoryCount = 0
                selectedStoryMemoryCount = 0
                durableMemories = emptyList()
                hasRollingSummary = false
                hasContextReset = summary.chat.contextResetOrderIndex != null
                modelId = settings.selectedModelId ?: "openrouter/auto"
                routingMode = settings.providerRoutingMode.name
                val preview = ScenarioRequestAssembler(
                    appContainer.scenarioRepository, appContainer.personaRepository,
                    appContainer.characterRepository, appContainer.memoryRepository,
                    appContainer.messageRepository, appContainer.storyMemoryRepository,
                    appContainer.lorebookRepository, appContainer.messageAttachmentRepository,
                    appContainer.modelProvider
                ).inspect(
                    summary, settings,
                    modelWindowOnly = appContainer.coopSessionManager?.state?.value?.room?.chatId != chatId
                )
                scenarioOperation = preview.operation
                totalMessages = preview.totalTurns
                preResetMessagesExcluded = preview.preResetTurns
                val request = preview.request
                if (request != null) {
                    val fit = request.fit
                    scenarioBudget = fit.decision
                    if (fit.decision.allowed) {
                        includedMessages = preview.includedSavedTurns
                        compiledMessages = fit.messages
                        scenarioNotice = fit.countsOnlyNotice()
                        imagesOmitted = fit.imagesOmitted
                        durableMemories = request.admittedLegacyMemories
                        durableMemoryCount = durableMemories.size
                        selectedStoryMemoryCount = request.admittedStoryMemoryCount
                        hasRollingSummary = request.summaryIncluded
                    } else {
                        inspectionFailure = "This context does not fit the selected model. No request would be sent."
                    }
                }
                return@LaunchedEffect
            }
            val natural = summary?.chat?.chatType?.let { chatType ->
                NaturalSoloCast.enabled(
                    chatType, settings.naturalSoloCast,
                    appContainer.coopSessionManager?.state?.value?.room?.chatId == chatId
                )
            } == true
            val naturalParticipants = if (natural) {
                appContainer.chatRepository.getParticipantsForChatOnce(chatId)
            } else emptyList()
            val anchorId = NaturalSoloCast.anchor(naturalParticipants, natural)
            val character = (characterId?.takeIf { id ->
                summary?.characters?.any { it.characterId == id } == true
            } ?: anchorId ?: summary?.characters?.firstOrNull()?.characterId)?.let {
                appContainer.characterRepository.getCharacterById(it)
            }
            val persona = summary?.personas?.firstOrNull()?.let { appContainer.personaRepository.getPersonaById(it.personaId) }
            val npcBankEnabled = appContainer.npcRepository?.getSettings(chatId)?.isEnabled == true
            val archivedHistory = appContainer.messageRepository.getMessagesForChatOnce(chatId)
            val allPrimaryHistory = archivedHistory
                .map { message ->
                    if (message.speakerType == com.example.data.model.SpeakerType.CHARACTER) {
                        message.copy(
                            content = com.example.domain.npc.NpcStructuredOutputParser
                                .finalVisibleStoryText(message.content)
                        )
                    } else message
                }
                .filter { it.isPrimaryVariant }
            val resetBoundary = summary?.chat?.contextResetOrderIndex
            val history = ContextResetPolicy.eligiblePrimaryMessages(allPrimaryHistory, resetBoundary)
            val acceptedWorldContext = appContainer.scenarioRepository?.worldContextForChat(chatId)
            selectedStoryMemoryCount = 0
            val memories = character?.let {
                LegacyMemoryEligibilityFilter.eligible(
                    memories = appContainer.memoryRepository.getMemoriesOnce(chatId, it.characterId),
                    chatId = chatId,
                    recipient = StoryActorRef(StoryActorKind.CHARACTER, it.characterId),
                    boundary = resetBoundary,
                    archivedMessages = archivedHistory
                )
            }.orEmpty()
            val rollingSummary = ContextResetPolicy.eligibleSummary(
                appContainer.memoryRepository.getSummaryOnce(chatId),
                resetBoundary
            )
                ?.summary
            modelId = settings.selectedModelId ?: "Default"
            routingMode = settings.providerRoutingMode.name
            durableMemoryCount = memories.size
            durableMemories = memories
            hasRollingSummary = !rollingSummary.isNullOrBlank()
            inspectedCharacterName = character?.displayName
            totalMessages = allPrimaryHistory.size
            preResetMessagesExcluded = allPrimaryHistory.size - history.size
            hasContextReset = resetBoundary != null
            includedMessages = 0
            compiledMessages = emptyList()

            val localStory = appContainer.coopSessionManager?.state?.value?.room?.chatId != chatId
            val attachmentRepository = appContainer.messageAttachmentRepository.takeIf { localStory }
            val draft = settings.draftMessage.orEmpty()
            val inspectDraft = draft.isNotBlank() || attachmentRepository?.getDrafts(chatId).orEmpty().isNotEmpty()
            if (character != null && persona != null && (history.isNotEmpty() || inspectDraft)) {
                val currentMessage = if (inspectDraft) MessageEntity(
                    chatId = chatId, speakerType = SpeakerType.PERSONA,
                    speakerId = persona.personaId, speakerDisplayNameSnapshot = persona.displayName,
                    content = draft, orderIndex = ((history.lastOrNull()?.orderIndex ?: resetBoundary ?: 0) + 1)
                ) else history.last()
                val priorHistory = if (inspectDraft) history else history.dropLast(1)
                val continuation = !inspectDraft && currentMessage.speakerType == SpeakerType.CHARACTER
                val source = currentMessage.takeIf { it.speakerType == SpeakerType.PERSONA }
                    ?: priorHistory.lastOrNull { it.speakerType == SpeakerType.PERSONA }
                val selectedModel = settings.selectedModelId ?: "openrouter/auto"
                val imageContext = StoryPromptImages.prepare(
                    attachmentRepository, appContainer.modelProvider, chatId, selectedModel,
                    (priorHistory.asSequence() + currentMessage).filter { it.speakerType == SpeakerType.PERSONA }
                        .map { it.messageId }.toSet(),
                    source?.messageId, draft = inspectDraft
                )
                val projectedNpcDossiers = if (npcBankEnabled) {
                    appContainer.npcRepository?.getProjectedDossiers(
                        chatId, afterOrderIndex = resetBoundary
                    ).orEmpty()
                } else emptyList()
                val coveredCharacterIds = projectedNpcDossiers.mapNotNull { it.linkedCharacterId }.toSet() +
                    projectedNpcDossiers.map { it.npcId }
                val naturalRoster = if (natural) {
                    NaturalSoloCast.roster(naturalParticipants, character.characterId, coveredCharacterIds)
                        .mapNotNull {
                            appContainer.characterRepository.getCharacterById(it)?.takeUnless { card -> card.isArchived }
                        }
                } else emptyList()
                val knownNpcSpeakers = projectedNpcDossiers
                    .filterNot { natural && (it.npcId == character.characterId || it.linkedCharacterId == character.characterId) }
                    .map { com.example.domain.story.StorySpeakerIdentity(it.npcId, it.displayName) } +
                    naturalRoster.map(NaturalSoloCast::identity)
                val linkedHistorySpeakers = if (natural) projectedNpcDossiers.mapNotNull {
                    it.linkedCharacterId?.let { id ->
                        id to com.example.domain.story.StorySpeakerIdentity(it.npcId, it.displayName)
                    }
                }.toMap() else emptyMap()
                val sceneCast = com.example.domain.npc.NpcSceneCastResolver.resolve(
                    projectedNpcDossiers.filterNot {
                        it.npcId == character.characterId || it.linkedCharacterId == character.characterId
                    }, history.takeLast(24)
                )
                val present = sceneCast.filter { it.presence == com.example.domain.npc.NpcScenePresence.PRESENT }
                val ensembleNarrationEnabled = summary.chat.chatType == ChatType.SOLO &&
                    (natural || settings.narratorEnabled ||
                        (npcBankEnabled && (present.isNotEmpty() || settings.coLeadEnsembleEnabled)))
                val coLeadNpcNames = if (ensembleNarrationEnabled && settings.coLeadEnsembleEnabled) {
                    present.map { it.dossier }.filter { it.keepInScene }
                        .take(NpcRepository.SOLO_ENSEMBLE_NPC_CONTEXT_LIMIT)
                        .map { it.displayName }
                } else emptyList()
                val supportingCast = listOfNotNull(
                    if (npcBankEnabled) {
                        appContainer.npcRepository?.relevantContext(
                            chatId = chatId,
                            recentMessages = history,
                            observerCharacterId = character.characterId,
                            activePersonaId = persona.personaId,
                            isGroup = summary.chat.chatType == ChatType.GROUP,
                            asOfOrderIndex = history.maxOfOrNull { it.orderIndex },
                            afterOrderIndex = resetBoundary,
                            limit = if (ensembleNarrationEnabled) {
                                NpcRepository.SOLO_ENSEMBLE_NPC_CONTEXT_LIMIT
                            } else {
                                NpcRepository.DEFAULT_NPC_CONTEXT_LIMIT
                            }
                        )
                    } else null,
                    NaturalSoloCast.rosterContext(naturalRoster)
                ).joinToString("\n\n").takeIf(String::isNotBlank)
                val activeLore = appContainer.lorebookRepository?.resolveActiveLore(
                    chatId = chatId,
                    chatHistory = priorHistory,
                    currentMessage = currentMessage,
                    recentMessageLimit = com.example.domain.memory.AutomaticMemoryManager.DEFAULT_RECENT_MESSAGE_LIMIT
                ).orEmpty()
                val selectedStoryMemories = appContainer.storyMemoryRepository?.retrieveForGeneration(
                    chatId = chatId,
                    recipient = StoryActorRef(StoryActorKind.CHARACTER, character.characterId),
                    sceneText = history.takeLast(7).joinToString(" ") { it.content }.takeLast(4_000),
                    activeActors = setOf(
                        StoryActorRef(StoryActorKind.CHARACTER, character.characterId),
                        StoryActorRef(StoryActorKind.PERSONA, persona.personaId)
                    )
                )?.selected.orEmpty()
                val compiler = ContextCompilerV1()
                val activeIds = if (summary.chat.chatType == ChatType.GROUP) {
                    appContainer.chatRepository.getParticipantsForChatOnce(chatId)
                        .filter { it.isActive }
                        .sortedBy { it.sortPosition }
                        .map { it.characterId }
                } else emptyList()
                val activeNames = activeIds.mapNotNull { id ->
                    appContainer.characterRepository.getCharacterById(id)?.displayName
                }
                fun compileWithMemories(
                    story: List<StoryMemoryRecord>, includeLegacy: Boolean = true, includeSummary: Boolean = true
                ) =
                    if (summary.chat.chatType == ChatType.GROUP) {
                    compiler.compileGroupCharacterContext(
                        character = character,
                        persona = persona,
                        activeCharacterNames = activeNames,
                        chatHistory = priorHistory,
                        currentMessage = currentMessage,
                        isContinuation = continuation,
                        responseProfile = settings.responseLengthProfile,
                        customMin = settings.customMin,
                        customTargetMax = settings.customTargetMax,
                        customHardMax = settings.customHardMax,
                        durableMemories = if (includeLegacy) memories else emptyList(),
                        storyMemories = story,
                        rollingSummary = if (includeSummary) rollingSummary else null,
                        worldContext = acceptedWorldContext,
                        activeLore = activeLore,
                        supportingCastContext = supportingCast,
                        npcBankEnabled = npcBankEnabled,
                        narratorEnabled = settings.narratorEnabled,
                        narratorInstructions = settings.narratorInstructions
                    )
                } else {
                    compiler.compileSoloContext(
                        character = character,
                        persona = persona,
                        chatHistory = priorHistory,
                        currentMessage = currentMessage,
                        isContinuation = continuation,
                        responseProfile = settings.responseLengthProfile,
                        customMin = settings.customMin,
                        customTargetMax = settings.customTargetMax,
                        customHardMax = settings.customHardMax,
                        durableMemories = if (includeLegacy) memories else emptyList(),
                        storyMemories = story,
                        rollingSummary = if (includeSummary) rollingSummary else null,
                        worldContext = acceptedWorldContext,
                        activeLore = activeLore,
                        supportingCastContext = supportingCast,
                        npcBankEnabled = npcBankEnabled,
                        narratorEnabled = settings.narratorEnabled,
                        narratorInstructions = settings.narratorInstructions,
                        ensembleNarrationEnabled = ensembleNarrationEnabled,
                        knownNpcSpeakers = knownNpcSpeakers,
                        coLeadNpcNames = coLeadNpcNames,
                        naturalSoloCast = natural,
                        linkedHistorySpeakers = linkedHistorySpeakers
                    )
                }
                val window = appContainer.modelProvider.cachedContextLength(selectedModel)
                val baseline = imageContext.attachRequired(compileWithMemories(
                    emptyList(), includeLegacy = false, includeSummary = false
                ))
                val allowed = StoryMemoryPromptBudget.select(
                    baseline, selectedStoryMemories, window, modelWindowOnly = localStory
                ).selected
                val textFit = PromptOptionalContextFitter.fit(
                    PromptOptionalContextChoices(memories.isNotEmpty(), allowed.isNotEmpty(), !rollingSummary.isNullOrBlank()),
                    window, modelWindowOnly = localStory
                ) { choices ->
                    imageContext.attachRequired(compileWithMemories(
                        if (choices.includeStoryMemories) allowed else emptyList(),
                        includeLegacy = choices.includeLegacyMemories,
                        includeSummary = choices.includeSummary
                    ))
                }
                if (textFit.decision.allowed) {
                    val fit = imageContext.addHistory(textFit, window)
                    compiledMessages = fit.messages
                    imagesOmitted = fit.imagesOmitted
                    includedMessages = fit.messages.count {
                        it.sourceMessageId != null && (!inspectDraft || it.sourceMessageId != currentMessage.messageId)
                    }
                    if (fit.legacyMemoriesOmitted) durableMemories = emptyList()
                    durableMemoryCount = durableMemories.size
                    hasRollingSummary = !rollingSummary.isNullOrBlank() && !fit.summaryOmitted
                    selectedStoryMemoryCount = if (fit.storyMemoriesOmitted) 0 else allowed.size
                } else {
                    inspectionFailure = "This context does not fit the selected model. No request would be sent."
                }

            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            inspectionFailure = failure.message ?: "Unable to inspect this conversation."
            compiledMessages = emptyList()
        } finally {
            isLoading = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Context Inspector") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = elsewhereTopAppBarColors()
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        if (isLoading) {
            Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
                CircularProgressIndicator()
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    inspectionFailure?.let { failure ->
                        Text(
                            failure,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer), border = elsewhereCardBorder()) {
                        Column(modifier = Modifier.padding(16.dp).fillMaxWidth()) {
                            Text("Settings Overview", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(8.dp))
                            Text("Model: $modelId", style = MaterialTheme.typography.bodySmall)
                            Text("Routing Mode: $routingMode", style = MaterialTheme.typography.bodySmall)
                            inspectedCharacterName?.let { Text("Character: $it", style = MaterialTheme.typography.bodySmall) }
                            scenarioOperation?.let { Text("Preview: $it", style = MaterialTheme.typography.bodySmall) }
                            scenarioBudget?.let { budget ->
                                val capacity = if (budget.inputCeilingTokens == Int.MAX_VALUE) ""
                                    else " / ${budget.inputCeilingTokens}"
                                Text("Estimated input tokens: ${budget.estimatedInputTokens}$capacity",
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            scenarioNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            val includedImages = compiledMessages.sumOf { it.images.size }
                            if (includedImages > 0 || imagesOmitted > 0) {
                                Text("Images included: $includedImages", style = MaterialTheme.typography.bodySmall)
                                Text("Images omitted: $imagesOmitted", style = MaterialTheme.typography.bodySmall)
                            }
                            Text("Total Messages: $totalMessages", style = MaterialTheme.typography.bodySmall)
                            Text("Included in Context: $includedMessages", style = MaterialTheme.typography.bodySmall)
                            Text("Omitted from Context: ${totalMessages - includedMessages}", style = MaterialTheme.typography.bodySmall)
                            if (hasContextReset) {
                                Text("Wack Boundary: Active", style = MaterialTheme.typography.bodySmall)
                                Text("Excluded by Wack: $preResetMessagesExcluded", style = MaterialTheme.typography.bodySmall)
                            }
                            Text("Durable Memories: $durableMemoryCount", style = MaterialTheme.typography.bodySmall)
                            Text("Selected Story Memories: $selectedStoryMemoryCount", style = MaterialTheme.typography.bodySmall)
                            Text("Rolling Summary: ${if (hasRollingSummary) "Included" else "Not included"}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (durableMemories.isNotEmpty()) {
                    item {
                        Card(modifier = Modifier.fillMaxWidth(), border = elsewhereCardBorder()) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Durable Memories", style = MaterialTheme.typography.titleMedium)
                                durableMemories.forEach { memory ->
                                    Row(modifier = Modifier.fillMaxWidth()) {
                                        Text(
                                            "[${memory.category.name}] ${memory.content}",
                                            modifier = Modifier.weight(1f),
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                        TextButton(
                                            onClick = {
                                                scope.launch {
                                                    appContainer.memoryRepository.deleteMemory(memory)
                                                    refreshVersion++
                                                }
                                            },
                                            colors = elsewhereDestructiveButtonColors()
                                        ) { Text("Delete") }
                                    }
                                }
                            }
                        }
                    }
                }
                items(compiledMessages) { msg ->
                    Card(modifier = Modifier.fillMaxWidth(), border = elsewhereCardBorder()) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text("Role: ${msg.role.name}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                            msg.name?.let {
                                Text("Name: $it", style = MaterialTheme.typography.labelMedium)
                            }
                            Spacer(Modifier.height(8.dp))
                            if (msg.images.isNotEmpty()) {
                                Text("Image attachments: ${msg.images.size}", style = MaterialTheme.typography.labelMedium)
                            }
                            Text(msg.content, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
        }
    }
}
