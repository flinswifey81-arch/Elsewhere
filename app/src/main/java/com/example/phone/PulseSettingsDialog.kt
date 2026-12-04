package com.example.phone

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.domain.provider.ModelProvider
import com.example.domain.provider.OpenRouterModel
import com.example.domain.provider.ProviderEndpoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun PulseSettingsDialog(settings: PulseModelSettings, provider: ModelProvider, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val controls by produceState<PulseModelSettings.Controls?>(null, settings) { value = settings.getControls() }
    val saved = controls
    var model by remember(saved) { mutableStateOf(saved?.modelId.orEmpty()) }
    var endpoint by remember(saved) { mutableStateOf(saved?.endpoint.orEmpty()) }
    var locked by remember(saved) { mutableStateOf(saved?.locked == true) }
    var posts by remember(saved) { mutableStateOf(saved?.maxPosts?.toString().orEmpty()) }
    var tokens by remember(saved) { mutableStateOf(saved?.maxTokens?.toString().orEmpty()) }
    var temperature by remember(saved) { mutableStateOf(saved?.temperature?.toString().orEmpty()) }
    var notice by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var modelList by remember { mutableStateOf<List<OpenRouterModel>?>(null) }
    var endpointList by remember(model) { mutableStateOf<List<ProviderEndpoint>?>(null) }
    var query by remember { mutableStateOf("") }
    val form = runCatching { PulseModelSettings.Controls(model.trim(), endpoint.trim().ifBlank { null }, locked,
        requireNotNull(posts.toIntOrNull()), requireNotNull(tokens.toIntOrNull()), requireNotNull(temperature.toFloatOrNull())) }
        .getOrNull()
    fun load(block: suspend () -> Unit) {
        scope.launch {
            busy = true
            notice = null
            try { block() } catch (e: CancellationException) { throw e }
            catch (e: Exception) { notice = e.message ?: "Couldn’t load Pulse settings." }
            finally { busy = false }
        }
    }
    AlertDialog(onDismissRequest = { if (!busy) onClose() }, title = { Text("Pulse generation settings") },
        text = { Column(Modifier.heightIn(max = 510.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Pulse uses the protected OpenRouter connection, not your Story model. It never generates in the background.")
            OutlinedTextField(model, { model = it.take(180) }, label = { Text("Pulse model ID") },
                singleLine = true, enabled = saved != null && !busy, modifier = Modifier.fillMaxWidth())
            TextButton(enabled = !busy, onClick = {
                if (modelList != null) modelList = null
                else load { modelList = provider.getModels().filter { PulseModelSettings.isValidModelId(it.id) } }
            }) { Text(if (modelList == null) "Load model catalog" else "Hide model catalog") }
            modelList?.let { entries ->
                OutlinedTextField(query, { query = it }, label = { Text("Search Pulse models") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
                entries.filter { it.id.contains(query, true) || it.name.contains(query, true) }.take(8).forEach { choice ->
                    TextButton(onClick = { model = choice.id; endpoint = ""; locked = false; modelList = null }) {
                        Text(choice.name)
                    }
                }
                if (entries.isNotEmpty() && model.isNotBlank() && entries.none { it.id == model }) {
                    Text("This model isn’t listed in the current catalog.", color = MaterialTheme.colorScheme.error)
                }
            }
            OutlinedTextField(endpoint, { endpoint = it.take(120); if (it.isBlank()) locked = false },
                label = { Text("Optional provider endpoint") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            TextButton(enabled = !busy && model.isNotBlank() && PulseModelSettings.isValidModelId(model.trim()),
                onClick = { if (endpointList != null) endpointList = null
                    else load { endpointList = provider.getEndpoints(model.trim()) } }) {
                Text(if (endpointList == null) "Load provider endpoints" else "Hide provider endpoints")
            }
            endpointList?.let { choices ->
                if (choices.isEmpty()) Text("No endpoints were listed for this model.")
                choices.take(10).forEach { choice ->
                    TextButton(onClick = { endpoint = choice.identifier; endpointList = null }) { Text(choice.name) }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(locked, { locked = it }, enabled = endpoint.isNotBlank() && !busy)
                Text("Only use this provider endpoint")
            }
            Text("The selected model never falls back to another model.")
            OutlinedTextField(posts, { posts = it.take(1) }, label = { Text("Maximum posts (1–8)") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(tokens, { tokens = it.take(4) }, label = { Text("Response token limit (256–4096)") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(temperature, { temperature = it.take(5) }, label = { Text("Temperature (0–2)") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            notice?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        } },
        confirmButton = { TextButton(enabled = !busy && saved != null && form != null, onClick = {
            load { settings.saveControls(checkNotNull(form)); onClose() }
        }, modifier = Modifier.testTag("pulse_save_controls")) { Text("Save") } },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("Cancel") } })
}

@Composable
internal fun PulseRequestInspector(request: PulseReplyEngine.Request) {
    Column(Modifier.fillMaxWidth().testTag("pulse_context_inspector"),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text("Context Inspector", style = MaterialTheme.typography.titleMedium)
        Text("${request.options.modelId} · ~${request.approximateInputTokens} input tokens", style = MaterialTheme.typography.labelLarge)
        Text("Up to ${request.publicPreview.maxPosts} posts · ${request.options.maxTokens} response tokens. No model fallback.")
        request.options.routing.preferredEndpoints.firstOrNull()?.let {
            Text("Provider endpoint: $it (${request.options.routing.mode.name.lowercase()})")
        }
        Text("Includes selected public events and public account profiles. Excludes photos, private chats, Gallery, Photo Banks, and private Story knowledge.")
        var exact by remember(request) { mutableStateOf(false) }
        TextButton(onClick = { exact = !exact }) { Text(if (exact) "Hide exact prompt" else "Show exact prompt") }
        if (exact) request.messages.forEach { message ->
            Text(message.role.name, style = MaterialTheme.typography.labelMedium)
            SelectionContainerPulse(message.content)
        }
    }
}

@Composable
private fun SelectionContainerPulse(content: String) {
    androidx.compose.foundation.text.selection.SelectionContainer { Text(content, style = MaterialTheme.typography.bodySmall) }
}
