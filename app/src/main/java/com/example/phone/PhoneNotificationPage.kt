package com.example.phone

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal const val LOCK_SCREEN_APPEARANCE_ID = "phone:lock-screen"

@Composable
internal fun PhoneLockScreen(
    look: PhoneLook, wallpaper: File?, options: PhoneNotificationOptions, rows: List<PhoneNoticeRow>,
    onUnlock: () -> Unit, onStory: () -> Unit
) {
    val now by produceState(System.currentTimeMillis()) {
        while (true) { value = System.currentTimeMillis(); kotlinx.coroutines.delay(15_000L) }
    }
    val unlock by rememberUpdatedState(onUnlock)
    Box(Modifier.fillMaxSize().testTag("phone_lock_screen").pointerInput(Unit) {
        var distance = 0f
        detectVerticalDragGestures(
            onDragStart = { distance = 0f },
            onDragCancel = { distance = 0f },
            onDragEnd = { if (distance < -72.dp.toPx()) unlock() }
        ) { change, amount -> change.consume(); distance += amount }
    }) {
        PhoneWallpaperPanel(look.copy(photoRevision = wallpaper?.lastModified()), wallpaper, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .38f)))
        Column(Modifier.align(Alignment.TopCenter).widthIn(max = 460.dp).fillMaxWidth()
            .padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(38.dp))
            Text(DateFormat.getDateInstance(DateFormat.FULL).format(Date(now)), color = Color.White)
            Text(DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(now)), color = Color.White,
                style = MaterialTheme.typography.displayLarge, modifier = Modifier.testTag("phone_lock_clock"))
            Spacer(Modifier.height(24.dp))
            val unread = rows.filter(PhoneNoticeRow::unread)
            if (unread.isNotEmpty() && options.privacy != PhoneNotificationPrivacy.HIDDEN) {
                Text("${unread.size} unread", color = Color.White)
                unread.take(3).forEach { row ->
                    Surface(Modifier.fillMaxWidth().padding(top = 8.dp), shape = RoundedCornerShape(16.dp)) {
                        Column(Modifier.padding(12.dp)) {
                            Text(row.notice.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (options.privacy == PhoneNotificationPrivacy.PREVIEW)
                                Text(row.notice.preview, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            Button(onClick = onUnlock, modifier = Modifier.testTag("phone_unlock")) { Text("Swipe up or tap to unlock") }
            TextButton(onClick = onStory, colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) {
                Text("Return to Story")
            }
        }
    }
}

@Composable
internal fun PhoneNotificationCenter(
    rows: List<PhoneNoticeRow>, onOpen: (PhoneActivityNotice) -> Unit,
    onRead: (PhoneActivityNotice) -> Unit, onDismiss: (PhoneActivityNotice) -> Unit, onClear: () -> Unit
) {
    LazyColumn(Modifier.fillMaxSize().testTag("phone_notification_center"),
        contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (rows.isEmpty()) "No notifications" else "${rows.count(PhoneNoticeRow::unread)} unread",
                    modifier = Modifier.weight(1f))
                if (rows.isNotEmpty()) TextButton(onClick = onClear) { Text("Clear all") }
            }
        }
        items(rows, key = { it.notice.id }) { row ->
            val item = row.notice
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Text(item.title, style = MaterialTheme.typography.titleSmall)
                    Text(item.preview, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Row {
                        TextButton(onClick = { onOpen(item) }) { Text("Open") }
                        if (row.unread) TextButton(onClick = { onRead(item) }) { Text("Mark read") }
                        TextButton(onClick = { onDismiss(item) }) { Text("Dismiss") }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PhoneNotificationSettings(
    owner: StoryPhoneActions.Target, options: PhoneNotificationOptions, media: PhoneContactMediaStore,
    onOptions: (PhoneNotificationOptions) -> Unit, onPhotoChanged: () -> Unit, onLock: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var error by remember(owner) { mutableStateOf<String?>(null) }
    var capture by remember(owner) { mutableStateOf(media.captureRevision()) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            try {
                media.importPhoto(owner, LOCK_SCREEN_APPEARANCE_ID, PhoneContactMediaStore.Kind.WALLPAPER, uri, capture)
                onPhotoChanged()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "Couldn't save lock-screen wallpaper." }
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Open Phone on its lock screen", Modifier.weight(1f))
        Switch(options.lockOnOpen, { onOptions(options.copy(lockOnOpen = it)) })
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Show notification banners in Story", Modifier.weight(1f))
        Switch(options.storyBanners, { onOptions(options.copy(storyBanners = it)) })
    }
    Text("Lock-screen previews")
    PhoneNotificationPrivacy.entries.forEach { privacy ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(options.privacy == privacy, { onOptions(options.copy(privacy = privacy)) })
            Text(when (privacy) {
                PhoneNotificationPrivacy.HIDDEN -> "Hide notifications"
                PhoneNotificationPrivacy.TITLE_ONLY -> "Show titles only"
                PhoneNotificationPrivacy.PREVIEW -> "Show message previews"
            })
        }
    }
    TextButton(onClick = {
        capture = media.captureRevision()
        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }) { Text("Choose lock-screen wallpaper") }
    if (media.wallpaper(owner, LOCK_SCREEN_APPEARANCE_ID) != null) TextButton(onClick = {
        val revision = media.captureRevision()
        scope.launch {
            try {
                media.reset(owner, LOCK_SCREEN_APPEARANCE_ID, PhoneContactMediaStore.Kind.WALLPAPER, revision)
                onPhotoChanged()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "Couldn't reset lock-screen wallpaper." }
        }
    }) { Text("Reset lock-screen wallpaper") }
    TextButton(onClick = onLock) { Text("Lock Phone now") }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}
