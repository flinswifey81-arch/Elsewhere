package com.example.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
internal fun PhoneTextContextInspectorDialog(
    contactName: String,
    inspection: Result<PhoneTextInspection>?,
    operation: String,
    switchOperation: (() -> Unit)? = null,
    switchLabel: String = "Inspect Continue",
    onClose: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Texting Context Inspector") },
        text = {
            when {
                inspection == null -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Preparing a preview for $contactName… Model metadata may refresh; no generation is sent.")
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                inspection.isFailure -> Text(
                    inspection.exceptionOrNull()?.message ?: "The prepared context could not be inspected.",
                    color = MaterialTheme.colorScheme.error
                )
                else -> {
                    val result = inspection.getOrThrow()
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 410.dp).testTag("phone_text_context_preview"),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        item {
                            Text(
                                if (result.allowed) "Preview only. Nothing was saved or sent."
                                else "This request exceeds the context budget and would not be sent.",
                                color = if (result.allowed) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.error
                            )
                        }
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text("Preview: $operation")
                                Text("Contact: $contactName")
                                Text("Model: ${result.options.modelId}")
                                val routing = result.options.routing
                                Text("Routing: ${routing.mode.name}")
                                if (routing.preferredEndpoints.isNotEmpty()) {
                                    Text("Preferred: ${routing.preferredEndpoints.joinToString()}")
                                }
                                if (result.currentImageCount + result.historicalImageCount > 0) {
                                    Text("Image input: ${result.currentImageCount} current, ${result.historicalImageCount} earlier")
                                }
                                Text("Estimated input: ${result.estimatedInputTokens} tokens")
                                result.inputCeilingTokens?.let { Text("Input budget: $it tokens") }
                                result.options.maxTokens?.let { Text("Reply limit: $it tokens") }
                            }
                        }
                        if (result.scope.isNotEmpty()) item {
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text("Scope", style = MaterialTheme.typography.titleSmall)
                                result.scope.forEach { Text(it) }
                            }
                        }
                        if (result.omitted.isNotEmpty()) item {
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text("Omitted", style = MaterialTheme.typography.titleSmall)
                                result.omitted.forEach { Text(it) }
                            }
                        }
                        item { Text("Request order", style = MaterialTheme.typography.titleSmall) }
                        itemsIndexed(result.messages) { index, message ->
                            Column(Modifier.padding(bottom = 6.dp).testTag("phone_text_context_part_$index")) {
                                Text("${index + 1}. ${message.role.name}", style = MaterialTheme.typography.labelMedium)
                                message.name?.takeIf(String::isNotBlank)?.let { Text(it) }
                                if (message.images.isNotEmpty()) Text("Includes ${message.images.size} image attachment(s).")
                                SelectionContainer { Text(message.content, style = MaterialTheme.typography.bodySmall) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Done") } },
        dismissButton = {
            switchOperation?.let { TextButton(onClick = it) { Text(switchLabel) } }
        }
    )
}
