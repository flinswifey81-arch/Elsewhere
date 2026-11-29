package com.example.ui.screens

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.domain.imports.CombinedResourceImport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer

@Composable
internal fun CombinedResourceImportCard(importer: CombinedResourceImport) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<CombinedResourceImport.Preview?>(null) }
    var status by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var showPaste by remember { mutableStateOf(false) }
    var pasted by remember { mutableStateOf("") }

    fun review(read: suspend () -> List<CombinedResourceImport.Source>) {
        if (busy) return
        busy = true
        status = null
        scope.launch {
            try {
                preview = importer.preview(read())
            } catch (c: CancellationException) { throw c }
            catch (e: Exception) { status = false to (e.message ?: "The import could not be previewed.") }
            finally { busy = false }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) review {
            require(uris.size <= CombinedResourceImport.MAX_RESOURCES) { "Choose at most 32 JSON files." }
            var totalBytes = 0L
            uris.map { uri ->
                val name = documentDisplayName(context, uri)
                val content = try {
                    readCombinedResourceDocument(context, uri)
                } catch (c: CancellationException) { throw c }
                catch (_: Exception) { error("$name: Could not read the JSON file or it exceeds the file size limit.") }
                totalBytes += content.toByteArray(Charsets.UTF_8).size
                require(totalBytes <= 8_000_000) { "The selected JSON files exceed the 8 MB combined limit." }
                CombinedResourceImport.Source(name, content)
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text("Import resources together", style = MaterialTheme.typography.titleSmall)
        Text(
            "Review a mix of Characters, Personas, Lorebooks, NPC Library banks, Scenarios, and World Definitions. " +
                "Existing resources aren’t replaced. Use the Phone to import a World Pulse pack.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedButton(
            onClick = { picker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
            modifier = Modifier.fillMaxWidth().testTag("combined_import_choose_files"),
            enabled = !busy,
        ) { Text(if (busy) "Checking resources…" else "Choose JSON files") }
        OutlinedButton(
            onClick = { showPaste = true },
            modifier = Modifier.fillMaxWidth().testTag("combined_import_paste_json"),
            enabled = !busy,
        ) { Text("Paste JSON") }
        status?.let { (success, message) ->
            Text(
                message,
                color = if (success) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("combined_import_status")
            )
        }
    }

    if (showPaste) AlertDialog(
        onDismissRequest = { showPaste = false },
        title = { Text("Paste resource JSON") },
        text = {
            OutlinedTextField(
                value = pasted,
                onValueChange = { pasted = it.take(2_000_001) },
                label = { Text("JSON definition or bundle") },
                minLines = 4,
                maxLines = 10,
                modifier = Modifier.fillMaxWidth().testTag("combined_import_json_text")
            )
        },
        confirmButton = {
            TextButton(enabled = pasted.isNotBlank() && !busy, onClick = {
                val source = pasted
                pasted = ""
                showPaste = false
                review { listOf(CombinedResourceImport.Source("Pasted JSON", source)) }
            }) { Text("Review") }
        },
        dismissButton = { TextButton(onClick = { showPaste = false }) { Text("Cancel") } }
    )

    preview?.let { pending ->
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text("Review resource import") },
            text = {
                Column(
                    Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("No resources have been added yet. The entire group will be added together or not at all.")
                    for (entry in pending.entries) {
                        Text("${entry.kind.label}: ${entry.label}\n${entry.source}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        preview = null
                        busy = true
                        scope.launch {
                            try {
                                val count = importer.apply(pending).size
                                status = true to if (count == 1) "Imported 1 resource." else "Imported $count resources together."
                            } catch (c: CancellationException) { throw c }
                            catch (e: Exception) { status = false to ("Nothing was imported. " + (e.message ?: "Please try again.")) }
                            finally { busy = false }
                        }
                    },
                    modifier = Modifier.testTag("combined_import_confirm"),
                ) { Text("Import all") }
            },
            dismissButton = { TextButton(onClick = { preview = null }) { Text("Cancel") } }
        )
    }
}

/** Read in the IO dispatcher and reject malformed input instead of silently replacing UTF-8 bytes. */
private suspend fun readCombinedResourceDocument(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
    val bytes = context.contentResolver.openInputStream(uri)?.use {
        it.readNBytes(CombinedResourceImport.MAX_SOURCE_BYTES + 1)
    } ?: error("The selected file could not be opened.")
    require(bytes.size <= CombinedResourceImport.MAX_SOURCE_BYTES) { "The JSON exceeds the 2 MB file limit." }
    Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
}
