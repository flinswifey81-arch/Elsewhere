package com.example.ui.screens

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.domain.imports.CombinedResourceImport
import com.example.phone.PulsePackSourceReview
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
    var selectDestination by remember {
        mutableStateOf<Pair<List<CombinedResourceImport.Source>, List<CombinedResourceImport.PulseDestination>>?>(null)
    }

    fun review(read: suspend () -> List<CombinedResourceImport.Source>) {
        if (busy) return
        busy = true
        status = null
        scope.launch {
            try {
                val sources = read()
                try {
                    preview = importer.preview(sources)
                } catch (_: CombinedResourceImport.PulseDestinationRequired) {
                    val destinations = importer.pulseDestinations()
                    if (destinations.isEmpty()) {
                        status = false to "Save a World before importing a Feed Pack here. An in-Story pack can be imported from the Persona Phone."
                    } else selectDestination = sources to destinations
                }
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
                "You can also choose a saved World or Campaign for World Pulse Feed Packs.",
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

    selectDestination?.let { (sources, destinations) ->
        AlertDialog(
            onDismissRequest = { selectDestination = null },
            title = { Text("Choose a World Pulse destination") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    destinations.forEach { destination ->
                        TextButton(onClick = {
                            selectDestination = null
                            busy = true
                            scope.launch {
                                try { preview = importer.preview(sources, destination) }
                                catch (c: CancellationException) { throw c }
                                catch (e: Exception) { status = false to (e.message ?: "Review the destination again.") }
                                finally { busy = false }
                            }
                        }) {
                            Column {
                                Text(destination.label)
                                Text(destination.campaignId ?: destination.worldId, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { selectDestination = null }) { Text("Cancel") } }
        )
    }

    preview?.let { pending ->
        val collisions = remember(pending) { pending.collisions }
        var approved by remember(pending) { mutableStateOf(emptySet<CombinedResourceImport.Target>()) }
        var useStarter by remember(pending) { mutableStateOf(false) }
        var openPack by remember(pending) { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text("Review resource import") },
            text = {
                Column(
                    Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("No changes have been made. This whole batch will be applied together or not at all.")
                    for (entry in pending.entries) {
                        Text("${entry.kind.label}: ${entry.label}\n${entry.source}", style = MaterialTheme.typography.bodySmall)
                    }
                    pending.pulseDestination?.let { destination ->
                        Text("World Pulse destination: ${destination.label}")
                        pending.feedPacks.forEach { pack ->
                            Text("${pack.name} · ${pack.platforms} platforms · ${pack.accounts} accounts · " +
                                "${pack.publicEvents} public events · ${pack.posts} posts · ${pack.replies} replies",
                                style = MaterialTheme.typography.bodySmall)
                            val showSource = openPack == pack.templateId
                            TextButton(onClick = { openPack = if (showSource) null else pack.templateId }) {
                                Text(if (showSource) "Hide public JSON" else "Review ${pack.name} public JSON")
                            }
                            if (showSource) {
                                val publicJson = remember(pack) { pack.definitionJson() }
                                PulsePackSourceReview(publicJson)
                            }
                        }
                        if (destination.campaignId != null && pending.feedPacks.any { it.starterId != null }) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = useStarter, onCheckedChange = { useStarter = it },
                                    modifier = Modifier.semantics { contentDescription = "Approve public Campaign starter content" })
                                Text("I approve the packs' starter events, posts and replies as public in this Campaign.")
                            }
                        }
                    }
                    if (collisions.isNotEmpty()) {
                        Text(
                            "Some IDs already exist. Confirm each replacement below to import this batch, or cancel without changing anything.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    for ((index, collision) in collisions.withIndex()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val selected = collision.target in approved
                            Checkbox(
                                checked = selected,
                                onCheckedChange = {
                                    approved = if (it) approved + collision.target else approved - collision.target
                                },
                                modifier = Modifier.testTag("combined_import_replace_$index").semantics {
                                    contentDescription = "Replace ${collision.entry.kind.label} ${collision.existingLabel}"
                                }
                            )
                            Column {
                                Text("Replace existing ${collision.entry.kind.label}: ${collision.existingLabel}")
                                Text(
                                    "With ${collision.entry.label} · ${collision.entry.source}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                if (collision.entry.kind == CombinedResourceImport.Kind.LOREBOOK) {
                                    Text(
                                        "This replaces the shared book, including removing entries omitted from the JSON.",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                if (collision.entry.kind == CombinedResourceImport.Kind.SCENARIO) {
                                    Text("Existing Scenario playthroughs keep their saved setup.",
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = approved.size == collisions.size,
                    onClick = {
                        val confirmed = approved
                        preview = null
                        busy = true
                        scope.launch {
                            try {
                                val results = importer.apply(pending, confirmed, useStarter)
                                val unchanged = results.count { it.alreadyPresent }
                                val count = results.size - unchanged
                                val replaced = results.count { it.replaced }
                                val message = when {
                                    count == 0 -> if (unchanged == 1) "This Feed Pack is already present."
                                        else "All $unchanged Feed Packs are already present."
                                    replaced == 0 && count == 1 -> "Imported 1 resource."
                                    replaced == 0 -> "Imported $count resources together."
                                    replaced == 1 -> "Imported $count resources, replacing 1 existing resource."
                                    else -> "Imported $count resources, replacing $replaced existing resources."
                                }
                                val skipped = if (count > 0 && unchanged > 0) {
                                    if (unchanged == 1) " One Feed Pack was already present."
                                    else " $unchanged Feed Packs were already present."
                                } else ""
                                status = true to (message + skipped)
                            } catch (c: CancellationException) { throw c }
                            catch (e: Exception) { status = false to (e.message ?: "The import did not finish. Review the batch again.") }
                            finally { busy = false }
                        }
                    },
                    modifier = Modifier.testTag("combined_import_confirm"),
                ) { Text(if (collisions.isEmpty()) "Import all" else "Replace and import all") }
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
