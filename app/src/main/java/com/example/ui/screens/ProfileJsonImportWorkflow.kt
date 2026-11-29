package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.domain.repository.DuplicateIdException
import com.example.domain.repository.ProfileFieldUpdate
import com.example.domain.repository.StaleProfileFieldUpdate
import com.example.domain.repository.StaleAppDataMutationException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Same-ID import is a USER decision for every file, not an implicit OR REPLACE.
 * All persistence is handled by the underlying repository and its mutation gate.
 */
@Composable
internal fun ProfileJsonImportWorkflow(
    type: String,
    showOptions: Boolean,
    onCloseOptions: () -> Unit,
    importProfile: suspend (json: String, replaceExisting: Boolean, importAsNew: Boolean) -> String,
    findExistingName: suspend (id: String) -> String?,
    reviewFieldUpdate: (suspend (id: String, json: String) -> ProfileFieldUpdate)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showPaste by remember { mutableStateOf(false) }
    var pastedJson by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var summary by remember { mutableStateOf<BatchImportSummary?>(null) }
    var waitingForReview by remember { mutableStateOf<List<PendingSameIdJson>>(emptyList()) }
    var completed by remember { mutableStateOf<List<BatchImportResult>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    // Even adjacent batch files sharing ONE ID must re-read the current card's
    // name after an approved replacement, before asking about the next file.
    var reviewRevision by remember { mutableIntStateOf(0) }

    fun finishOne(result: BatchImportResult) {
        val allResults = completed + result
        val remaining = waitingForReview.drop(1)
        completed = allResults
        waitingForReview = remaining
        reviewRevision++
        if (remaining.isEmpty()) {
            summary = BatchImportSummary(allResults)
            completed = emptyList()
        }
    }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty() && !busy && waitingForReview.isEmpty()) {
            scope.launch {
                busy = true
                try {
                    val staged = stageDuplicateJsonDocuments(context, uris) { json ->
                        importProfile(json, false, false)
                    }
                    completed = staged.completed
                    waitingForReview = staged.duplicates
                    if (staged.duplicates.isEmpty()) {
                        summary = BatchImportSummary(staged.completed)
                        completed = emptyList()
                    }
                } catch (failure: Exception) {
                    error = failure.message ?: "Could not import the selected files."
                } finally {
                    busy = false
                }
            }
        }
    }

    if (showOptions) {
        AlertDialog(
            onDismissRequest = onCloseOptions,
            title = { Text("Import $type") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            onCloseOptions()
                            launcher.launch(arrayOf("application/json", "text/plain", "*/*"))
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Choose JSON Files") }
                    OutlinedButton(
                        onClick = { onCloseOptions(); showPaste = true },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Paste JSON") }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = onCloseOptions) { Text("Cancel") }
            }
        )
    }

    if (showPaste) {
        AlertDialog(
            onDismissRequest = { if (!busy) showPaste = false },
            title = { Text("Paste $type JSON") },
            text = {
                OutlinedTextField(
                    value = pastedJson, onValueChange = { pastedJson = it },
                    label = { Text("JSON Content") },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp, max = 320.dp),
                    maxLines = 12,
                    enabled = !busy
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && pastedJson.isNotBlank(),
                    onClick = {
                        if (!busy) scope.launch {
                            busy = true
                            try {
                                importProfile(pastedJson, false, false)
                                showPaste = false
                                pastedJson = ""
                                summary = BatchImportSummary(
                                    listOf(BatchImportResult("Pasted JSON"))
                                )
                            } catch (duplicate: DuplicateIdException) {
                                // Close the editor only AFTER staging the user's original
                                // JSON, which will be reused unchanged on confirmation.
                                waitingForReview = listOf(
                                    PendingSameIdJson("Pasted JSON", pastedJson, duplicate.id)
                                )
                                completed = emptyList()
                                showPaste = false
                                pastedJson = ""
                            } catch (failure: Exception) {
                                error = failure.message ?: "JSON import failed."
                            } finally {
                                busy = false
                            }
                        }
                    }
                ) { Text(if (busy) "Importing…" else "Import") }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { showPaste = false }) { Text("Cancel") }
            }
        )
    }

    val pending = waitingForReview.firstOrNull()
    var existingName by remember(pending, reviewRevision) { mutableStateOf<String?>(null) }
    var fieldReview by remember(pending, reviewRevision) { mutableStateOf<ProfileFieldUpdate?>(null) }
    var reviewError by remember(pending, reviewRevision) { mutableStateOf<String?>(null) }
    LaunchedEffect(pending, reviewRevision) {
        if (pending == null) return@LaunchedEffect
        try {
            existingName = findExistingName(pending.id)
            fieldReview = reviewFieldUpdate?.invoke(pending.id, pending.json)
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (failure: Exception) {
            reviewError = failure.message ?: "Could not compare the saved and incoming fields."
        }
    }
    pending?.let { item ->
        AlertDialog(
            onDismissRequest = {
                if (!busy) finishOne(BatchImportResult(item.fileName, skipped = true))
            },
            title = { Text("$type ID already exists") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("File: ${item.fileName}")
                    Text("Existing $type: ${existingName ?: "(existing saved card)"}")
                    Text("Matching ID: ${item.id}")
                    val alreadySaved = completed.count { it.succeeded }
                    if (alreadySaved > 0) {
                        val countLabel = if (alreadySaved == 1) "1 earlier file" else "$alreadySaved earlier files"
                        Text("$countLabel already saved. Keeping this card does not undo those imports.")
                    }
                    Text(
                        "Replace $type JSON replaces the entire definition, including removing omitted fields. " +
                            "Both options keep the same card, chats, memories, and local avatar."
                    )
                    if (reviewFieldUpdate != null) {
                        val review = fieldReview
                        when {
                            reviewError != null -> Text("Supplied fields could not be reviewed: ${reviewError.orEmpty()}")
                            review == null -> Text("Comparing saved and incoming fields…")
                            review.changes.isEmpty() -> Text("No supplied fields would change.")
                            else -> {
                                Text("Update supplied fields keeps the rest of the card as it is.")
                                review.changes.forEach { change ->
                                    Text(change.field, style = MaterialTheme.typography.titleSmall)
                                    Text("Current: ${change.current}")
                                    Text("Incoming: ${change.incoming}")
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Column {
                    if (reviewFieldUpdate != null) {
                        val review = fieldReview
                        TextButton(
                            modifier = Modifier.testTag("confirm_update_fields_${type.lowercase()}_json"),
                            enabled = !busy && review != null && review.changes.isNotEmpty(),
                            onClick = {
                                if (busy || review == null) return@TextButton
                                busy = true
                                scope.launch {
                                    try {
                                        review.apply()
                                        finishOne(BatchImportResult(item.fileName, updated = true))
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (failure: Exception) {
                                        if (failure is StaleProfileFieldUpdate || failure is StaleAppDataMutationException) {
                                            reviewRevision++
                                        }
                                        error = failure.message ?: "The supplied fields could not be saved."
                                    } finally {
                                        busy = false
                                    }
                                }
                            }
                        ) { Text("Update supplied fields") }
                    }
                    TextButton(
                        modifier = Modifier.testTag("confirm_replace_${type.lowercase()}_json"),
                        enabled = !busy,
                        onClick = {
                            if (busy) return@TextButton
                            busy = true
                            scope.launch {
                                try {
                                    importProfile(item.json, true, false)
                                    finishOne(BatchImportResult(item.fileName, updated = true))
                                } catch (failure: Exception) {
                                    // Never reinsert as a new card on a stale confirmation.
                                    error = failure.message ?: "The original card could not be updated."
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    ) { Text(if (busy) "Replacing…" else "Replace $type JSON") }
                }
            },
            dismissButton = {
                Column {
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            if (busy) return@TextButton
                            busy = true
                            scope.launch {
                                try {
                                    importProfile(item.json, false, true)
                                    finishOne(BatchImportResult(item.fileName))
                                } catch (failure: Exception) {
                                    error = failure.message ?: "Could not create a separate copy."
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    ) { Text("Import separate copy") }
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            finishOne(BatchImportResult(item.fileName, skipped = true))
                        }
                    ) { Text("Keep existing") }
                }
            }
        )
    }
    error?.let { message ->
        AlertDialog(
            onDismissRequest = { error = null },
            title = { Text("$type Import Error") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { error = null }) { Text("OK") } }
        )
    }
    summary?.let { result ->
        BatchImportSummaryDialog("$type Import", result, type.lowercase()) {
            summary = null
        }
    }
}
