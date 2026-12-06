package com.example.phone

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.example.domain.repository.AppDataMaintenanceCoordinator
import com.example.phonelab.systems.GroupMessage
import com.example.phonelab.systems.PhoneGenerationDetails
import com.example.phonelab.systems.PhoneGroupStore
import com.example.phonelab.systems.Speaker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

@Composable
internal fun PhoneGroupHost(
    target: StoryPhoneActions.Target, group: PhoneGroupUi, phone: StoryPhoneActions, replyEngine: PhoneReplyEngine,
    media: PhoneContactMediaStore, contacts: List<PhoneGroupContactUi>,
    sharedPhotos: List<ByteArray>?, onSharedPhotosAccepted: () -> Unit,
    onChanged: () -> Unit, chooseGallery: () -> Unit, manage: () -> Unit
) {
    val context = LocalContext.current.applicationContext
    val draftStore = remember(context) { PhoneGroupDraftStore(context) }
    val coordinator = AppDataMaintenanceCoordinator.Global
    val draftRevision = remember(target, group.id) { coordinator.captureRevision() }
    var rows by remember { mutableStateOf(emptyList<GroupMessage>()) }
    var older by remember { mutableStateOf<PhoneGroupStore.HistoryCursor?>(null) }
    var pageError by remember { mutableStateOf<String?>(null) }
    var detailsId by remember { mutableStateOf<String?>(null) }
    var shareText by remember { mutableStateOf<String?>(null) }
    var shareMember by remember { mutableStateOf<PhoneGroupContactUi?>(null) }
    var shareBusy by remember { mutableStateOf(false) }
    var shareError by remember { mutableStateOf<String?>(null) }
    var carry by remember { mutableStateOf<Pair<String, String>?>(null) }
    var inspection by remember { mutableStateOf<Triple<String?, String?, PhoneGroupDraftUi>?>(null) }
    suspend fun reload(edited: String? = null, deleted: String? = null) {
        val page = phone.groupPage(target, group.id)
        val oldestNew = page.messages.firstOrNull()?.sequence ?: Long.MAX_VALUE
        val retained = rows.filter { it.sequence < oldestNew && it.message.id != deleted && it.message.id != edited }
        val oldEdited = if (edited != null && page.messages.none { it.message.id == edited } &&
            rows.any { it.message.id == edited }) phone.groupMessage(target, group.id, edited) else null
        val keepCursor = retained.isNotEmpty() || oldEdited != null
        rows = (retained + listOfNotNull(oldEdited) + page.messages).distinctBy { it.message.id }.sortedBy { it.sequence }
        if (!keepCursor) older = page.older
        phone.readGroup(target, group.id)
        onChanged()
    }
    LaunchedEffect(target, group.id) {
        try { reload() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { pageError = e.message ?: "Could not open this group." }
    }
    pageError?.let { Text(it, color = MaterialTheme.colorScheme.error); return }
    val latestSource = rows.lastOrNull { it.message.speaker == Speaker.PERSONA }
    val messages = rows.map { row ->
        PhoneGroupMessageUi(
            id = row.message.id,
            sender = PhoneGroupContactUi(row.senderId, row.senderName, contacts.find { it.id == row.senderId }?.portrait),
            fromPersona = row.message.speaker == Speaker.PERSONA,
            text = row.message.text,
            timestamp = row.message.timestamp,
            attachmentCount = row.message.attachmentCount,
            canReplay = row.sourceId != null,
            hasGenerationDetails = row.sourceId != null,
            canRetry = row.message.id == latestSource?.message?.id && rows.none { it.sourceId == row.message.id }
        )
    }
    suspend fun changeMedia(kind: PhoneContactMediaStore.Kind, bytes: ByteArray?) {
        val revision = media.captureRevision()
        if (bytes == null) media.reset(target, "group:${group.id}", kind, revision)
        else media.setJpeg(target, "group:${group.id}", kind, bytes, revision)
        onChanged()
    }
    PhoneGroupConversation(group, messages, older != null, PhoneGroupThreadActions(
        loadOlder = {
            older?.let { cursor ->
                val next = phone.groupPage(target, group.id, cursor)
                rows = (next.messages + rows).distinctBy { it.message.id }
                older = next.older
            }
        },
        send = { text, images, speaker ->
            val source = phone.saveGroupText(target, group.id, text, images)
            try {
                // Clear the durable composer as soon as its outgoing row is saved. A canceled
                // provider stream never turns an already delivered draft into a duplicate send.
                withContext(Dispatchers.IO + NonCancellable) {
                    coordinator.withMutation(draftRevision) { draftStore.write(target, group.id, PhoneGroupDraftUi()) }
                }
                if (speaker != null) replyEngine.generateGroup(phone.prepareGroupReply(
                    target, group.id, speaker, source, useLiveStoryContext = true))
                reload()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                attemptPhone { reload() }
                throw PhoneGroupDeliveryFailure(e.message ?: "The text was saved, but the conversation could not finish updating.")
            }
        },
        replay = { id, continuation ->
            replyEngine.generateGroup(phone.prepareGroupReply(target, group.id, null, id, continuation))
            reload(edited = id)
        },
        edit = { id, text -> phone.editGroupText(target, group.id, id, text); reload(edited = id) },
        delete = { id -> phone.deleteGroupText(target, group.id, id); reload(deleted = id) },
        attachments = { id -> phone.groupPhotos(target, group.id, id).map { it.jpeg } },
        loadDraft = { withContext(Dispatchers.IO) { draftStore.read(target, group.id) } },
        saveDraft = { draft -> withContext(Dispatchers.IO) {
            coordinator.withMutation(draftRevision) { draftStore.write(target, group.id, draft) }
        } },
        saveGalleryPhotos = { photos -> PhoneGalleryStore(context).saveCopies(target, photos, "Group text photo"); Unit },
        chooseGallery = chooseGallery,
        inspect = { speaker, id, draft -> inspection = Triple(speaker, id, draft) },
        generationDetails = { detailsId = it },
        addToStory = { id -> rows.find { it.message.id == id }?.let { row ->
            carry = row.message.id to if (row.message.text == PhonePhotoContract.PHOTO_ONLY) "" else row.message.text
        } },
        manage = manage,
        setPortrait = { changeMedia(PhoneContactMediaStore.Kind.PORTRAIT, it) },
        setWallpaper = { changeMedia(PhoneContactMediaStore.Kind.WALLPAPER, it) },
        retry = { id, speaker ->
            replyEngine.generateGroup(phone.prepareGroupReply(target, group.id, speaker, id))
            reload()
        },
        shareEarlier = { id -> shareText = id; shareMember = null; shareError = null }
    ), sharedPhotos, onSharedPhotosAccepted)

    detailsId?.let { id ->
        val detail by produceState<Result<PhoneGenerationDetails?>?>(null, id) {
            value = attemptPhone { phone.groupDetails(target, group.id, id) }
        }
        TextGenerationDetailsDialog(detail) { detailsId = null }
    }
    inspection?.let { (speaker, id, draft) ->
        val result by produceState<Result<PhoneTextInspection>?>(null, speaker, id, draft) {
            value = attemptPhone {
                val input = if (id == null) phone.previewGroupText(target, group.id, speaker, draft.text, draft.images)
                    else phone.prepareGroupReply(target, group.id, speaker, id).input
                replyEngine.inspect(target, input)
            }
        }
        PhoneTextContextInspectorDialog(group.name, result, "Group text", onClose = { inspection = null })
    }
    shareText?.let { textId ->
        val selected = shareMember
        val scope = rememberCoroutineScope()
        AlertDialog(onDismissRequest = { if (!shareBusy) shareText = null },
            title = { Text("Share an earlier group text") },
            text = {
                androidx.compose.foundation.layout.Column {
                    Text("Only the member you choose will receive this earlier text and its attachments.")
                    group.members.forEach { member ->
                        FilterChip(selected = member.id == selected?.id, onClick = { shareMember = member },
                            label = { Text(member.name) })
                    }
                    shareError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }, confirmButton = {
                Button(enabled = selected != null && !shareBusy, onClick = {
                    val member = selected ?: return@Button
                    shareBusy = true
                    scope.launch {
                        attemptPhone { phone.shareEarlierGroupText(target, group.id, textId, member.id) }
                            .onSuccess { shareText = null }
                            .onFailure { shareError = it.message ?: "Could not share the text." }
                        shareBusy = false
                    }
                }) { Text("Share text") }
            }, dismissButton = { TextButton(enabled = !shareBusy, onClick = { shareText = null }) { Text("Cancel") } })
    }
    carry?.let { (id, text) ->
        PhoneStoryNoteReview(text, "Review group text", onDismiss = { carry = null }) { reviewed ->
            phone.saveReviewedGroupNote(target, group.id, id, reviewed)
        }
    }
}

@Composable
internal fun PhoneStoryNoteReview(
    initial: String, title: String, onDismiss: () -> Unit, save: suspend (String) -> Unit
) {
    var body by remember(initial) { mutableStateOf(initial) }
    var pending by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(pending) {
        pending?.let {
            val result = attemptPhone { save(it) }
            result.onSuccess { onDismiss() }.onFailure { failure ->
                error = failure.message ?: "Could not save the reviewed Story note."
                pending = null
            }
        }
    }
    PhoneEditorOverlay(onDismissRequest = { if (pending == null) onDismiss() },
        title = { Text(title) },
        text = {
            androidx.compose.foundation.layout.Column {
                Text("Save only the text you review here as a private Story memory. No images or entire conversation will be shared.")
                OutlinedTextField(body, { body = it.take(12_000) }, label = { Text("Reviewed note") },
                    modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 8)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(enabled = body.isNotBlank() && pending == null, onClick = { pending = body.trim() }) {
                Text("Save reviewed note")
            }
        }, dismissButton = { TextButton(enabled = pending == null, onClick = onDismiss) { Text("Cancel") } })
}
