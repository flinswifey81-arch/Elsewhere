package com.example.phone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
internal fun PhoneNotesPage(scope: PhoneOrganizerScope, onShareToStory: ((String) -> Unit)? = null) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { PhoneOrganizerStore(context) }
    val jobs = rememberCoroutineScope()
    val initial = remember(store, scope) { runCatching { store.read(scope) } }
    var data by remember(initial) { mutableStateOf(initial.getOrNull() ?: PhoneOrganizerData(scope)) }
    var query by rememberSaveable(scope.storyId, scope.personaId) { mutableStateOf("") }
    var editor by remember(scope) { mutableStateOf<PhonePersonaNote?>(null) }
    var deletion by remember(scope) { mutableStateOf<PhonePersonaNote?>(null) }
    var sharing by remember(scope) { mutableStateOf<PhonePersonaNote?>(null) }
    var error by remember(scope) { mutableStateOf(initial.exceptionOrNull()?.message) }
    var busy by remember(scope) { mutableStateOf(false) }

    fun change(action: suspend () -> PhoneOrganizerData, after: () -> Unit = {}) {
        if (busy) return
        busy = true
        error = null
        jobs.launch {
            try {
                data = action()
                after()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Could not save the note."
            } finally {
                busy = false
            }
        }
    }
    val rows = data.notes.filter { it.matches(query) }.sortedWith(
        compareByDescending<PhonePersonaNote> { it.pinned }.thenByDescending { it.modifiedAt }.thenBy { it.id }
    )
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Notes", modifier = Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            FilledTonalButton(onClick = { error = null; editor = PhonePersonaNote() }, enabled = !busy && initial.isSuccess) {
                Text("New note")
            }
        }
        Text("Private to this Persona and Story.", style = MaterialTheme.typography.labelMedium)
        OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth().testTag("phone_notes_search"),
            label = { Text("Search notes") }, singleLine = true)
        if (editor == null && deletion == null && sharing == null) OrganizerError(error)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 16.dp)) {
            if (rows.isEmpty()) item { Text(if (query.isBlank()) "No notes yet." else "No matching notes.") }
            items(rows, key = { it.id }) { note ->
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Column(Modifier.fillMaxWidth().clickable(enabled = !busy) { error = null; editor = note }) {
                            Text(note.title.ifBlank { "Untitled note" }, style = MaterialTheme.typography.titleMedium)
                            Text(note.body.ifBlank { note.checklist.joinToString("\n") { it.text } },
                                maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Text("Edited ${formatNoteDate(note.modifiedAt)}", style = MaterialTheme.typography.labelSmall)
                        }
                        if (note.checklist.isNotEmpty()) {
                            Text("${note.checklist.count { it.checked }} of ${note.checklist.size} checked",
                                style = MaterialTheme.typography.labelMedium)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = {
                                val revision = store.captureRevision()
                                change({ store.saveNote(scope, note.copy(pinned = !note.pinned), revision) })
                            }, enabled = !busy) { Text(if (note.pinned) "Unpin" else "Pin") }
                            if (onShareToStory != null) TextButton(onClick = { sharing = note }, enabled = !busy) {
                                Text("Share")
                            }
                            TextButton(onClick = { error = null; deletion = note }, enabled = !busy) { Text("Delete") }
                        }
                    }
                }
            }
        }
    }
    editor?.let { note ->
        PhoneNotesEditor(note, busy, error, onClose = { if (!busy) { editor = null; error = null } }, onSave = { edited ->
            val revision = store.captureRevision()
            change({ store.saveNote(scope, edited, revision) }) { editor = null }
        })
    }
    deletion?.let { note ->
        AlertDialog(
            onDismissRequest = { if (!busy) { deletion = null; error = null } },
            title = { Text("Delete note?") },
            text = { Column { Text(note.title.ifBlank { "Untitled note" }); OrganizerError(error) } },
            confirmButton = {
                TextButton(onClick = {
                    val revision = store.captureRevision()
                    change({ store.deleteNote(scope, note.id, revision) }) { deletion = null }
                }, enabled = !busy) { Text("Delete note") }
            },
            dismissButton = { TextButton(onClick = { deletion = null; error = null }, enabled = !busy) { Text("Cancel") } }
        )
    }
    sharing?.let { note ->
        var reviewed by remember(note.id) { mutableStateOf(note.reviewedStoryText()) }
        PhoneEditorOverlay(
            onDismissRequest = { sharing = null },
            title = { Text("Review text for Story") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Only the text below will go to Story review. The original note stays private.")
                    OutlinedTextField(reviewed, { reviewed = it }, label = { Text("Text to share") },
                        modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp).testTag("phone_note_review_text"), minLines = 3, maxLines = 10)
                    if (reviewed.trim().length > PhoneOrganizerStore.MAX_BODY) {
                        OrganizerError("Story memories can hold 12,000 characters. Shorten this excerpt to continue.")
                    }
                }
            },
            confirmButton = { TextButton(onClick = { onShareToStory?.invoke(reviewed.trim()); sharing = null },
                enabled = reviewed.isNotBlank() && reviewed.trim().length <= PhoneOrganizerStore.MAX_BODY) { Text("Review in Story") } },
            dismissButton = { TextButton(onClick = { sharing = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun PhoneNotesEditor(note: PhonePersonaNote, busy: Boolean, error: String?, onClose: () -> Unit,
                             onSave: (PhonePersonaNote) -> Unit) {
    var title by rememberSaveable(note.id) { mutableStateOf(note.title) }
    var body by rememberSaveable(note.id) { mutableStateOf(note.body) }
    var check by rememberSaveable(note.id) { mutableStateOf("") }
    var items by remember(note.id) { mutableStateOf(note.checklist) }
    val hasInput = title.isNotBlank() || body.isNotBlank() || items.isNotEmpty() || check.isNotBlank()
    PhoneEditorOverlay(
        onDismissRequest = onClose,
        title = { Text(if (note.createdAt == 0L) "New note" else "Edit note") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { if (it.length <= PhoneOrganizerStore.MAX_TITLE) title = it },
                    modifier = Modifier.fillMaxWidth().testTag("phone_note_title"), singleLine = true, label = { Text("Title") })
                OutlinedTextField(body, { if (it.length <= PhoneOrganizerStore.MAX_BODY) body = it },
                    modifier = Modifier.fillMaxWidth().testTag("phone_note_body"), minLines = 4, maxLines = 12,
                    label = { Text("Note") })
                if (note.createdAt > 0) {
                    Text("Created ${formatNoteDate(note.createdAt)} · Edited ${formatNoteDate(note.modifiedAt)}",
                        style = MaterialTheme.typography.labelSmall)
                }
                Text("Checklist", style = MaterialTheme.typography.labelLarge)
                items.forEachIndexed { i, item ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Checkbox(item.checked, { checked -> items = items.mapIndexed { index, row ->
                            if (index == i) row.copy(checked = checked) else row
                        } })
                        OutlinedTextField(item.text, { value -> if (value.length <= PhoneOrganizerStore.MAX_CHECK_TEXT) {
                            items = items.mapIndexed { index, row -> if (index == i) row.copy(text = value) else row }
                        } }, label = { Text("Item ${i + 1}") }, modifier = Modifier.weight(1f), maxLines = 3)
                        TextButton(onClick = { items = items.filterIndexed { index, _ -> index != i } }) { Text("Remove") }
                    }
                }
                if (items.size < PhoneOrganizerStore.MAX_CHECK_ITEMS) {
                    OutlinedTextField(check, { if (it.length <= PhoneOrganizerStore.MAX_CHECK_TEXT) check = it },
                        label = { Text("New checklist item") }, modifier = Modifier.fillMaxWidth(), maxLines = 3)
                    TextButton(enabled = check.isNotBlank(), onClick = {
                        items = items + PhoneNoteCheck(check.trim())
                        check = ""
                    }) { Text("Add checklist item") }
                }
                OrganizerError(error)
            }
        },
        confirmButton = { TextButton(onClick = {
            val ordered = items.filter { it.text.isNotBlank() } +
                listOfNotNull(check.trim().takeIf { it.isNotBlank() }?.let { PhoneNoteCheck(it) })
            onSave(note.copy(title = title, body = body, checklist = ordered))
        }, enabled = !busy && hasInput) { Text("Save note") } },
        dismissButton = { TextButton(onClick = onClose, enabled = !busy) { Text("Cancel") } }
    )
}

private fun formatNoteDate(epochMillis: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM,
    DateFormat.SHORT).format(Date(epochMillis))

@Composable
internal fun OrganizerError(message: String?) {
    if (message != null) Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
}
