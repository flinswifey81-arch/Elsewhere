package com.example.phone

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import com.example.di.AppContainer
import com.example.domain.repository.AppDataMaintenanceCoordinator
import com.example.domain.repository.ProfileImageKind
import java.io.File
import java.util.Date
import com.example.phonelab.PulseFeedPack
import com.example.phonelab.systems.ContactRole
import com.example.phonelab.systems.Destination
import com.example.phonelab.systems.PhoneGenerationDetails
import com.example.phonelab.systems.PhoneMessage
import com.example.phonelab.systems.PhoneStore
import com.example.phonelab.systems.Speaker
import com.example.ui.components.ResourceTextField
import com.example.ui.screens.MessageMenu
import com.example.ui.components.elsewhereCardBorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import androidx.lifecycle.repeatOnLifecycle
import java.util.UUID

internal suspend fun <T> attemptPhone(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StoryPhoneScreen(chatId: String, app: AppContainer, phone: StoryPhoneActions, onClose: () -> Unit) {
    val context = LocalContext.current
    val phoneAppearance = remember(context.applicationContext) { PhoneAppearanceStore(context.applicationContext) }
    var inboxRevision by remember { mutableIntStateOf(0) }
    var search by rememberSaveable { mutableStateOf("") }
    var section by rememberSaveable { mutableStateOf("home") }
    var contactId by rememberSaveable { mutableStateOf<String?>(null) }
    var editContactId by rememberSaveable { mutableStateOf<String?>(null) }
    var openGroupId by rememberSaveable { mutableStateOf<String?>(null) }
    var groupEditor by rememberSaveable { mutableStateOf(false) }
    var returnToGroupFromGallery by rememberSaveable { mutableStateOf<String?>(null) }
    var pulseLocation by remember { mutableStateOf<Pair<String,String>?>(null) }
    var calendarEventId by rememberSaveable { mutableStateOf<String?>(null) }
    var reviewedNote by remember { mutableStateOf<Pair<StoryPhoneActions.Target, String>?>(null) }
    var personaId by rememberSaveable { mutableStateOf<String?>(null) }
    val candidates by produceState<List<Pair<String, String>>?>(null, chatId) {
        val active = app.chatRepository.getPersonaParticipantsForChat(chatId)
        active.collect { members ->
            val ids = members.filter { it.isActive }.map { it.personaId }.toSet()
            value = app.chatRepository.getChatSummaryById(chatId)?.personas.orEmpty()
                .filter { it.personaId in ids }.map { it.personaId to it.displayName }
        }
    }
    val persona = candidates.orEmpty().singleOrNull() ?: candidates.orEmpty().find { it.first == personaId }
    val target = persona?.let { StoryPhoneActions.Target(chatId, it.first) }
    var galleryShare by remember(target) { mutableStateOf<Pair<String, List<ByteArray>>?>(null) }
    val appearanceScope = rememberCoroutineScope()
    val notificationState = remember(context.applicationContext) { PhoneNotificationState(context) }
    var noticeRevision by remember { mutableIntStateOf(0) }
    var lockPhotoRevision by remember { mutableIntStateOf(0) }
    val notificationOptions = remember(target, noticeRevision) {
        target?.let(notificationState::options) ?: PhoneNotificationOptions()
    }
    var unlocked by rememberSaveable(chatId, target?.personaId) { mutableStateOf(false) }
    var manuallyLocked by rememberSaveable(chatId, target?.personaId) { mutableStateOf(false) }
    val locked = target != null && (manuallyLocked || (notificationOptions.lockOnOpen && !unlocked))
    val organizer = remember(context.applicationContext) { PhoneOrganizerStore(context) }
    val organizerVersion by organizer.changes.collectAsState()
    val organizerScope = target?.let { PhoneOrganizerScope(it.chatId, it.personaId) }
    val noticeSnapshot by produceState<Pair<StoryPhoneActions.Target, List<PhoneActivityNotice>>?>(null,
        target, inboxRevision, section, organizerVersion) {
        value = if (target == null || organizerScope == null) null
        else target to buildList {
            addAll(attemptPhone { phone.privateNotifications(target) }.getOrDefault(emptyList()))
            addAll(attemptPhone { phone.groupNotifications(target) }.getOrDefault(emptyList()))
            addAll(attemptPhone { phone.pulseNotifications(target) }.getOrDefault(emptyList()))
            addAll(attemptPhone { withContext(Dispatchers.IO) { organizer.reminders(organizerScope) } }
                .getOrDefault(emptyList()).map { reminder ->
                val link = PhoneActivityLink(PhoneActivityKind.CALENDAR, reminder.eventId, reminder.sourceId)
                // Never convert fictional chronology to current device wall time.
                PhoneActivityNotice(phoneNoticeId(link), Long.MIN_VALUE, "Calendar reminder", reminder.title, link)
            })
        }
    }
    val recentNotices = noticeSnapshot?.takeIf { it.first == target }?.second.orEmpty()
    val notificationRows = remember(target, recentNotices, noticeRevision) {
        target?.let { notificationState.rows(it, recentNotices) }.orEmpty()
    }
    fun updateNotifications(change: (StoryPhoneActions.Target) -> Unit) {
        val owner = target ?: return
        val revision = AppDataMaintenanceCoordinator.Global.captureRevision()
        appearanceScope.launch {
            attemptPhone {
                withContext(Dispatchers.IO) {
                    AppDataMaintenanceCoordinator.Global.withMutation(revision) { change(owner) }
                }
            }.onSuccess { noticeRevision++ }.onFailure {
                android.widget.Toast.makeText(context, it.message ?: "Could not save notifications.",
                    android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
    var look by remember(target?.personaId) { mutableStateOf(target?.let { phoneAppearance.read(it.personaId) } ?: PhoneLook()) }
    fun updateLook(newLook: PhoneLook) {
        target?.let { appearanceScope.launch { phoneAppearance.save(it.personaId, newLook) } }
        look = newLook
    }
    val ownedLoad by produceState<Pair<StoryPhoneActions.Target, Result<StoryPhoneActions.Inbox>>?>(null, target, inboxRevision) {
        if (target == null) value = null
        else value = target to attemptPhone { phone.inbox(target) }
    }
    val loaded = ownedLoad?.takeIf { it.first == target }?.second
    val inbox = loaded?.getOrNull()
    val groupSnapshot by produceState<Pair<StoryPhoneActions.Target, List<StoryPhoneActions.GroupSummary>>?>(null,
        target, inboxRevision) {
        value = if (target == null) null else target to attemptPhone { phone.groups(target) }.getOrDefault(emptyList())
    }
    val groups = groupSnapshot?.takeIf { it.first == target }?.second.orEmpty()
    val contact = inbox?.contacts?.find { it.id == contactId }
    val editingContact = inbox?.contacts?.find { it.id == editContactId }
    val contactStore = remember(context.applicationContext) { PhoneContactPreferencesStore(context.applicationContext) }
    val contactMedia = remember(context.applicationContext) { PhoneContactMediaStore(context.applicationContext) }
    var preferencesRevision by remember { mutableIntStateOf(0) }
    val contactPreferences = remember(target, inbox, preferencesRevision) {
        if (target == null) emptyMap()
        else inbox?.contacts.orEmpty().associate { it.id to contactStore.read(target, it.id) }
    }
    fun preferences(row: StoryPhoneActions.Contact) = contactPreferences[row.id] ?: PhoneContactPreferences()
    fun savedName(row: StoryPhoneActions.Contact) = preferences(row).displayName(row.name)
    fun unread(row: StoryPhoneActions.Contact) = preferences(row).unread(row)
    val unreadCount = inbox?.contacts.orEmpty().count(::unread) + groups.count { it.unread > 0 }
    fun updateContact(id: String, change: (PhoneContactPreferences) -> PhoneContactPreferences) {
        val owner = target ?: return
        val revision = contactStore.captureRevision()
        appearanceScope.launch {
            attemptPhone { contactStore.update(owner, id, revision, change) }
                .onSuccess { preferencesRevision++ }
                .onFailure {
                    android.widget.Toast.makeText(context, it.message ?: "Could not save contact preferences.",
                        android.widget.Toast.LENGTH_SHORT).show()
                }
        }
    }
    val musicStore = remember(context.applicationContext) { PhoneMusicStore(context.applicationContext) }
    val musicWorldId = inbox?.worldId
    val maintenance by AppDataMaintenanceCoordinator.Global.state.collectAsState()
    var musicConfig by remember(musicWorldId, maintenance.revision) {
        mutableStateOf(musicWorldId?.let(musicStore::read) ?: PhoneMusicConfig(visible = false))
    }
    fun updateMusic(config: PhoneMusicConfig) {
        val worldId = musicWorldId ?: return
        if (maintenance.isReplacingData) return
        val revision = maintenance.revision
        musicConfig = config
        if (!config.visible && section == "music") section = "home"
        appearanceScope.launch(start = CoroutineStart.UNDISPATCHED) {
            attemptPhone { withContext(NonCancellable) { musicStore.write(worldId, config, revision) } }.onFailure { error ->
                if (maintenance.revision == revision && musicConfig == config) musicConfig = musicStore.read(worldId)
                android.widget.Toast.makeText(context, error.message ?: "Could not save Music.",
                    android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
    val musicActive = musicConfig.visible && musicWorldId != null &&
        contact == null && section in listOf("home", "music")
    val localPlayback = rememberLocalPlayback(musicConfig.visible && musicWorldId != null && musicConfig.tracks.isNotEmpty())
    val playbackState = rememberLocalPlaybackState(localPlayback, musicWorldId, musicActive)
    val musicControls = LocalPlaybackActions(
        toggle = { musicWorldId?.let(localPlayback::toggle) },
        previous = { musicWorldId?.let(localPlayback::previous) },
        next = { musicWorldId?.let(localPlayback::next) },
        seek = { position -> musicWorldId?.let { localPlayback.seek(it, position) } },
        shuffle = { musicWorldId?.let(localPlayback::shuffle) },
        repeat = { musicWorldId?.let(localPlayback::repeat) },
        stop = { musicWorldId?.let(localPlayback::stop) }
    )
    LaunchedEffect(target) {
        ProactivePhoneSettings.arrivals.collect { (arrival, _) ->
            if (arrival == target) inboxRevision++
        }
    }
    val portraitRepo = app.profileImageRepository
    fun portrait(row: StoryPhoneActions.Contact): File? {
        target?.let { contactMedia.portrait(it, row.id) }?.let { return it }
        val portrait = when {
            row.id.startsWith("character:") -> portraitRepo?.resolveImage(ProfileImageKind.CHARACTER, row.id.substringAfter(':'))
            row.id.startsWith("npc:") -> portraitRepo?.resolveImage(ProfileImageKind.NPC, row.id.substringAfter(':'))
            else -> null
        }
        return portrait ?: row.linkedPortraitId?.let { portraitRepo?.resolveImage(ProfileImageKind.CHARACTER, it) }
    }
    fun groupUi(summary: StoryPhoneActions.GroupSummary): PhoneGroupUi {
        val id = summary.group.key.groupId
        val members = summary.members.map { member ->
            val savedContact = inbox?.contacts?.firstOrNull { it.id == member.id }
            PhoneGroupContactUi(member.id, savedContact?.let(::savedName) ?: member.name, savedContact?.let(::portrait))
        }
        return PhoneGroupUi(id, summary.group.name, members,
            target?.let { contactMedia.portrait(it, "group:$id") },
            target?.let { contactMedia.wallpaper(it, "group:$id") },
            summary.latest?.let { row ->
                val text = if (row.message.hasPhoto && row.message.text == PhonePhotoContract.PHOTO_ONLY) "Photo" else row.message.text
                "${row.senderName}: $text"
            }, summary.latest?.sequence, summary.unread > 0)
    }
    val visibleGroup = groups.firstOrNull { it.group.key.groupId == openGroupId }?.let(::groupUi)
    LaunchedEffect(target, visibleGroup?.id, recentNotices, locked) {
        val id = visibleGroup?.id ?: return@LaunchedEffect
        if (locked || target == null) return@LaunchedEffect
        val read = notificationRows.filter { it.unread && it.notice.link.kind == PhoneActivityKind.GROUP_TEXT &&
            it.notice.link.destination == id }.map(PhoneNoticeRow::notice)
        if (read.isNotEmpty()) updateNotifications { notificationState.markRead(it, read) }
    }
    val groupContacts = inbox?.contacts.orEmpty().filter { it.id in inbox?.groupEligibleIds.orEmpty() }
        .map { PhoneGroupContactUi(it.id, savedName(it), portrait(it)) }
    fun showGroup(id: String) { section = "texts"; contactId = null; openGroupId = id }
    val contactPortrait = remember(target, contact?.id, contact?.linkedPortraitId, inboxRevision, preferencesRevision) {
        contact?.let(::portrait)
    }
    val contactWallpaper = remember(target, contact?.id, preferencesRevision) {
        if (target != null && contact != null) contactMedia.wallpaper(target, contact.id) else null
    }
    val drafts = rememberSaveableStateHolder()
    val replyEngine = remember(app, phone) { PhoneReplyEngine(app.chatRepository, app.modelProvider, phone) }
    fun back() {
        if (locked) onClose()
        else if (groupEditor) groupEditor = false
        else if (returnToGroupFromGallery != null) {
            showGroup(returnToGroupFromGallery!!); returnToGroupFromGallery = null
        }
        else if (openGroupId != null) { openGroupId = null; galleryShare = null; inboxRevision++ }
        else if (editContactId != null) editContactId = null
        else if (contactId != null) { contactId = null; galleryShare = null; inboxRevision++ }
        else if (section != "home") section = "home"
        else onClose()
    }
    BackHandler { back() }
    PersonaPhoneTheme(look) {
    Surface(Modifier.fillMaxSize().testTag("persona_phone"), color = MaterialTheme.colorScheme.background) {
        Scaffold(
            modifier = Modifier.fillMaxSize().imePadding(),
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                if (!locked && (section != "home" || contact != null || editingContact != null || inbox == null)) TopAppBar(
                    title = {
                        if (visibleGroup != null) Text(visibleGroup.name, maxLines = 1)
                        else if (editingContact != null) Text("Contact details")
                        else if (contact != null) {
                            Row(verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                PhoneAvatar(savedName(contact), contactPortrait, size = 38.dp, header = true)
                                Text(savedName(contact), style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        } else Text(when (section) {
                            "texts" -> "Messages"
                            "contacts" -> "Contacts"
                            "pulse" -> "World Pulse"
                            "settings" -> "Phone Settings"
                            "music" -> "Music"
                            "gallery" -> "Gallery"
                            "notifications" -> "Notifications"
                            "notes" -> "Notes"
                            "calendar" -> "Calendar"
                            else -> "Persona’s Phone"
                        })
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                    navigationIcon = {
                        IconButton(onClick = ::back) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back on the phone")
                        }
                    },
                    actions = {
                        if (section != "home" || contact != null) IconButton(onClick = {
                            section = "home"; contactId = null; editContactId = null; openGroupId = null
                            returnToGroupFromGallery = null; galleryShare = null; inboxRevision++
                        }) { Icon(Icons.Default.Home, "Phone home") }
                        IconButton(onClick = onClose, modifier = Modifier.testTag("phone_return_story")) {
                            Icon(Icons.Default.Close, "Return to Story")
                        }
                    },
                    windowInsets = WindowInsets(0, 0, 0, 0)
                )
            }
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding).clipToBounds()) {
                when {
                    candidates == null || (target != null && loaded == null) ->
                        CircularProgressIndicator(Modifier.align(Alignment.Center))
                    candidates.isNullOrEmpty() -> PhoneNotice("Add a Persona to this story to open their phone.")
                    persona == null -> Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Whose phone are you opening?", style = MaterialTheme.typography.titleMedium)
                        candidates.orEmpty().forEach { (id, name) ->
                            OutlinedButton(onClick = { personaId = id }) { Text(name) }
                        }
                    }
                    target == null -> Unit
                    inbox == null -> PhoneNotice(loaded?.exceptionOrNull()?.message ?: "This phone isn't available.")
                    locked -> PhoneLockScreen(look,
                        remember(target, lockPhotoRevision) { contactMedia.wallpaper(target, LOCK_SCREEN_APPEARANCE_ID) },
                        notificationOptions, notificationRows,
                        onUnlock = { manuallyLocked = false; unlocked = true }, onStory = onClose)
                    section == "notifications" -> PhoneNotificationCenter(notificationRows,
                        onOpen = { item ->
                            updateNotifications { notificationState.markRead(it, item) }
                            when (item.link.kind) {
                                PhoneActivityKind.TEXT -> if (inbox.contacts.any { it.id == item.link.destination }) {
                                    section = "texts"; openGroupId = null; contactId = item.link.destination
                                }
                                PhoneActivityKind.GROUP_TEXT -> if (groups.any { it.group.key.groupId == item.link.destination }) {
                                    showGroup(item.link.destination)
                                }
                                PhoneActivityKind.PULSE -> if (look.pulseEnabled) {
                                    val parts = item.link.destination.split('\u0000', limit = 2)
                                    if (parts.size == 2) { pulseLocation = parts[0] to parts[1]; section = "pulse" }
                                }
                                PhoneActivityKind.CALENDAR -> { calendarEventId = item.link.destination; section = "calendar" }
                            }
                        }, onRead = { item -> updateNotifications { notificationState.markRead(it, item) } },
                        onDismiss = { item -> updateNotifications { notificationState.dismiss(it, item) } },
                        onClear = { updateNotifications { notificationState.clear(it, recentNotices) } })
                    visibleGroup != null -> key(target, visibleGroup.id) {
                        PhoneGroupHost(target, visibleGroup, phone, replyEngine, contactMedia,
                            groupContacts + visibleGroup.members,
                            galleryShare?.takeIf { it.first == "group:${visibleGroup.id}" }?.second,
                            onSharedPhotosAccepted = { galleryShare = null },
                            onChanged = { inboxRevision++ },
                            chooseGallery = {
                                returnToGroupFromGallery = visibleGroup.id
                                openGroupId = null; section = "gallery"
                            },
                            manage = { groupEditor = true })
                    }
                    section == "notes" && organizerScope != null -> PhoneNotesPage(organizerScope) { reviewedNote = target to it }
                    section == "calendar" && organizerScope != null -> PhoneCalendarPage(organizerScope, initialEventId = calendarEventId)
                    editingContact != null -> key(target, editingContact.id) {
                        PhoneContactEditor(editingContact, preferences(editingContact),
                            onSave = { alias, pinned ->
                                updateContact(editingContact.id) { it.copy(alias = alias, pinned = pinned) }
                                editContactId = null
                            }, onCancel = { editContactId = null }, target = target, mediaStore = contactMedia,
                            onMediaChanged = { preferencesRevision++ })
                    }
                    contact != null -> drafts.SaveableStateProvider("${target.personaId}:${contact.id}") {
                        PhoneThread(target, persona.second, contact, phone, replyEngine, inbox.campaignLinked,
                            displayName = savedName(contact),
                            wallpaper = contactWallpaper,
                            onReadPosition = { position ->
                                updateContact(contact.id) { it.markRead(position) }
                                val visible = recentNotices.filter { it.link.kind == PhoneActivityKind.TEXT &&
                                    it.link.destination == contact.id }
                                if (visible.isNotEmpty()) updateNotifications { notificationState.markRead(it, visible) }
                            },
                            onContactDetails = { editContactId = contact.id },
                            sharedPhotos = galleryShare?.takeIf { it.first == contact.id }?.second,
                            onSharedPhotoAccepted = { galleryShare = null })
                    }
                    section == "texts" || section == "contacts" -> Column(Modifier.fillMaxSize()) {
                        OutlinedTextField(search, { search = it }, modifier = Modifier.fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp).testTag("phone_contact_search"),
                            shape = RoundedCornerShape(26.dp),
                            label = { Text("Find a contact") }, singleLine = true,
                            leadingIcon = { Icon(Icons.Default.Search, null) },
                            trailingIcon = if (search.isNotEmpty()) ({ IconButton(onClick = { search = "" }) {
                                Icon(Icons.Default.Close, "Clear search")
                            } }) else null)
                        TextButton(onClick = { openGroupId = null; groupEditor = true },
                            modifier = Modifier.testTag("phone_create_group")) { Text("New group") }
                        val filtered = inbox.contacts.filter { row ->
                            row.name.contains(search.trim(), ignoreCase = true) ||
                                savedName(row).contains(search.trim(), ignoreCase = true)
                        }
                        val pinned = filtered.filter { preferences(it).pinned }
                        val unpinned = filtered.filterNot { preferences(it).pinned }
                        val directoryOnly = section == "contacts"
                        val recent = if (directoryOnly) emptyList() else unpinned.filter { it.latest != null }
                        val directory = (if (directoryOnly) unpinned else unpinned.filter { it.latest == null })
                            .sortedBy { savedName(it).lowercase() }
                        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("phone_contacts"),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 5.dp, bottom = 18.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            val filteredGroups = groups.filter { it.group.name.contains(search.trim(), ignoreCase = true) }
                            if (filteredGroups.isNotEmpty()) {
                                item(key = "Group conversations") { Text("Group conversations", Modifier.padding(12.dp)) }
                                items(filteredGroups, key = { "group:${it.group.key.groupId}" }) { summary ->
                                    PhoneGroupInboxRow(groupUi(summary)) { showGroup(summary.group.key.groupId) }
                                }
                            }
                            if (filtered.isEmpty() && filteredGroups.isEmpty()) item {
                                PhoneNotice(if (search.isNotBlank()) "No matching contacts." else "No contacts yet.")
                            }
                            listOf("Pinned" to pinned, "Recent conversations" to recent, "All contacts" to directory)
                                .filter { it.second.isNotEmpty() }.forEach { (heading, contacts) ->
                                    item(key = heading) {
                                        Text(heading, Modifier.padding(start = 14.dp, top = 12.dp, bottom = 5.dp),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    items(contacts, key = { it.id }) { row ->
                                        val image = remember(target, row.id, row.linkedPortraitId, inboxRevision, preferencesRevision) { portrait(row) }
                                        Surface(onClick = { contactId = row.id }, shape = RoundedCornerShape(20.dp),
                                            color = MaterialTheme.colorScheme.surface,
                                            modifier = Modifier.fillMaxWidth().testTag("phone_contact_${row.id}")) {
                                            Row(Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
                                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                                verticalAlignment = Alignment.CenterVertically) {
                                                PhoneAvatar(savedName(row), image)
                                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                                    Text(savedName(row), style = MaterialTheme.typography.titleMedium,
                                                        fontWeight = if (unread(row)) FontWeight.Bold else FontWeight.Medium,
                                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    if (directoryOnly && preferences(row).alias.isNotBlank()) {
                                                        Text(row.name, style = MaterialTheme.typography.bodySmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                    } else if (!directoryOnly) row.latest?.let { latest ->
                                                        Text((if (latest.speaker == Speaker.PERSONA) "You: " else "") +
                                                            (when {
                                                                latest.text != PhonePhotoContract.PHOTO_ONLY || !latest.hasPhoto -> latest.text
                                                                latest.attachmentCount == 1 -> "Photo"
                                                                else -> "${latest.attachmentCount} photos"
                                                            }),
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                                            fontWeight = if (unread(row)) FontWeight.SemiBold else FontWeight.Normal,
                                                            style = MaterialTheme.typography.bodySmall)
                                                    }
                                                }
                                                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                    if (!directoryOnly) row.latest?.let {
                                                        Text(phoneTime(it.timestamp), style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                    }
                                                    if (unread(row)) Box(Modifier.size(9.dp)
                                                        .background(MaterialTheme.colorScheme.primary, CircleShape)
                                                        .testTag("phone_unread_${row.id}")
                                                        .semantics { contentDescription = "Unread conversation" })
                                                    if (preferences(row).pinned) Icon(Icons.Default.PushPin, "Pinned",
                                                        modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                                                }
                                                IconButton(onClick = { editContactId = row.id },
                                                    modifier = Modifier.testTag("phone_contact_details_${row.id}")) {
                                                    Icon(Icons.Default.MoreVert, "Contact details")
                                                }
                                            }
                                        }
                                    }
                                }
                        }
                    }
                    section == "pulse" && look.pulseEnabled -> PhonePulse(target, phone, app.pulseModelSettings, app.modelProvider,
                        inbox.pulseCampaignLinked, initialLocation = pulseLocation)
                    section == "gallery" -> key(target) {
                        PhoneGalleryPage(target, phone, inbox.contacts.map { it.id to savedName(it) } +
                            groups.map { "group:${it.group.key.groupId}" to it.group.name },
                            onWallpaper = { jpeg ->
                                val revision = phoneAppearance.setGalleryWallpaper(target.personaId, jpeg)
                                look = phoneAppearance.read(target.personaId).copy(photoRevision = revision)
                            },
                            onShare = { id, bytes ->
                                galleryShare = id to listOf(bytes)
                                returnToGroupFromGallery = null
                                if (id.startsWith("group:")) showGroup(id.substringAfter(':'))
                                else { section = "texts"; contactId = id }
                            }, inboxRevision = inboxRevision, onShareMultiple = { id, images ->
                                galleryShare = id to images
                                returnToGroupFromGallery = null
                                if (id.startsWith("group:")) showGroup(id.substringAfter(':'))
                                else { section = "texts"; contactId = id }
                            })
                    }
                    section == "music" && musicConfig.visible -> key(musicWorldId) {
                        PhoneMusicPage(musicConfig, playbackState, ::updateMusic,
                            onPlay = { queue, start, shuffle ->
                                if (musicWorldId == null) "This world is unavailable."
                                else localPlayback.playQueue(musicWorldId, queue, start, shuffle)
                            }, controls = musicControls)
                    }
                    section == "settings" -> PhoneAppearancePage(target.personaId, persona.second, look, phoneAppearance, ::updateLook) {
                        PhoneNotificationSettings(target, notificationOptions, contactMedia,
                            onOptions = { options -> updateNotifications { notificationState.options(it, options) } },
                            onPhotoChanged = { lockPhotoRevision++ },
                            onLock = { manuallyLocked = true })
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Show Music")
                                Text("Applies to this world or standalone story. Hiding Music keeps saved playlists.",
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(checked = musicConfig.visible, onCheckedChange = {
                                updateMusic(musicConfig.copy(visible = it))
                            }, modifier = Modifier.testTag("phone_enable_music"))
                        }
                    }
                    else -> {
                        val recent = inbox.contacts.filter { it.latest != null }.let { candidates ->
                            candidates.filter(::unread).ifEmpty { candidates }
                                .maxByOrNull { it.latest?.timestamp ?: Long.MIN_VALUE }
                        }
                        PersonaPhoneLauncher(
                            look = look,
                            wallpaperPhoto = phoneAppearance.file(target.personaId),
                            personaName = persona.second,
                            onMessages = { section = "texts" },
                            onPulse = { section = "pulse" },
                            onSettings = { section = "settings" },
                            onClose = onClose,
                            recent = recent,
                            onRecent = { id -> section = "texts"; contactId = id },
                            musicVisible = musicConfig.visible,
                            onMusic = { section = "music" },
                            localPlaybackState = playbackState,
                            localTrack = musicConfig.tracks.find { playbackState.mediaId?.substringAfter(':') == it.id },
                            musicControls = musicControls,
                            onContacts = { section = "contacts" },
                            unreadConversations = unreadCount,
                            recentDisplayName = recent?.let(::savedName),
                            recentUnread = recent?.let(::unread) == true,
                            onGallery = { section = "gallery" },
                            onNotifications = { section = "notifications"; inboxRevision++ },
                            unreadNotifications = notificationRows.count(PhoneNoticeRow::unread),
                            onNotes = { section = "notes" },
                            onCalendar = { calendarEventId = null; section = "calendar" },
                            recentGroup = groups.firstOrNull { it.latest != null &&
                                (it.latest.message.timestamp >= (recent?.latest?.timestamp ?: Long.MIN_VALUE) || it.unread > 0) }
                                ?.let(::groupUi),
                            onRecentGroup = ::showGroup
                        )
                    }
                }
            }
        }
    }
    if (groupEditor && target != null && !locked) PhoneGroupEditorDialog(visibleGroup,
        groupContacts,
        onDismiss = { groupEditor = false },
        onSave = { name, ids ->
            val id = phone.saveGroup(target, visibleGroup?.id, name, ids)
            inboxRevision++
            groupEditor = false
            showGroup(id)
        })
    if (target != null && !locked) reviewedNote?.takeIf { it.first == target }?.let { (_, draft) ->
        PhoneStoryNoteReview(draft, "Review note for Story", onDismiss = { reviewedNote = null }) {
            phone.saveReviewedPhoneNote(target, it)
        }
    }
    }
}

/** A phone shell, not a second narrative engine. All routes use the existing phone actions. */
@Composable
internal fun PersonaPhoneLauncher(
    look: PhoneLook,
    wallpaperPhoto: File?,
    personaName: String,
    onMessages: () -> Unit,
    onPulse: () -> Unit,
    onSettings: () -> Unit,
    onClose: () -> Unit,
    recent: StoryPhoneActions.Contact? = null,
    onRecent: (String) -> Unit = {},
    musicVisible: Boolean = false,
    onMusic: () -> Unit = {},
    localPlaybackState: LocalPlaybackState = LocalPlaybackState(),
    localTrack: LocalAudioTrack? = null,
    musicControls: LocalPlaybackActions = LocalPlaybackActions(),
    onContacts: (() -> Unit)? = null,
    unreadConversations: Int = 0,
    recentDisplayName: String? = null,
    recentUnread: Boolean = false,
    onGallery: (() -> Unit)? = null,
    onNotifications: (() -> Unit)? = null,
    unreadNotifications: Int = 0,
    onNotes: (() -> Unit)? = null,
    onCalendar: (() -> Unit)? = null,
    recentGroup: PhoneGroupUi? = null,
    onRecentGroup: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val time by produceState(System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            kotlinx.coroutines.delay(60_000L)
        }
    }
    // The device clock is display-only; it is not the narrative clock.
    val date = remember(time, context) {
        val locale = context.resources.configuration.locales[0]
        val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "EEEMMMd")
        java.text.SimpleDateFormat(pattern, locale).format(Date(time))
    }
    Box(Modifier.fillMaxSize().testTag("phone_launcher")) {
        PhoneWallpaperPanel(look, wallpaperPhoto, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
            Color.Black.copy(alpha = .65f), Color.Black.copy(alpha = .30f), Color.Black.copy(alpha = .65f)
        ))))
        Column(
            Modifier.align(Alignment.Center).widthIn(max = 480.dp).fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 12.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("$personaName’s phone", color = Color.White,
                    style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Surface(color = Color.Black.copy(alpha = .42f), shape = CircleShape) {
                    IconButton(onClick = onClose, modifier = Modifier.testTag("phone_return_story")) {
                        Icon(Icons.Default.Close, "Return to Story", tint = Color.White)
                    }
                }
            }
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(Modifier.height(22.dp))
                Text(date, color = Color.White, style = MaterialTheme.typography.titleMedium)
                Text(phoneTime(time), color = Color.White,
                    style = MaterialTheme.typography.displayLarge,
                    modifier = Modifier.testTag("phone_launcher_clock"))
                Spacer(Modifier.height(28.dp))
                if (musicVisible && localPlaybackState.activeHere) {
                    LocalNowPlayingCard(localPlaybackState, localTrack, musicControls, compact = true, onOpen = onMusic)
                    Spacer(Modifier.height(20.dp))
                }
                if (recentGroup != null) {
                    PhoneGroupInboxRow(recentGroup) { onRecentGroup(recentGroup.id) }
                    Spacer(Modifier.height(20.dp))
                } else if (recent != null && recent.latest != null) {
                    val latest = recent.latest
                    Surface(
                        onClick = { onRecent(recent.id) },
                        modifier = Modifier.fillMaxWidth().testTag("phone_recent_widget"),
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = .96f)
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Default.ChatBubbleOutline, contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                Text(if (recentUnread) "New message" else "Messages", style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(phoneTime(latest.timestamp), style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(recentDisplayName ?: recent.name, style = MaterialTheme.typography.titleMedium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(latest.text, style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                    PhoneAppTile("Settings", Icons.Default.Settings, "phone_settings",
                        Modifier.widthIn(max = 100.dp), onSettings)
                    if (onContacts != null) PhoneAppTile("Contacts", Icons.Default.Person, "phone_directory",
                        Modifier.widthIn(max = 100.dp), onContacts)
                    if (onGallery != null) PhoneAppTile("Gallery", Icons.Default.Image, "phone_gallery",
                        Modifier.widthIn(max = 100.dp), onGallery)
                }
                if (onNotifications != null || onNotes != null || onCalendar != null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                        if (onNotifications != null) PhoneAppTile("Notifications", Icons.Default.Notifications,
                            "phone_notifications", Modifier.widthIn(max = 100.dp), onNotifications, unreadNotifications)
                        if (onNotes != null) PhoneAppTile("Notes", Icons.Default.Edit,
                            "phone_notes", Modifier.widthIn(max = 100.dp), onNotes)
                        if (onCalendar != null) PhoneAppTile("Calendar", Icons.Default.DateRange,
                            "phone_calendar", Modifier.widthIn(max = 100.dp), onCalendar)
                    }
                }
                Spacer(Modifier.height(20.dp))
            }
            Surface(
                modifier = Modifier.fillMaxWidth().testTag("phone_launcher_dock"),
                shape = RoundedCornerShape(28.dp),
                color = Color.Black.copy(alpha = .46f)
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.Top
                ) {
                    PhoneAppTile("Messages", Icons.Default.ChatBubbleOutline, "phone_texting",
                        Modifier.weight(1f), onMessages, badgeCount = unreadConversations)
                    if (look.pulseEnabled) PhoneAppTile("World Pulse", Icons.Default.Public,
                        "phone_world_pulse", Modifier.weight(1f), onPulse)
                    if (musicVisible) PhoneAppTile("Music", Icons.Default.MusicNote,
                        "phone_music", Modifier.weight(1f), onMusic)
                }
            }
        }
    }
}

@Composable
private fun PhoneAppTile(title: String, icon: ImageVector, tag: String, modifier: Modifier,
    onOpen: () -> Unit, badgeCount: Int = 0
) {
    Column(
        modifier.clip(RoundedCornerShape(18.dp))
            .clickable(role = Role.Button, onClick = onOpen)
            .testTag(tag).padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box {
            Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(56.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, modifier = Modifier.size(28.dp))
                }
            }
            if (badgeCount > 0) Badge(Modifier.align(Alignment.TopEnd).offset(x = 5.dp, y = (-5).dp)
                .testTag("phone_messages_unread_badge").semantics {
                    contentDescription = "$badgeCount unread conversations"
                }) { Text(if (badgeCount > 99) "99+" else badgeCount.toString()) }
        }
        Surface(shape = RoundedCornerShape(8.dp), color = Color.Black.copy(alpha = .65f)) {
            Text(title, color = Color.White, style = MaterialTheme.typography.labelMedium,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp))
        }
    }
}

@Composable
private fun PhoneAvatar(name: String, image: File?, size: Dp = 46.dp, header: Boolean = false) {
    val modifier = Modifier.size(size).then(
        if (header) Modifier.testTag(if (image != null) "phone_header_portrait" else "phone_header_initial") else Modifier
    )
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = modifier) {
        Box(contentAlignment = Alignment.Center) {
            Text(name.firstOrNull()?.uppercase().orEmpty(), color = MaterialTheme.colorScheme.onPrimaryContainer)
            if (image != null) PhoneLocalImage(image, Modifier.fillMaxSize().clip(CircleShape), image.lastModified())
        }
    }
}

/** A client-only handoff state, never an assistant message, or part of history. */
@Composable
private fun PhoneTypingBubble(contactName: String) {
    Surface(
        shape = RoundedCornerShape(22.dp, 22.dp, 22.dp, 6.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.testTag("phone_typing_bubble").semantics {
            liveRegion = LiveRegionMode.Polite
            contentDescription = "$contactName is replying"
        }
    ) {
        Row(
            Modifier.padding(horizontal = 15.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            repeat(3) { index ->
                Box(Modifier.size(7.dp).background(
                    MaterialTheme.colorScheme.onSurface.copy(alpha = .43f + index * .15f), CircleShape
                ))
            }
        }
    }
}

@Composable
private fun phoneTime(epoch: Long): String {
    val context = LocalContext.current
    return remember(epoch, context) { android.text.format.DateFormat.getTimeFormat(context).format(Date(epoch)) }
}

@Composable
private fun PhoneNotice(text: String) {
    Text(text, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private sealed interface PhoneTextPreview {
    data class Draft(val text: String, val photos: List<ByteArray>) : PhoneTextPreview
    data class Retry(val id: String) : PhoneTextPreview
    data class History(val replyId: String, val continueReply: Boolean = false) : PhoneTextPreview
}

@Composable
internal fun PhoneThread(
    target: StoryPhoneActions.Target,
    personaName: String,
    contact: StoryPhoneActions.Contact,
    phone: StoryPhoneActions,
    engine: PhoneReplyEngine,
    campaignLinked: Boolean,
    displayName: String = contact.name,
    onReadPosition: (PhoneStore.MessagePosition) -> Unit = {},
    onContactDetails: (() -> Unit)? = null,
    sharedPhotos: List<ByteArray>? = null,
    onSharedPhotoAccepted: () -> Unit = {},
    wallpaper: File? = null
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val readCallback by rememberUpdatedState(onReadPosition)
    var authorMenu by remember { mutableStateOf(false) }
    var messages by remember { mutableStateOf<List<PhoneMessage>>(emptyList()) }
    var older by remember { mutableStateOf<PhoneStore.HistoryCursor?>(null) }
    var loadingOlder by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }
    var draft by rememberSaveable { mutableStateOf("") }
    var requestRunning by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var savedNotice by remember { mutableStateOf<String?>(null) }
    var reviewing by remember { mutableStateOf<List<PhoneMessage>?>(null) }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var shownMenu by remember { mutableStateOf<String?>(null) }
    var replayAvailable by remember { mutableStateOf(false) }
    var menuPending by remember { mutableStateOf<String?>(null) }
    var proactiveDialog by remember { mutableStateOf(false) }
    var rule by remember(target, contact.id) { mutableStateOf(phone.proactiveSettings.current(target.chatId)) }
    var changingRule by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<PhoneMessage?>(null) }
    var deleting by remember { mutableStateOf<PhoneMessage?>(null) }
    var mutationRunning by remember { mutableStateOf(false) }
    var detailsFor by remember { mutableStateOf<PhoneMessage?>(null) }
    var inspection by remember(target, contact.id) { mutableStateOf<PhoneTextPreview?>(null) }
    var pickedPhotos by remember(target, contact.id) { mutableStateOf<List<ByteArray>>(emptyList()) }
    var draftLoaded by remember(target, contact.id) { mutableStateOf(false) }
    data class ViewingPhoto(val index: Int, val group: List<PhoneStore.Attachment>)
    var viewingPhoto by remember(target, contact.id) { mutableStateOf<ViewingPhoto?>(null) }
    var savingGalleryPhoto by remember { mutableStateOf(false) }
    var gallerySaveError by remember { mutableStateOf<String?>(null) }
    val galleryStore = remember(context.applicationContext) { PhoneGalleryStore(context.applicationContext) }
    var preparingPhoto by remember { mutableStateOf(false) }
    val consumeSharedPhoto by rememberUpdatedState(onSharedPhotoAccepted)
    suspend fun replacePhotos(
        images: List<ByteArray>,
        revision: com.example.domain.repository.AppDataRevision = phone.draftRevision()
    ) {
        require(images.size <= PhoneStore.MAX_ATTACHMENTS) {
            "A text can have up to four photos. Remove a photo or choose fewer."
        }
        phone.saveDraftPhotos(target, contact.id, images, revision)
        pickedPhotos = images
    }
    LaunchedEffect(target, contact.id) {
        attemptPhone { phone.draftPhotos(target, contact.id) }
            .onSuccess { pickedPhotos = it }
            .onFailure { notice = it.message ?: "This draft could not be reopened." }
        draftLoaded = true
    }
    LaunchedEffect(sharedPhotos, draftLoaded) {
        if (draftLoaded && sharedPhotos != null) {
            preparingPhoto = true
            try {
                attemptPhone { replacePhotos(pickedPhotos + sharedPhotos) }
                    .onFailure { notice = it.message ?: "These Gallery photos could not be attached." }
            } finally {
                preparingPhoto = false
                consumeSharedPhoto()
            }
        }
    }
    val pickPhoto = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(PhoneStore.MAX_ATTACHMENTS)
    ) { uris ->
        if (uris.isNotEmpty() && draftLoaded && !requestRunning && !preparingPhoto) {
            preparingPhoto = true
            notice = null
            val revision = phone.draftRevision()
            scope.launch {
                try {
                    attemptPhone {
                        require(uris.size + pickedPhotos.size <= PhoneStore.MAX_ATTACHMENTS) {
                            "A text can have up to four photos. Remove a photo or choose fewer."
                        }
                        replacePhotos(pickedPhotos + uris.map { CharacterPhotoBank.prepareJpeg(context, it) }, revision)
                    }.onFailure { notice = it.message ?: "The selected photos could not be attached." }
                } finally { preparingPhoto = false }
            }
        }
    }
    LaunchedEffect(target, contact.id) {
        attemptPhone { phone.messagePage(target, contact.id) }
            .onSuccess { page -> messages = page.messages; older = page.older; ready = true }
            .onFailure { notice = it.message ?: "This thread could not be loaded." }
    }
    val lastVisibleId = messages.lastOrNull()?.id
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(target, contact.id, ready, lastVisibleId, lifecycle) {
        if (ready && lastVisibleId != null) {
            lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                attemptPhone { phone.messagePosition(target, contact.id, lastVisibleId) }
                    .getOrNull()?.let(readCallback)
            }
        }
    }
    fun updateVisible(id: String, updated: PhoneMessage?) {
        val index = messages.indexOfFirst { it.id == id }
        messages = when {
            index < 0 && updated != null -> messages + updated
            index < 0 -> messages
            updated == null -> messages.filterNot { it.id == id }
            else -> messages.toMutableList().also { it[index] = updated }
        }
        if (updated == null) selected -= id
    }
    LaunchedEffect(target, contact.id) {
        ProactivePhoneSettings.arrivals.collect { (arrival, who) ->
            if (arrival == target && who == contact.id) {
                attemptPhone { phone.messagePage(target, contact.id) }.onSuccess { page ->
                    page.messages.filter { row -> messages.none { it.id == row.id } }.forEach { row ->
                        updateVisible(row.id, row)
                    }
                }
            }
        }
    }
    fun openMenu(message: PhoneMessage) {
        menuPending = message.id
        scope.launch {
            val allowed = message.speaker == Speaker.CONTACT &&
                (attemptPhone { phone.canRegenerateText(target, contact.id, message.id) }.getOrNull() == true)
            if (menuPending == message.id) {
                replayAvailable = allowed
                shownMenu = message.id
                menuPending = null
            }
        }
    }
    fun loadOlder() {
        val cursor = older ?: return
        if (loadingOlder || requestRunning || mutationRunning) return
        loadingOlder = true
        notice = null
        scope.launch {
            try {
                attemptPhone { phone.messagePage(target, contact.id, cursor) }
                    .onSuccess { page ->
                        val visible = messages.mapTo(hashSetOf()) { it.id }
                        messages = page.messages.filterNot { it.id in visible } + messages
                        older = page.older
                    }
                    .onFailure { notice = it.message ?: "Older texts could not be loaded." }
            } finally { loadingOlder = false }
        }
    }
    fun send(retryId: String? = null, regenerateId: String? = null, continuation: Boolean = false, initiate: Boolean = false) {
        if (!ready || !draftLoaded || requestRunning || mutationRunning || loadingOlder || preparingPhoto ||
            (!initiate && retryId == null && regenerateId == null &&
                ((draft.isBlank() && pickedPhotos.isEmpty()) || draft.length > 4000))) return
        val sent = draft
        val sentPhotos = pickedPhotos
        requestRunning = true
        notice = null
        scope.launch {
            try {
                val pending = when {
                    initiate -> requireNotNull(phone.prepareInitiatedText(target, contact.id, automatic = false)) {
                        "This contact can’t text first yet. Finish any pending reply or wait a moment before nudging again."
                    }
                    regenerateId != null -> phone.prepareRegeneration(target, contact.id, regenerateId, continuation)
                    retryId != null -> phone.retryText(target, contact.id, retryId)
                    else -> withContext(NonCancellable) {
                        phone.prepareText(target, contact.id, UUID.randomUUID().toString(), sent,
                            System.currentTimeMillis(), sentPhotos).also {
                            if (draft == sent) draft = ""
                            updateVisible(it.messageId, phone.message(target, contact.id, it.messageId))
                            if (pickedPhotos === sentPhotos && sentPhotos.isNotEmpty()) {
                                attemptPhone { replacePhotos(emptyList()) }.onFailure {
                                    notice = "The text was saved, but its draft copies could not be cleared."
                                }
                            }
                        }
                    }
                }
                val replyId = engine.reply(pending)
                val reply = phone.message(target, contact.id, replyId)
                val followUp = phone.message(target, contact.id, "$replyId-2")
                updateVisible(replyId, reply)
                followUp?.let { updateVisible(it.id, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice = e.message ?: "The reply could not be generated."
            } finally { requestRunning = false }
        }
    }
    fun mutate(id: String, action: suspend () -> Unit) {
        if (requestRunning || mutationRunning || loadingOlder) return
        mutationRunning = true
        notice = null
        savedNotice = null
        scope.launch {
            try {
                attemptPhone { action(); phone.message(target, contact.id, id) }
                    .onSuccess { updateVisible(id, it) }
                    .onFailure { notice = it.message ?: "Could not update the text." }
            } finally { mutationRunning = false }
        }
    }
    val latest = messages.lastOrNull()
    val canSelectTexts = messages.isNotEmpty() && (contact.role == ContactRole.LEAD || campaignLinked)
    val canInspect = ready && draftLoaded && !requestRunning && !mutationRunning && !loadingOlder && !preparingPhoto &&
        (((draft.isNotBlank() || pickedPhotos.isNotEmpty()) && draft.length <= 4000) ||
            (draft.isBlank() && pickedPhotos.isEmpty() && latest?.speaker == Speaker.PERSONA))
    Box(Modifier.fillMaxSize()) {
        wallpaper?.let { PhoneConversationBackdrop(it, Modifier.matchParentSize()) }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selecting) {
                TextButton(onClick = { selecting = false; selected = emptySet() }) { Text("Cancel selection") }
                TextButton(enabled = selected.isNotEmpty(), onClick = {
                    reviewing = messages.filter { it.id in selected }; selected = emptySet(); selecting = false
                }) { Text("Review ${selected.size} selected") }
            } else {
                Spacer(Modifier.weight(1f))
                Box {
                    IconButton(onClick = { authorMenu = true }, modifier = Modifier.testTag("phone_author_tools")) {
                        Icon(Icons.Default.MoreVert, "Conversation options")
                    }
                    DropdownMenu(expanded = authorMenu, onDismissRequest = { authorMenu = false }) {
                        if (onContactDetails != null) DropdownMenuItem(text = { Text("Contact details") },
                            enabled = !requestRunning && !mutationRunning && !loadingOlder && !preparingPhoto,
                            onClick = {
                            authorMenu = false; onContactDetails()
                        }, modifier = Modifier.testTag("phone_thread_contact_details"))
                        if (canSelectTexts) DropdownMenuItem(text = { Text("Select texts") },
                            enabled = !requestRunning && !mutationRunning, onClick = {
                                authorMenu = false; selecting = true; selected = emptySet()
                            })
                        DropdownMenuItem(text = { Text("Check-ins") }, enabled = ready, onClick = {
                            authorMenu = false
                            rule = phone.proactiveSettings.current(target.chatId)
                            proactiveDialog = true
                        }, modifier = Modifier.testTag("phone_proactive_settings"))
                        DropdownMenuItem(text = { Text("Context Inspector") }, enabled = canInspect, onClick = {
                            authorMenu = false
                            inspection = if (draft.isNotBlank() || pickedPhotos.isNotEmpty()) PhoneTextPreview.Draft(draft, pickedPhotos)
                                else latest?.let { PhoneTextPreview.Retry(it.id) }
                        }, modifier = Modifier.testTag("phone_text_inspect_context"))
                    }
                }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("phone_messages"), reverseLayout = true,
            contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (requestRunning) item(key = "phone-typing-indicator") { PhoneTypingBubble(displayName) }
            items(messages.asReversed(), key = { it.id }) { message ->
                val persona = message.speaker == Speaker.PERSONA
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val maxBubbleWidth = maxWidth * .84f
                    Box(Modifier.align(if (persona) Alignment.CenterEnd else Alignment.CenterStart)
                        .widthIn(max = maxBubbleWidth)) {
                        Card(
                            onClick = {
                                if (!selecting) openMenu(message)
                                else if (message.id in selected) selected -= message.id
                                else if (selected.size < 32) selected += message.id
                            },
                            modifier = Modifier.testTag("phone_text_message_${message.id}"),
                            shape = if (persona) RoundedCornerShape(22.dp, 22.dp, 6.dp, 22.dp)
                                else RoundedCornerShape(22.dp, 22.dp, 22.dp, 6.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = if (persona) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = if (persona) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                            )
                        ) {
                            Column((if (message.hasPhoto) Modifier.widthIn(max = 242.dp).fillMaxWidth()
                                else Modifier.width(IntrinsicSize.Max)).padding(horizontal = 14.dp, vertical = 9.dp)) {
                                if (selecting) Text(if (message.id in selected) "✓ Selected" else "Tap to select",
                                    style = MaterialTheme.typography.labelSmall)
                                if (message.hasPhoto) {
                                    val photos by produceState<List<PhoneStore.Attachment>?>(null, target, contact.id, message) {
                                        value = attemptPhone { phone.messagePhotos(target, contact.id, message.id) }.getOrNull()
                                    }
                                    val attachments = photos.orEmpty()
                                    attachments.forEachIndexed { index, attachment ->
                                        val canView = !selecting
                                        PhonePhotoView(attachment.jpeg, if (persona) "Persona photo ${index + 1}" else "Photo ${index + 1} from $displayName",
                                            Modifier.fillMaxWidth().height(if (attachments.size > 1) 110.dp else 146.dp).testTag("phone_inline_photo")
                                                .clickable(enabled = canView, onClickLabel = "View photo ${index + 1}") {
                                                    gallerySaveError = null
                                                    viewingPhoto = ViewingPhoto(index, attachments)
                                                })
                                    }
                                    if (attachments.size < message.attachmentCount) {
                                        Text(if (photos == null) "Photo attachments" else "One or more photos could not be opened.",
                                            style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                                if (!message.hasPhoto || message.text != PhonePhotoContract.PHOTO_ONLY) {
                                    Text(message.text, style = MaterialTheme.typography.bodyLarge)
                                }
                                Text(phoneTime(message.timestamp), Modifier.padding(top = 3.dp).align(Alignment.End),
                                    style = MaterialTheme.typography.labelSmall, color = LocalContentColor.current.copy(alpha = .77f))
                            }
                        }
                        MessageMenu(
                            expanded = shownMenu == message.id,
                            onDismiss = { shownMenu = null },
                            onCopy = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText("Text message", message.text))
                                savedNotice = "Text copied."
                            },
                            onEdit = { editing = message },
                            onDelete = { deleting = message },
                            onRegenerate = if (persona || !replayAvailable) null else ({ send(regenerateId = message.id) }),
                            onContinue = if (!persona && replayAvailable && message.text.length < 3999) ({ send(regenerateId = message.id, continuation = true) }) else null,
                            onShowMetadata = if (persona) null else ({ detailsFor = message }),
                            mutationsEnabled = !requestRunning && !mutationRunning && !loadingOlder,
                            onSaveMemory = if (contact.role == ContactRole.LEAD || campaignLinked) ({
                                savedNotice = null
                                reviewing = listOf(message)
                            }) else null,
                            saveMemoryLabel = "Add to Story",
                            onInspectContext = if (persona || !replayAvailable) null else ({ inspection = PhoneTextPreview.History(message.id) })
                        )
                    }
                }
            }
            if (older != null) item(key = "older-texts") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    TextButton(
                        enabled = !loadingOlder && !requestRunning && !mutationRunning,
                        onClick = ::loadOlder,
                        modifier = Modifier.testTag("phone_load_older_texts")
                    ) { Text(if (loadingOlder) "Loading older texts…" else "Load older texts") }
                }
            }
            if (ready && messages.isEmpty() && older == null) item {
                PhoneNotice("No messages yet. Say hello!")
            }
        }
        notice?.let { Text(it, Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.error) }
        savedNotice?.let { Text(it, Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.primary) }
        if (!requestRunning && !loadingOlder && latest?.speaker == Speaker.PERSONA) {
            TextButton(onClick = { send(latest.id) }) { Text("Retry reply") }
        }
        if (preparingPhoto) Text("Preparing photo…", Modifier.padding(horizontal = 14.dp), style = MaterialTheme.typography.bodySmall)
        if (pickedPhotos.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pickedPhotos.forEachIndexed { index, photo ->
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        PhonePhotoView(photo, "Selected photo ${index + 1}", Modifier.size(48.dp))
                        IconButton(enabled = !requestRunning && !preparingPhoto, onClick = {
                            preparingPhoto = true
                            scope.launch {
                                try {
                                    attemptPhone { replacePhotos(pickedPhotos.filterIndexed { i, _ -> i != index }) }
                                        .onFailure { notice = it.message ?: "Could not remove this draft photo." }
                                } finally { preparingPhoto = false }
                            }
                        }) { Icon(Icons.Default.Close, "Remove photo ${index + 1}") }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            IconButton(enabled = ready && draftLoaded && !requestRunning && !loadingOlder && !preparingPhoto &&
                pickedPhotos.size < PhoneStore.MAX_ATTACHMENTS, onClick = {
                pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }, modifier = Modifier.testTag("phone_attach_photo")) { Icon(Icons.Default.Image, "Attach photo") }
            OutlinedTextField(draft, { draft = it }, modifier = Modifier.weight(1f).testTag("phone_text_composer"),
                shape = RoundedCornerShape(26.dp),
                label = { Text("Text $displayName") }, maxLines = 4,
                isError = draft.length > 4000, enabled = ready && !requestRunning && !loadingOlder)
            Button(onClick = { send() }, enabled = ready && draftLoaded && !requestRunning && !loadingOlder && !preparingPhoto &&
                (draft.isNotBlank() || pickedPhotos.isNotEmpty()) && draft.length <= 4000) {
                Text("Send")
            }
        }
    }
    }
    if (proactiveDialog) {
        val enabled = rule?.matches(target, contact.id) == true
        AlertDialog(
            onDismissRequest = { if (!changingRule) proactiveDialog = false },
            title = { Text("Proactive texts") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Let ${contact.name} text first in this Story. After four hours of inactivity, Android can run one automatic check-in per day using your Story model, even if Elsewhere is closed. Timing is approximate. Check-ins appear here, not as system notifications.")
                    if (!enabled && rule != null) Text("Enabling this contact replaces the chat’s current check-in contact.")
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Enable for this chat", modifier = Modifier.weight(1f))
                        Switch(checked = enabled, enabled = !changingRule, onCheckedChange = { next ->
                            changingRule = true
                            scope.launch {
                                try {
                                    attemptPhone { phone.configureProactive(target, contact.id, next) }
                                        .onFailure { notice = it.message ?: "Could not change check-ins." }
                                    rule = phone.proactiveSettings.current(target.chatId)
                                } finally { changingRule = false }
                            }
                        }, modifier = Modifier.testTag("phone_proactive_toggle"))
                    }
                    if (enabled) FilledTonalButton(
                        enabled = !requestRunning && !changingRule && !preparingPhoto &&
                            messages.lastOrNull()?.speaker != Speaker.PERSONA,
                        onClick = { proactiveDialog = false; send(initiate = true) },
                        modifier = Modifier.testTag("phone_proactive_nudge")
                    ) { Text("Let them text first") }
                }
            },
            confirmButton = { TextButton(enabled = !changingRule, onClick = { proactiveDialog = false }) { Text("Done") } }
        )
    }
    viewingPhoto?.let { viewed ->
        fun saveToCameraRoll(images: List<ByteArray>) {
            savingGalleryPhoto = true
            gallerySaveError = null
            scope.launch {
                try {
                    galleryStore.saveCopies(target, images, "Photo from conversation with $displayName")
                    viewingPhoto = null
                    savedNotice = if (images.size == 1) "Saved to camera roll." else "Saved ${images.size} photos to camera roll."
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { gallerySaveError = e.message ?: "Could not save these photos." }
                finally { savingGalleryPhoto = false }
            }
        }
        AlertDialog(onDismissRequest = { if (!savingGalleryPhoto) viewingPhoto = null },
            title = { Text("Photo ${viewed.index + 1} of ${viewed.group.size}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PhonePhotoView(viewed.group[viewed.index].jpeg, "Full photo", Modifier.fillMaxWidth().height(280.dp))
                    if (viewed.group.size > 1) {
                        Row {
                            TextButton(enabled = viewed.index > 0 && !savingGalleryPhoto,
                                onClick = { viewingPhoto = viewed.copy(index = viewed.index - 1) }) { Text("Previous") }
                            TextButton(enabled = viewed.index < viewed.group.lastIndex && !savingGalleryPhoto,
                                onClick = { viewingPhoto = viewed.copy(index = viewed.index + 1) }) { Text("Next") }
                        }
                        TextButton(enabled = !savingGalleryPhoto, onClick = { saveToCameraRoll(viewed.group.map { it.jpeg }) }) {
                            Text("Save all to Gallery")
                        }
                    }
                    gallerySaveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (savingGalleryPhoto) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(enabled = !savingGalleryPhoto, modifier = Modifier.testTag("phone_save_message_photo"),
                    onClick = { saveToCameraRoll(listOf(viewed.group[viewed.index].jpeg)) }) { Text("Save to Gallery") }
            },
            dismissButton = { TextButton(enabled = !savingGalleryPhoto, onClick = { viewingPhoto = null }) { Text("Done") } })
    }
    inspection?.let { operation ->
        val result by produceState<Result<PhoneTextInspection>?>(null, target, contact.id, operation) {
            value = null
            value = attemptPhone {
                when (operation) {
                    is PhoneTextPreview.Draft -> engine.inspectDraft(target, contact.id, operation.text, operation.photos)
                    is PhoneTextPreview.Retry -> engine.inspectRetry(target, contact.id, operation.id)
                    is PhoneTextPreview.History -> engine.inspectHistorical(target, contact.id, operation.replyId, operation.continueReply)
                }
            }
        }
        val title = when (operation) {
            is PhoneTextPreview.Draft -> "Send draft"
            is PhoneTextPreview.Retry -> "Retry latest outgoing text"
            is PhoneTextPreview.History -> if (operation.continueReply) "Continue saved reply" else "Regenerate saved reply"
        }
        PhoneTextContextInspectorDialog(contact.name, result, title,
            switchOperation = if (operation is PhoneTextPreview.History &&
                messages.any { it.id == operation.replyId && it.text.length < 3999 }) {
                { inspection = operation.copy(continueReply = !operation.continueReply) }
            } else null,
            switchLabel = if (operation is PhoneTextPreview.History && operation.continueReply)
                "Inspect Regenerate" else "Inspect Continue"
        ) { inspection = null }
    }
    detailsFor?.let { message ->
        val result by produceState<Result<PhoneGenerationDetails?>?>(null, target, contact.id, message.id) {
            value = attemptPhone { phone.textGenerationDetails(target, contact.id, message.id) }
        }
        TextGenerationDetailsDialog(result) { detailsFor = null }
    }
    editing?.let { message ->
        var replacement by remember(message.id) {
            mutableStateOf(message.text.takeUnless { message.hasPhoto && it == PhonePhotoContract.PHOTO_ONLY }.orEmpty())
        }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Edit text") },
            text = {
                ResourceTextField(replacement, { replacement = it }, "Text", maxLength = 4000,
                    modifier = Modifier.testTag("phone_text_edit_field"))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        editing = null
                        mutate(message.id) { phone.editText(target, contact.id, message, replacement) }
                    },
                    enabled = (message.hasPhoto || replacement.isNotBlank()) && replacement.length <= 4000,
                    modifier = Modifier.testTag("phone_text_confirm_edit")
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } }
        )
    }
    deleting?.let { message ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete this text?") },
            text = { Text("This removes only this text. Notes you already added to Story, Campaign, or World Canon are kept.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleting = null
                        mutate(message.id) { phone.deleteText(target, contact.id, message) }
                    },
                    modifier = Modifier.testTag("phone_text_confirm_delete")
                ) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } }
        )
    }
    reviewing?.let { messagesToReview ->
        val storyCharacter = contact.role == ContactRole.LEAD
        val sources = messagesToReview.map { it.id }
        PhoneReview(messagesToReview, personaName, contact.name, storyCharacter, campaignLinked, onClose = { reviewing = null }) { note, destination ->
            when (destination) {
                Destination.STORY_MEMORY -> {
                    phone.addTextToStory(target, contact.id, sources, note)
                    savedNotice = "Added to Story for $personaName and ${contact.name}."
                }
                Destination.PLAYTHROUGH_LORE, Destination.WORLD_CANON_DRAFT -> {
                    val id = UUID.randomUUID().toString()
                    phone.saveSelected(target, contact.id, id, sources, note, destination)
                    val title = "Text with ${contact.name}".take(160)
                    if (destination == Destination.WORLD_CANON_DRAFT) {
                        phone.queueWorldReview(target, contact.id, id, title)
                        savedNotice = "Saved as a draft in World Canon."
                    } else {
                        phone.saveCampaignNote(target, contact.id, id, title)
                        savedNotice = "Saved to the Campaign’s Discoveries."
                    }
                }
            }
        }
    }
}

@Composable
internal fun TextGenerationDetailsDialog(
    result: Result<PhoneGenerationDetails?>?,
    dismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Generation Details") },
        text = {
            val details = result?.getOrNull()
            when {
                result == null -> CircularProgressIndicator()
                result?.isFailure == true -> Text("Could not load generation details.")
                details == null -> Text("Generation details were not recorded for this text.")
                else -> Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Latest successful request for this text.", style = MaterialTheme.typography.bodySmall)
                    listOf(
                        "Requested model" to details.requestedModel,
                        "Resolved model" to details.resolvedModel,
                        "Provider" to details.provider,
                        "Prompt tokens" to details.promptTokens,
                        "Completion tokens" to details.completionTokens,
                        "Total tokens" to details.totalTokens,
                        "Reasoning tokens" to details.reasoningTokens,
                        "Cached tokens" to details.cachedTokens,
                        "Reported cost" to details.reportedCost?.let { "$" + it },
                        "Finish reason" to details.finishReason,
                        "Generation time" to details.durationMs?.let { "$it ms" },
                        "Current images sent" to details.currentImageCount,
                        "Earlier images sent" to details.historicalImageCount
                    ).forEach { (label, value) -> Text("$label: ${value ?: "Not reported"}") }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Done") } }
    )
}

@Composable
private fun PhoneReview(
    messages: List<PhoneMessage>,
    personaName: String,
    contactName: String,
    storyCharacter: Boolean,
    campaignLinked: Boolean,
    onClose: () -> Unit,
    onSave: suspend (String, Destination) -> Unit
) {
    val options = buildList {
        if (storyCharacter) add(Destination.STORY_MEMORY to "Add to Story")
        if (campaignLinked) {
            add(Destination.PLAYTHROUGH_LORE to "Campaign Discovery")
            add(Destination.WORLD_CANON_DRAFT to "World Canon draft")
        }
    }
    val selection = messages.map { it.id }
    val initial = if (messages.size == 1) messages.first().text else messages.joinToString("\n\n") {
        val name = if (it.speaker == Speaker.PERSONA) personaName else contactName
        "$name: ${it.text}"
    }
    var note by remember(selection) { mutableStateOf(initial) }
    var destination by remember(selection, storyCharacter, campaignLinked) { mutableStateOf(options.firstOrNull()?.first) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val limit = if (destination == Destination.STORY_MEMORY) 4000 else 12000
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text(if (messages.size == 1) "Review this text" else "Review ${messages.size} texts") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (options.isNotEmpty()) {
                    ResourceTextField(note, { note = it }, "Text to save", maxLength = limit, enabled = !busy)
                    if (options.size > 1) for ((choice, label) in options) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = choice == destination, enabled = !busy, onClick = { destination = choice })
                            Text(label)
                        }
                    }
                } else {
                    Text(initial)
                }
                val description = when (destination) {
                    Destination.STORY_MEMORY ->
                        "Only $personaName and $contactName are included. $contactName can recall this in their own Story replies, not in shared narration. Other characters won't be given this note."
                    Destination.PLAYTHROUGH_LORE ->
                        "Saves a Campaign Discovery. It isn’t automatically shared with the Story engine."
                    Destination.WORLD_CANON_DRAFT ->
                        "Saves a draft, not accepted canon. Review it under the World’s Canon tab."
                    null -> "NPC texts stay in this thread. Private Story recall requires a Character who can reply on their own."
                }
                Text(description)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            val choice = destination
            if (choice != null) TextButton(
                enabled = !busy && note.isNotBlank() && note.length <= limit,
                modifier = Modifier.testTag("phone_save_reviewed_text"),
                onClick = {
                    busy = true
                    scope.launch {
                        attemptPhone { onSave(note, choice) }.onSuccess { onClose() }
                            .onFailure { error = it.message ?: "Could not save this note." }
                        busy = false
                    }
                }
            ) { Text(if (choice == Destination.STORY_MEMORY) "Add to Story" else "Save reviewed text") }
        },
        dismissButton = { TextButton(onClick = onClose, enabled = !busy) { Text(if (options.isEmpty()) "Close" else "Cancel") } }
    )
}
