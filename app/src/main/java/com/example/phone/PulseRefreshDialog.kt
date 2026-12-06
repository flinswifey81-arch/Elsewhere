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
import com.example.phonelab.PulseGeneratedPost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun PulseRefreshDialog(
    target: StoryPhoneActions.Target,
    pack: StoryPhoneActions.FeedPack,
    channel: StoryPhoneActions.FeedChannel,
    phone: StoryPhoneActions,
    settings: PulseModelSettings,
    provider: ModelProvider,
    campaignLinked: Boolean,
    preferredEvent: String? = null,
    onClose: () -> Unit,
    onPublished: (Int) -> Unit
) {
    val scope = rememberCoroutineScope()
    val controls by produceState<PulseModelSettings.Controls?>(null, settings) { value = settings.getControls() }
    val model = controls?.modelId
    val engine = remember(provider) { PulseReplyEngine(provider) }
    var selected by remember(preferredEvent) { mutableStateOf(setOfNotNull(preferredEvent)) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<StoryPhoneActions.PendingPulse?>(null) }
    var posts by remember { mutableStateOf<List<PulseGeneratedPost>>(emptyList()) }
    var details by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    data class Prepared(val pending: StoryPhoneActions.PendingPulse, val request: PulseReplyEngine.Request)
    var prepared by remember(selected, controls, channel.id) { mutableStateOf<Prepared?>(null) }
    suspend fun prepare(): Prepared {
        val active = requireNotNull(controls)
        val candidate = phone.preparePulse(target, pack.id, channel.id, selected.toList(), active.maxPosts)
        return Prepared(candidate, engine.prepare(active, candidate.request))
    }
    PhoneEditorOverlay(
        modifier = Modifier.testTag("pulse_refresh_editor"),
        onDismissRequest = { if (!busy) onClose() },
        title = { Text(if (pending == null) "Generate for ${channel.name}" else "Review generated posts") },
        text = {
            Column(Modifier.heightIn(max = 390.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val current = pending
                if (current == null) {
                    Text("One request to ${model?.takeIf(String::isNotBlank) ?: "the Pulse model"}. It may use OpenRouter credits.")
                    if (model == "") Text("Choose a specific Pulse model in Settings → Default engine first.")
                    Text("Select up to 8 public events. Private texts and your main Story are never sent to Pulse.")
                    channel.publicEvents.forEach { event ->
                        Row(verticalAlignment = Alignment.Top, modifier = Modifier.fillMaxWidth()) {
                            Checkbox(checked = event.id in selected, modifier = Modifier.testTag("pulse_event_${event.id}"), enabled = !busy &&
                                (event.id in selected || selected.size < 8),
                                onCheckedChange = { selected = if (it) selected + event.id else selected - event.id })
                            Text(event.summary, Modifier.weight(1f).padding(top = 12.dp))
                        }
                    }
                    val staged = prepared
                    if (staged == null) TextButton(enabled = !busy && !model.isNullOrBlank() && selected.isNotEmpty(),
                        onClick = {
                            busy = true
                            error = null
                            scope.launch {
                                try { prepared = prepare() }
                                catch (e: CancellationException) { throw e }
                                catch (e: Exception) { error = e.message ?: "Couldn’t prepare Pulse context." }
                                finally { busy = false }
                            }
                        }) { Text("Inspect context") }
                    else PulseRequestInspector(staged.request)
                } else {
                    Text(if (campaignLinked) "Nothing has been added yet. These posts will appear only in this playthrough, not in World Canon."
                        else "Nothing has been added yet. These posts will appear only in this Story.")
                    posts.forEach { post ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(current.request.accounts.first { it.id == post.accountId }.name,
                                    style = MaterialTheme.typography.titleSmall)
                                if (post.kind == "rumor") Text("Rumor · unverified", color = MaterialTheme.colorScheme.tertiary)
                                Text(post.text)
                            }
                        }
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            val generating = pending == null
            TextButton(
                enabled = !busy && if (generating) !model.isNullOrBlank() && selected.isNotEmpty() else posts.isNotEmpty(),
                modifier = Modifier.testTag(if (generating) "pulse_generate" else "pulse_publish"),
                onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            val existing = pending
                            if (existing == null) {
                                val compiled = prepared ?: prepare()
                                val batch = engine.generatePrepared(compiled.request)
                                posts = batch.posts
                                details = batch.details
                                pending = compiled.pending
                            } else onPublished(phone.publishPulse(existing, posts, details))
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { error = e.message ?: "Couldn't finish this Pulse batch." }
                        finally { busy = false }
                    }
                }
            ) { Text(if (generating) "Generate preview" else "Add posts to feed") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("Cancel") } }
    )
}
