package com.example.phone

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.phonelab.systems.PhoneStore
import com.example.ui.screens.MessageMenu
import java.io.File
import java.util.Date
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class PhoneGroupContactUi(val id: String, val name: String, val portrait: File? = null)
internal data class PhoneGroupUi(
    val id: String,
    val name: String,
    val members: List<PhoneGroupContactUi>,
    val portrait: File? = null,
    val wallpaper: File? = null,
    val latestPreview: String? = null,
    val latestSequence: Long? = null,
    val unread: Boolean = false
)
internal data class PhoneGroupMessageUi(
    val id: String,
    val sender: PhoneGroupContactUi,
    val fromPersona: Boolean,
    val text: String,
    val timestamp: Long,
    val attachmentCount: Int = 0,
    val canReplay: Boolean = false,
    val hasGenerationDetails: Boolean = !fromPersona,
    val canRetry: Boolean = false
)

/** The host owns chronology, context inspection, reviewed Story sharing and all durable mutations. */
internal data class PhoneGroupThreadActions(
    val loadOlder: suspend () -> Unit,
    val send: suspend (text: String, photos: List<ByteArray>, speakerId: String?) -> Unit,
    val replay: suspend (messageId: String, continuation: Boolean) -> Unit,
    val edit: suspend (messageId: String, text: String) -> Unit,
    val delete: suspend (messageId: String) -> Unit,
    val attachments: suspend (messageId: String) -> List<ByteArray>,
    val loadDraft: suspend () -> PhoneGroupDraftUi,
    val saveDraft: suspend (PhoneGroupDraftUi) -> Unit,
    val saveGalleryPhotos: suspend (List<ByteArray>) -> Unit,
    val chooseGallery: () -> Unit,
    val inspect: (speakerId: String?, messageId: String?, draft: PhoneGroupDraftUi) -> Unit,
    val generationDetails: (messageId: String) -> Unit,
    val addToStory: (messageId: String) -> Unit,
    val manage: () -> Unit,
    val setPortrait: suspend (ByteArray?) -> Unit,
    val setWallpaper: suspend (ByteArray?) -> Unit,
    val retry: (suspend (messageId: String, speakerId: String?) -> Unit)? = null,
    val shareEarlier: ((messageId: String) -> Unit)? = null
)

/** Outgoing Persona row is already stored; generation failed and is retried from that row. */
internal class PhoneGroupDeliveryFailure(message: String) : IllegalStateException(message)

private const val GROUP_TITLE_LIMIT = 80

@Composable
internal fun PhoneGroupInboxRow(group: PhoneGroupUi, onOpen: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(18.dp)) {
        Row(
            Modifier.fillMaxWidth().testTag("phone_group_inbox_${group.id}")
                .clickable(role = Role.Button, onClickLabel = "Open ${group.name}", onClick = onOpen)
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            GroupAvatar(group.name, group.portrait)
            Column(Modifier.weight(1f)) {
                Text(group.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(group.latestPreview ?: group.members.joinToString(", ") { it.name }.ifBlank { "Group conversation" },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (group.unread) Badge { Text("Unread") }
        }
    }
}

@Composable
internal fun PhoneGroupEditorDialog(
    group: PhoneGroupUi?,
    contacts: List<PhoneGroupContactUi>,
    onDismiss: () -> Unit,
    onSave: suspend (String, Set<String>) -> Unit
) {
    var title by rememberSaveable(group?.id) { mutableStateOf(group?.name.orEmpty()) }
    var selected by rememberSaveable(group?.id) { mutableStateOf(ArrayList(group?.members.orEmpty().map { it.id })) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val choices = (contacts + group?.members.orEmpty()).distinctBy { it.id }
    val available = contacts.mapTo(hashSetOf()) { it.id }
    PhoneEditorOverlay(
        modifier = Modifier.testTag("phone_group_editor"),
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(if (group == null) "New group" else "Manage group") },
        text = {
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedTextField(title, { if (it.length <= GROUP_TITLE_LIMIT) title = it },
                    enabled = !saving, singleLine = true, label = { Text("Group name") },
                    modifier = Modifier.fillMaxWidth().testTag("phone_group_name"))
                Text(if (group == null) "Choose at least two contacts." else
                    "Changes apply to future messages. New members don’t see earlier messages.",
                    style = MaterialTheme.typography.bodySmall)
                if (choices.isEmpty()) Text("No eligible contacts in this Story.")
                choices.forEach { contact ->
                    val checked = contact.id in selected
                    val canToggle = !saving && (contact.id in available || checked)
                    Row(Modifier.fillMaxWidth().testTag("phone_group_contact_${contact.id}"),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Checkbox(checked, { enabled ->
                            selected = ArrayList(if (enabled) selected + contact.id else selected - contact.id)
                        }, enabled = canToggle, modifier = Modifier.testTag("phone_group_select_${contact.id}"))
                        GroupAvatar(contact.name, contact.portrait, 32.dp)
                        Text(contact.name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                error?.let { GroupError(it) }
            }
        },
        confirmButton = {
            TextButton(enabled = !saving && title.isNotBlank() && (group != null || selected.size >= 2),
                modifier = Modifier.testTag("phone_group_save"),
                onClick = {
                    saving = true
                    error = null
                    scope.launch {
                        try {
                            onSave(title.trim(), selected.toSet())
                            onDismiss()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.message ?: "The group could not be saved."
                        } finally {
                            saving = false
                        }
                    }
                }) { Text(if (group == null) "Create group" else "Save group") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) { Text("Cancel") } }
    )
}

@Composable
internal fun PhoneGroupConversation(
    group: PhoneGroupUi,
    messages: List<PhoneGroupMessageUi>,
    hasOlder: Boolean,
    actions: PhoneGroupThreadActions,
    sharedPhotos: List<ByteArray>? = null,
    onSharedPhotosAccepted: () -> Unit = {}
): Unit = key(group.id) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentActions by rememberUpdatedState(actions)
    val consumedShare by rememberUpdatedState(onSharedPhotosAccepted)
    val writeLock = remember { Mutex() }
    val draftWriteRevision = remember { AtomicLong() }
    var draft by remember { mutableStateOf(PhoneGroupDraftUi()) }
    var draftLoaded by remember { mutableStateOf(false) }
    var draftError by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf<String?>(null) }
    var memberId by rememberSaveable { mutableStateOf<String?>(null) }
    var speakerPicker by remember { mutableStateOf(false) }
    var conversationOptions by remember { mutableStateOf(false) }
    var openMenu by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<PhoneGroupMessageUi?>(null) }
    var deleting by remember { mutableStateOf<PhoneGroupMessageUi?>(null) }
    data class Viewer(val index: Int, val images: List<ByteArray>)
    var viewer by remember { mutableStateOf<Viewer?>(null) }
    val selected = group.members.firstOrNull { it.id == memberId }

    suspend fun saveDraft(next: PhoneGroupDraftUi, revision: Long? = null): Boolean =
        withContext(NonCancellable) {
            writeLock.withLock {
                if (revision != null && draftWriteRevision.get() != revision) return@withLock false
                currentActions.saveDraft(next)
                true
            }
        }
    fun runWork(label: String, block: suspend () -> Unit) {
        if (working != null) return
        working = label
        notice = null
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { notice = e.message ?: "$label failed." }
            finally { working = null }
        }
    }
    fun writeDraft(next: PhoneGroupDraftUi) {
        draft = next
        val revision = draftWriteRevision.incrementAndGet()
        // Enqueue before navigating away, but collapse stale queued keystrokes.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try { if (saveDraft(next, revision) && draftWriteRevision.get() == revision) draftError = null }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (draftWriteRevision.get() == revision) draftError = e.message ?: "This group draft could not be saved."
            }
        }
    }
    fun appendPhotos(photos: List<ByteArray>) {
        require(draft.images.size + photos.size <= PhoneStore.MAX_ATTACHMENTS) {
            "A text can have up to four photos. Remove a photo or choose fewer."
        }
        writeDraft(draft.copy(images = draft.images + photos))
    }
    LaunchedEffect(group.id) {
        try { draft = currentActions.loadDraft(); draftLoaded = true }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { notice = e.message ?: "This group draft could not be reopened." }
    }
    LaunchedEffect(sharedPhotos, draftLoaded) {
        if (sharedPhotos != null && draftLoaded) {
            try { appendPhotos(sharedPhotos) }
            catch (e: Exception) { notice = e.message ?: "These Gallery photos could not be attached." }
            finally { consumedShare() }
        }
    }
    val photos = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(PhoneStore.MAX_ATTACHMENTS)
    ) { uris ->
        if (uris.isNotEmpty() && draftLoaded) runWork("Adding photos") {
            require(draft.images.size + uris.size <= PhoneStore.MAX_ATTACHMENTS) {
                "A text can have up to four photos. Remove a photo or choose fewer."
            }
            appendPhotos(uris.map { CharacterPhotoBank.prepareJpeg(context, it) })
        }
    }
    val portrait = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) runWork("Saving group portrait") {
            currentActions.setPortrait(CharacterPhotoBank.prepareJpeg(context, uri))
        }
    }
    val wallpaper = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) runWork("Saving group wallpaper") {
            currentActions.setWallpaper(CharacterPhotoBank.prepareJpeg(context, uri))
        }
    }
    fun send() {
        val snapshot = draft
        runWork(if (selected == null) "Sending" else "${selected.name} is replying") {
            draftWriteRevision.incrementAndGet()
            saveDraft(snapshot)
            try {
                currentActions.send(snapshot.text, snapshot.images, selected?.id)
            } catch (failure: PhoneGroupDeliveryFailure) {
                draft = PhoneGroupDraftUi()
                saveDraft(draft)
                throw failure
            }
            draft = PhoneGroupDraftUi()
            saveDraft(draft)
            draftError = null
        }
    }

    Box(Modifier.fillMaxSize().testTag("phone_group_thread")) {
        group.wallpaper?.let { PhoneLocalImage(it, Modifier.matchParentSize(), it.lastModified()) }
        Column(Modifier.fillMaxSize().imePadding()) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = .95f)) {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GroupAvatar(group.name, group.portrait)
                    Column(Modifier.weight(1f)) {
                        Text(group.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(group.members.joinToString(", ") { it.name }.ifBlank { "No active participants" },
                            maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                    }
                    Box {
                        IconButton(onClick = { conversationOptions = true }, enabled = working == null,
                            modifier = Modifier.testTag("phone_group_options")) {
                            Icon(Icons.Filled.MoreVert, "Group options")
                        }
                        DropdownMenu(conversationOptions, { conversationOptions = false }) {
                            fun option(action: () -> Unit): () -> Unit = { conversationOptions = false; action() }
                            DropdownMenuItem(text = { Text("Manage group") }, onClick = option(currentActions.manage))
                            DropdownMenuItem(text = { Text("Set group portrait") }, onClick = option {
                                portrait.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            })
                            DropdownMenuItem(text = { Text("Reset group portrait") }, enabled = group.portrait != null,
                                onClick = option { runWork("Resetting group portrait") { currentActions.setPortrait(null) } })
                            DropdownMenuItem(text = { Text("Set conversation wallpaper") }, onClick = option {
                                wallpaper.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            })
                            DropdownMenuItem(text = { Text("Reset conversation wallpaper") }, enabled = group.wallpaper != null,
                                onClick = option { runWork("Resetting wallpaper") { currentActions.setWallpaper(null) } })
                            DropdownMenuItem(text = { Text("Context Inspector") }, enabled = selected != null,
                                onClick = option { currentActions.inspect(selected?.id, null, draft) })
                        }
                    }
                }
            }

            LazyColumn(Modifier.weight(1f).fillMaxWidth(), reverseLayout = true,
                contentPadding = PaddingValues(vertical = 8.dp, horizontal = 9.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                working?.takeIf { it.endsWith("is replying") }?.let { status ->
                    item(key = "group-typing") { GroupTyping(status) }
                }
                items(messages.asReversed(), key = { "group-text-" + it.id }) { message ->
                    GroupMessageBubble(
                        message = message,
                        loadPhotos = { currentActions.attachments(message.id) },
                        showPhoto = { index, images -> notice = null; viewer = Viewer(index, images) },
                        expanded = openMenu == message.id,
                        onToggle = { openMenu = if (openMenu == message.id) null else message.id },
                        onDismiss = { openMenu = null },
                        onCopy = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("Group message", message.text))
                        },
                        onEdit = { editing = message },
                        onDelete = { deleting = message },
                        onReplay = { continuation ->
                            runWork("Preparing reply") { currentActions.replay(message.id, continuation) }
                        },
                        onDetails = { currentActions.generationDetails(message.id) },
                        onInspect = { currentActions.inspect(null, message.id, PhoneGroupDraftUi()) },
                        onStory = { currentActions.addToStory(message.id) },
                        onShareEarlier = currentActions.shareEarlier?.takeIf { group.members.isNotEmpty() }
                            ?.let { share -> { share(message.id) } },
                        onRetry = currentActions.retry?.takeIf { message.canRetry && selected != null }
                            ?.let { retry -> { runWork("Preparing reply") { retry(message.id, selected?.id) } } },
                        mutationsEnabled = working == null
                    )
                }
                if (hasOlder) item(key = "group-older") {
                    TextButton(
                        onClick = { runWork("Loading older messages") { currentActions.loadOlder() } },
                        enabled = working == null, modifier = Modifier.testTag("phone_group_load_older")
                    ) { Text("Load older texts") }
                }
                if (messages.isEmpty() && !hasOlder) item(key = "group-empty") {
                    Surface(color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = .95f),
                        shape = RoundedCornerShape(12.dp)) {
                        Text("No messages yet. Say hello!", Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = .95f)) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 9.dp, vertical = 4.dp)) {
                    (notice ?: draftError)?.let { GroupError(it) }
                    if (draft.images.isNotEmpty()) Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        draft.images.forEachIndexed { index, bytes ->
                            Box(Modifier.size(72.dp)) {
                                PhonePhotoView(bytes, "Draft photo ${index + 1}", Modifier.fillMaxSize())
                                IconButton(onClick = {
                                    writeDraft(draft.copy(images = draft.images.filterIndexed { i, _ -> i != index }))
                                }, enabled = working == null,
                                    modifier = Modifier.align(Alignment.TopEnd).testTag("phone_group_remove_photo_$index")) {
                                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface) {
                                        Icon(Icons.Filled.Close, "Remove photo ${index + 1}", Modifier.size(20.dp))
                                    }
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                        val canAdd = draftLoaded && working == null && draft.images.size < PhoneStore.MAX_ATTACHMENTS
                        TextButton(onClick = { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                            enabled = canAdd) { Text("Add photos") }
                        TextButton(onClick = currentActions.chooseGallery, enabled = canAdd) { Text("Gallery") }
                        Box {
                            TextButton(onClick = { speakerPicker = true }, enabled = working == null && group.members.isNotEmpty(),
                                modifier = Modifier.testTag("phone_group_speaker_picker")) {
                                Text(selected?.let { "Reply: ${it.name}" } ?: "Choose who replies")
                            }
                            DropdownMenu(speakerPicker, { speakerPicker = false }) {
                                DropdownMenuItem(text = { Text("No generated reply") }, onClick = {
                                    memberId = null; speakerPicker = false
                                })
                                group.members.forEach { member ->
                                    DropdownMenuItem(text = { Text(member.name) },
                                        leadingIcon = { GroupAvatar(member.name, member.portrait, 28.dp) },
                                        onClick = { memberId = member.id; speakerPicker = false })
                                }
                            }
                        }
                    }
                    val hasDraft = draft.text.isNotBlank() || draft.images.isNotEmpty()
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedTextField(draft.text, { if (it.length <= PhoneGroupDraftStore.MAX_TEXT_CHARS) {
                            writeDraft(draft.copy(text = it))
                        } }, modifier = Modifier.weight(1f).testTag("phone_group_composer"), maxLines = 3,
                            enabled = draftLoaded && working == null, placeholder = { Text("Group message") })
                        TextButton(onClick = ::send, enabled = draftLoaded && working == null && hasDraft,
                            modifier = Modifier.testTag("phone_group_send")) { Text("Send") }
                    }
                }
            }
        }
    }

    editing?.let { message ->
        var text by rememberSaveable(message.id) { mutableStateOf(if (message.attachmentCount > 0 &&
            message.text == PhonePhotoContract.PHOTO_ONLY) "" else message.text) }
        PhoneEditorOverlay(
            onDismissRequest = { if (working == null) editing = null },
            title = { Text("Edit group text") },
            text = {
                Column {
                    OutlinedTextField(text, { if (it.length <= PhoneGroupDraftStore.MAX_TEXT_CHARS) text = it },
                        maxLines = 6, enabled = working == null, modifier = Modifier.fillMaxWidth())
                    notice?.let { GroupError(it) }
                }
            },
            confirmButton = {
                TextButton(onClick = { runWork("Saving changes") {
                    currentActions.edit(message.id, text); editing = null
                } }, enabled = working == null && (text.isNotBlank() || message.attachmentCount > 0)) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = null }, enabled = working == null) { Text("Cancel") } }
        )
    }
    deleting?.let { message ->
        AlertDialog(onDismissRequest = { if (working == null) deleting = null }, title = { Text("Delete group text?") },
            text = {
                Column {
                    Text("Only this message and its attached copies will be removed.")
                    notice?.let { GroupError(it) }
                }
            },
            confirmButton = { TextButton(onClick = { runWork("Deleting text") {
                currentActions.delete(message.id); deleting = null
            } }, enabled = working == null) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }, enabled = working == null) { Text("Cancel") } }
        )
    }
    viewer?.let { shown ->
        var page by remember(shown) { mutableIntStateOf(shown.index) }
        val close: (Int) -> Unit = { if (working == null) viewer = null }
        fun save(photos: List<ByteArray>) = runWork("Saving to Gallery") {
            currentActions.saveGalleryPhotos(photos)
            viewer = null
        }
        Dialog(onDismissRequest = { close(page) }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).navigationBarsPadding()) {
                Box(Modifier.weight(1f)) {
                    PhoneGalleryViewerContent(shown.images.mapIndexed { index, _ -> "Group photo ${index + 1}" },
                        initialPage = shown.index,
                        load = { index -> withContext(Dispatchers.Default) {
                            val bytes = shown.images[index]
                            requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)).asImageBitmap()
                        } },
                        onDismiss = close,
                        onPageChanged = { page = it })
                }
                notice?.let { GroupError(it) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    TextButton(onClick = { save(listOf(shown.images[page])) }, enabled = working == null) {
                        Text("Save this photo")
                    }
                    if (shown.images.size > 1) TextButton(onClick = { save(shown.images) }, enabled = working == null) {
                        Text("Save all photos")
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupMessageBubble(
    message: PhoneGroupMessageUi,
    loadPhotos: suspend () -> List<ByteArray>,
    showPhoto: (Int, List<ByteArray>) -> Unit,
    expanded: Boolean,
    onToggle: () -> Unit,
    onDismiss: () -> Unit,
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onReplay: (Boolean) -> Unit,
    onDetails: () -> Unit,
    onInspect: () -> Unit,
    onStory: () -> Unit,
    onShareEarlier: (() -> Unit)?,
    onRetry: (() -> Unit)?,
    mutationsEnabled: Boolean = true
) {
    val context = LocalContext.current
    val timestamp = remember(context, message.timestamp) {
        android.text.format.DateFormat.getTimeFormat(context).format(Date(message.timestamp))
    }
    val own = message.fromPersona
    Row(Modifier.fillMaxWidth(),
        horizontalArrangement = if (own) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Top) {
        if (!own) {
            GroupAvatar(message.sender.name, message.sender.portrait, 28.dp)
            Spacer(Modifier.width(5.dp))
        }
        Column(Modifier.widthIn(max = 285.dp)) {
            if (!own) Text(message.sender.name, modifier = Modifier.padding(start = 7.dp),
                color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelMedium)
            Surface(
                modifier = Modifier.testTag("phone_group_bubble_${message.id}"),
                shape = if (own) RoundedCornerShape(20.dp, 20.dp, 5.dp, 20.dp) else RoundedCornerShape(20.dp, 20.dp, 20.dp, 5.dp),
                color = if (own) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = if (own) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
            ) {
                Column(Modifier.padding(horizontal = 10.dp, vertical = 5.dp)) {
                    if (message.attachmentCount > 0) {
                        val photos by produceState<Result<List<ByteArray>>?>(null, message.id, message.attachmentCount, message.text) {
                            value = try { Result.success(loadPhotos()) }
                            catch (e: CancellationException) { throw e }
                            catch (e: Exception) { Result.failure(e) }
                        }
                        photos?.getOrNull()?.let { images -> images.forEachIndexed { index, bytes ->
                            PhonePhotoView(bytes, "Photo ${index + 1} from ${message.sender.name}",
                                Modifier.width(210.dp).height(if (images.size > 1) 108.dp else 145.dp)
                                    .padding(bottom = 3.dp)
                                    .clickable(onClickLabel = "View photo ${index + 1}") { showPhoto(index, images) })
                        } }
                        if (photos == null) Text("Photo attachments", style = MaterialTheme.typography.labelSmall)
                        else if ((photos?.getOrNull()?.size ?: 0) < message.attachmentCount) {
                            Text("One or more photos could not be opened.", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (message.attachmentCount == 0 || message.text != PhonePhotoContract.PHOTO_ONLY) {
                        Text(message.text, style = MaterialTheme.typography.bodyLarge)
                    }
                    if (onRetry != null) TextButton(onClick = onRetry, enabled = mutationsEnabled,
                        modifier = Modifier.testTag("phone_group_retry_${message.id}"),
                        colors = ButtonDefaults.textButtonColors(contentColor = LocalContentColor.current)) { Text("Request reply") }
                    Row(Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                        Text(timestamp, style = MaterialTheme.typography.labelSmall)
                        Box {
                            IconButton(onClick = onToggle, modifier = Modifier.testTag("phone_group_message_options_${message.id}")) {
                                Icon(Icons.Filled.MoreVert, "Message options from ${message.sender.name}", Modifier.size(18.dp))
                            }
                            MessageMenu(
                                expanded = expanded,
                                onDismiss = onDismiss,
                                onCopy = onCopy,
                                onEdit = onEdit,
                                onDelete = onDelete,
                                onRegenerate = if (message.canReplay && !own) ({ onReplay(false) }) else null,
                                onContinue = if (message.canReplay && !own && message.text.length < PhoneGroupDraftStore.MAX_TEXT_CHARS - 1) {
                                    { onReplay(true) }
                                } else null,
                                onShowMetadata = if (message.hasGenerationDetails) onDetails else null,
                                mutationsEnabled = mutationsEnabled,
                                onSaveMemory = if (message.attachmentCount == 0 || message.text != PhonePhotoContract.PHOTO_ONLY) onStory else null,
                                saveMemoryLabel = "Add to Story",
                                onInspectContext = if (message.canReplay && !own) onInspect else null,
                                onShareWithGroupMember = onShareEarlier
                            )
                        }
                    }
                }
            }
        }
        if (own) {
            Spacer(Modifier.width(5.dp))
            GroupAvatar(message.sender.name, message.sender.portrait, 30.dp)
        }
    }
}

@Composable
private fun GroupError(message: String) {
    Text(message, modifier = Modifier.padding(vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun GroupAvatar(name: String, portrait: File?, size: Dp = 44.dp) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(size)) {
        Box(contentAlignment = Alignment.Center) {
            Text(name.firstOrNull()?.uppercase().orEmpty(), color = MaterialTheme.colorScheme.onPrimaryContainer)
            if (portrait != null) PhoneLocalImage(portrait, Modifier.fillMaxSize().clip(CircleShape), portrait.lastModified())
        }
    }
}

@Composable
private fun GroupTyping(status: String) {
    Surface(shape = RoundedCornerShape(17.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(9.dp).testTag("phone_group_typing").semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            repeat(3) { Box(Modifier.size(5.dp).background(MaterialTheme.colorScheme.onSurfaceVariant, CircleShape)) }
            Text(status, style = MaterialTheme.typography.labelSmall)
        }
    }
}
