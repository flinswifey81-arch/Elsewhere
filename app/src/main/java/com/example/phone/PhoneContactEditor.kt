package com.example.phone

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.example.domain.repository.AppDataRevision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/** Presentation settings, not edits to a Character or NPC dossier. */
@Composable
internal fun PhoneContactEditor(
    contact: StoryPhoneActions.Contact,
    preferences: PhoneContactPreferences,
    onSave: (String, Boolean) -> Unit,
    onCancel: () -> Unit,
    target: StoryPhoneActions.Target? = null,
    mediaStore: PhoneContactMediaStore? = null,
    onMediaChanged: () -> Unit = {}
) {
    var alias by rememberSaveable(contact.id) { mutableStateOf(preferences.alias) }
    var pinned by rememberSaveable(contact.id) { mutableStateOf(preferences.pinned) }
    val coroutineScope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var mediaRevision by remember { mutableLongStateOf(0L) }
    var pendingKind by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingRevision by rememberSaveable { mutableStateOf<Long?>(null) }

    fun change(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        notice = null
        coroutineScope.launch {
            try {
                action()
                mediaRevision++
                onMediaChanged()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                notice = failure.message ?: "This conversation image could not be saved."
            } finally { busy = false }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val kind = PhoneContactMediaStore.Kind.entries.firstOrNull { it.name == pendingKind }
        val revision = pendingRevision?.let { AppDataRevision(it) }
        pendingKind = null
        pendingRevision = null
        if (uri != null && target != null && mediaStore != null && kind != null && revision != null) change {
            mediaStore.importPhoto(target, contact.id, kind, uri, revision)
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(20.dp).testTag("phone_contact_editor"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(contact.name, style = MaterialTheme.typography.headlineSmall)
        OutlinedTextField(alias, { alias = it.take(80) }, singleLine = true,
            label = { Text("Saved contact name") }, placeholder = { Text(contact.name) },
            supportingText = { Text("Leave blank to use the original name. This only changes how the contact appears on this phone.") },
            modifier = Modifier.fillMaxWidth().testTag("phone_contact_alias"))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Pin conversation", style = MaterialTheme.typography.titleMedium)
                Text("Keep this contact at the top of Messages.", style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = pinned, onCheckedChange = { pinned = it },
                modifier = Modifier.testTag("phone_contact_pin"))
        }
        TextButton(enabled = alias.isNotEmpty(), onClick = { alias = "" }) { Text("Use original name") }
        if (target != null && mediaStore != null) {
            HorizontalDivider()
            Text("Conversation appearance", style = MaterialTheme.typography.titleMedium)
            Text("Changes here apply immediately, to this contact on this Story’s phone only.",
                style = MaterialTheme.typography.bodySmall)
            PhoneContactMediaStore.Kind.entries.forEach { kind ->
                val portrait = kind == PhoneContactMediaStore.Kind.PORTRAIT
                val file = remember(target, contact.id, kind, mediaRevision) {
                    if (portrait) mediaStore.portrait(target, contact.id) else mediaStore.wallpaper(target, contact.id)
                }
                file?.let { PhoneLocalImage(it, Modifier.fillMaxWidth().height(112.dp)
                    .clip(RoundedCornerShape(14.dp)), mediaRevision) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = !busy && pendingKind == null, onClick = {
                        pendingRevision = mediaStore.captureRevision().value
                        pendingKind = kind.name
                        try {
                            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        } catch (_: Exception) {
                            pendingKind = null
                            pendingRevision = null
                            notice = "Could not open the photo picker."
                        }
                    }, modifier = Modifier.testTag(if (portrait) "phone_upload_contact_portrait" else "phone_upload_conversation_wallpaper")) {
                        Text(if (portrait) "Set contact portrait" else "Set chat wallpaper")
                    }
                    if (file != null) TextButton(enabled = !busy && pendingKind == null, onClick = {
                        val revision = mediaStore.captureRevision()
                        change { mediaStore.reset(target, contact.id, kind, revision) }
                    }, modifier = Modifier.testTag(if (portrait) "phone_reset_contact_portrait" else "phone_reset_conversation_wallpaper")) {
                        Text(if (portrait) "Reset portrait" else "Reset wallpaper")
                    }
                }
            }
            if (busy) CircularProgressIndicator(Modifier.size(24.dp))
            notice?.let { Text(it, color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        }
        Button(enabled = !busy, onClick = { onSave(alias.trim(), pinned) }, modifier = Modifier.fillMaxWidth()
            .testTag("phone_contact_save")) { Text("Save contact") }
        OutlinedButton(enabled = !busy, onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
    }
}
