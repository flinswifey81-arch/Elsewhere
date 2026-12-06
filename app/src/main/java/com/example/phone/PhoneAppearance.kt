package com.example.phone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts

internal enum class PhoneMode(val label: String) { DARK("Dark"), LIGHT("Light"), SYSTEM("System") }
internal enum class PhoneWallpaper(val label: String) {
    MOONLIGHT("Moonlight"), GARDEN("Night garden"), SUNSET("Sunset")
}

internal data class PhoneLook(
    val mode: PhoneMode = PhoneMode.DARK,
    val wallpaper: PhoneWallpaper = PhoneWallpaper.MOONLIGHT,
    val accent: Long = 0xFFB6C9FF,
    val photoRevision: Long? = null,
    val pulseEnabled: Boolean = true
)

/** Phone appearance is keyed to the saved Persona ID, not her name or current World. */
internal class PhoneAppearanceStore(context: Context) {
    private val app = context.applicationContext
    private val settings = app.getSharedPreferences("persona_phone_appearance", Context.MODE_PRIVATE)
    private val directory = File(app.noBackupFilesDir, "phone-wallpapers")

    private fun key(id: String) = MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
        .joinToString("") { "%02x".format(it) }

    private fun photo(id: String) = File(directory, key(id) + ".jpg")

    fun file(id: String): File? = photo(id).takeIf { it.isFile }

    fun read(id: String): PhoneLook {
        val prefix = key(id)
        return PhoneLook(
            mode = PhoneMode.entries.firstOrNull { it.name == settings.getString("$prefix.mode", null) } ?: PhoneMode.DARK,
            wallpaper = PhoneWallpaper.entries.firstOrNull { it.name == settings.getString("$prefix.wall", null) }
                ?: PhoneWallpaper.MOONLIGHT,
            accent = settings.getLong("$prefix.accent", 0xFFB6C9FF),
            photoRevision = settings.getLong("$prefix.photo", 0L).takeIf { it > 0L && file(id) != null },
            pulseEnabled = settings.getBoolean("$prefix.pulse", true)
        )
    }

    fun write(id: String, look: PhoneLook) {
        settings.edit().putLook(id, look).apply()
    }

    internal fun replaceBackupLooks(looks: Map<String, PhoneLook>) {
        val edit = settings.edit().clear()
        for ((id, look) in looks) edit.putLook(id, look)
        check(edit.commit()) { "Could not restore Phone appearance." }
    }

    private fun android.content.SharedPreferences.Editor.putLook(id: String, look: PhoneLook):
        android.content.SharedPreferences.Editor {
        val prefix = key(id)
        return putString("$prefix.mode", look.mode.name).putString("$prefix.wall", look.wallpaper.name)
            .putLong("$prefix.accent", look.accent).putLong("$prefix.photo", look.photoRevision ?: 0L)
            .putBoolean("$prefix.pulse", look.pulseEnabled)
    }

    suspend fun save(id: String, look: PhoneLook) = withContext(Dispatchers.IO) {
        com.example.domain.repository.AppDataMaintenanceCoordinator.Global.withMutation { write(id, look) }
    }

    suspend fun importPhoto(id: String, uri: Uri): Long = withContext(Dispatchers.IO) {
        com.example.domain.repository.AppDataMaintenanceCoordinator.Global.withMutation { importPhotoLocked(id, uri) }
    }

    /** A Gallery copy already uses the bounded, metadata-free Phone JPEG contract. */
    suspend fun setGalleryWallpaper(id: String, jpeg: ByteArray): Long = withContext(Dispatchers.IO) {
        com.example.domain.repository.AppDataMaintenanceCoordinator.Global.withMutation {
            require(jpeg.size in 4..CharacterPhotoBank.MAX_JPEG_BYTES &&
                jpeg[0] == 0xff.toByte() && jpeg[1] == 0xd8.toByte() &&
                jpeg[jpeg.size - 2] == 0xff.toByte() && jpeg.last() == 0xd9.toByte()) { "Invalid Gallery photo." }
            require(directory.isDirectory || directory.mkdirs()) { "Couldn't open private wallpaper storage." }
            val temp = File.createTempFile("gallery-wall-", ".jpg", directory)
            try {
                temp.outputStream().use { it.write(jpeg); it.fd.sync() }
                Files.move(temp.toPath(), photo(id).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally { temp.delete() }
            val revision = System.currentTimeMillis()
            write(id, read(id).copy(photoRevision = revision))
            revision
        }
    }

    private fun importPhotoLocked(id: String, uri: Uri): Long {
        require(directory.isDirectory || directory.mkdirs()) { "Couldn't open private wallpaper storage." }
        val resolver = app.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
        require(bounds.outWidth > 0 && bounds.outHeight > 0 && maxSide <= 24_000) { "Choose a valid image under 24,000 pixels per side." }
        var sample = 1
        while (maxSide / sample > 1500) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = requireNotNull(resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }) {
            "This image couldn't be opened."
        }
        val temp = File.createTempFile("wall-", ".jpg", directory)
        try {
            temp.outputStream().use { require(bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it)) { "Wallpaper could not be saved." } }
            Files.move(temp.toPath(), photo(id).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            bitmap.recycle()
            temp.delete()
        }
        val revision = System.currentTimeMillis()
        write(id, read(id).copy(photoRevision = revision))
        return revision
    }
}

@Composable
internal fun PersonaPhoneTheme(look: PhoneLook, content: @Composable () -> Unit) {
    val dark = when (look.mode) {
        PhoneMode.DARK -> true
        PhoneMode.LIGHT -> false
        PhoneMode.SYSTEM -> isSystemInDarkTheme()
    }
    val background = if (dark) Color(0xFF101525) else Color(0xFFF6F7FE)
    val surface = if (dark) Color(0xFF161D30) else Color.White
    var accent = Color(look.accent)
    repeat(24) {
        if (contrast(accent, surface) < 4.5f || contrast(accent, background) < 4.5f)
            accent = lerp(accent, if (dark) Color.White else Color.Black, .12f)
    }
    val onAccent = if (contrast(accent, Color.Black) >= contrast(accent, Color.White)) Color.Black else Color.White
    val scheme = if (dark) darkColorScheme(
        primary = accent, onPrimary = onAccent, background = background, surface = surface,
        surfaceContainerHigh = Color(0xFF25304A), primaryContainer = Color(0xFF334875),
        onPrimaryContainer = Color(0xFFF1F4FF), onBackground = Color(0xFFF2F3FA)
    ) else lightColorScheme(
        primary = accent, onPrimary = onAccent, background = background, surface = surface,
        surfaceContainerHigh = Color(0xFFE8EDF8), primaryContainer = Color(0xFFDDE6FF),
        onPrimaryContainer = Color(0xFF151B34), onBackground = Color(0xFF12182A)
    )
    // A Persona's device uses its own system typography, not Elsewhere's story typography.
    MaterialTheme(colorScheme = scheme, typography = Typography(), content = content)
}

internal fun contrast(first: Color, second: Color): Float {
    val a = first.luminance()
    val b = second.luminance()
    return (maxOf(a, b) + .05f) / (minOf(a, b) + .05f)
}

@Composable
internal fun PhoneWallpaperPanel(look: PhoneLook, photo: File?, modifier: Modifier = Modifier) {
    val colors = when (look.wallpaper) {
        PhoneWallpaper.MOONLIGHT -> listOf(Color(0xFF202953), Color(0xFF475783), Color(0xFF12192E))
        PhoneWallpaper.GARDEN -> listOf(Color(0xFF294B3C), Color(0xFF527466), Color(0xFF142420))
        PhoneWallpaper.SUNSET -> listOf(Color(0xFF5E3655), Color(0xFFAF6675), Color(0xFF35263E))
    }
    Box(modifier.background(Brush.verticalGradient(colors))) {
        if (look.photoRevision != null && photo != null) key(look.photoRevision) {
            PhoneLocalImage(photo, Modifier.fillMaxSize(), look.photoRevision)
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .25f)))
        }
    }
}

@Composable
internal fun PhoneLocalImage(source: File, modifier: Modifier, revision: Long? = null) {
    val image by produceState<ImageBitmap?>(null, source.absolutePath, revision) {
        value = null
        value = withContext(Dispatchers.IO) {
            runCatching { BitmapFactory.decodeFile(source.absolutePath)?.asImageBitmap() }.getOrNull()
        }
    }
    image?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier) }
}

@Composable
internal fun PhoneAppearancePage(
    persona: String, name: String, look: PhoneLook, store: PhoneAppearanceStore, onChange: (PhoneLook) -> Unit
) = PhoneAppearancePage(persona, name, look, store, onChange, {})

@Composable
internal fun PhoneAppearancePage(
    persona: String, name: String, look: PhoneLook, store: PhoneAppearanceStore, onChange: (PhoneLook) -> Unit,
    additionalSettings: @Composable () -> Unit
) {
    val job = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var custom by remember(look.accent) {
        mutableStateOf((look.accent and 0xFFFFFF).toString(16).padStart(6, '0').uppercase())
    }
    val choosePhoto = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !busy) job.launch {
            busy = true
            try {
                val revision = store.importPhoto(persona, uri)
                onChange(look.copy(photoRevision = revision))
                notice = null
            } catch (c: CancellationException) { throw c }
            catch (e: Exception) { notice = e.message ?: "Wallpaper could not be saved." }
            finally { busy = false }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("$name’s phone", style = MaterialTheme.typography.headlineSmall)
        Surface(shape = RoundedCornerShape(18.dp)) {
            PhoneWallpaperPanel(look, store.file(persona), Modifier.fillMaxWidth().height(110.dp))
        }
        Text("Wallpaper", style = MaterialTheme.typography.titleMedium)
        PhoneWallpaper.entries.forEach { wall ->
            FilterChip(selected = look.wallpaper == wall && look.photoRevision == null,
                enabled = !busy, onClick = { onChange(look.copy(wallpaper = wall, photoRevision = null)) },
                label = { Text(wall.label) })
        }
        OutlinedButton(enabled = !busy, onClick = { choosePhoto.launch(arrayOf("image/*")) }) { Text("Upload wallpaper") }
        Text("Appearance", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PhoneMode.entries.forEach { mode ->
                FilterChip(selected = look.mode == mode, onClick = { onChange(look.copy(mode = mode)) },
                    enabled = !busy, label = { Text(mode.label) }, modifier = Modifier.testTag("phone_mode_${mode.name}"))
            }
        }
        Text("Accent color", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Sky" to 0xFFB6C9FF, "Rose" to 0xFFFFB3D1, "Mint" to 0xFF9FDCBE).forEach { (label, color) ->
                FilterChip(selected = look.accent == color, onClick = { onChange(look.copy(accent = color)) },
                    enabled = !busy, label = { Text(label) })
            }
        }
        OutlinedTextField(value = custom, onValueChange = { custom = it.take(6) },
            label = { Text("Custom accent (hex)") }, enabled = !busy, singleLine = true, prefix = { Text("#") })
        TextButton(enabled = !busy && custom.length == 6 && custom.toLongOrNull(16) != null,
            onClick = { custom.toLongOrNull(16)?.let { onChange(look.copy(accent = 0xFF000000 or it)) } }) {
            Text("Apply accent")
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Show World Pulse")
                Text("Hiding the app keeps your feeds.", style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = look.pulseEnabled, onCheckedChange = { onChange(look.copy(pulseEnabled = it)) },
                enabled = !busy, modifier = Modifier.testTag("phone_enable_pulse"))
        }
        additionalSettings()
        TextButton(enabled = !busy, onClick = { onChange(PhoneLook(pulseEnabled = look.pulseEnabled)); notice = null }) { Text("Restore defaults") }
        if (busy) LinearProgressIndicator()
        notice?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}
