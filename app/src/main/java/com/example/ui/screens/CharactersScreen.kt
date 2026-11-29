package com.example.ui.screens

import com.example.ui.components.ResourceTextField
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.model.CharacterEntity
import com.example.data.model.ManualCharacterFields
import com.example.phone.CharacterPhotoBankPage
import com.example.domain.repository.CharacterRepository
import com.example.domain.repository.ProfileImageKind
import com.example.domain.repository.ProfileImageRepository
import com.example.domain.repository.ProfileDeletionResult
import com.example.ui.components.ProfileLibraryActions
import com.example.ui.components.ElsewhereEmptyState
import com.example.ui.components.elsewhereCardBorder
import com.example.ui.components.elsewhereDestructiveButtonColors
import com.example.ui.components.elsewhereTextFieldColors
import com.example.ui.components.elsewhereTopAppBarColors
import com.example.ui.components.ProfileImageAvatar
import com.example.ui.components.ProfileImageEditor
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CharactersScreen(
    repository: CharacterRepository,
    profileImageRepository: ProfileImageRepository? = null,
    modifier: Modifier = Modifier,
    libraryHeader: (@Composable () -> Unit)? = null,
    collectionsRepository: com.example.domain.repository.IdentityCollectionRepository? = null,
    onCharacterSelected: (String) -> Unit
) {
    val characters by repository.getAllCharacters().collectAsState(initial = emptyList())
    var query by rememberSaveable { mutableStateOf("") }
    var gallery by rememberSaveable { mutableStateOf(true) }
    val collections = observeCollections(collectionsRepository)
    val collectionKind = com.example.data.model.CollectionIdentityKind.CHARACTER
    var collectionId by rememberSaveable { mutableStateOf<String?>(null) }
    val collection = collections.firstOrNull { it.collection.collectionId == collectionId }
    var editingCollectionId by rememberSaveable { mutableStateOf<String?>(null) }
    val visible = if (libraryHeader == null) characters else remember(characters, query, collection, collections) {
        characters.filter {
            (collection == null || collection.contains(collectionKind, it.characterId)) &&
                query.matchesLibraryQuery(it.displayName, it.characterName, *it.aliases.toTypedArray(),
                    *collections.labelsFor(collectionKind, it.characterId).toTypedArray())
        }
    }
    val coroutineScope = rememberCoroutineScope()
    
    var showImportOptions by remember { mutableStateOf(false) }
    var importError by remember { mutableStateOf<String?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var editingCharacter by remember { mutableStateOf<CharacterEntity?>(null) }
    var characterPendingDeletion by remember { mutableStateOf<CharacterEntity?>(null) }
    var deletionInProgress by remember { mutableStateOf(false) }
    var deletionNotice by remember { mutableStateOf<String?>(null) }
    var deletionSucceeded by remember { mutableStateOf(false) }
    
    ProfileJsonImportWorkflow(
        type = "Character",
        showOptions = showImportOptions,
        onCloseOptions = { showImportOptions = false },
        importProfile = { json, replaceExisting, importAsNew ->
            repository.importCharacterJson(json, replaceExisting, importAsNew)
        },
        findExistingName = { id -> repository.getCharacterById(id)?.displayName },
        reviewFieldUpdate = repository::reviewCharacterFieldUpdate
    )
    importError?.let { message ->
        AlertDialog(
            onDismissRequest = { importError = null },
            title = { Text("Character Editor Error") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { importError = null }) { Text("OK") }
            }
        )
    }

    characterPendingDeletion?.let { character ->
        AlertDialog(
            onDismissRequest = {
                if (!deletionInProgress) characterPendingDeletion = null
            },
            title = { Text("Delete Character Permanently?") },
            text = {
                Text(
                    "Permanently delete \"${character.displayName}\" and its profile-scoped " +
                        "relationships and memories? This cannot be undone. The Character will be removed " +
                        "from every chat, but all historical messages and speaker names will remain. " +
                        "A chat with no remaining Character will become history-only."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deletionInProgress = true
                        coroutineScope.launch {
                            deletionNotice = try {
                                when (val result = repository.deleteCharacterPermanently(character.characterId)) {
                                    is ProfileDeletionResult.Deleted -> {
                                        deletionSucceeded = true
                                        if (result.affectedChatCount == 0) {
                                            null
                                        } else {
                                            val chatLabel = if (result.affectedChatCount == 1) "chat" else "chats"
                                            val historyOnly = if (result.historyOnlyChatCount == 0) "" else {
                                                " ${result.historyOnlyChatCount} now ${if (result.historyOnlyChatCount == 1) "opens" else "open"} as history-only."
                                            }
                                            "Deleted \"${character.displayName}\" and removed the Character from " +
                                                "${result.affectedChatCount} $chatLabel. All historical messages were kept.$historyOnly"
                                        }
                                    }
                                    ProfileDeletionResult.NotFound -> {
                                        deletionSucceeded = false
                                        "This Character no longer exists."
                                    }
                                }
                            } catch (_: Exception) {
                                deletionSucceeded = false
                                "The Character could not be deleted. No chat or message was changed."
                            }
                            deletionInProgress = false
                            characterPendingDeletion = null
                        }
                    },
                    enabled = !deletionInProgress,
                    colors = elsewhereDestructiveButtonColors(),
                    modifier = Modifier.testTag("confirm_delete_character")
                ) {
                    Text(if (deletionInProgress) "Deleting…" else "Delete Permanently")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { characterPendingDeletion = null },
                    enabled = !deletionInProgress
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    deletionNotice?.let { notice ->
        AlertDialog(
            onDismissRequest = { deletionNotice = null },
            title = { Text(if (deletionSucceeded) "Character Deleted" else "Character Not Deleted") },
            text = { Text(notice) },
            confirmButton = {
                TextButton(onClick = { deletionNotice = null }) { Text("OK") }
            }
        )
    }

    if (showEditor) {
        ManualCharacterEditor(
            initialFields = editingCharacter?.let(repository::getManualFields) ?: ManualCharacterFields(),
            profileId = editingCharacter?.characterId,
            profileImageRepository = profileImageRepository,
            isEditing = editingCharacter != null,
            onCancel = {
                showEditor = false
                editingCharacter = null
            },
            onSave = { fields ->
                coroutineScope.launch {
                    try {
                        val existing = editingCharacter
                        if (existing == null) {
                            repository.createManualCharacter(fields)
                        } else {
                            repository.updateManualCharacter(existing.characterId, fields)
                        }
                        showEditor = false
                        editingCharacter = null
                        importError = null
                    } catch (e: Exception) {
                        importError = e.localizedMessage ?: "Unable to save Character."
                    }
                }
            },
            modifier = modifier
        )
        return
    }

    if (collectionsRepository != null) editingCollectionId?.let { id ->
        val existing = collections.firstOrNull { it.collection.collectionId == id }
        if (id.isEmpty() || existing != null) {
            androidx.compose.runtime.key(id) {
            CollectionEditor(collectionsRepository, existing, collectionKind, characters.map { it.storyIdentity() },
                profileImageRepository, onClose = { editingCollectionId = null },
                onDeleted = { collectionId = null; editingCollectionId = null })
            }
            return
        }
    }

    Scaffold(
        topBar = {
            if (libraryHeader != null) Column {
                libraryHeader()
                LibrarySearch(query, { query = it }, "Search characters", "library_character_search")
                LibraryNewAndImport("Character", onNew = { editingCharacter = null; showEditor = true }, onImport = { showImportOptions = true })
                if (collectionsRepository != null) {
                    LibraryCollectionActions(collections, collectionId, { collectionId = it },
                        onEdit = { editingCollectionId = collection?.collection?.collectionId ?: "" },
                        gallery = gallery, onToggleGallery = { gallery = !gallery })
                } else if (characters.isNotEmpty()) {
                    TextButton(onClick = { gallery = !gallery }, modifier = Modifier.padding(start = 8.dp)) {
                        Text(if (gallery) "List view" else "Gallery view")
                    }
                }
            } else CenterAlignedTopAppBar(
                title = { Text("Characters", style = MaterialTheme.typography.titleLarge) },
                colors = elsewhereTopAppBarColors()
            )
        },
        floatingActionButton = {
            if (libraryHeader == null) ProfileLibraryActions(
                profileType = "Character",
                onNew = {
                    editingCharacter = null
                    showEditor = true
                },
                onImport = { showImportOptions = true }
            )
        },
        modifier = modifier.testTag("characters_screen"),
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        if (visible.isEmpty() && (query.isNotBlank() || collection != null) && libraryHeader != null) {
            Box(Modifier.fillMaxSize().padding(padding).padding(16.dp), contentAlignment = Alignment.Center) {
                Text("No matching characters.")
            }
        } else if (characters.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    ElsewhereEmptyState(
                        icon = Icons.Default.Person,
                        title = "Your library is empty.",
                        message = "Create a Character or import a character card (JSON) to start."
                    )
                    if (libraryHeader == null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            editingCharacter = null
                            showEditor = true
                        }) {
                            Text("New Character")
                        }
                        OutlinedButton(onClick = { showImportOptions = true }) {
                            Text("Choose JSON Files")
                        }
                    }
                }
            }
        } else if (libraryHeader != null && gallery) {
            LibraryIdentityGallery(
                identities = visible.map { LibraryIdentity(it.characterId, it.displayName, it.characterName, it.isArchived, collections.labelsFor(collectionKind, it.characterId)) },
                portraits = profileImageRepository, kind = ProfileImageKind.CHARACTER, type = "character",
                modifier = Modifier.fillMaxSize().padding(padding).testTag("character_gallery"),
                onEdit = { id -> visible.firstOrNull { it.characterId == id }?.let {
                    editingCharacter = it
                    showEditor = true
                } },
                onDelete = { id -> characterPendingDeletion = visible.firstOrNull { it.characterId == id } }
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding).testTag("character_list"),
                contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(visible, key = { it.characterId }) { character ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("character_item_${character.characterId}"),
                        onClick = {
                            if (libraryHeader == null) onCharacterSelected(character.characterId)
                            else { editingCharacter = character; showEditor = true }
                        },
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ),
                        border = elsewhereCardBorder()
                    ) {
                        Row(modifier = Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                            ProfileImageAvatar(
                                repository = profileImageRepository,
                                kind = ProfileImageKind.CHARACTER,
                                profileId = character.characterId,
                                displayName = character.displayName,
                                size = if (libraryHeader != null) 62.dp else 48.dp
                            )
                            Spacer(modifier = Modifier.width(16.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = character.displayName,
                                        style = MaterialTheme.typography.titleLarge,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    if (character.isArchived) {
                                        Surface(
                                            color = MaterialTheme.colorScheme.surfaceVariant,
                                            shape = RoundedCornerShape(8.dp)
                                        ) {
                                            Text(
                                                text = "Archived",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                            )
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = character.characterName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                val labels = collections.labelsFor(collectionKind, character.characterId)
                                if (labels.isNotEmpty()) CollectionLabels(labels)
                                if (character.aliases.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "Aliases: ${character.aliases.joinToString(", ")}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            IconButton(
                                onClick = {
                                    editingCharacter = character
                                    showEditor = true
                                },
                                modifier = Modifier.testTag("edit_character_${character.characterId}")
                            ) {
                                Icon(Icons.Default.Edit, contentDescription = "Edit ${character.displayName}")
                            }
                            IconButton(
                                onClick = { characterPendingDeletion = character },
                                modifier = Modifier.testTag("delete_character_${character.characterId}")
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = "Delete ${character.displayName}",
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ManualCharacterEditor(
    initialFields: ManualCharacterFields,
    profileId: String?,
    profileImageRepository: ProfileImageRepository?,
    isEditing: Boolean,
    onCancel: () -> Unit,
    onSave: (ManualCharacterFields) -> Unit,
    modifier: Modifier = Modifier
) {
    var fields by remember(initialFields) { mutableStateOf(initialFields) }
    var showPhotoBank by rememberSaveable(profileId) { mutableStateOf(false) }
    if (showPhotoBank && profileId != null) {
        CharacterPhotoBankPage(profileId, fields.name.ifBlank { "Character" }, onClose = { showPhotoBank = false })
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (isEditing) "Edit Character" else "New Character") },
                navigationIcon = {
                    IconButton(onClick = onCancel) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    TextButton(
                        onClick = { onSave(fields) },
                        enabled = fields.name.isNotBlank(),
                        modifier = Modifier.testTag("save_character")
                    ) {
                        Text("Save")
                    }
                },
                colors = elsewhereTopAppBarColors()
            )
        },
        modifier = modifier.testTag("manual_character_editor"),
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).testTag("character_editor_fields"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                ProfileImageEditor(
                    repository = profileImageRepository,
                    kind = ProfileImageKind.CHARACTER,
                    profileId = profileId,
                    displayName = fields.name.ifBlank { "Character" },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (profileId != null && com.example.BuildConfig.BUILD_TYPE == "phoneIntegration") {
                item {
                    OutlinedButton(onClick = { showPhotoBank = true },
                        modifier = Modifier.fillMaxWidth().testTag("open_character_photo_bank")) {
                        Text("Photo Bank")
                    }
                }
            }
            item { EditorSectionTitle("Identity & Opening") }
            item {
                CharacterTextField("Name", fields.name, { fields = fields.copy(name = it) }, singleLine = true)
            }
            item {
                CharacterTextField("Short Backstory", fields.shortBackstory, { fields = fields.copy(shortBackstory = it) })
            }
            item {
                CharacterTextField("Initial Message", fields.initialMessage, { fields = fields.copy(initialMessage = it) })
            }
            item {
                CharacterTextField("System Instructions", fields.systemInstructions, { fields = fields.copy(systemInstructions = it) })
            }
            item { EditorSectionTitle("Voice & Personality") }
            item {
                CharacterTextField("Personality", fields.personality, { fields = fields.copy(personality = it) })
            }
            item {
                CharacterTextField("Tone", fields.tone, { fields = fields.copy(tone = it) })
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    CharacterTextField("How to text", fields.howToText, { fields = fields.copy(howToText = it) })
                    Text("For Persona Phone only. Describe their messages: length, punctuation, slang, or emojis.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                CharacterTextField("Age", fields.age, { fields = fields.copy(age = it) }, singleLine = true)
            }
            item {
                CharacterTextField("Birthday", fields.birthday, { fields = fields.copy(birthday = it) }, singleLine = true)
            }
            item { EditorSectionTitle("Story & Preferences") }
            item {
                CharacterTextField("Story", fields.story, { fields = fields.copy(story = it) })
            }
            item {
                CharacterTextField("Likes", fields.likes, { fields = fields.copy(likes = it) })
            }
            item {
                CharacterTextField("Dislikes", fields.dislikes, { fields = fields.copy(dislikes = it) })
            }
            item {
                CharacterTextField("Conversational Goals", fields.conversationalGoals, { fields = fields.copy(conversationalGoals = it) })
            }
            item {
                CharacterTextField("Conversational Examples", fields.conversationalExamples, { fields = fields.copy(conversationalExamples = it) })
            }
            item {
                CharacterTextField("Appearance", fields.appearance, { fields = fields.copy(appearance = it) })
            }
            item { EditorSectionTitle("Knowledge") }
            item {
                CharacterTextField("Knowledge: Relationships", fields.knowledgeRelationships, { fields = fields.copy(knowledgeRelationships = it) })
            }
            item {
                CharacterTextField("Knowledge: General", fields.knowledgeGeneral, { fields = fields.copy(knowledgeGeneral = it) })
            }
        }
    }
}

@Composable
private fun CharacterTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    singleLine: Boolean = false
) {
    if (!singleLine) {
        ResourceTextField(value, onValueChange, label,
            modifier = Modifier.fillMaxWidth().testTag("character_field_$label"), minLines = 3, maxLines = Int.MAX_VALUE)
        return
    }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = singleLine,
        minLines = if (singleLine) 1 else 3,
        shape = MaterialTheme.shapes.medium,
        colors = elsewhereTextFieldColors(),
        modifier = Modifier.fillMaxWidth().testTag("character_field_$label")
    )
}

@Composable
private fun EditorSectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp, start = 4.dp)
    )
}
