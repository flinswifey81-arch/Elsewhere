package com.example.phone

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.ui.components.elsewhereTopAppBarColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** User-selected gallery only. This screen cannot transfer a photo to any Story or model. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CharacterPhotoBankPage(characterId: String, characterName: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val bank = remember(context.applicationContext) { CharacterPhotoBank(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var entries by remember(characterId) { mutableStateOf<List<CharacterPhotoBank.Entry>>(emptyList()) }
    var loaded by remember(characterId) { mutableStateOf(false) }
    var working by remember(characterId) { mutableStateOf(false) }
    var error by remember(characterId) { mutableStateOf<String?>(null) }
    var writingLabel by remember(characterId) { mutableStateOf<CharacterPhotoBank.Entry?>(null) }
    var deleting by remember(characterId) { mutableStateOf<CharacterPhotoBank.Entry?>(null) }
    fun runChange(block: suspend () -> Unit) {
        if (working) return
        working = true
        error = null
        scope.launch {
            try {
                block()
                entries = bank.entries(characterId)
                loaded = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Could not update the Photo Bank."
            } finally { working = false }
        }
    }
    LaunchedEffect(characterId) {
        try {
            entries = bank.entries(characterId)
            loaded = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Could not open this Character’s Photo Bank."
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) runChange {
            writingLabel = bank.add(characterId, uri)
        }
    }
    BackHandler(enabled = working) { /* Finish the current file operation before closing. */ }
    BackHandler(enabled = !working && writingLabel == null && deleting == null, onBack = onClose)

    Scaffold(topBar = {
        TopAppBar(title = { Text("Photo Bank") }, colors = elsewhereTopAppBarColors(), navigationIcon = {
            IconButton(onClick = onClose, enabled = !working) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
        })
    }, modifier = Modifier.testTag("character_photo_bank")) { insets ->
        LazyColumn(Modifier.fillMaxSize().padding(insets), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Text(characterName, style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                Text("Only photos you choose for this Character go here. On a new text, the Story model can see these labels and pick one photo for its reply. The bank images stay on this device.")
                Spacer(Modifier.height(8.dp))
                Text("Up to ${CharacterPhotoBank.MAX_ENTRIES} photos per Character.", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                Button(onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    enabled = !working && loaded && entries.size < CharacterPhotoBank.MAX_ENTRIES,
                    modifier = Modifier.testTag("character_photo_add")) { Text("Add photo") }
            }
            if (working) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
            if (loaded && entries.isEmpty()) item { Text("No photos saved yet.") }
            items(entries, key = { it.id }) { entry ->
                val thumbnail by produceState<ImageBitmap?>(null, characterId, entry.id) {
                    val bytes = bank.read(characterId, entry.id) ?: return@produceState
                    value = withContext(Dispatchers.IO) {
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                            BitmapFactory.Options().apply { inSampleSize = 3 })?.asImageBitmap()
                    }
                }
                ElevatedCard(Modifier.fillMaxWidth().testTag("character_photo_entry_${entry.id}")) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        val image = thumbnail
                        if (image != null) Image(image, contentDescription = entry.label,
                            modifier = Modifier.size(76.dp), contentScale = ContentScale.Crop)
                        else Surface(Modifier.size(76.dp), color = MaterialTheme.colorScheme.surfaceVariant) {}
                        Column(Modifier.weight(1f)) {
                            Text(entry.label, style = MaterialTheme.typography.titleSmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = { writingLabel = entry }, enabled = !working) { Text("Edit label") }
                                TextButton(onClick = { deleting = entry }, enabled = !working) { Text("Remove") }
                            }
                        }
                    }
                }
            }
        }
    }

    writingLabel?.let { entry ->
        var text by remember(entry.id) { mutableStateOf(entry.label) }
        AlertDialog(
            onDismissRequest = { writingLabel = null },
            title = { Text("Photo label") },
            text = {
                OutlinedTextField(text, { if (it.length <= CharacterPhotoBank.MAX_LABEL) text = it },
                    label = { Text("Label") }, singleLine = true, modifier = Modifier.testTag("character_photo_label"))
            },
            confirmButton = {
                TextButton(onClick = {
                    writingLabel = null
                    runChange { bank.rename(characterId, entry.id, text) }
                }, enabled = !working && text.isNotBlank()) { Text("Save label") }
            },
            dismissButton = { TextButton(onClick = { writingLabel = null }) { Text("Cancel") } }
        )
    }
    deleting?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Remove ${entry.label}?") },
            text = { Text("This removes the bank photo for this Character. Copies already sent in Texting will stay in their threads.") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    runChange { bank.remove(characterId, entry.id) }
                }, enabled = !working, modifier = Modifier.testTag("character_photo_remove_confirm")) {
                    Text("Remove photo", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } }
        )
    }
}
