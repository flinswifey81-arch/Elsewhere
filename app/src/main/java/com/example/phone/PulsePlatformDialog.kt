package com.example.phone

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.phonelab.PulseImportStore

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PulsePlatformDialog(
    channel: StoryPhoneActions.FeedChannel,
    campaignLinked: Boolean,
    busy: Boolean,
    error: String?,
    onClose: () -> Unit,
    onSave: (PulseImportStore.Branding) -> Unit,
) {
    val initial = channel.branding
    var name by rememberSaveable(channel.id) { mutableStateOf(initial.name) }
    var style by rememberSaveable(channel.id) { mutableStateOf(initial.style) }
    var icon by rememberSaveable(channel.id) { mutableStateOf(initial.icon) }
    var accent by rememberSaveable(channel.id) { mutableStateOf(initial.accentColor.orEmpty()) }
    val color = accent.trim().uppercase()
    val validColor = color.isEmpty() || Regex("#[0-9A-F]{6}").matches(color)
    PhoneEditorOverlay(onDismissRequest = { if (!busy) onClose() }, title = { Text("Customize platform") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (campaignLinked) "Changes apply to this platform across its World. Accounts and history stay in place."
                else "Changes apply to this Story’s platform. Accounts and history stay in place.")
                OutlinedTextField(name, { name = it.take(80) }, enabled = !busy, singleLine = true,
                    label = { Text("Platform name") }, modifier = Modifier.fillMaxWidth().testTag("pulse_platform_name"))
                Text("Layout", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf("timeline" to "Timeline", "photo_feed" to "Photo feed", "bulletin" to "Bulletin", "forum" to "Forum")
                        .forEach { (value, label) ->
                            FilterChip(style == value, { style = value }, { Text(label) }, enabled = !busy)
                        }
                }
                Text("Icon", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf(null to "Default", "globe" to "Globe", "camera" to "Camera", "newspaper" to "Newspaper",
                        "forum" to "Forum", "music" to "Music").forEach { (value, label) ->
                        FilterChip(icon == value, { icon = value }, { Text(label) }, enabled = !busy)
                    }
                }
                OutlinedTextField(accent, { accent = it.take(7) }, enabled = !busy, isError = !validColor,
                    singleLine = true, label = { Text("Accent color (#RRGGBB)") }, modifier = Modifier.fillMaxWidth(),
                    supportingText = { Text(if (validColor) "Leave blank to use the Phone accent." else "Example: #4B7BEC") })
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && name.isNotBlank() && validColor,
                onClick = { onSave(PulseImportStore.Branding(name.trim(), style, icon, color.ifEmpty { null })) },
                modifier = Modifier.testTag("pulse_save_platform")) { Text("Save platform") }
        },
        dismissButton = { TextButton(onClick = onClose, enabled = !busy) { Text("Cancel") } })
}
