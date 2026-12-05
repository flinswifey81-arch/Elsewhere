package com.example.phone

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Newspaper
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Public
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun PulseMasthead(
    pack: StoryPhoneActions.FeedPack?,
    channel: StoryPhoneActions.FeedChannel?,
    campaignLinked: Boolean,
    actions: @Composable ColumnScope.() -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val iconName = channel?.icon ?: when (channel?.style) {
        "photo_feed" -> "camera"
        "bulletin" -> "newspaper"
        "forum" -> "forum"
        else -> "globe"
    }
    val icon = when (iconName) {
        "camera" -> Icons.Default.PhotoCamera
        "newspaper" -> Icons.Default.Newspaper
        "forum" -> Icons.Default.Forum
        "music" -> Icons.Default.MusicNote
        else -> Icons.Default.Public
    }
    val brand = channel?.accentColor?.let { Color(it) }
    val onBrand = brand?.let { if (it.luminance() > 0.179f) Color.Black else Color.White } ?: colors.onPrimary
    val format = when (channel?.style) {
        "photo_feed" -> "Media feed"
        "bulletin" -> "News & bulletin"
        "forum" -> "Forum"
        "timeline" -> "Timeline"
        else -> "Social feed"
    }
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = colors.primaryContainer) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(Modifier.size(38.dp), shape = CircleShape, color = brand ?: colors.primary) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(icon, contentDescription = null,
                            modifier = Modifier.size(21.dp), tint = onBrand)
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(format, style = MaterialTheme.typography.labelMedium, color = colors.onPrimaryContainer)
                    Text(channel?.name ?: "World Pulse", style = MaterialTheme.typography.titleLarge,
                        color = colors.onPrimaryContainer, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val packName = pack?.name?.takeUnless { it == channel?.name }
                    Text(listOfNotNull(packName, if (campaignLinked) "Playthrough" else "Story").joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium, color = colors.onPrimaryContainer,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            actions()
        }
    }
}

@Composable
internal fun PulseFeedTabs(selected: PulseFeedView, onSelect: (PulseFeedView) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(22.dp)
    Surface(Modifier.fillMaxWidth(), shape = shape, color = colors.surfaceContainerHigh) {
        Row(Modifier.selectableGroup().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            PulseFeedView.entries.forEach { view ->
                val active = view == selected
                Surface(
                    modifier = Modifier.weight(1f)
                        .clip(shape)
                        .selectable(selected = active, onClick = { onSelect(view) }, role = Role.Tab)
                        .testTag("pulse_view_${view.name.lowercase()}"),
                    shape = shape,
                    color = if (active) colors.primary else colors.surfaceContainerHigh,
                    contentColor = if (active) colors.onPrimary else colors.onSurfaceVariant
                ) {
                    Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 5.dp),
                        contentAlignment = Alignment.Center) {
                        Text(view.label, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

/** A visual fallback only; profile labels and stable IDs stay separate. */
@Composable
internal fun PulseAccountAvatar(label: String, compact: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val head = label.trim().firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "•"
    Surface(Modifier.size(if (compact) 31.dp else 41.dp), shape = CircleShape,
        color = if (compact) colors.tertiaryContainer else colors.secondaryContainer,
        contentColor = if (compact) colors.onTertiaryContainer else colors.onSecondaryContainer) {
        Box(contentAlignment = Alignment.Center) {
            Text(head, style = if (compact) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
internal fun PulseAccountLabel(byline: String, compact: Boolean = false) {
    val name = byline.substringBefore(" · @")
    val handle = byline.substringAfter(" · @", missingDelimiterValue = "")
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PulseAccountAvatar(name, compact)
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall)
            if (handle.isNotEmpty()) Text("@$handle", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun PulseReplyGlyph() {
    Icon(Icons.Default.ChatBubbleOutline, contentDescription = null, modifier = Modifier.size(16.dp))
}
