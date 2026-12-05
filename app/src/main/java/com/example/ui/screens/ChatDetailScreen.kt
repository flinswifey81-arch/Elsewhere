package com.example.ui.screens

import android.graphics.BitmapFactory
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.example.data.model.MessageEntity
import com.example.data.model.SpeakerType
import com.example.data.model.ChatType
import com.example.data.model.MessageAttachmentEntity
import com.example.di.AppContainer
import com.example.ui.components.MarkdownText
import com.example.ui.components.ProfileImageAvatar
import com.example.ui.components.elsewhereDestructiveButtonColors
import com.example.ui.components.elsewhereTextFieldColors
import com.example.ui.components.elsewhereTopAppBarColors
import com.example.ui.theme.LocalElsewhereSemanticColors
import com.example.domain.repository.ProfileImageKind
import com.example.domain.repository.ProfileImageRepository
import com.example.domain.export.ChatPdfTurnRange
import com.example.domain.export.ChatTranscriptPdfExporter
import com.example.data.model.NpcDossier
import com.example.data.model.ScenarioNpc
import com.example.domain.npc.NpcSpeakerPortraitResolver
import com.example.domain.story.StoryResponse
import com.example.domain.story.StoryResponseCodec
import com.example.domain.story.StorySpeakerIdentity
import com.example.domain.story.StorySegmentType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatDetailScreen(
    chatId: String,
    appContainer: AppContainer,
    onNavigateBack: () -> Unit,
    onChatDeleted: () -> Unit,
    onNavigateToSettings: () -> Unit = {},
    onNavigateToInspector: (String?) -> Unit = {},
    onNavigateToLorebooks: () -> Unit = {},
    onNavigateToStoryMemories: () -> Unit = {},
    onNavigateToNpcBank: () -> Unit = {},
    onNavigateToScenarioSessionEditor: () -> Unit = {},
    modifier: Modifier = Modifier,
    onNavigateToPhone: (() -> Unit)? = null,
    keyboardInsets: WindowInsets = WindowInsets.ime
) {
    // Navigation ordinarily destroys a screen-scoped ViewModel on exit. Use one application-
    // owned store per chat so switching chats cannot cancel a pending provider response.
    val navigationOwner = checkNotNull(LocalViewModelStoreOwner.current)
    val retainedStores = appContainer.retainedChatViewModelStores
    val chatOwner = remember(chatId, retainedStores, navigationOwner) {
        retainedStores?.ownerFor(chatId) ?: navigationOwner
    }
    val viewModel: ChatDetailViewModel = viewModel(
        viewModelStoreOwner = chatOwner,
        factory = ChatDetailViewModel.Factory(
            chatId = chatId,
            chatRepository = appContainer.chatRepository,
            messageRepository = appContainer.messageRepository,
            characterRepository = appContainer.characterRepository,
            personaRepository = appContainer.personaRepository,
            modelProvider = appContainer.modelProvider,
            memoryRepository = appContainer.memoryRepository,
            lorebookRepository = appContainer.lorebookRepository,
            // Co-op is intentionally dormant in the product UI. Persisted room data and
            // protocol wiring remain available for a future revisit, but ordinary chats must
            // stay local and usable rather than inheriting stale room restrictions.
            coopSessionManager = null,
            messageAttachmentRepository = appContainer.messageAttachmentRepository,
            scenarioRepository = appContainer.scenarioRepository,
            npcRepository = appContainer.npcRepository,
            npcOutputParser = appContainer.npcOutputParser,
            generationLifecycle = appContainer.generationNotifications,
            storyMemoryRepository = appContainer.storyMemoryRepository,
            storyPhone = appContainer.storyPhone
        )
    )

    DisposableEffect(chatId, retainedStores, viewModel) {
        retainedStores?.onAttached(chatId, viewModel::hasPendingGenerationWork)
        appContainer.generationNotifications?.dismissReady(chatId)
        onDispose { retainedStores?.onDetached(chatId) }
    }

    val context = LocalContext.current
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Notification denial never blocks generation. */ }
    val askForNotificationPermissionOnce: () -> Unit = {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
        ) {
            val preferences = context.getSharedPreferences(
                "elsewhere_reply_notifications", Context.MODE_PRIVATE
            )
            if (!preferences.getBoolean("permission_asked", false)) {
                preferences.edit().putBoolean("permission_asked", true).apply()
                // An unavailable permission dialog must never swallow a Send.
                runCatching { notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
            }
        }
    }

    val uiState by viewModel.uiState.collectAsState()
    val linkedStoryLabel by produceState<String?>(null, chatId, onNavigateToPhone != null) {
        if (onNavigateToPhone == null) return@produceState
        val campaigns = appContainer.campaignRepository
        val campaign = campaigns?.campaignForChat(chatId) ?: return@produceState
        val chapter = campaigns?.chapters(campaign.campaignId)?.firstOrNull { it.chatId == chatId }
        val world = appContainer.worldRepository?.getWorld(campaign.worldId)
        value = listOfNotNull(world?.title, campaign.title, chapter?.title).joinToString(" · ")
    }
    val npcFlow = remember(chatId, appContainer.npcRepository) {
        appContainer.npcRepository?.observeProjectedDossiers(chatId)
    }
    val npcDossiers: List<NpcDossier> = npcFlow?.collectAsState(initial = emptyList())?.value.orEmpty()
    val draft by viewModel.draft.collectAsState()
    val clipboardManager = LocalClipboardManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val openPhoneForBanner by rememberUpdatedState(onNavigateToPhone)
    LaunchedEffect(chatId, appContainer.storyPhone, snackbarHostState) {
        val phone = appContainer.storyPhone ?: return@LaunchedEffect
        val options = com.example.phone.PhoneNotificationState(context)
        com.example.phone.ProactivePhoneSettings.arrivals.collect { (target, sender) ->
            if (target.chatId != chatId || openPhoneForBanner == null) return@collect
            // Do not reveal which Persona received a private text in a mixed-Persona Story.
            val activePersonas = appContainer.chatRepository.getPersonaParticipantsForChat(chatId).first()
                .filter { it.isActive }.map { it.personaId }
            if (activePersonas.singleOrNull() != target.personaId) return@collect
            val display = options.options(target)
            if (!display.storyBanners || display.privacy == com.example.phone.PhoneNotificationPrivacy.HIDDEN) return@collect
            val saved = com.example.phone.attemptPhone { phone.privateNotifications(target) }.getOrNull()
                ?.firstOrNull { it.link.destination == sender } ?: return@collect
            if (options.rows(target, listOf(saved)).none { it.unread }) return@collect
            val body = when (display.privacy) {
                com.example.phone.PhoneNotificationPrivacy.PREVIEW -> "Phone · ${saved.title}: ${saved.preview.take(90)}"
                else -> "Phone · New message from ${saved.title}"
            }
            if (snackbarHostState.showSnackbar(body, actionLabel = "Open Phone") == SnackbarResult.ActionPerformed)
                openPhoneForBanner?.invoke()
        }
    }
    val coroutineScope = rememberCoroutineScope()
    var showDeleteChatConfirm by remember { mutableStateOf(false) }
    var showChatToolsMenu by remember { mutableStateOf(false) }
    val pdfExporter = remember(appContainer.messageRepository) {
        ChatTranscriptPdfExporter(appContainer.messageRepository)
    }
    var showPdfExport by remember { mutableStateOf(false) }
    var pdfCountLoading by remember { mutableStateOf(false) }
    var pdfInProgress by remember { mutableStateOf(false) }
    var pdfTurnCount by remember { mutableIntStateOf(0) }
    var pdfFirstTurn by rememberSaveable(chatId) { mutableStateOf("1") }
    var pdfLastTurn by rememberSaveable(chatId) { mutableStateOf("") }
    var pendingPdfRange by remember { mutableStateOf<ChatPdfTurnRange?>(null) }
    val pdfSaveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        val requested = pendingPdfRange
        pendingPdfRange = null
        if (uri != null && requested != null) {
            coroutineScope.launch {
                pdfInProgress = true
                try {
                    val title = (uiState as? ChatUiState.Success)
                        ?.chatSummary?.chat?.displayName ?: "Chat"
                    val result = withContext(Dispatchers.IO) {
                        val stream = context.contentResolver.openOutputStream(uri, "wt")
                            ?: error("Cannot write to the selected PDF file.")
                        stream.use { pdfExporter.export(chatId, title, requested, it) }
                    }
                    snackbarHostState.showSnackbar(
                        "PDF saved: " + result.turns + " turns, " + result.pages + " pages"
                    )
                } catch (failure: Exception) {
                    snackbarHostState.showSnackbar(
                        "PDF export failed: " + (failure.message ?: "Unknown error")
                    )
                } finally {
                    pdfInProgress = false
                }
            }
        }
    }

    var showChatMenu by remember { mutableStateOf(false) }
    var showHistorySearch by rememberSaveable(chatId) { mutableStateOf(false) }
    var showWackConfirm by remember { mutableStateOf(false) }
    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        uri?.let(viewModel::addDraftImage)
    }

    LaunchedEffect(uiState) {
        if (uiState is ChatUiState.Deleted) {
            retainedStores?.forget(chatId)
            onChatDeleted()
        }
    }

    if (showPdfExport) {
        val first = pdfFirstTurn.toIntOrNull()
        val last = pdfLastTurn.toIntOrNull()
        val validRange = !pdfCountLoading && !pdfInProgress &&
            first != null && last != null && first >= 1 &&
            last >= first && last <= pdfTurnCount
        AlertDialog(
            onDismissRequest = { if (!pdfInProgress) showPdfExport = false },
            title = { Text("Download chat as PDF") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        if (pdfCountLoading) "Counting selected story turns…"
                        else "Selected story turns: " + pdfTurnCount,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        "Saves the selected message variants in story order. " +
                            "Your older transcript, including pre-Wack messages, is preserved. " +
                            "Unselected regenerations and unsent drafts are excluded.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = pdfFirstTurn,
                            onValueChange = { pdfFirstTurn = it.filter(Char::isDigit).take(8) },
                            label = { Text("First turn") },
                            singleLine = true,
                            modifier = Modifier.weight(1f).testTag("pdf_export_first_turn")
                        )
                        OutlinedTextField(
                            value = pdfLastTurn,
                            onValueChange = { pdfLastTurn = it.filter(Char::isDigit).take(8) },
                            label = { Text("Last turn") },
                            singleLine = true,
                            modifier = Modifier.weight(1f).testTag("pdf_export_last_turn")
                        )
                    }
                    TextButton(
                        enabled = !pdfCountLoading && pdfTurnCount > 0,
                        onClick = {
                            pdfFirstTurn = "1"
                            pdfLastTurn = pdfTurnCount.toString()
                        }
                    ) { Text("Entire chat") }
                    Text(
                        "PDFs are not encrypted. Save private roleplays in a location you trust.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = validRange,
                    modifier = Modifier.testTag("pdf_export_save"),
                    onClick = {
                        pendingPdfRange = ChatPdfTurnRange(
                            requireNotNull(first), requireNotNull(last)
                        )
                        showPdfExport = false
                        val chatName = (uiState as? ChatUiState.Success)
                            ?.chatSummary?.chat?.displayName.orEmpty()
                            .replace(Regex("[^A-Za-z0-9_-]"), "_")
                            .take(70).ifBlank { "Elsewhere_Chat" }
                        pdfSaveLauncher.launch(chatName + ".pdf")
                    }
                ) { Text("Save PDF") }
            },
            dismissButton = {
                TextButton(onClick = { showPdfExport = false }) { Text("Cancel") }
            }
        )
    }

    if (showHistorySearch) {
        ChatHistorySearchDialog(
            chatId = chatId,
            messageRepository = appContainer.messageRepository,
            onDismiss = { showHistorySearch = false }
        )
    }

    Scaffold(
        snackbarHost = {
            SnackbarHost(snackbarHostState) { snackbarData ->
                Snackbar(
                    snackbarData = snackbarData,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        },
        topBar = {
            TopAppBar(
                title = {
                    val story = (uiState as? ChatUiState.Success)?.chatSummary?.chat
                    if (onNavigateToPhone == null) Text(text = story?.displayName ?: "Chat", maxLines = 1)
                    else Column {
                        Text(text = story?.displayName ?: "Story", maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        story?.chatType?.let { type ->
                            val mode = type.name.lowercase().replaceFirstChar { it.uppercaseChar() }
                            Text(listOfNotNull(mode, linkedStoryLabel).joinToString(" · "), maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (onNavigateToPhone != null) IconButton(onClick = onNavigateToPhone,
                        modifier = Modifier.testTag("story_phone_shortcut")) {
                        Icon(Icons.Default.PhoneAndroid, "Persona’s Phone")
                    }
                    Box {
                        val successState = uiState as? ChatUiState.Success
                        val toolActionsEnabled = successState != null &&
                            successState.historyLoaded &&
                            !successState.isGenerating &&
                            !successState.partialStopped &&
                            successState.inChatToolStatus?.kind != InChatToolStatusKind.WORKING
                        TextButton(onClick = { showChatToolsMenu = true }) { Text("Tools", maxLines = 1) }
                        DropdownMenu(
                            expanded = showChatToolsMenu,
                            onDismissRequest = { showChatToolsMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Download chat as PDF") },
                                enabled = toolActionsEnabled && !pdfInProgress,
                                modifier = Modifier.testTag("download_chat_pdf"),
                                onClick = {
                                    showChatToolsMenu = false
                                    showPdfExport = true
                                    pdfCountLoading = true
                                    coroutineScope.launch {
                                        runCatching { pdfExporter.selectedTurnCount(chatId) }
                                            .onSuccess { count ->
                                                pdfTurnCount = count
                                                pdfFirstTurn = "1"
                                                pdfLastTurn = count.toString()
                                            }
                                            .onFailure {
                                                pdfTurnCount = 0
                                                snackbarHostState.showSnackbar(
                                                    "Could not read chat length: " +
                                                        (it.message ?: "Unknown error")
                                                )
                                            }
                                        pdfCountLoading = false
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text("Update Memory Now")
                                },
                                enabled = toolActionsEnabled,
                                onClick = {
                                    showChatToolsMenu = false
                                    viewModel.updateMemoryNow()
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        "Wack — reset future context",
                                        color = MaterialTheme.colorScheme.error
                                    )
                                },
                                enabled = toolActionsEnabled,
                                onClick = {
                                    showChatToolsMenu = false
                                    showWackConfirm = true
                                }
                            )
                        }
                    }
                    Box {
                        IconButton(onClick = { showChatMenu = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "Chat navigation and actions")
                        }
                        DropdownMenu(expanded = showChatMenu, onDismissRequest = { showChatMenu = false }) {
                            if (onNavigateToPhone != null) DropdownMenuItem(
                                text = { Text("Persona’s Phone") },
                                leadingIcon = { Icon(Icons.Filled.Smartphone, contentDescription = null) },
                                modifier = Modifier.testTag("open_persona_phone"),
                                onClick = { showChatMenu = false; onNavigateToPhone() }
                            )
                            DropdownMenuItem(
                                text = { Text("Context Inspector") },
                                leadingIcon = { Icon(Icons.Filled.Info, contentDescription = null) },
                                onClick = {
                                    showChatMenu = false
                                    onNavigateToInspector((uiState as? ChatUiState.Success)?.selectedGroupCharacterId)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Search chat history") },
                                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                                modifier = Modifier.testTag("search_chat_history"),
                                onClick = {
                                    showChatMenu = false
                                    showHistorySearch = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Story Memories") },
                                leadingIcon = { Icon(Icons.Filled.Bookmarks, contentDescription = null) },
                                onClick = { showChatMenu = false; onNavigateToStoryMemories() }
                            )
                            DropdownMenuItem(
                                text = { Text("Chat Lorebooks") },
                                leadingIcon = { Icon(Icons.Filled.MenuBook, contentDescription = null) },
                                onClick = { showChatMenu = false; onNavigateToLorebooks() }
                            )
                            if ((uiState as? ChatUiState.Success)?.chatSummary?.chat?.chatType != ChatType.SCENARIO) DropdownMenuItem(
                                text = { Text("NPC Bank") },
                                leadingIcon = { Icon(Icons.Filled.Groups, contentDescription = null) },
                                onClick = { showChatMenu = false; onNavigateToNpcBank() }
                            )
                            if ((uiState as? ChatUiState.Success)?.chatSummary?.chat?.chatType == ChatType.SCENARIO) {
                                val current = uiState as? ChatUiState.Success
                                DropdownMenuItem(
                                    text = { Text("Edit this Scenario playthrough") },
                                    modifier = Modifier.testTag("edit_active_scenario_playthrough"),
                                    enabled = current != null && current.historyLoaded &&
                                        !current.isGenerating && !current.partialStopped,
                                    onClick = {
                                        showChatMenu = false
                                        onNavigateToScenarioSessionEditor()
                                    }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Chat Settings") },
                                leadingIcon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                                onClick = { showChatMenu = false; onNavigateToSettings() }
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("Delete entire chat", color = MaterialTheme.colorScheme.error) },
                                leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                                onClick = { showChatMenu = false; showDeleteChatConfirm = true }
                            )
                        }
                    }
                },
                colors = elsewhereTopAppBarColors()
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                // Resize the transcript's viewport, not the composer itself.
                // Padding a growing focused field can move the whole window
                // above the status bar when Android pans to reveal its caret.
                .windowInsetsPadding(keyboardInsets)
        ) {
            when (val state = uiState) {
                is ChatUiState.Loading -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }
                is ChatUiState.Error -> {
                    Text("Error loading chat.", modifier = Modifier.align(Alignment.Center))
                }
                is ChatUiState.Deleted -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }
                is ChatUiState.Success -> {
                    val isHistoryOnly = state.isHistoryOnlyChat()
                    Column(modifier = Modifier.fillMaxSize()) {
                        state.inChatToolStatus?.let { status ->
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                color = if (status.kind == InChatToolStatusKind.ERROR) {
                                    MaterialTheme.colorScheme.errorContainer
                                } else {
                                    MaterialTheme.colorScheme.secondaryContainer
                                }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (status.kind == InChatToolStatusKind.WORKING) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp
                                        )
                                    }
                                    Text(status.message, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        val hasStreamingItem = state.isGenerating || state.partialStopped
                        val hasEarlierControl = state.hasEarlierHistory ||
                            state.isLoadingEarlierHistory
                        AutoScrollingChatColumn(
                            conversationKey = chatId,
                            historyLoaded = state.historyLoaded,
                            itemCount = state.groupedMessages.size +
                                (if (hasStreamingItem) 1 else 0) +
                                (if (hasEarlierControl) 1 else 0),
                            isStreaming = hasStreamingItem,
                            hasEarlierHistory = state.hasEarlierHistory,
                            isLoadingEarlierHistory = state.isLoadingEarlierHistory,
                            onLoadEarlier = viewModel::loadEarlierMessages,
                            onReturnedToLatest = viewModel::returnToLatestMessages,
                            streamContentKey = state.streamingContent,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        ) {
                            if (hasEarlierControl) {
                                item(key = "load-earlier-messages") {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.Center
                                    ) {
                                        TextButton(
                                            enabled = state.hasEarlierHistory &&
                                                !state.isLoadingEarlierHistory,
                                            onClick = viewModel::loadEarlierMessages
                                        ) {
                                            Text(
                                                if (state.isLoadingEarlierHistory)
                                                    "Loading earlier messages…"
                                                else "Load earlier messages"
                                            )
                                        }
                                    }
                                }
                            }
                            items(state.groupedMessages, key = { it.primaryMessage.messageId }) { group ->
                                MessageBubble(
                                    group = group,
                                    profileImageRepository = appContainer.profileImageRepository,
                                    npcDossiers = npcDossiers,
                                    scenarioNpcs = state.scenarioNpcs,
                                    attachments = state.attachments.filter { it.messageId == group.primaryMessage.messageId },
                                    attachmentFile = { attachment -> appContainer.messageAttachmentRepository?.resolveFile(attachment) },
                                    mutationsEnabled = !state.isGenerating &&
                                        !state.partialStopped && !state.partialResolutionInProgress,
                                    onSwitchVariant = { msgId -> viewModel.switchVariant(group.primaryMessage.variantGroupId ?: group.primaryMessage.messageId, msgId) },
                                    onRegenerate = {
                                        askForNotificationPermissionOnce()
                                        viewModel.regenerateMessage(it)
                                    },
                                    onContinue = {
                                        askForNotificationPermissionOnce()
                                        viewModel.continueMessage(it)
                                    },
                                    onCopy = { content ->
                                        clipboardManager.setText(AnnotatedString(content))
                                        coroutineScope.launch {
                                            snackbarHostState.showSnackbar("Message copied")
                                        }
                                    },
                                    onEdit = { id, content -> viewModel.editMessage(id, content) },
                                    onDelete = { viewModel.deleteMessage(it) },
                                    onShowMetadata = { viewModel.showGenerationDetails(it) },
                                    onSaveMemory = appContainer.storyMemoryRepository?.let { archive ->
                                        { messageId: String ->
                                            coroutineScope.launch {
                                                runCatching { archive.saveFromMessage(chatId, messageId) }
                                                    .onSuccess {
                                                        snackbarHostState.showSnackbar("Saved to Story Memories")
                                                    }
                                                    .onFailure {
                                                        snackbarHostState.showSnackbar(it.message ?: "Unable to save Story Memory")
                                                    }
                                            }
                                        }
                                    }
                                )
                            }
                            
                            if (hasStreamingItem) {
                                item(key = "streaming-response") {
                                    val generationCharacterName = state.generationCharacterId
                                        ?.let { id ->
                                            state.groupCharacters.firstOrNull {
                                                it.character.characterId == id
                                            }?.character?.displayName
                                                ?: state.chatSummary.characters.firstOrNull {
                                                    it.characterId == id
                                                }?.displayName
                                        }
                                    StreamingBubble(
                                        content = state.streamingContent ?: "",
                                        characterId = state.generationCharacterId
                                            ?: state.chatSummary.characters.firstOrNull()?.characterId,
                                        profileImageRepository = appContainer.profileImageRepository,
                                        npcDossiers = npcDossiers,
                                        scenarioNpcs = state.scenarioNpcs,
                                        scenario = state.chatSummary.chat.chatType == ChatType.SCENARIO,
                                        characterName = generationCharacterName
                                            ?: (if (state.chatSummary.chat.chatType == ChatType.SCENARIO) "Narrator" else null)
                                            ?: state.chatSummary.characters.firstOrNull()?.displayName
                                            ?: "Character"
                                    )
                                }
                            }
                        }

                        if (
                            state.chatSummary.chat.chatType == ChatType.GROUP &&
                            state.chatSummary.personas.isNotEmpty() &&
                            !state.partialStopped
                        ) {
                            GroupCharacterControls(
                                characters = state.groupCharacters,
                                availableCharacters = state.availableGroupCharacters,
                                selectedCharacterId = state.selectedGroupCharacterId,
                                isGenerating = state.isGenerating,
                                canGenerate = state.messages.any { it.isPrimaryVariant },
                                onSelectCharacter = viewModel::selectGroupCharacter,
                                onGenerate = viewModel::generateGroupResponse,
                                onSetActive = viewModel::setGroupCharacterActive,
                                onMove = viewModel::moveGroupCharacter,
                                onRemove = viewModel::removeGroupCharacter,
                                onAdd = viewModel::addGroupCharacter
                            )
                        }

                        if (
                            state.chatSummary.chat.chatType == ChatType.SOLO &&
                            !state.chatSettings.naturalSoloCast &&
                            state.soloSpotlightCharacters.count { it.isActive } > 1 &&
                            !state.partialStopped
                        ) {
                            SoloSpotlightControls(
                                characters = state.soloSpotlightCharacters,
                                selectedId = state.selectedSoloSpotlightId,
                                isGenerating = state.isGenerating,
                                onSelect = viewModel::selectSoloSpotlight
                            )
                        }

                        if (isHistoryOnly) {
                            HistoryOnlyChatNotice()
                        } else if (state.partialStopped) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(8.dp),
                                horizontalArrangement = Arrangement.SpaceEvenly
                            ) {
                                Button(
                                    onClick = { viewModel.keepPartial() },
                                    enabled = !state.partialResolutionInProgress
                                ) {
                                    Text("Keep Partial")
                                }
                                OutlinedButton(
                                    onClick = { viewModel.discardPartial() },
                                    enabled = !state.partialResolutionInProgress
                                ) {
                                    Text("Discard")
                                }
                            }
                        } else {
                            state.generationError?.let { error ->
                                Surface(
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(error, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                        TextButton(onClick = viewModel::retryGeneration) { Text("Retry") }
                                    }
                                }
                            }
                            state.generationWarning?.let { warning ->
                                Surface(
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            Icons.Filled.Info,
                                            contentDescription = null,
                                            modifier = Modifier.padding(end = 8.dp)
                                        )
                                        Text(
                                            warning,
                                            modifier = Modifier.weight(1f),
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                }
                            }
                            Surface(
                                color = MaterialTheme.colorScheme.surface,
                                tonalElevation = 3.dp,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.fillMaxWidth().padding(8.dp)) {
                                    if (onNavigateToPhone != null) state.chatSummary.personas.firstOrNull()?.let { owner ->
                                        Text("Writing as ${owner.personaName}", Modifier.padding(start = 8.dp, bottom = 4.dp),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            style = MaterialTheme.typography.labelMedium)
                                    }
                                    if (state.draftAttachments.isNotEmpty()) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            state.draftAttachments.forEach { attachment ->
                                                DraftImagePreview(
                                                    attachment = attachment,
                                                    file = appContainer.messageAttachmentRepository?.resolveFile(attachment),
                                                    onRemove = { viewModel.removeDraftImage(attachment.attachmentId) }
                                                )
                                            }
                                        }
                                        Text(
                                            "Attached images are normalized to remove embedded metadata, stored only on this device, and sent to the selected model provider when this turn is generated.",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(top = 4.dp)
                                        )
                                        Spacer(Modifier.height(8.dp))
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                    IconButton(
                                        onClick = {
                                            imagePicker.launch(
                                                PickVisualMediaRequest(
                                                    ActivityResultContracts.PickVisualMedia.ImageOnly
                                                )
                                            )
                                        },
                                        enabled = !state.isGenerating && state.draftAttachments.size < 4
                                    ) {
                                        Icon(Icons.Filled.AddPhotoAlternate, contentDescription = "Attach image")
                                    }
                                        OutlinedTextField(
                                        value = draft,
                                        onValueChange = viewModel::onDraftChanged,
                                        modifier = Modifier.weight(1f).testTag("story_text_composer"),
                                        placeholder = { Text("Type a message...") },
                                        maxLines = 5,
                                        shape = MaterialTheme.shapes.medium,
                                            colors = elsewhereTextFieldColors(),
                                            enabled = true
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    if (state.isGenerating) {
                                        IconButton(onClick = { viewModel.stopGeneration() }) {
                                            Icon(Icons.Filled.Stop, contentDescription = "Stop Generation", tint = MaterialTheme.colorScheme.error)
                                        }
                                    } else {
                                        val isGroup = state.chatSummary.chat.chatType == ChatType.GROUP
                                        val canSend = draft.isNotBlank() || state.draftAttachments.isNotEmpty() ||
                                            (!isGroup && state.messages.lastOrNull()?.speakerType == SpeakerType.PERSONA)
                                        IconButton(
                                            onClick = {
                                                askForNotificationPermissionOnce()
                                                if (draft.isNotBlank() || state.draftAttachments.isNotEmpty()) viewModel.sendMessage()
                                                else if (!isGroup) viewModel.retryGeneration()
                                            },
                                            enabled = canSend && !state.partialResolutionInProgress
                                        ) {
                                            Icon(
                                                Icons.Filled.Send,
                                                contentDescription = "Send",
                                                tint = if (canSend) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                                }
                                            )
                                        }
                                    }
                                }
                                }
                            }
                        }
                    }
                    
                    if (state.generationDetails.isVisible) {
                        AlertDialog(
                            onDismissRequest = { viewModel.hideGenerationDetails() },
                            title = { Text("Generation Details") },
                            text = {
                                val meta = state.generationDetails.metadata
                                if (meta == null) {
                                    Text("No metadata found for this response.")
                                } else {
                                    Column {
                                        Text("Model: ${meta.resolvedModelId}")
                                        Text("Provider: ${meta.provider}")
                                        Text("Tokens: ${meta.completionTokens} / ${meta.totalTokens}")
                                        Text("Cost: $${meta.reportedCost}")
                                        Text("Duration: ${meta.generationTimeMs} ms")
                                    }
                                }
                            },
                            confirmButton = {
                                TextButton(onClick = { viewModel.hideGenerationDetails() }) {
                                    Text("Close")
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    if (showWackConfirm) {
        AlertDialog(
            onDismissRequest = { showWackConfirm = false },
            title = { Text("Wack old context?") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())
                ) {
                    Text(
                        "This creates a persistent reset boundary for future model context. " +
                            "Your visible transcript and variants, durable memories, Lorebooks, NPC Bank records, images, and chat/model/Narrator settings stay saved. " +
                            "If this chat contains facts you want saved as durable memory, cancel and run Update Memory Now first. " +
                            "The rolling summary is cleared, and messages before this point will no longer be used for generation, Lorebook keyword scans, automatic summaries, or Context Inspector. " +
                            "Retry, Regenerate, and Continue will not run on pre-reset messages. This does not remove information from requests already sent to a model provider."
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showWackConfirm = false
                        viewModel.wackContext()
                    },
                    colors = elsewhereDestructiveButtonColors()
                ) {
                    Text("Wack")
                }
            },
            dismissButton = {
                TextButton(onClick = { showWackConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showDeleteChatConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteChatConfirm = false },
            title = { Text("Delete Chat") },
            text = { Text("Delete this entire chat and all of its messages and chat-specific memory? This cannot be undone.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteChatConfirm = false
                        viewModel.deleteChat()
                    },
                    colors = elsewhereDestructiveButtonColors()
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteChatConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

internal fun ChatUiState.Success.isHistoryOnlyChat(): Boolean =
    chatSummary.personas.isEmpty() || when (chatSummary.chat.chatType) {
        ChatType.SCENARIO -> false
        ChatType.SOLO -> chatSummary.characters.isEmpty()
        ChatType.GROUP -> groupParticipantsLoaded && groupCharacters.isEmpty()
    }

@Composable
private fun HistoryOnlyChatNotice() {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = "History only — a required Character or Persona was permanently deleted. " +
                "Saved messages and speaker names are preserved. Add a Character where available; " +
                "otherwise new messages and AI replies remain disabled.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
        )
    }
}

/** In a Solo story, the selected Character writes the NEXT reply, not past turns. */
@Composable
internal fun SoloSpotlightControls(
    characters: List<GroupCharacterState>,
    selectedId: String?,
    isGenerating: Boolean,
    onSelect: (String) -> Unit
) {
    val active = characters.filter { it.isActive }.sortedBy { it.sortPosition }
    val selected = active.firstOrNull { it.character.characterId == selectedId }
    var expanded by rememberSaveable { mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().testTag("solo_spotlight_controls")
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            TextButton(
                onClick = { expanded = !expanded },
                modifier = Modifier.fillMaxWidth().testTag("solo_spotlight_toggle")
            ) {
                Text("Character spotlight: ${selected?.character?.displayName ?: "Select"}")
            }
            if (expanded) {
                Text(
                    "Choose who answers the next turn. Earlier messages, NPC state " +
                        "and story memories stay in this same chat.",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    active.forEach { member ->
                        FilterChip(
                            selected = member.character.characterId == selectedId,
                            onClick = { onSelect(member.character.characterId) },
                            enabled = !isGenerating,
                            label = { Text(member.character.displayName) },
                            modifier = Modifier.testTag(
                                "solo_spotlight_select_${member.character.characterId}"
                            )
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun GroupCharacterControls(
    characters: List<GroupCharacterState>,
    availableCharacters: List<com.example.data.model.CharacterEntity>,
    selectedCharacterId: String?,
    isGenerating: Boolean,
    canGenerate: Boolean,
    onSelectCharacter: (String) -> Unit,
    onGenerate: (String?) -> Unit,
    onSetActive: (String, Boolean) -> Unit,
    onMove: (String, Int) -> Unit,
    onRemove: (String) -> Unit,
    onAdd: (String) -> Unit
) {
    val activeCharacters = characters.filter { it.isActive }.sortedBy { it.sortPosition }
    val orderedCharacters = characters.sortedBy { it.sortPosition }
    val participantIds = characters.mapTo(mutableSetOf()) { it.character.characterId }
    val addableCharacters = availableCharacters.filter { it.characterId !in participantIds }
    val selectedCharacter = activeCharacters.firstOrNull {
        it.character.characterId == selectedCharacterId
    }
    var showManageCharacters by remember { mutableStateOf(false) }
    var controlsExpanded by rememberSaveable { mutableStateOf(false) }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TextButton(
                onClick = { controlsExpanded = !controlsExpanded },
                modifier = Modifier.fillMaxWidth().testTag("group_controls_toggle")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Group controls", style = MaterialTheme.typography.labelLarge)
                        Text(
                            text = if (isGenerating) {
                                "Generating ${selectedCharacter?.character?.displayName ?: "reply"}…"
                            } else {
                                "Next: ${selectedCharacter?.character?.displayName ?: "Select character"} · ${activeCharacters.size} active"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                    Icon(
                        if (controlsExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = if (controlsExpanded) "Collapse group controls" else "Expand group controls"
                    )
                }
            }
            if (controlsExpanded) {
                Column(
                    modifier = Modifier.fillMaxWidth().testTag("group_controls_content"),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Next Character",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        activeCharacters.forEach { groupCharacter ->
                            FilterChip(
                                selected = groupCharacter.character.characterId == selectedCharacterId,
                                onClick = { onSelectCharacter(groupCharacter.character.characterId) },
                                enabled = !isGenerating,
                                label = { Text(groupCharacter.character.displayName) }
                            )
                        }
                    }
                    Button(
                        onClick = { onGenerate(selectedCharacterId) },
                        enabled = selectedCharacter != null && canGenerate && !isGenerating,
                        modifier = Modifier.fillMaxWidth().testTag("group_controls_generate")
                    ) {
                        Text(
                            if (isGenerating) {
                                "Generating ${selectedCharacter?.character?.displayName ?: "reply"}…"
                            } else {
                                "Generate ${selectedCharacter?.character?.displayName ?: "Character"} Reply"
                            }
                        )
                    }
                    TextButton(
                        onClick = { showManageCharacters = true },
                        enabled = !isGenerating,
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text("Manage Characters")
                    }
                }
            }
        }
    }

    if (showManageCharacters) {
        AlertDialog(
            onDismissRequest = { showManageCharacters = false },
            title = { Text("Manage Group Characters") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "Reorder, mute, or remove Characters. Removing a Character keeps every historical message and speaker name.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    orderedCharacters.forEachIndexed { index, groupCharacter ->
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    "${index + 1}. ${groupCharacter.character.displayName}" +
                                        if (groupCharacter.isActive) "" else " (muted)",
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    TextButton(
                                        onClick = { onMove(groupCharacter.character.characterId, -1) },
                                        enabled = index > 0
                                    ) { Text("Up") }
                                    TextButton(
                                        onClick = { onMove(groupCharacter.character.characterId, 1) },
                                        enabled = index < orderedCharacters.lastIndex
                                    ) { Text("Down") }
                                    TextButton(
                                        onClick = {
                                            onSetActive(
                                                groupCharacter.character.characterId,
                                                !groupCharacter.isActive
                                            )
                                        }
                                    ) { Text(if (groupCharacter.isActive) "Mute" else "Activate") }
                                    TextButton(
                                        onClick = { onRemove(groupCharacter.character.characterId) },
                                        colors = elsewhereDestructiveButtonColors()
                                    ) { Text("Remove") }
                                }
                            }
                        }
                    }
                    if (addableCharacters.isNotEmpty()) {
                        HorizontalDivider()
                        Text("Add existing Character", style = MaterialTheme.typography.titleSmall)
                        addableCharacters.forEach { character ->
                            OutlinedButton(
                                onClick = { onAdd(character.characterId) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Add ${character.displayName}")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showManageCharacters = false }) { Text("Done") }
            }
        )
    }
}

@Composable
internal fun AutoScrollingChatColumn(
    conversationKey: String,
    historyLoaded: Boolean,
    itemCount: Int,
    isStreaming: Boolean,
    streamContentKey: String?,
    modifier: Modifier = Modifier,
    hasEarlierHistory: Boolean = false,
    isLoadingEarlierHistory: Boolean = false,
    onLoadEarlier: (() -> Unit)? = null,
    onReturnedToLatest: (() -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit
) {
    var initialScrollComplete by rememberSaveable(conversationKey) { mutableStateOf(false) }
    var followStreaming by remember(conversationKey) { mutableStateOf(false) }
    val isUserDragging by listState.interactionSource.collectIsDraggedAsState()
    val nearBottomThresholdPx = with(LocalDensity.current) { 72.dp.roundToPx() }

    LaunchedEffect(conversationKey, historyLoaded, itemCount) {
        if (historyLoaded && !initialScrollComplete) {
            listState.scrollToBottom(itemCount)
            initialScrollComplete = true
            followStreaming = true
        }
    }

    LaunchedEffect(isUserDragging, initialScrollComplete) {
        if (!initialScrollComplete) return@LaunchedEffect
        followStreaming = if (isUserDragging) {
            false
        } else {
            listState.isNearBottom(nearBottomThresholdPx)
        }
    }

    // Scrollback triggers only after a user-driven scroll reaches the older
    // edge. Loading a page prepends stable keyed items, preserving their
    // visible anchor instead of jumping the reader to the latest reply.
    LaunchedEffect(
        conversationKey, historyLoaded, initialScrollComplete,
        hasEarlierHistory, isLoadingEarlierHistory
    ) {
        if (!historyLoaded || !initialScrollComplete || !hasEarlierHistory ||
            isLoadingEarlierHistory) return@LaunchedEffect
        snapshotFlow {
            listState.isScrollInProgress && listState.firstVisibleItemIndex <= 2
        }.distinctUntilChanged().collect { nearTop ->
            if (nearTop) onLoadEarlier?.invoke()
        }
    }

    // Once the reader has returned to the live end, older loaded pages can
    // be released from ViewModel memory. They remain in Room for scrollback.
    LaunchedEffect(conversationKey, historyLoaded, initialScrollComplete) {
        if (!historyLoaded || !initialScrollComplete) return@LaunchedEffect
        snapshotFlow {
            !listState.isScrollInProgress &&
                listState.isNearBottom(nearBottomThresholdPx)
        }.distinctUntilChanged().collect { atLatest ->
            if (atLatest) onReturnedToLatest?.invoke()
        }
    }

    LaunchedEffect(isStreaming, streamContentKey, itemCount) {
        if (
            initialScrollComplete &&
            isStreaming &&
            followStreaming &&
            !isUserDragging
        ) {
            listState.scrollToBottom(itemCount)
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.alpha(
            if (!historyLoaded || initialScrollComplete) 1f else 0f
        ),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content
    )
}

private suspend fun LazyListState.scrollToBottom(itemCount: Int) {
    if (itemCount <= 0) return

    val lastIndex = itemCount - 1
    scrollToItem(lastIndex)
    val lastItem = layoutInfo.visibleItemsInfo.firstOrNull { it.index == lastIndex } ?: return
    val hiddenBottom = lastItem.offset + lastItem.size - layoutInfo.viewportEndOffset
    if (hiddenBottom > 0) {
        scrollBy(hiddenBottom.toFloat())
    }
}

private fun LazyListState.isNearBottom(thresholdPx: Int): Boolean {
    val info = layoutInfo
    if (info.totalItemsCount == 0) return true

    val lastVisibleItem = info.visibleItemsInfo.lastOrNull() ?: return false
    if (lastVisibleItem.index != info.totalItemsCount - 1) return false

    val hiddenBottom = lastVisibleItem.offset + lastVisibleItem.size - info.viewportEndOffset
    return hiddenBottom <= thresholdPx
}

@Composable
fun MessageBubble(
    group: MessageGroup,
    profileImageRepository: ProfileImageRepository? = null,
    npcDossiers: List<NpcDossier> = emptyList(),
    scenarioNpcs: List<ScenarioNpc> = emptyList(),
    attachments: List<MessageAttachmentEntity> = emptyList(),
    attachmentFile: (MessageAttachmentEntity) -> File? = { null },
    responsibleParticipantName: String? = null,
    mutationsEnabled: Boolean = true,
    onSwitchVariant: (String) -> Unit,
    onRegenerate: (String) -> Unit,
    onContinue: (String) -> Unit,
    onCopy: (String) -> Unit,
    onEdit: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onShowMetadata: (String) -> Unit,
    onSaveMemory: ((String) -> Unit)? = null
) {
    val message = group.primaryMessage
    val isUser = message.speakerType == SpeakerType.PERSONA
    val ensembleStory = remember(
        message.content, message.speakerType, message.speakerId, message.speakerDisplayNameSnapshot, npcDossiers
    ) {
        when (message.speakerType) {
            SpeakerType.NARRATOR -> StoryResponseCodec.decode(message.content)
            SpeakerType.CHARACTER -> StoryResponseCodec.recoverForDisplay(
                content = message.content,
                primaryCharacter = StorySpeakerIdentity(
                    message.speakerId.orEmpty(), message.speakerDisplayNameSnapshot
                ),
                knownNpcs = npcDossiers.map { StorySpeakerIdentity(it.npcId, it.displayName) }
            )
            else -> null
        }
    }
    if (ensembleStory != null) {
        EnsembleMessageBubble(
            group = group,
            story = ensembleStory,
            profileImageRepository = profileImageRepository,
            npcDossiers = npcDossiers,
            scenarioNpcs = scenarioNpcs,
            responsibleParticipantName = responsibleParticipantName,
            mutationsEnabled = mutationsEnabled,
            onSwitchVariant = onSwitchVariant,
            onRegenerate = onRegenerate,
            onContinue = onContinue,
            onCopy = onCopy,
            onEdit = onEdit,
            onDelete = onDelete,
            onShowMetadata = onShowMetadata,
            onSaveMemory = onSaveMemory
        )
        return
    }
    val profileImageKind = when (message.speakerType) {
        SpeakerType.PERSONA -> ProfileImageKind.PERSONA
        SpeakerType.CHARACTER -> ProfileImageKind.CHARACTER
        else -> null
    }
    val alignment = if (isUser) Alignment.CenterEnd else Alignment.CenterStart
    val semanticColors = LocalElsewhereSemanticColors.current
    val color = if (isUser) semanticColors.personaBubble else semanticColors.characterBubble
    val textColor = if (isUser) semanticColors.onPersonaBubble else semanticColors.onCharacterBubble
    val shape = if (isUser) {
        RoundedCornerShape(16.dp, 16.dp, 0.dp, 16.dp)
    } else {
        RoundedCornerShape(16.dp, 16.dp, 16.dp, 0.dp)
    }

    var showMenu by remember { mutableStateOf(false) }
    var isEditing by remember { mutableStateOf(false) }
    var editContent by remember { mutableStateOf(message.content) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (isUser) Spacer(Modifier.weight(1f))
            Text(
                text = message.speakerDisplayNameSnapshot,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
            )
            if (message.editedAt != null) {
                Text(
                    text = "(edited)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.padding(end = 8.dp)
                )
            }
            if (!isUser) Spacer(Modifier.weight(1f))
            Box {
                IconButton(onClick = { showMenu = true }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "Message menu")
                }
                MessageMenu(
                    expanded = showMenu,
                    onDismiss = { showMenu = false },
                    onCopy = { onCopy(message.content) },
                    onEdit = { isEditing = true },
                    onDelete = { showDeleteConfirm = true },
                    onRegenerate = if (isUser) null else ({ onRegenerate(message.messageId) }),
                    onContinue = if (isUser) null else ({ onContinue(message.messageId) }),
                    onShowMetadata = if (isUser) null else ({ onShowMetadata(message.messageId) }),
                    onSaveMemory = onSaveMemory?.let { action -> { action(message.messageId) } },
                    mutationsEnabled = mutationsEnabled
                )
            }
        }
        responsibleParticipantName?.let { participant ->
            Text(
                text = "Sent by $participant",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp)
            )
        }
        
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
        ) {
            if (!isUser) {
                ProfileImageAvatar(
                    repository = profileImageRepository,
                    kind = profileImageKind,
                    profileId = message.speakerId,
                    displayName = message.speakerDisplayNameSnapshot,
                    size = 36.dp,
                    contentDescription = "Profile picture for ${message.speakerDisplayNameSnapshot}",
                    modifier = Modifier.testTag("message_avatar_${message.speakerType.name}_${message.speakerId}")
                )
                Spacer(Modifier.width(6.dp))
            }
            Surface(
                shape = shape,
                color = color,
                tonalElevation = 1.dp,
                modifier = Modifier.weight(1f, fill = false).testTag("chat_message_bubble")
            ) {
                if (isEditing) {
                    Column(modifier = Modifier.padding(8.dp)) {
                        OutlinedTextField(
                            value = editContent,
                            onValueChange = { editContent = it },
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.medium,
                            colors = elsewhereTextFieldColors()
                        )
                        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                            TextButton(onClick = { isEditing = false; editContent = message.content }) {
                                Text("Cancel")
                            }
                            TextButton(onClick = {
                                onEdit(message.messageId, editContent)
                                isEditing = false
                            }) {
                                Text("Save")
                            }
                        }
                    }
                } else {
                    Column(modifier = Modifier.padding(12.dp)) {
                        if (attachments.isNotEmpty()) {
                            attachments.sortedBy { it.sortPosition }.forEach { attachment ->
                                LocalAttachmentImage(
                                    file = attachmentFile(attachment),
                                    contentDescription = "Image sent by ${message.speakerDisplayNameSnapshot}",
                                    modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)
                                )
                                Spacer(Modifier.height(8.dp))
                            }
                        }
                        if (message.content.isNotBlank()) {
                            MarkdownText(
                                markdown = message.content,
                                color = textColor
                            )
                        }
                    }
                }
            }

            if (isUser) {
                Spacer(Modifier.width(6.dp))
                ProfileImageAvatar(
                    repository = profileImageRepository,
                    kind = profileImageKind,
                    profileId = message.speakerId,
                    displayName = message.speakerDisplayNameSnapshot,
                    size = 36.dp,
                    contentDescription = "Profile picture for ${message.speakerDisplayNameSnapshot}",
                    modifier = Modifier.testTag("message_avatar_${message.speakerType.name}_${message.speakerId}")
                )
            }
        }

        if (group.variants.size > 1) {
            val currentIndex = group.variants.indexOfFirst { it.messageId == message.messageId }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 4.dp, start = 8.dp, end = 8.dp)
            ) {
                Text(
                    text = "<",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable(enabled = mutationsEnabled) {
                        if (currentIndex > 0) {
                            onSwitchVariant(group.variants[currentIndex - 1].messageId)
                        }
                    }.padding(4.dp)
                )
                Text(
                    text = "${currentIndex + 1} / ${group.variants.size}",
                    style = MaterialTheme.typography.labelSmall
                )
                Text(
                    text = ">",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable(enabled = mutationsEnabled) {
                        if (currentIndex < group.variants.size - 1) {
                            onSwitchVariant(group.variants[currentIndex + 1].messageId)
                        }
                    }.padding(4.dp)
                )
            }
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete Message") },
            text = { Text("Are you sure you want to delete this message?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDelete(message.messageId)
                        showDeleteConfirm = false
                    },
                    colors = elsewhereDestructiveButtonColors()
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun EnsembleMessageBubble(
    group: MessageGroup,
    story: StoryResponse,
    profileImageRepository: ProfileImageRepository?,
    npcDossiers: List<NpcDossier>,
    scenarioNpcs: List<ScenarioNpc>,
    responsibleParticipantName: String?,
    mutationsEnabled: Boolean,
    onSwitchVariant: (String) -> Unit,
    onRegenerate: (String) -> Unit,
    onContinue: (String) -> Unit,
    onCopy: (String) -> Unit,
    onEdit: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onShowMetadata: (String) -> Unit,
    onSaveMemory: ((String) -> Unit)? = null
) {
    val message = group.primaryMessage
    var showMenu by remember { mutableStateOf(false) }
    var isEditing by remember { mutableStateOf(false) }
    val editableText = if (message.speakerType == SpeakerType.NARRATOR) {
        StoryResponseCodec.promptTranscript(message.content)
    } else StoryResponseCodec.readableTranscript(story)
    var editContent by remember(message.messageId, message.content) { mutableStateOf(editableText) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                responsibleParticipantName?.let { participant ->
                    Text(
                        text = "Sent by $participant",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                }
                if (message.editedAt != null) {
                    Text(
                        text = "(edited)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
            Box {
                IconButton(onClick = { showMenu = true }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "Message menu")
                }
                MessageMenu(
                    expanded = showMenu,
                    onDismiss = { showMenu = false },
                    onCopy = { onCopy(StoryResponseCodec.readableTranscript(story)) },
                    onEdit = { isEditing = true },
                    onDelete = { showDeleteConfirm = true },
                    onRegenerate = { onRegenerate(message.messageId) },
                    onContinue = { onContinue(message.messageId) },
                    onShowMetadata = { onShowMetadata(message.messageId) },
                    onSaveMemory = onSaveMemory?.let { action -> { action(message.messageId) } },
                    mutationsEnabled = mutationsEnabled
                )
            }
        }
        if (isEditing) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
            ) {
                Column(Modifier.padding(8.dp)) {
                    OutlinedTextField(
                        value = editContent,
                        onValueChange = { editContent = it },
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        colors = elsewhereTextFieldColors()
                    )
                    Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                        TextButton(onClick = {
                            isEditing = false
                            editContent = editableText
                        }) { Text("Cancel") }
                        TextButton(onClick = {
                            onEdit(message.messageId, editContent)
                            isEditing = false
                        }) { Text("Save") }
                    }
                }
            }
        } else {
            StorySegments(
                story = story,
                primaryCharacterId = message.speakerId,
                primaryCharacterName = message.speakerDisplayNameSnapshot,
                profileImageRepository = profileImageRepository,
                npcDossiers = npcDossiers,
                scenarioNpcs = scenarioNpcs,
                scenario = message.speakerType == SpeakerType.NARRATOR
            )
        }

        if (group.variants.size > 1) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 42.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                EnsembleVariantSelector(
                    group = group,
                    mutationsEnabled = mutationsEnabled,
                    onSwitchVariant = onSwitchVariant
                )
            }
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete Message") },
            text = { Text("Delete this complete narrated response?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDelete(message.messageId)
                        showDeleteConfirm = false
                    },
                    colors = elsewhereDestructiveButtonColors()
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun StorySegments(
    story: StoryResponse,
    primaryCharacterId: String?,
    primaryCharacterName: String,
    profileImageRepository: ProfileImageRepository?,
    npcDossiers: List<NpcDossier>,
    scenarioNpcs: List<ScenarioNpc> = emptyList(),
    scenario: Boolean = false
) {
    val semanticColors = LocalElsewhereSemanticColors.current
    story.segments.forEachIndexed { index, segment ->
        if (index > 0) Spacer(Modifier.height(8.dp))
        when (segment.type) {
            StorySegmentType.NARRATION -> Text(
                text = segment.content,
                style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 6.dp)
                    .testTag("story_narration_$index")
            )
            StorySegmentType.CHARACTER, StorySegmentType.NPC -> {
                val isPrimary = segment.type == StorySegmentType.CHARACTER
                val scenarioPortrait = if (scenario && !isPrimary) {
                    scenarioNpcs.singleOrNull {
                        it.npcId == segment.speakerId &&
                            it.name.trim().equals(segment.speakerName, ignoreCase = true)
                    }?.sourceCharacterId
                } else null
                val speakerId = when {
                    isPrimary -> primaryCharacterId
                    scenario -> scenarioPortrait
                    else -> NpcSpeakerPortraitResolver.resolveId(segment.speakerId, segment.speakerName, npcDossiers)
                }
                val speakerName = if (isPrimary) primaryCharacterName else segment.speakerName ?: "Supporting character"
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.Start) {
                    Text(
                        text = speakerName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 50.dp, bottom = 2.dp)
                    )
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                        ProfileImageAvatar(
                            repository = profileImageRepository,
                            kind = if (isPrimary || scenarioPortrait != null) ProfileImageKind.CHARACTER else ProfileImageKind.NPC,
                            profileId = speakerId,
                            displayName = speakerName,
                            size = 36.dp,
                            contentDescription = "Profile picture for $speakerName",
                            modifier = Modifier.testTag("story_speaker_${segment.type.name}_$index")
                        )
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(16.dp, 16.dp, 16.dp, 0.dp),
                            color = semanticColors.characterBubble,
                            tonalElevation = 1.dp,
                            modifier = Modifier.weight(1f, fill = false).testTag("story_message_bubble_$index")
                        ) {
                            MarkdownText(
                                markdown = segment.content,
                                color = semanticColors.onCharacterBubble,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EnsembleVariantSelector(
    group: MessageGroup,
    mutationsEnabled: Boolean,
    onSwitchVariant: (String) -> Unit
) {
    val currentIndex = group.variants.indexOfFirst { it.messageId == group.primaryMessage.messageId }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "<",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.clickable(enabled = mutationsEnabled && currentIndex > 0) {
                onSwitchVariant(group.variants[currentIndex - 1].messageId)
            }.padding(4.dp)
        )
        Text(text = "${currentIndex + 1} / ${group.variants.size}", style = MaterialTheme.typography.labelSmall)
        Text(
            text = ">",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.clickable(
                enabled = mutationsEnabled && currentIndex in 0 until group.variants.lastIndex
            ) {
                onSwitchVariant(group.variants[currentIndex + 1].messageId)
            }.padding(4.dp)
        )
    }
}

@Composable
private fun DraftImagePreview(
    attachment: MessageAttachmentEntity,
    file: File?,
    onRemove: () -> Unit
) {
    Box(Modifier.size(92.dp)) {
        LocalAttachmentImage(
            file = file,
            contentDescription = "Selected image",
            modifier = Modifier.fillMaxSize()
        )
        FilledIconButton(
            onClick = onRemove,
            modifier = Modifier.align(Alignment.TopEnd).size(28.dp)
        ) {
            Icon(Icons.Filled.Close, contentDescription = "Remove image", modifier = Modifier.size(16.dp))
        }
    }
}

@Composable
private fun LocalAttachmentImage(
    file: File?,
    contentDescription: String,
    modifier: Modifier = Modifier
) {
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, file?.absolutePath) {
        value = withContext(Dispatchers.IO) {
            file?.takeIf(File::isFile)?.let { imageFile ->
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(imageFile.absolutePath, bounds)
                var sample = 1
                while (bounds.outWidth / sample > 1600 || bounds.outHeight / sample > 1600) sample *= 2
                BitmapFactory.decodeFile(
                    imageFile.absolutePath,
                    BitmapFactory.Options().apply { inSampleSize = sample }
                )?.asImageBitmap()
            }
        }
    }
    val image = bitmap
    if (image == null) {
        Surface(modifier = modifier, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
            Box(contentAlignment = Alignment.Center) { Text("Image unavailable", style = MaterialTheme.typography.bodySmall) }
        }
    } else {
        Image(
            bitmap = image,
            contentDescription = contentDescription,
            modifier = modifier,
            contentScale = ContentScale.Crop
        )
    }
}

@Composable
fun MessageMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onRegenerate: (() -> Unit)?,
    onContinue: (() -> Unit)?,
    onShowMetadata: (() -> Unit)?,
    mutationsEnabled: Boolean = true,
    onSaveMemory: (() -> Unit)? = null,
    saveMemoryLabel: String = "Save as Story Memory",
    onInspectContext: (() -> Unit)? = null,
    onShareWithGroupMember: (() -> Unit)? = null
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss
    ) {
        DropdownMenuItem(
            text = { Text("Copy") },
            onClick = { onDismiss(); onCopy() }
        )
        if (onSaveMemory != null) {
            DropdownMenuItem(
                text = { Text(saveMemoryLabel) },
                onClick = { onDismiss(); onSaveMemory() },
                enabled = mutationsEnabled
            )
        }
        DropdownMenuItem(
            text = { Text("Edit") },
            onClick = { onDismiss(); onEdit() },
            enabled = mutationsEnabled
        )
        if (onRegenerate != null) {
            DropdownMenuItem(
                text = { Text("Regenerate") },
                onClick = { onDismiss(); onRegenerate() },
                enabled = mutationsEnabled
            )
        }
        if (onContinue != null) {
            DropdownMenuItem(
                text = { Text("Continue") },
                onClick = { onDismiss(); onContinue() },
                enabled = mutationsEnabled
            )
        }
        if (onInspectContext != null) {
            DropdownMenuItem(
                text = { Text("Inspect reply context") },
                onClick = { onDismiss(); onInspectContext() },
                enabled = mutationsEnabled
            )
        }
        if (onShowMetadata != null) {
            DropdownMenuItem(
                text = { Text("Generation Details") },
                onClick = { onDismiss(); onShowMetadata() }
            )
        }
        if (onShareWithGroupMember != null) {
            DropdownMenuItem(
                text = { Text("Share with group member…") },
                onClick = { onDismiss(); onShareWithGroupMember() },
                enabled = mutationsEnabled
            )
        }
        DropdownMenuItem(
            text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
            onClick = { onDismiss(); onDelete() },
            enabled = mutationsEnabled
        )
    }
}

@Composable
fun StreamingBubble(
    content: String,
    characterName: String,
    characterId: String? = null,
    profileImageRepository: ProfileImageRepository? = null,
    npcDossiers: List<NpcDossier> = emptyList(),
    scenarioNpcs: List<ScenarioNpc> = emptyList(),
    scenario: Boolean = false
) {
    val story = remember(content) { StoryResponseCodec.decode(content) }
    if (story != null) {
        Column(modifier = Modifier.fillMaxWidth()) {
            StorySegments(
                story = story,
                primaryCharacterId = characterId,
                primaryCharacterName = characterName,
                profileImageRepository = profileImageRepository,
                npcDossiers = npcDossiers,
                scenarioNpcs = scenarioNpcs,
                scenario = scenario
            )
            Text(
                text = "Generating…",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 50.dp, top = 4.dp)
            )
        }
        return
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start
    ) {
        Text(
            text = "$characterName (typing...)",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
        )
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            ProfileImageAvatar(
                repository = profileImageRepository,
                kind = ProfileImageKind.CHARACTER,
                profileId = characterId,
                displayName = characterName,
                size = 36.dp,
                contentDescription = "Profile picture for $characterName",
                modifier = Modifier.testTag("streaming_avatar_${characterId.orEmpty()}")
            )
            Spacer(Modifier.width(6.dp))
            Surface(
                shape = RoundedCornerShape(16.dp, 16.dp, 16.dp, 0.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                tonalElevation = 1.dp,
                modifier = Modifier.weight(1f, fill = false).testTag("streaming_message_bubble")
            ) {
                MarkdownText(
                    markdown = content,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }
    }
}
