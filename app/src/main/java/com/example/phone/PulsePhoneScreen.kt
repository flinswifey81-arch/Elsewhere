package com.example.phone

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import com.example.phonelab.PulseFeedPack
import com.example.phonelab.PulseImportStore
import com.example.ui.components.ResourceTextField
import com.example.ui.components.elsewhereCardBorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun PhoneNotice(text: String) {
    Text(text, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private data class PulseMenuItem(
    val post: StoryPhoneActions.FeedPost,
    val reply: StoryPhoneActions.FeedReply? = null
) {
    val text get() = reply?.text ?: post.text
    val generation get() = if (reply == null) post.generation else reply.generation
    val details get() = if (reply == null) post.details else reply.details
    val kind get() = reply?.kind ?: post.kind
}

@Composable
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
internal fun PhonePulse(
    target: StoryPhoneActions.Target, phone: StoryPhoneActions, model: PulseModelSettings?,
    provider: com.example.domain.provider.ModelProvider,
    campaignLinked: Boolean, initialLocation: Pair<String, String>? = null
) {
    val scope = rememberCoroutineScope()
    data class PublicPhotoViewer(val descriptions: List<String>, val page: Int, val images: List<ByteArray>)
    var publicPhotoViewer by remember(target) { mutableStateOf<PublicPhotoViewer?>(null) }
    fun openPublicPhotos(titles: List<String>, page: Int, images: List<ByteArray>) {
        publicPhotoViewer = PublicPhotoViewer(titles, page, images)
    }
    val context = LocalContext.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val pulseEngine = remember(provider) { PulseReplyEngine(provider) }
    var actionItem by remember { mutableStateOf<PulseMenuItem?>(null) }
    var messageAction by remember { mutableStateOf<String?>(null) }
    var feed by remember(target) { mutableStateOf<List<StoryPhoneActions.FeedPack>>(emptyList()) }
    var notice by remember { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var showImport by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var editingPlatform by remember(target) { mutableStateOf<Pair<String, StoryPhoneActions.FeedChannel>?>(null) }
    var reviseDefinition by remember { mutableStateOf<Pair<String, String>?>(null) }
    var showRefresh by remember { mutableStateOf(false) }
    var selectedEvent by remember { mutableStateOf<String?>(null) }
    var composeKind by remember(target) { mutableStateOf<String?>(null) }
    var parentPost by remember { mutableStateOf<StoryPhoneActions.FeedPost?>(null) }
    var saveSelection by remember { mutableStateOf<Pair<StoryPhoneActions.FeedPost, StoryPhoneActions.FeedReply?>?>(null) }
    var pasted by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<StoryPhoneActions.FeedPreview?>(null) }
    var includePosts by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var packId by rememberSaveable(initialLocation) { mutableStateOf(initialLocation?.first) }
    var channelId by rememberSaveable(initialLocation) { mutableStateOf(initialLocation?.second) }
    var feedView by rememberSaveable(initialLocation) { mutableStateOf(PulseFeedView.FOR_YOU) }
    var manageFollowing by remember { mutableStateOf(false) }
    var exportJson by remember { mutableStateOf<String?>(null) }
    val pack = feed.firstOrNull { it.id == packId } ?: feed.firstOrNull()
    val channel = pack?.channels?.firstOrNull { it.id == channelId } ?: pack?.channels?.firstOrNull()
    LaunchedEffect(target, revision) {
        attemptPhone { phone.feed(target) }.onSuccess { feed = it }
            .onFailure { notice = it.message ?: "The feed could not be opened." }
    }
    fun writePulse(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                attemptPhone { block() }.onSuccess { revision++ }.onFailure { notice = it.message ?: "Could not update this feed." }
            } finally { busy = false }
        }
    }
    fun previewFile(bytes: ByteArray) = scope.launch {
        attemptPhone { phone.previewFeedPack(target, bytes) }
            .onSuccess { preview = it; includePosts = false; showImport = false; notice = null }
            .onFailure { notice = it.message ?: "The Feed Pack could not be read." }
    }
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            attemptPhone {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use {
                        it.readNBytes(PulseFeedPack.MAX_BYTES + 1)
                    } ?: error("Could not open the selected file.")
                }
            }.onSuccess { previewFile(it) }.onFailure { notice = it.message ?: "Could not read the selected file." }
        }
    }
    val exportDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val json = exportJson
        exportJson = null
        if (uri != null && json != null) scope.launch {
            attemptPhone {
                withContext(Dispatchers.IO) {
                    val output = context.contentResolver.openOutputStream(uri, "wt")
                        ?: error("Could not open the selected export location.")
                    output.bufferedWriter(Charsets.UTF_8).use { it.write(json) }
                }
            }.onSuccess {
                showImport = false
                reviseDefinition = null
                notice = "Feed Pack definition exported."
            }.onFailure { notice = it.message ?: "The Feed Pack could not be exported." }
        }
    }
    fun loadDefinition(selected: StoryPhoneActions.FeedPack, use: (String) -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                attemptPhone { phone.exportFeedPack(target, selected.id) }
                    .onSuccess { notice = null; use(it) }
                    .onFailure { notice = it.message ?: "The Feed Pack could not be opened." }
            } finally {
                busy = false
            }
        }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("phone_pulse_feeds"),
        contentPadding = PaddingValues(start = 12.dp, top = 10.dp, end = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item(key = "pulse-masthead") {
            PulseMasthead(pack, channel, campaignLinked) {
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                    if (channel != null && pack != null) {
                        TextButton(enabled = !busy, onClick = { notice = null; editingPlatform = pack.id to channel },
                            modifier = Modifier.testTag("pulse_customize_platform")) { Text("Customize platform") }
                        FilledTonalButton(enabled = !busy, onClick = { notice = null; composeKind = "post" },
                            modifier = Modifier.testTag("pulse_new_post")) { Text("Post") }
                        TextButton(enabled = !busy, onClick = { notice = null; composeKind = "share" },
                            modifier = Modifier.testTag("pulse_share_story")) { Text("Share publicly") }
                    }
                    if (pack == null) FilledTonalButton(enabled = !busy, onClick = {
                        writePulse { packId = phone.createDefaultFeed(target); channelId = null }
                    }, modifier = Modifier.testTag("pulse_create_feed")) { Text("Start a feed") }
                    TextButton(onClick = { notice = null; showImport = true; reviseDefinition = null }) { Text("Feed Packs") }
                    if (model != null) TextButton(enabled = !busy, onClick = { showSettings = true }) { Text("Pulse settings") }
                    if (model != null && channel?.publicEvents?.isNotEmpty() == true && channel.canGenerate) {
                        TextButton(onClick = { selectedEvent = null; showRefresh = true }, modifier = Modifier.testTag("pulse_refresh")) {
                            Text("Generate feed preview")
                        }
                    }
                }
            }
        }
        if (notice != null) item { PhoneNotice(notice.orEmpty()) }
        if (pack == null) item { PhoneNotice("Start a feed here or import a Feed Pack for custom platforms and accounts.") }
        if (feed.size > 1) item(key = "pulse-packs") {
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                feed.forEach { option ->
                    FilterChip(selected = option.id == pack?.id, onClick = { packId = option.id; channelId = null },
                        label = { Text(option.name) })
                }
            }
        }
        pack?.let { selected ->
            if (selected.channels.size > 1) item(key = "pulse-channels") {
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    selected.channels.forEach { option ->
                        FilterChip(selected = option.id == channel?.id, onClick = { channelId = option.id },
                            label = { Text(option.name) })
                    }
                }
            }
        }
        channel?.let { selected ->
            item(key = "pulse-tabs") { PulseFeedTabs(feedView) { feedView = it } }
            if (feedView == PulseFeedView.FOLLOWING) item {
                OutlinedButton(onClick = { manageFollowing = true }, enabled = selected.accounts.isNotEmpty(),
                    modifier = Modifier.testTag("pulse_manage_following")) { Text("Manage follows") }
            }
            val visible = selected.postsFor(feedView)
            if (visible.isEmpty()) item {
                PhoneNotice(when (feedView) {
                    PulseFeedView.FOR_YOU -> "No posts in this feed yet."
                    PulseFeedView.FOLLOWING -> "No posts from accounts you follow on this platform."
                    PulseFeedView.TRENDING -> "No posts have likes or replies on this platform yet."
                })
            }
            items(visible, key = { "post:${pack?.id}:${selected.id}:${it.id}" }) { post ->
                Card(Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(if (selected.style == "photo_feed") 26.dp else 20.dp),
                    colors = CardDefaults.cardColors(containerColor = if (selected.style == "bulletin")
                        MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh),
                    border = elsewhereCardBorder()) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        PulseMessageHeader(post.byline, PulseMenuItem(post), busy,
                            model != null && selected.publicEvents.any { it.id == post.generation?.eventId },
                            onCopy = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(it)) },
                            onAction = { item, action ->
                                if (action == "save") saveSelection = item.post to item.reply
                                else { actionItem = item; messageAction = action }
                            })
                        if (selected.style == "bulletin") {
                            Text(if (post.kind == "announcement") "Notice" else "Public update",
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                        }
                        if (selected.style == "forum") {
                            Text("Discussion · ${post.replies.size} replies", style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.secondary)
                        }
                        if (post.kind == "rumor") Text("Rumor · unverified", color = MaterialTheme.colorScheme.tertiary)
                        val feedId = checkNotNull(pack).id
                        if (selected.style == "photo_feed") PulsePostPhotos(post.photoCount, true, ::openPublicPhotos) {
                            phone.readPulsePhotos(target, feedId, selected.id, post.id)
                        }
                        if (post.text.isNotBlank()) Text(post.text,
                            style = if (selected.style == "bulletin") MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                            fontWeight = if (selected.style == "bulletin") FontWeight.Medium else null)
                        if (selected.style != "photo_feed") PulsePostPhotos(post.photoCount, false, ::openPublicPhotos) {
                            phone.readPulsePhotos(target, feedId, selected.id, post.id)
                        }
                        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            TextButton(enabled = !busy, onClick = {
                                writePulse { phone.togglePulseLike(target, checkNotNull(pack).id, selected.id, post.id) }
                            }) { Text(if (post.liked) "Unlike · ${post.likes}" else if (post.likes > 0) "Like · ${post.likes}" else "Like") }
                            TextButton(enabled = !busy, onClick = { notice = null; parentPost = post; composeKind = "reply" }) {
                                PulseReplyGlyph()
                                Spacer(Modifier.width(4.dp))
                                Text("Reply")
                            }
                            TextButton(enabled = !busy && post.text.isNotBlank(), onClick = { saveSelection = post to null },
                                modifier = Modifier.testTag("pulse_add_to_story_${post.id}")) { Text("Add to Story") }
                            if (post.sharedEvent && model != null && selected.canGenerate) {
                                TextButton(enabled = !busy, onClick = { selectedEvent = post.id; showRefresh = true }) {
                                    Text("Generate reactions")
                                }
                            }
                        }
                        post.replies.forEach { reply ->
                            Surface(
                                modifier = Modifier.fillMaxWidth().padding(start = 13.dp),
                                shape = RoundedCornerShape(15.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow
                            ) {
                                Column(Modifier.padding(start = 10.dp, end = 3.dp, bottom = 8.dp)) {
                                    PulseMessageHeader(reply.byline, PulseMenuItem(post, reply), busy,
                                        model != null && selected.publicEvents.any { it.id == reply.generation?.eventId },
                                        onCopy = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(it)) },
                                        onAction = { item, action ->
                                            if (action == "save") saveSelection = item.post to item.reply
                                            else { actionItem = item; messageAction = action }
                                        })
                                    if (reply.kind == "rumor") Text("Rumor · unverified", color = MaterialTheme.colorScheme.tertiary)
                                    Text(reply.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(end = 7.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (manageFollowing && pack != null && channel != null) {
        AlertDialog(onDismissRequest = { if (!busy) manageFollowing = false },
            title = { Text("Follow accounts") },
            text = {
                Column(Modifier.heightIn(max = 310.dp).verticalScroll(rememberScrollState())) {
                    channel.accounts.forEach { account ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(end = 6.dp)) {
                                PulseAccountLabel(account.byline, compact = true)
                                account.publicBio?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            }
                            Switch(checked = account.following, enabled = !busy,
                                onCheckedChange = { following ->
                                    writePulse { phone.setPulseFollowing(target, pack.id, channel.id, account.id, following) }
                                }, modifier = Modifier.testTag("pulse_follow_${account.id}"))
                        }
                    }
                }
            },
            confirmButton = { TextButton(enabled = !busy, onClick = { manageFollowing = false }) { Text("Done") } })
    }
    if (showSettings && model != null) PulseSettingsDialog(model, provider) { showSettings = false }
    editingPlatform?.let { (feedId, original) ->
        PulsePlatformDialog(original, campaignLinked, busy, notice, onClose = { editingPlatform = null }) { branding ->
            writePulse {
                phone.editPulsePlatform(target, feedId, original.id, branding, original.branding)
                editingPlatform = null
                notice = "Platform updated without changing its history."
            }
        }
    }
    actionItem?.let { item ->
        val action = messageAction.orEmpty()
        val close = { actionItem = null; messageAction = null }
        when (action) {
            "details" -> AlertDialog(onDismissRequest = close, title = { Text("Generation Details") }, text = {
                Column(Modifier.heightIn(max = 350.dp).verticalScroll(rememberScrollState())) {
                    if (item.kind == "persona") Text("Written by your Persona. No model request.")
                    else if (item.details.isEmpty()) Text("Generation details weren’t recorded for this message.")
                    else item.details.forEach { (label, value) -> Text("$label: $value") }
                }
            }, confirmButton = { TextButton(onClick = close) { Text("Done") } })
            "edit" -> PulseEditMessageDialog(item, busy, close) { value ->
                writePulse {
                    phone.editPulseMessage(target, checkNotNull(pack).id, checkNotNull(channel).id,
                        item.post.id, item.reply?.id, item.text, value)
                    close()
                }
            }
            "delete" -> AlertDialog(onDismissRequest = { if (!busy) close() }, title = { Text("Delete Message") },
                text = { Text(if (item.reply == null)
                    "Remove this post and its replies from this feed? Anything separately saved to Story memory stays there."
                    else "Remove this reply from the feed? Anything separately saved to Story memory stays there.") },
                confirmButton = { TextButton(enabled = !busy, onClick = {
                    writePulse {
                        phone.editPulseMessage(target, checkNotNull(pack).id, checkNotNull(channel).id,
                            item.post.id, item.reply?.id, item.text, null)
                        close()
                    }
                }) { Text("Delete") } },
                dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("Cancel") } })
            "regenerate", "continue" -> {
                var staged by remember(item, action) { mutableStateOf<Pair<StoryPhoneActions.PendingPulse, PulseReplyEngine.Request>?>(null) }
                var generationError by remember(item, action) { mutableStateOf<String?>(null) }
                suspend fun compile(): Pair<StoryPhoneActions.PendingPulse, PulseReplyEngine.Request> {
                    val engineSettings = checkNotNull(model).getControls()
                    val pending = phone.preparePulseFromMessage(target, checkNotNull(pack).id,
                        checkNotNull(channel).id, checkNotNull(item.generation))
                    return pending to pulseEngine.prepare(engineSettings, pending.request,
                        continueFrom = item.text.takeIf { action == "continue" })
                }
                fun launchHistory(block: suspend () -> Unit) {
                    if (busy) return
                    busy = true
                    generationError = null
                    scope.launch {
                        try { attemptPhone { block() }.onFailure { generationError = it.message ?: "Pulse couldn’t generate this reply." } }
                        finally { busy = false }
                    }
                }
                AlertDialog(onDismissRequest = { if (!busy) close() },
                    title = { Text(if (action == "continue") "Continue" else "Regenerate") },
                    text = {
                        Column(Modifier.heightIn(max = 365.dp).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(if (action == "continue")
                                "Generate one new public follow-up with the Pulse model? This may use OpenRouter credits."
                                else "Replace this AI message if a new reaction is generated successfully? This may use OpenRouter credits.")
                            val request = staged?.second
                            if (request == null) TextButton(enabled = !busy && model != null && item.generation != null,
                                onClick = { launchHistory { staged = compile() } }) { Text("Inspect context") }
                            else PulseRequestInspector(request)
                            generationError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        }
                    },
                    confirmButton = { TextButton(enabled = !busy && model != null && item.generation != null, onClick = {
                        launchHistory {
                            val (pending, request) = staged ?: compile()
                            val result = pulseEngine.generatePrepared(request)
                            if (action == "continue") phone.publishPulse(pending, result.posts, result.details)
                            else phone.editPulseMessage(target, checkNotNull(pack).id, checkNotNull(channel).id,
                                item.post.id, item.reply?.id, item.text, result.posts.single().text,
                                result.details + if (item.kind == "rumor" || result.posts.single().kind == "rumor")
                                    mapOf("_rumor" to "true") else emptyMap(), expectedRevision = pending.revision)
                            revision++
                            close()
                        }
                    }) { Text(if (action == "continue") "Continue" else "Regenerate") } },
                    dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("Cancel") } })
            }
        }
    }
    if (showRefresh && model != null && pack != null && channel != null) {
        PulseRefreshDialog(target, pack, channel, phone, model, provider, campaignLinked, selectedEvent,
            onClose = { showRefresh = false },
            onPublished = { added ->
                showRefresh = false
                revision++
                notice = if (added == 0) "Those posts are already in this feed." else "Added $added reactions to this feed."
            })
    }
    if (composeKind != null && pack != null && channel != null) {
        val kind = checkNotNull(composeKind)
        val replyTo = parentPost
        key(target, pack.id, channel.id, replyTo?.id) {
            val openingRevision = remember { phone.draftRevision() }
            PulsePersonaComposer(kind, busy, notice, onClose = { composeKind = null; parentPost = null }) { message, reactToIt, photos ->
                writePulse {
                    if (kind == "reply") phone.replyAsPersona(target, pack.id, channel.id, checkNotNull(replyTo).id,
                        message, expectedRevision = openingRevision)
                    else phone.postAsPersona(target, pack.id, channel.id, message, reactToIt, photos,
                        expectedRevision = openingRevision)
                    composeKind = null
                    parentPost = null
                    notice = if (kind == "share") "Shared publicly in this feed." else if (kind == "reply") "Reply posted." else "Posted as your Persona."
                }
            }
        }
    }
    saveSelection?.let { (post, reply) ->
        AlertDialog(
            onDismissRequest = { if (!busy) saveSelection = null },
            title = { Text("Add to Story") },
            text = {
                Column(Modifier.heightIn(max = 310.dp).verticalScroll(rememberScrollState())) {
                    Text(reply?.text ?: post.text)
                    Spacer(Modifier.height(8.dp))
                    Text(if ((reply?.kind ?: post.kind) == "rumor")
                        "This is saved to this Story as an unverified public rumor, not a fact."
                    else "This Story can refer to this public post or reply. It won't change World Canon.")
                }
            },
            confirmButton = { TextButton(enabled = !busy && pack != null && channel != null, onClick = {
                writePulse {
                    phone.savePulseToStory(target, checkNotNull(pack).id, checkNotNull(channel).id, post.id, reply?.id)
                    saveSelection = null
                    notice = "Saved to this Story's memory."
                }
            }) { Text("Save to Story") } },
            dismissButton = { TextButton(enabled = !busy, onClick = { saveSelection = null }) { Text("Cancel") } }
        )
    }
    if (showImport) AlertDialog(
        onDismissRequest = { showImport = false; reviseDefinition = null },
        title = { Text("World Pulse Feed Packs") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { documents.launch(arrayOf("application/json", "text/json", "text/plain")) }) {
                    Text("Choose JSON file")
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = !busy && reviseDefinition == null, onClick = { pasted = StoryPhoneActions.customFeedExample }) {
                        Text("Start from example")
                    }
                    if (pack != null) {
                        TextButton(enabled = !busy, onClick = { loadDefinition(pack) { pasted = it; reviseDefinition = null } }) {
                            Text("Edit a copy")
                        }
                        TextButton(enabled = !busy, onClick = { loadDefinition(pack) { pasted = it; reviseDefinition = pack.id to it } },
                            modifier = Modifier.testTag("pulse_revise_pack")) { Text("Revise in place") }
                        TextButton(enabled = !busy, onClick = {
                            loadDefinition(pack) {
                                exportJson = it
                                exportDocument.launch("world-pulse.feed-pack.json")
                            }
                        }) { Text("Export selected definition") }
                    }
                }
                Text(if (reviseDefinition == null) "Import a separate Feed Pack. Export includes authored public material."
                    else "Keep existing platform and account IDs and leave starter history unchanged. This revises the selected pack without replacing its history.")
                ResourceTextField(pasted, { pasted = it }, "Feed Pack JSON", maxLength = PulseFeedPack.MAX_BYTES)
                notice?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = pasted.isNotBlank() && pasted.length <= PulseFeedPack.MAX_BYTES,
                onClick = { previewFile(pasted.toByteArray(Charsets.UTF_8)) }) { Text("Review JSON") }
        },
        dismissButton = { TextButton(onClick = { showImport = false; reviseDefinition = null }) { Text("Cancel") } }
    )
    preview?.let { reviewed ->
        val counts = reviewed.content
        AlertDialog(
            onDismissRequest = { if (!busy) { preview = null; reviseDefinition = null } },
            title = { Text("Review ${counts.name}") },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${counts.platforms} platforms · ${counts.accounts} accounts")
                Text(when {
                    reviseDefinition != null && campaignLinked -> "Revise this pack’s World platform definitions in place. Established posts, follows and playthroughs stay separate."
                    reviseDefinition != null -> "Revise this Story’s pack in place. Established posts and follows stay."
                    campaignLinked -> "Platform definitions go to this World. Starter posts go only to this playthrough."
                    else -> "Platform definitions and starter posts stay in this Story."
                })
                var showPublicSource by remember(reviewed) { mutableStateOf(false) }
                TextButton(onClick = { showPublicSource = !showPublicSource }) {
                    Text(if (showPublicSource) "Hide public JSON" else "Review public JSON")
                }
                if (showPublicSource) {
                    PulsePackSourceReview(counts.definitionForReview())
                }
                if (reviseDefinition == null && counts.starterForReview() != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = includePosts, enabled = !busy, onCheckedChange = { includePosts = it })
                    Text("Also import the starter feed (${counts.posts} posts, ${counts.replies} replies)")
                }
                notice?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            } },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    val revisionTarget = reviseDefinition
                    try {
                        attemptPhone {
                            if (revisionTarget != null) {
                                phone.reviseReviewedPack(reviewed, revisionTarget.first, revisionTarget.second)
                                null
                            } else phone.importReviewedPack(reviewed, includePosts)
                        }.onSuccess { receipt ->
                            preview = null
                            pasted = ""
                            reviseDefinition = null
                            if (revisionTarget != null) {
                                packId = revisionTarget.first
                                notice = "Feed Pack revised in place."
                            } else if (receipt != null) {
                                packId = receipt.starterId ?: receipt.templateId
                                channelId = null
                                notice = if (receipt.addedTemplate || receipt.addedStarter) "Feed Pack imported." else "This Feed Pack is already here."
                            }
                            revision++
                        }.onFailure { notice = it.message ?: "The Feed Pack could not be saved." }
                    } finally { busy = false }
                }
            }) { Text(if (reviseDefinition == null) "Import here" else "Save revision") } },
            dismissButton = { TextButton(onClick = { preview = null; reviseDefinition = null }, enabled = !busy) { Text("Cancel") } }
        )
    }
    publicPhotoViewer?.let { photo ->
        PhoneGalleryViewer(photo.descriptions, photo.page, read = { photo.images.getOrNull(it) }) {
            publicPhotoViewer = null
        }
    }

}

@Composable
private fun PulsePersonaComposer(
    kind: String, busy: Boolean, error: String?, onClose: () -> Unit, onSubmit: (String, Boolean, List<ByteArray>) -> Unit
) {
    val context = LocalContext.current
    val coroutine = rememberCoroutineScope()
    var photos by remember(kind) { mutableStateOf<List<ByteArray>>(emptyList()) }
    var pickerBusy by remember { mutableStateOf(false) }
    var photoError by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(PulseImportStore.MAX_POST_PHOTOS)) { uris ->
        if (uris.isNotEmpty()) coroutine.launch {
            pickerBusy = true
            photoError = null
            try {
                require(photos.size + uris.size <= PulseImportStore.MAX_POST_PHOTOS) {
                    "A public post can have at most ${PulseImportStore.MAX_POST_PHOTOS} photos. No photos were added."
                }
                val copies = uris.map { CharacterPhotoBank.prepareJpeg(context, it) }
                photos = photos + copies
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                photoError = if (photos.size + uris.size > PulseImportStore.MAX_POST_PHOTOS)
                    "A public post can have at most ${PulseImportStore.MAX_POST_PHOTOS} photos. No photos were added."
                else "Couldn't read all the selected photos. No photos were added."
            } finally { pickerBusy = false }
        }
    }
    var draft by rememberSaveable(kind) { mutableStateOf("") }
    var publicForReactions by rememberSaveable(kind) { mutableStateOf(kind == "share") }
    val limit = if (kind == "reply") 1000 else if (publicForReactions) 1600 else 2400
    val hasContent = draft.isNotBlank() || (!publicForReactions && kind != "reply" && photos.isNotEmpty())
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text(when (kind) { "share" -> "Share publicly"; "reply" -> "Reply as your Persona"; else -> "Post as your Persona" }) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (kind == "share") Text("Write only what people in the Story are allowed to know. Nothing is copied from the RP.")
                ResourceTextField(draft, { draft = it }, "Public text", maxLength = limit, enabled = !busy)
                if (kind == "post") Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = publicForReactions, onCheckedChange = { publicForReactions = it }, enabled = !busy)
                    Text("Allow me to generate reactions to this post later")
                }
                if (kind != "reply") {
                    OutlinedButton(enabled = !busy && !pickerBusy && photos.size < PulseImportStore.MAX_POST_PHOTOS,
                        onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        modifier = Modifier.testTag("pulse_pick_public_photos")) {
                        Text("Add public photos · ${photos.size}/${PulseImportStore.MAX_POST_PHOTOS}")
                    }
                    photos.forEachIndexed { index, bytes ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            PhonePhotoView(bytes, "Photo selected for public post ${index + 1}", Modifier.size(64.dp))
                            TextButton(enabled = !busy && !pickerBusy,
                                onClick = { photos = photos.filterIndexed { i, _ -> i != index } }) { Text("Remove photo ${index + 1}") }
                        }
                    }
                    if (photos.isNotEmpty()) Text("These copies will be visible to everyone in this fictional feed. The model never receives the images.")
                }
                photoError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Text("Posting does not make a model request.")
            }
        },
        confirmButton = { TextButton(enabled = !busy && !pickerBusy && hasContent && draft.length <= limit,
            onClick = { onSubmit(draft, publicForReactions, photos) }) { Text(if (kind == "reply") "Post reply" else "Publish post") } },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("Cancel") } }
    )
}

@Composable
private fun PulseMessageHeader(
    title: String, item: PulseMenuItem, busy: Boolean, canGenerate: Boolean,
    onCopy: (String) -> Unit, onAction: (PulseMenuItem, String) -> Unit
) {
    var show by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { PulseAccountLabel(title, compact = item.reply != null) }
        Box {
            IconButton(onClick = { show = true }, modifier = Modifier.size(48.dp).testTag(
                "pulse_menu_${item.reply?.id ?: item.post.id}"
            )) { Icon(Icons.Default.MoreVert, "Message options") }
            com.example.ui.screens.MessageMenu(
                expanded = show, onDismiss = { show = false },
                onCopy = { onCopy(item.text) }, onEdit = { onAction(item, "edit") },
                onDelete = { onAction(item, "delete") },
                onRegenerate = if (canGenerate && item.generation != null) ({ onAction(item, "regenerate") }) else null,
                onContinue = if (canGenerate && item.generation != null) ({ onAction(item, "continue") }) else null,
                onShowMetadata = { onAction(item, "details") },
                mutationsEnabled = !busy,
                onSaveMemory = if (item.text.isNotBlank()) ({ onAction(item, "save") }) else null
            )
        }
    }
}

@Composable
private fun PulseEditMessageDialog(
    item: PulseMenuItem, busy: Boolean, close: () -> Unit, onSave: (String) -> Unit
) {
    var draft by rememberSaveable(item.post.id, item.reply?.id) { mutableStateOf(item.text) }
    val limit = if (item.reply != null) 1200 else if (item.post.sharedEvent) 1600 else 2400
    val acceptsEmpty = item.reply == null && !item.post.sharedEvent && item.post.photoCount > 0
    AlertDialog(onDismissRequest = { if (!busy) close() }, title = { Text("Edit Message") },
        text = { ResourceTextField(draft, { draft = it }, "Message text", maxLength = limit, enabled = !busy) },
        confirmButton = { TextButton(enabled = !busy && (draft.isNotBlank() || acceptsEmpty) && draft.length <= limit, onClick = { onSave(draft) }) { Text("Save") } },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("Cancel") } })
}
