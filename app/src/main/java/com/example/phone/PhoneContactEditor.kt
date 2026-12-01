package com.example.phone

import androidx.compose.foundation.layout.*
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
    onCancel: () -> Unit
) {
    var alias by rememberSaveable(contact.id) { mutableStateOf(preferences.alias) }
    var pinned by rememberSaveable(contact.id) { mutableStateOf(preferences.pinned) }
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
        Button(onClick = { onSave(alias.trim(), pinned) }, modifier = Modifier.fillMaxWidth()
            .testTag("phone_contact_save")) { Text("Save contact") }
        OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
    }
}
