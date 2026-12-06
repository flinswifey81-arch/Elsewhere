package com.example.domain.backup

import android.content.Context
import com.example.phone.PhoneAppearanceStore
import com.example.phone.PhoneContactMediaStore
import com.example.phone.PhoneContactPreferences
import com.example.phone.PhoneContactPreferencesStore
import com.example.phone.PhoneOrganizerStore
import com.example.phone.PhoneNotificationState
import com.example.phone.PhoneLook
import com.example.phone.PhoneMode
import com.example.phone.PhoneWallpaper
import com.example.phone.PulseModelSettings
import com.example.domain.backup.PhoneMediaBackupSection.Companion.isPhoneMedia
import com.example.phonelab.PulseJson
import com.example.phonelab.PulseImportStore
import com.example.phonelab.systems.PhoneStore
import com.example.phonelab.systems.ThreadKey
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Full encrypted archive section. This does not participate in additive World Archive exports. */
internal class PhoneBackupSection(private val context: Context) {
    private val media = PhoneMediaBackupSection(context)
    private val phoneAppearance get() = PhoneAppearanceStore(context)
    private val contactPreferences get() = PhoneContactPreferencesStore(context)
    private val pulseDirectory get() = File(context.noBackupFilesDir, "phone-pulse")
    private val wallpaperDirectory get() = File(context.noBackupFilesDir, "phone-wallpapers")

    suspend fun snapshot(payload: BackupPayload, staging: File, includeDeviceSources: Boolean = false): List<BackupBinarySource> {
        require(staging.isDirectory) { "Phone backup staging is unavailable." }
        val appearance = phoneAppearance
        val wallpapers = mutableListOf<BackupBinarySource>()
        val looks = JSONArray()
        for (persona in payload.personas) {
            val id = persona.personaId
            val look = appearance.read(id)
            if (look == PhoneLook()) continue
            val image = look.photoRevision?.let {
                requireNotNull(appearance.file(id)) { "The selected Phone wallpaper is missing." }
            }
            if (image != null) {
                val copy = image.copyTo(File(staging, "phone-wallpaper-${hash(id)}.jpg"))
                wallpapers += source(copy, wallpaperName(id), BackupFileKind.PHONE_WALLPAPER, id, "image/jpeg")
            }
            looks.put(JSONObject().put("persona", id).put("mode", look.mode.name).put("wallpaper", look.wallpaper.name)
                .put("accent", look.accent).put("pulse", look.pulseEnabled)
                .put("photoRevision", look.photoRevision ?: JSONObject.NULL))
        }
        val rows = PhoneStore(context).use { it.exportBackupRows { true } }
        val mediaSnapshot = media.snapshot(payload, staging, includeDeviceSources)
        val contactAssets = mutableListOf<BackupBinarySource>()
        val contactRows = JSONArray()
        val owners = contactMediaOwners(payload)
        PhoneContactMediaStore(context).archive({ it.storyId to it.personaId in owners }) { scope, kind, original ->
            val owner = contactMediaOwner(scope, kind)
            val copy = original.copyTo(File(staging, "phone-contact-$owner.jpg"))
            contactAssets += source(copy, contactMediaName(owner), BackupFileKind.PHONE_CONTACT_MEDIA, owner, "image/jpeg")
            contactRows.put(JSONObject().put("story", scope.storyId).put("persona", scope.personaId)
                .put("contact", scope.contactId).put("kind", kind.name))
        }
        val groups = PhoneStore(context).use { store -> store.groups.exportBackupRows { it.storyId to it.personaId in owners } }
        val organizer = PhoneOrganizerStore(context).backupSnapshotForOwners(owners)
        val pulseControls = PulseModelSettings(context).getControls()
        val snapshot = JSONObject().put("version", 5).put("looks", looks).put("rows", rows)
            .put("groups", groups)
            .put("organizer", organizer)
            .put("notifications", PhoneNotificationState(context).backupSnapshot(owners))
            .put("pulseModel", pulseControls.modelId.ifBlank { null } ?: JSONObject.NULL)
            .put("pulseControls", pulseControls.backupOptions())
            .put("contactPreferences", contactPreferences.backupSnapshot())
            .put("media", mediaSnapshot.metadata)
            .put("contactMedia", contactRows)
        // Keep dormant scopes too: removing a cast member or a Campaign must
        // not silently remove their saved phone history from a full backup.
        val pulseFiles = pulseDirectory.listFiles().orEmpty().filter { it.isFile && PULSE_FILENAME.matches(it.name) }
            .sortedBy { it.name }.map { saved ->
                require(saved.length() in 1..MAX_PULSE_BYTES) { "Stored Pulse data exceeds the backup size limit." }
                val owner = saved.nameWithoutExtension
                val copy = saved.copyTo(File(staging, "phone-pulse-$owner.json"))
                source(copy, pulseName(owner), BackupFileKind.PHONE_PULSE, owner, "application/json")
            }
        val state = File(staging, "phone-state.json").apply { writeText(snapshot.toString()) }
        return listOf(source(state, STATE_PATH, BackupFileKind.PHONE_STATE, STATE_OWNER, "application/json")) +
            wallpapers + pulseFiles + mediaSnapshot.files + contactAssets
    }

    fun validateManifest(payload: BackupPayload, manifest: BackupManifest) {
        val phone = manifest.files.filter { it.kind.isPhone() }
        if (phone.isEmpty()) return // Legacy archive; do not remove a separate local Phone.
        val state = phone.filter { it.kind == BackupFileKind.PHONE_STATE }.singleOrNull()
        require(state?.ownerId == STATE_OWNER && state.entryName == STATE_PATH &&
            state.mimeType == "application/json" && state.byteSize <= MAX_STATE_BYTES) { "Invalid Phone backup state." }
        val personas = payload.personas.map { it.personaId }.toSet()
        for (file in phone) when (file.kind) {
            BackupFileKind.PHONE_WALLPAPER -> require(file.ownerId in personas &&
                file.entryName == wallpaperName(file.ownerId) && file.mimeType == "image/jpeg" &&
                file.byteSize <= BackupArchiveIO.MAX_SINGLE_ENTRY_BYTES) { "Invalid Phone wallpaper metadata." }
            BackupFileKind.PHONE_PULSE -> require(PULSE_OWNER.matches(file.ownerId) &&
                file.entryName == pulseName(file.ownerId) && file.mimeType == "application/json" &&
                file.byteSize <= MAX_PULSE_BYTES) { "Invalid Pulse backup scope." }
            BackupFileKind.PHONE_GALLERY_PHOTO, BackupFileKind.CHARACTER_PHOTO_BANK -> require(
                file.mimeType == "image/jpeg" && file.byteSize in 4..com.example.phone.CharacterPhotoBank.MAX_JPEG_BYTES.toLong()
            ) { "Invalid Phone media image metadata." }
            BackupFileKind.PHONE_CONTACT_MEDIA -> require(PULSE_OWNER.matches(file.ownerId) &&
                file.entryName == contactMediaName(file.ownerId) && file.mimeType == "image/jpeg" &&
                file.byteSize in 4..com.example.phone.CharacterPhotoBank.MAX_JPEG_BYTES.toLong()
            ) { "Invalid Phone contact media metadata." }
            else -> Unit
        }
    }

    fun validateFiles(backup: ValidatedBackup, allowDeviceSources: Boolean = false) {
        val state = readState(backup, allowDeviceSources) ?: return
        PhoneStore(context).use { store ->
            store.validateBackupRows(state.rows, ::validThread)
            state.groups?.let { groups -> store.groups.validateBackupRows(groups) { it.storyId to it.personaId in state.owners } }
        }
        for (manifest in backup.manifest.files.filter { it.kind == BackupFileKind.PHONE_PULSE }) {
            val channel = backup.extractedFiles.getValue(manifest.entryName)
            require(channel.length() in 1..MAX_PULSE_BYTES)
            val raw = channel.readText()
            PulseImportStore.validateArchivedDefinitions(raw)
            val root = PulseJson.parse(raw) as? Map<*, *> ?: error("Invalid saved Pulse state.")
            require(root.keys.all { it in setOf("templates", "templateRevisions", "campaigns", "social") }) { "Unknown Pulse backup section." }
            root.forEach { (name, value) ->
                require(value is Map<*, *>) { "Invalid Pulse backup section." }
                if (name == "templates" || name == "templateRevisions") {
                    value.values.forEach { template ->
                        require(template is String && PulseJson.parse(template) is Map<*, *>) { "Invalid Pulse template." }
                    }
                } else require(value.keys.all { key -> key is String && usableId(key) } &&
                    value.values.all { it is Map<*, *> }) {
                    "Pulse backup has an invalid Campaign identity."
                }
            }
        }
    }

    /** The enclosing full restore and exact recovery use the same section and maintenance lease. */
    suspend fun apply(backup: ValidatedBackup, allowDeviceSources: Boolean, replacedCharacterIds: Set<String>) {
        val state = readState(backup, allowDeviceSources) ?: return
        PhoneStore(context).use { store ->
            store.replaceBackupRows(state.rows, ::validThread)
            state.groups?.let { groups -> store.groups.replaceBackupRows(groups) { it.storyId to it.personaId in state.owners } }
        }
        state.organizer?.let { PhoneOrganizerStore(context).replaceBackup(it) }
        state.notifications?.let { PhoneNotificationState(context).replaceBackup(it, state.owners) }
        replaceFiles(pulseDirectory, backup, BackupFileKind.PHONE_PULSE) { "${it.ownerId}.json" }
        replaceFiles(wallpaperDirectory, backup, BackupFileKind.PHONE_WALLPAPER) { "${hash(it.ownerId)}.jpg" }
        phoneAppearance.replaceBackupLooks(state.looks)
        PulseModelSettings(context).replaceBackupControls(state.pulseControls)
        state.contacts?.let(contactPreferences::replaceBackup)
        state.media?.let { media.apply(it, backup, replacedCharacterIds) }
        state.contactMedia?.let { records ->
            PhoneContactMediaStore(context).replaceArchive(records) {
                backup.extractedFiles.getValue(contactMediaName(contactMediaOwner(it.scope, it.kind))).readBytes()
            }
        }
    }

    private fun replaceFiles(
        directory: File, backup: ValidatedBackup, kind: BackupFileKind,
        name: (BackupFileManifest) -> String
    ) {
        val stage = Files.createTempDirectory(context.noBackupFilesDir.toPath(), "phone-install-").toFile()
        try {
            val files = backup.manifest.files.filter { it.kind == kind }
            files.forEach { manifest ->
                backup.extractedFiles.getValue(manifest.entryName).copyTo(File(stage, name(manifest)))
            }
            // Install complete files via atomic rename; no imported path is ever used as a local path.
            require(directory.isDirectory || directory.mkdirs()) { "Phone storage is unavailable." }
            val expected = files.map(name).toSet()
            stage.listFiles().orEmpty().forEach { Files.move(it.toPath(), File(directory, it.name).toPath(), ATOMIC_MOVE, REPLACE_EXISTING) }
            directory.listFiles().orEmpty().filter { file ->
                file.name.matches(Regex("[a-f0-9]{64}\\.(json|jpg)")) && file.name !in expected
            }.forEach { file -> require(file.delete()) { "Could not replace the previous Phone data." } }
        } finally { stage.deleteRecursively() }
    }

    private data class SavedState(
        val rows: JSONObject,
        val looks: Map<String, PhoneLook>,
        val pulseControls: PulseModelSettings.Controls,
        val contacts: Map<String, PhoneContactPreferences>?,
        val media: PhoneMediaBackupSection.Media?,
        val contactMedia: List<PhoneContactMediaStore.Archived>?,
        val groups: JSONObject?, val organizer: JSONObject?, val notifications: JSONArray?,
        val owners: Set<Pair<String, String>>,
    )

    private fun readState(backup: ValidatedBackup, allowDeviceSources: Boolean): SavedState? {
        val manifest = backup.manifest.files.singleOrNull { it.kind == BackupFileKind.PHONE_STATE } ?: return null
        val raw = backup.extractedFiles.getValue(manifest.entryName).readText()
        require(PulseJson.parse(raw) is Map<*, *>) { "Invalid Phone backup state." }
        val state = JSONObject(raw)
        val fields = setOf("version", "looks", "rows", "pulseModel")
        val actualFields = state.keys().asSequence().toSet()
        val version = state.get("version")
        val contacts = when (version) {
            1 -> {
                require(actualFields == fields) { "Invalid Phone backup fields." }
                null
            }
            2 -> {
                require(actualFields == fields + "contactPreferences") { "Invalid Phone backup fields." }
                contactPreferences.validateBackup(state.getJSONObject("contactPreferences"))
            }
            3 -> {
                require(actualFields == fields + setOf("contactPreferences", "media")) { "Invalid Phone backup fields." }
                contactPreferences.validateBackup(state.getJSONObject("contactPreferences"))
            }
            4 -> {
                require(actualFields == fields + setOf("contactPreferences", "media", "contactMedia")) {
                    "Invalid Phone backup fields."
                }
                contactPreferences.validateBackup(state.getJSONObject("contactPreferences"))
            }
            5 -> {
                val versionFive = fields + setOf("contactPreferences", "media", "contactMedia", "groups", "organizer", "notifications")
                require(actualFields == versionFive || actualFields == versionFive + "pulseControls") {
                    "Invalid Phone backup fields."
                }
                contactPreferences.validateBackup(state.getJSONObject("contactPreferences"))
            }
            else -> error("Unsupported Phone backup version.")
        }
        val pulseModel = if (state.isNull("pulseModel")) null else state.get("pulseModel") as String
        require(pulseModel == null || PulseModelSettings.isValidModelId(pulseModel) && pulseModel.isNotBlank()) {
            "Invalid saved Pulse model."
        }
        val pulseControls = PulseModelSettings.readBackupControls(pulseModel,
            if (version == 5 && state.has("pulseControls")) state.getJSONObject("pulseControls") else null)
        val wallpapers = backup.manifest.files.filter { it.kind == BackupFileKind.PHONE_WALLPAPER }
            .map { it.ownerId }.toSet()
        val personaIds = backup.payload.personas.map { it.personaId }.toSet()
        val looks = linkedMapOf<String, PhoneLook>()
        val array = state.getJSONArray("looks")
        require(array.length() <= personaIds.size) { "Invalid Phone appearance count." }
        repeat(array.length()) { index ->
            val item = array.getJSONObject(index)
            require(item.keys().asSequence().toSet() == setOf("persona", "mode", "wallpaper", "accent", "photoRevision", "pulse"))
            val id = item.get("persona") as String
            require(id in personaIds && id !in looks) { "Phone appearance has an unknown or duplicate Persona." }
            val accent = item.getLong("accent")
            val photo = if (item.isNull("photoRevision")) null else item.getLong("photoRevision").also { require(it > 0) }
            require(accent in 0..0xFFFF_FFFFL && (photo != null) == (id in wallpapers)) {
                "Phone appearance and wallpaper do not match."
            }
            looks[id] = PhoneLook(
                mode = PhoneMode.valueOf(item.get("mode") as String),
                wallpaper = PhoneWallpaper.valueOf(item.get("wallpaper") as String),
                accent = accent, photoRevision = photo,
                pulseEnabled = item.get("pulse") as Boolean
            )
        }
        require(looks.keys.containsAll(wallpapers)) { "Phone wallpaper has no saved owner." }
        val savedMedia = if (version == 3 || version == 4 || version == 5) media.read(state.getJSONObject("media"), backup, allowDeviceSources) else {
            require(backup.manifest.files.none { it.kind.isPhoneMedia() }) { "Phone media has no compatible metadata." }
            null
        }
        val contactAssets = backup.manifest.files.filter { it.kind == BackupFileKind.PHONE_CONTACT_MEDIA }
            .associateBy { it.entryName }.toMutableMap()
        val savedContactMedia = if (version == 4 || version == 5) {
            val records = state.getJSONArray("contactMedia")
            require(records.length() <= minOf(BackupArchiveIO.MAX_ENTRY_COUNT, PhoneContactMediaStore.MAX_ARCHIVE_IMAGES)) { "Too many Phone contact images." }
            val owners = contactMediaOwners(backup.payload)
            List(records.length()) { index ->
                val row = records.getJSONObject(index)
                require(row.keys().asSequence().toSet() == setOf("story", "persona", "contact", "kind")) {
                    "Invalid Phone contact image fields."
                }
                val scope = PhoneContactMediaStore.Scope(row.get("story") as String, row.get("persona") as String,
                    row.get("contact") as String)
                require(scope.storyId to scope.personaId in owners) { "Phone contact image has an unknown owner." }
                val kind = PhoneContactMediaStore.Kind.valueOf(row.get("kind") as String)
                val owner = contactMediaOwner(scope, kind)
                val path = contactMediaName(owner)
                val asset = requireNotNull(contactAssets.remove(path)) { "Missing or duplicate Phone contact image." }
                require(asset.ownerId == owner && asset.mimeType == "image/jpeg" &&
                    asset.byteSize in 4..com.example.phone.CharacterPhotoBank.MAX_JPEG_BYTES.toLong()) {
                    "Invalid Phone contact image metadata."
                }
                val jpeg = backup.extractedFiles.getValue(path)
                require(jpeg.length() == asset.byteSize) { "Phone contact image size does not match." }
                PhoneContactMediaStore.validateJpeg(jpeg.readBytes())
                PhoneContactMediaStore.Archived(scope, kind)
            }
        } else null
        require(contactAssets.isEmpty()) { "Unexpected Phone contact image." }
        val owners = contactMediaOwners(backup.payload)
        val groups = if (version == 5) state.getJSONObject("groups") else null
        val organizer = if (version == 5) state.getJSONObject("organizer").also {
            require(PhoneOrganizerStore(context).validateBackup(it).all { row -> row.scope.storyId to row.scope.personaId in owners })
        } else null
        val notifications = if (version == 5) state.getJSONArray("notifications").also {
            PhoneNotificationState(context).validateBackup(it, owners)
        } else null
        return SavedState(state.getJSONObject("rows"), looks, pulseControls, contacts, savedMedia, savedContactMedia,
            groups, organizer, notifications, owners)
    }

    private fun contactMediaOwners(payload: BackupPayload): Set<Pair<String, String>> {
        val stories = payload.chats.mapTo(hashSetOf()) { it.chatId }
        val personas = payload.personas.mapTo(hashSetOf()) { it.personaId }
        return payload.chatPersonaParticipants.filter { it.chatId in stories && it.personaId in personas }
            .mapTo(hashSetOf()) { it.chatId to it.personaId }
    }

    private fun validThread(key: ThreadKey): Boolean {
        val scope = key.scope
        // These are durable original keys, not display labels or inferred membership.
        // The application still requires a matching active Identity and Story at read time.
        if (scope.worldId.startsWith("story-only:") || scope.campaignId.startsWith("story-only:")) {
            if (scope.worldId != scope.campaignId || !LOCAL_SCOPE.matches(scope.worldId)) return false
        }
        val (kind, id) = key.contactId.substringBefore(':') to key.contactId.substringAfter(':', "")
        return when (kind) {
            "character", "npc" -> usableId(id)
            "scenario" -> PULSE_OWNER.matches(id)
            else -> false
        }
    }

    private fun usableId(id: String): Boolean = id.isNotBlank() && id.length <= 200 &&
        '\u0000' !in id && Charsets.UTF_8.newEncoder().canEncode(id)

    companion object {
        const val STATE_PATH = "files/phone/state.json"
        private const val STATE_OWNER = "persona-phone"
        const val MAX_STATE_BYTES = 32L * 1024L * 1024L
        const val MAX_PULSE_BYTES = 16L * 1024L * 1024L
        fun BackupFileKind.isPhone(): Boolean = isPhoneMedia() || this in setOf(
            BackupFileKind.PHONE_STATE, BackupFileKind.PHONE_PULSE, BackupFileKind.PHONE_WALLPAPER, BackupFileKind.PHONE_CONTACT_MEDIA
        )
        private val LOCAL_SCOPE = Regex("story-only:[a-f0-9]{64}")
        private val PULSE_OWNER = Regex("[a-f0-9]{64}")
        private val PULSE_FILENAME = Regex("[a-f0-9]{64}\\.json")
        private fun contactMediaOwner(scope: PhoneContactMediaStore.Scope, kind: PhoneContactMediaStore.Kind) =
            hash(scope.key + "\u0000" + kind.name)
        private fun contactMediaName(owner: String) = "files/phone/contact-media/$owner.jpg"
        private fun wallpaperName(id: String) = "files/phone/wallpapers/${hash(id)}.jpg"
        private fun pulseName(id: String) = "files/phone/pulse/$id.json"
        private fun hash(id: String): String = MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
            .joinToString("") { "%02x".format(it) }
        private fun source(file: File, path: String, kind: BackupFileKind, id: String, mime: String) =
            BackupBinarySource(BackupFileManifest(path, kind, id, file.length(), BackupArchiveIO.sha256(file), mime), file)
    }
}
