package com.example.phonelab

import java.io.IOException
import java.util.Base64
import com.example.phonelab.systems.PhoneSentPhoto
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE

/**
 * Private on-device storage. On Android pass a subdirectory of Context.getNoBackupFilesDir().
 * One atomic snapshot per World keeps the template and approved campaign starter consistent.
 */
class PulseImportStore(
    private val directory: Path,
    private val membership: Membership,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    /** Resolve scope from local records, never from the imported pack. */
    interface Membership {
        fun worldExists(worldId: String): Boolean
        fun campaignBelongsToWorld(worldId: String, campaignId: String): Boolean
    }

    class Preview internal constructor(
        internal val owner: PulseImportStore,
        internal val pack: PulseFeedPack,
        val worldId: String,
        val campaignId: String?,
    ) {
        val name get() = pack.name
        val platforms get() = pack.platforms
        val accounts get() = pack.accounts
        val publicEvents get() = pack.publicEvents
        val posts get() = pack.posts
        val replies get() = pack.replies
        /** Local review only. Do not feed arbitrary template fields to a model automatically. */
        fun templateForReview(): String = pack.templateJson
        /** Local review only. Confirm that this material is public in-world before importing it. */
        fun starterForReview(): String? = pack.starterJson
        fun definitionForReview(): String = pack.definitionJson()
    }

    data class Receipt(val addedTemplate: Boolean, val addedStarter: Boolean, val templateId: String, val starterId: String?)
    data class Starter(val templateId: String, val stateJson: String)

    fun preview(content: ByteArray, worldId: String, campaignId: String? = null): Preview {
        checkScope(worldId, campaignId)
        return Preview(this, PulseFeedPack.parse(content), worldId, campaignId)
    }

    /** Invoke after local review. Using the starter requires separate approval and a playthrough. */
    fun apply(preview: Preview, reviewedUseStarter: Boolean = false): Receipt {
        require(preview.owner === this) { "Preview belongs to another import store." }
        val (world, campaign, pack) = Triple(preview.worldId, preview.campaignId, preview.pack)
        require(!reviewedUseStarter || (campaign != null && pack.starterId != null)) {
            "Select a playthrough and a pack with starter content."
        }
        return access(world, campaign, create = true) { path, contents ->
            val changedTemplate = section(contents, "templates").putIfAbsent(pack.templateId, pack.templateJson) == null
            val changedStarter = if (reviewedUseStarter) {
                val starters = section(section(contents, "campaigns"), requireNotNull(campaign))
                starters.putIfAbsent(requireNotNull(pack.starterId),
                    mapOf("templateId" to pack.templateId, "stateJson" to pack.starterJson)) == null
            } else false
            if (changedTemplate || changedStarter) write(path, contents)
            Receipt(changedTemplate, changedStarter, pack.templateId, pack.starterId.takeIf { reviewedUseStarter })
        }
    }

    data class Branding(val name: String, val style: String, val icon: String?, val accentColor: String?)

    /** Revision retains immutable imported identity and all campaign-local history. */
    fun revise(preview: Preview, feedId: String, expectedDefinition: String) {
        require(preview.owner === this) { "Preview belongs to another import store." }
        val campaign = requireNotNull(preview.campaignId)
        access(preview.worldId, campaign) { path, contents ->
            val key = templateKey(contents, campaign, feedId)
            val original = originalTemplate(contents, key)
            val current = effectiveTemplate(contents, key)
            val starter = starterRow(contents, campaign, feedId)["stateJson"] as? String
            require(PulseFeedPack.fromStored(current, starter).definitionJson() == expectedDefinition) {
                "This Feed Pack changed after editing began. Open the latest definition."
            }
            // Revision keeps imported history stable; JSON can omit starterState or carry the exact prior state.
            require(preview.pack.starterJson == null || preview.pack.starterJson == starter) {
                "An in-place revision cannot change starter posts or public events. Import separately to change those."
            }
            installRevision(path, contents, key, original, current, preview.pack.templateJson)
        }
    }

    fun editPlatform(world: String, campaign: String, feed: String, platform: String,
                     branding: Branding, expected: Branding) = access(world, campaign) { path, contents ->
        val key = templateKey(contents, campaign, feed)
        val original = originalTemplate(contents, key)
        val current = effectiveTemplate(contents, key)
        val config = jsonObject(current).entries.associate { it.key.toString() to it.value }
        val platforms = objectsIn(current, "platforms")
        val row = requireNotNull(platforms.firstOrNull { it["id"] == platform }) {
            "This platform is no longer in this Feed Pack."
        }
        val prior = Branding(row["name"] as String, row["style"] as String,
            row["icon"] as? String, row["accentColor"] as? String)
        require(prior == expected) { "This platform changed after editing began. Open its settings again." }
        val edited = row.toMutableMap().apply {
            put("name", branding.name.trim())
            put("style", branding.style)
            if (branding.icon == null) remove("icon") else put("icon", branding.icon)
            if (branding.accentColor == null) remove("accentColor") else put("accentColor", branding.accentColor)
        }
        val revised = PulseJson.canonical(config + ("platforms" to platforms.map {
            if (it["id"] == platform) edited else it
        }))
        installRevision(path, contents, key, original, current, revised)
    }

    private fun installRevision(path: Path, contents: MutableMap<String, Any?>, key: String,
                                original: String, current: String, revised: String) {
        val proposed = PulseFeedPack.fromStored(revised, null).templateJson
        requireCompatibleRevision(original, proposed)
        requireCompatibleRevision(current, proposed)
        // Revalidate every starter sharing this World template against the proposed account layout.
        section(contents, "campaigns").values.forEach { campaign ->
            (campaign as? Map<*, *>)?.values.orEmpty().filterIsInstance<Map<*, *>>()
                .filter { it["templateId"] == key }.forEach {
                    PulseFeedPack.fromStored(proposed, it["stateJson"] as? String)
                }
        }
        if (proposed != current) {
            section(contents, "templateRevisions")[key] = proposed
            write(path, contents)
        }
    }

    private fun templateKey(contents: MutableMap<String, Any?>, campaign: String, feed: String) =
        starterRow(contents, campaign, feed)["templateId"] as? String ?: feed

    private fun originalTemplate(contents: MutableMap<String, Any?>, id: String): String =
        section(contents, "templates")[id] as? String
            ?: throw IllegalArgumentException("The selected Feed Pack is no longer available.")

    private fun effectiveTemplate(contents: MutableMap<String, Any?>, id: String): String =
        section(contents, "templateRevisions")[id] as? String ?: originalTemplate(contents, id)

    fun templates(worldId: String): Map<String, String> = access(worldId, null) { _, contents ->
        section(contents, "templates").keys.associateWith { effectiveTemplate(contents, it) }
    }

    /** Export authored public material only, with the exact selected starter when present. */
    fun exportDefinition(worldId: String, campaignId: String, feedId: String): String =
        access(worldId, campaignId) { _, contents ->
            val row = starterRow(contents, campaignId, feedId)
            val templateId = row["templateId"] as? String ?: feedId
            val template = effectiveTemplate(contents, templateId)
            PulseFeedPack.fromStored(template, row["stateJson"] as? String).definitionJson()
        }

    /** Returns only campaign-local approved starter data; this class has no read path to private texts. */
    fun campaignStarters(worldId: String, campaignId: String): Map<String, Starter> =
        access(worldId, campaignId) { _, contents ->
            val templates = section(contents, "templates")
            val rows = section(section(contents, "campaigns"), campaignId)
            rows.keys.associateWith { id ->
                val row = section(rows, id)
                val template = row["templateId"] as? String
                val state = row["stateJson"] as? String
                if (template == null || templates[template] !is String || state == null)
                    throw IOException("Stored campaign starter has no matching World template.")
                Starter(template, state)
            }
        }

    data class PersonaPost(val id: String, val personaId: String, val name: String, val text: String,
                           val sharedEvent: Boolean, val photoCount: Int = 0, val savedAtMs: Long? = null)
    data class PersonaReply(val id: String, val personaId: String, val name: String, val text: String, val savedAtMs: Long? = null)
    data class Participation(
        val posts: List<PersonaPost>, val replies: Map<String, List<PersonaReply>>, val likes: Map<String, Set<String>>,
        val revisions: Map<String, MessageRevision>,
        val follows: Map<String, Set<String>> = emptyMap()
    )

    data class MessageRevision(
        val text: String?, val deleted: Boolean, val details: Map<String, String> = emptyMap()
    )
    fun messageKey(post: String, reply: String?) = if (reply == null) post else "$post:$reply"

    /** Imported seeds and old generations are editable without mutating the original pack. */
    fun editMessage(world: String, campaign: String, feed: String, platform: String, post: String,
                    reply: String?, original: String, replacement: String?, details: Map<String, String>? = null) =
        access(world, campaign, create = true) { path, contents ->
            val row = requirePost(contents, campaign, feed, platform, post)
            val config = requirePlatform(contents, campaign, feed, platform)
            val accounts = objectsIn(config, "accounts").filter { it["platformId"] == platform }.map { it["id"] }.toSet()
            val starter = starterRow(contents, campaign, feed)
            val sourcePost = (starter["stateJson"] as? String)?.let { objectsIn(it, "posts") }
                .orEmpty().firstOrNull { it["id"] == post && it["accountId"] in accounts }
            val generated = section(if (starter["stateJson"] == null) row else starter, "generated")
            val source = if (reply == null) {
                section(row, "posts")[post] as? Map<*, *> ?: generated[post] as? Map<*, *> ?: sourcePost
            } else {
                val aiReply = (generated[reply] as? Map<*, *>)?.takeIf { it["eventId"] == post && it["accountId"] in accounts }
                val seedReply = (sourcePost?.get("replies") as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
                    .firstOrNull { it["id"] == reply && it["accountId"] in accounts }
                (section(row, "replies")[post] as? Map<*, *>)?.get(reply) as? Map<*, *> ?: aiReply ?: seedReply
            }
            requireNotNull(source) { "This post or reply no longer exists." }
            val revisions = section(row, "revisions")
            val postEdit = revisions[messageKey(post, null)] as? Map<*, *>
            val key = messageKey(post, reply)
            val previous = revisions[key] as? Map<*, *>
            require(postEdit?.get("deleted") != true && previous?.get("deleted") != true &&
                (previous?.get("text") ?: source["text"]) == original) { "This message changed. Open its menu again." }
            val body = replacement?.trim()
            val photoPost = reply == null && (source["photos"] as? List<*>)?.isNotEmpty() == true
            val postLimit = if (source["sharedEvent"] == true) 1600 else 2400
            require(body == null || ((body.isNotEmpty() || (photoPost && source["sharedEvent"] != true)) &&
                body.length <= (if (reply == null) postLimit else 1200) && '\u0000' !in body)) { "Write a non-blank message within the length limit." }
            revisions[key] = buildMap {
                put("deleted", body == null)
                if (body != null) put("text", body)
                if (details != null) put("details", details)
                else previous?.get("details")?.let { put("details", it) }
            }
            if (body == null && photoPost) {
                val posts = section(row, "posts")
                posts[post] = source.filterKeys { it != "photos" }
            }
            write(path, contents)
        }

    fun participation(world: String, campaign: String, feed: String, platform: String): Participation =
        access(world, campaign) { _, contents ->
            val row = social(contents, campaign, feed, platform)
            val posts = section(row, "posts").entries.sortedBy { (it.value as Map<*, *>)["sequence"].toString().toIntOrNull() ?: 0 }.map { (id, raw) ->
                val item = raw as Map<*, *>
                PersonaPost(id, item["persona"] as String, item["name"] as String,
                    item["text"] as String, item["sharedEvent"] == true,
                    (item["photos"] as? List<*>)?.size ?: 0, timestamp(item["savedAtMs"]))
            }
            val replies = section(row, "replies").mapValues { (_, raw) ->
                (raw as Map<*, *>).entries.sortedBy { (it.value as Map<*, *>)["sequence"].toString().toIntOrNull() ?: 0 }.map { (id, value) ->
                    val item = value as Map<*, *>
                    PersonaReply(id as String, item["persona"] as String, item["name"] as String, item["text"] as String, timestamp(item["savedAtMs"]))
                }
            }
            val likes = section(row, "likes").mapValues { (_, raw) ->
                (raw as Map<*, *>).keys.filterIsInstance<String>().toSet()
            }
            val revisions = section(row, "revisions").mapValues { (_, raw) ->
                val value = raw as Map<*, *>
                MessageRevision(value["text"] as? String, value["deleted"] == true, detailStrings(value["details"]))
            }
            val follows = section(row, "follows").mapValues { (_, raw) ->
                (raw as Map<*, *>).keys.filterIsInstance<String>().toSet()
            }
            Participation(posts, replies, likes, revisions, follows)
        }

    fun publishAsPersona(world: String, campaign: String, feed: String, platform: String,
                         persona: String, name: String, text: String, sharedEvent: Boolean,
                         publicPhotos: List<ByteArray> = emptyList()): String =
        access(world, campaign, create = true) { path, contents ->
            requirePlatform(contents, campaign, feed, platform)
            require(publicPhotos.size <= MAX_POST_PHOTOS) { "Attach up to $MAX_POST_PHOTOS public photos." }
            val photos = publicPhotos.map { Base64.getEncoder().encodeToString(PhoneSentPhoto.copyValidated(it)) }
            val value = contribution(persona, name, text, if (sharedEvent) 1600 else 2400,
                allowBlank = !sharedEvent && photos.isNotEmpty())
            val id = "persona-" + java.util.UUID.randomUUID()
            val posts = section(social(contents, campaign, feed, platform), "posts")
            posts[id] = value + mapOf("sharedEvent" to sharedEvent, "sequence" to posts.size.toString(),
                "savedAtMs" to nowMs().toString()) + if (photos.isNotEmpty()) mapOf("photos" to photos) else emptyMap()
            write(path, contents)
            id
        }

    fun replyAsPersona(world: String, campaign: String, feed: String, platform: String, post: String,
                       persona: String, name: String, text: String) =
        access(world, campaign, create = true) { path, contents ->
            val row = requirePost(contents, campaign, feed, platform, post)
            val replies = section(section(row, "replies"), post)
            replies["reply-" + java.util.UUID.randomUUID()] =
                contribution(persona, name, text, 1000) +
                    mapOf("sequence" to replies.size.toString(), "savedAtMs" to nowMs().toString())
            write(path, contents)
        }

    /** Stable Pack account IDs are local to this platform; the viewer is a real Persona ID. */
    fun setFollowing(world: String, campaign: String, feed: String, platform: String,
                     persona: String, account: String, following: Boolean) =
        access(world, campaign, create = true) { path, contents ->
            require(usable(persona))
            val config = requirePlatform(contents, campaign, feed, platform)
            require(objectsIn(config, "accounts").any {
                it["id"] == account && it["platformId"] == platform
            }) { "This account is no longer available on this platform." }
            val all = section(social(contents, campaign, feed, platform), "follows")
            val viewer = section(all, persona)
            if (following) viewer[account] = true else viewer.remove(account)
            if (viewer.isEmpty()) all.remove(persona)
            write(path, contents)
        }

    fun toggleLike(world: String, campaign: String, feed: String, platform: String, post: String,
                   persona: String): Boolean = access(world, campaign, create = true) { path, contents ->
        require(usable(persona))
        val row = requirePost(contents, campaign, feed, platform, post)
        val likes = section(section(row, "likes"), post)
        val liked = if (likes.remove(persona) == null) { likes[persona] = true; true } else false
        write(path, contents)
        liked
    }

    @Suppress("UNCHECKED_CAST")
    private fun starterRow(contents: MutableMap<String, Any?>, campaign: String, feed: String): MutableMap<String, Any?> =
        (section(section(contents, "campaigns"), campaign)[feed] as? MutableMap<String, Any?>) ?: linkedMapOf()

    private fun contribution(persona: String, name: String, text: String, limit: Int, allowBlank: Boolean = false): Map<String, Any> {
        val body = text.trim()
        require(usable(persona) && name.isNotBlank() && name.length <= 120 && '\u0000' !in name)
        require((allowBlank || body.isNotEmpty()) && body.length <= limit && '\u0000' !in body) { "Write 1 to $limit characters." }
        return mapOf("persona" to persona, "name" to name, "text" to body)
    }

    private fun social(contents: MutableMap<String, Any?>, campaign: String, feed: String, platform: String) =
        section(section(section(section(contents, "social"), campaign), feed), platform)

    private fun requirePlatform(contents: MutableMap<String, Any?>, campaign: String, feed: String, platform: String): String {
        val config = effectiveTemplate(contents, templateKey(contents, campaign, feed))
        require(objectsIn(config, "platforms").any { it["id"] == platform }) {
            "This platform is no longer available in this feed."
        }
        return config
    }

    private fun requirePost(contents: MutableMap<String, Any?>, campaign: String, feed: String, platform: String,
                            post: String): MutableMap<String, Any?> {
        val config = requirePlatform(contents, campaign, feed, platform)
        val accounts = objectsIn(config, "accounts").filter { it["platformId"] == platform }.map { it["id"] }.toSet()
        val row = social(contents, campaign, feed, platform)
        val starter = starterRow(contents, campaign, feed)
        val generated = section(starter, "generated")[post] as? Map<*, *>
        val original = (starter["stateJson"] as? String)?.let { objectsIn(it, "posts") }
        require(section(row, "posts").containsKey(post) ||
            generated?.get("accountId") in accounts ||
            (section(row, "generated")[post] as? Map<*, *>)?.get("accountId") in accounts ||
            original.orEmpty().any { it["id"] == post && it["accountId"] in accounts }) {
            "This post is no longer available in this feed."
        }
        return row
    }

    /** Only public copies, addressed by exact World/Campaign/feed/platform/post. */
    fun readPublicPhoto(world: String, campaign: String, feed: String, platform: String, post: String, index: Int): ByteArray? =
        readPublicPhotoData(world, campaign, feed, platform, post) { it.getOrNull(index)?.let(::decodePhoto) }

    fun readPublicPhotos(world: String, campaign: String, feed: String, platform: String, post: String): List<ByteArray> =
        readPublicPhotoData(world, campaign, feed, platform, post) { it.map(::decodePhoto) }

    private fun <T> readPublicPhotoData(world: String, campaign: String, feed: String, platform: String,
                                        post: String, decode: (List<*>) -> T): T =
        access(world, campaign) { _, contents ->
            requirePlatform(contents, campaign, feed, platform)
            val social = social(contents, campaign, feed, platform)
            val deleted = (section(social, "revisions")[post] as? Map<*, *>)?.get("deleted") == true
            val row = section(social, "posts")[post] as? Map<*, *>
            val photos = if (deleted) emptyList<Any?>() else (row?.get("photos") as? List<*>).orEmpty()
            require(photos.size <= MAX_POST_PHOTOS) { "Invalid saved public photo list." }
            decode(photos)
        }

    data class PublishedPost(val id: String, val accountId: String, val eventId: String, val kind: String, val text: String,
        val details: Map<String, String> = emptyMap(), val savedAtMs: Long? = null)
    private fun detailStrings(raw: Any?): Map<String, String> = (raw as? Map<*, *>)?.entries.orEmpty()
        .mapNotNull { (k, v) -> if (k is String && v is String) k to v else null }.toMap()

    /** Revalidate against the selected campaign's current starter inside the file lock. */
    fun publishReviewedBatch(worldId: String, campaignId: String, starterId: String, platformId: String,
                             selectedEvents: Set<String>, maxPosts: Int, candidates: List<PulseGeneratedPost>,
                             details: Map<String, String> = emptyMap()): Int =
        access(worldId, campaignId) { path, contents ->
            val row = starterRow(contents, campaignId, starterId)
            val config = requirePlatform(contents, campaignId, starterId, platformId)
            val starter = row["stateJson"] as? String
            val accounts = objectsIn(config, "accounts").filter { it["platformId"] == platformId }.mapNotNull { it["id"] as? String }.toSet()
            val social = social(contents, campaignId, starterId, platformId)
            val publicEvents = starter?.let { objectsIn(it, "publicEvents") }.orEmpty().filter { it["visibility"] == "public" }
                .mapNotNull { it["id"] as? String }.toSet() + section(social, "posts").filterValues {
                    (it as? Map<*, *>)?.get("sharedEvent") == true
                }.keys.filter { (section(social, "revisions")[it] as? Map<*, *>)?.get("deleted") != true }
            require(maxPosts in 1..8 && candidates.size in 1..maxPosts && selectedEvents.size in 1..8 &&
                publicEvents.containsAll(selectedEvents)) { "Review a valid batch of selected public events." }
            val published = section(if (starter == null) social else row, "generated")
            val oldSize = published.size
            for (p in candidates) {
                require(p.accountId in accounts && p.eventId in selectedEvents &&
                    p.kind in setOf("reaction", "rumor") && p.text.isNotBlank() &&
                    p.text.length <= 1200 && '\u0000' !in p.text) { "Invalid post for this feed." }
                val id = "generated-" + pulseDigest(PulseJson.canonical(listOf(p.accountId, p.eventId, p.kind, p.text)))
                published.putIfAbsent(id, mapOf("accountId" to p.accountId, "eventId" to p.eventId, "kind" to p.kind, "text" to p.text, "details" to details, "savedAtMs" to nowMs().toString()))
            }
            val added = published.size - oldSize
            if (added != 0) write(path, contents)
            added
        }

    fun publishedPosts(worldId: String, campaignId: String, starterId: String, platformId: String? = null): List<PublishedPost> =
        access(worldId, campaignId) { _, contents ->
            val row = starterRow(contents, campaignId, starterId)
            val source = if (row["stateJson"] == null && platformId != null)
                social(contents, campaignId, starterId, platformId) else row
            section(source, "generated").map { (id, raw) ->
                require(raw is Map<*, *>) { "Stored generated post is invalid." }
                PublishedPost(id, raw["accountId"] as String, raw["eventId"] as String,
                    raw["kind"] as String, raw["text"] as String, detailStrings(raw["details"]), timestamp(raw["savedAtMs"]))
            }
        }

    private fun objectsIn(json: String, key: String): List<Map<*, *>> =
        ((PulseJson.parse(json) as? Map<*, *>)?.get(key) as? List<*>).orEmpty()
            .map { it as? Map<*, *> ?: error("Invalid stored Feed Pack record.") }

    /** Remove only this campaign's seeds before erasing its membership. */
    fun deleteCampaignStarters(worldId: String, campaignId: String): Boolean =
        access(worldId, campaignId) { path, contents ->
            val removedStarter = section(contents, "campaigns").remove(campaignId) != null
            val removedSocial = section(contents, "social").remove(campaignId) != null
            if (Files.exists(path) && (removedStarter || removedSocial)) {
                write(path, contents)
                true
            } else false
        }

    private fun checkScope(world: String, campaign: String?) {
        require(usable(world) && membership.worldExists(world)) { "Home World not found." }
        require(campaign == null || (usable(campaign) && membership.campaignBelongsToWorld(world, campaign))) {
            "Campaign not found in the selected World."
        }
    }

    private fun usable(id: String): Boolean = id.isNotBlank() && id.length <= 200 &&
        '\u0000' !in id && Charsets.UTF_8.newEncoder().canEncode(id)

    private fun <T> access(
        world: String,
        campaign: String?,
        create: Boolean = false,
        operation: (Path, MutableMap<String, Any?>) -> T,
    ): T = synchronized(IN_PROCESS) {
        checkScope(world, campaign)
        val stem = snapshotFilename(world).removeSuffix(".json")
        val path = directory.resolve("$stem.json")
        if (!create && !Files.exists(path)) return@synchronized operation(path, linkedMapOf())
        Files.createDirectories(directory)
        FileChannel.open(directory.resolve("$stem.lock"), CREATE, WRITE).use { channel ->
            channel.lock().use {
                // Recheck after a preview, including if a campaign was removed while waiting.
                checkScope(world, campaign)
                operation(path, read(path))
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun read(path: Path): MutableMap<String, Any?> {
        if (!Files.exists(path)) return linkedMapOf()
        if (Files.size(path) > MAX_WORLD_BYTES) throw IOException("Stored feed exceeds its local size limit.")
        return try {
            PulseJson.parse(String(Files.readAllBytes(path), Charsets.UTF_8)) as? MutableMap<String, Any?>
                ?: throw IOException("Expected stored object.")
        } catch (e: IllegalArgumentException) {
            throw IOException("Stored feed could not be read.", e)
        }
    }

    private fun write(path: Path, contents: Map<String, Any?>) {
        val bytes = PulseJson.canonical(contents).toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_WORLD_BYTES) throw IOException("This World is at the local feed storage limit.")
        val temp = Files.createTempFile(path.parent, ".pulse-", ".tmp")
        try {
            FileChannel.open(temp, WRITE).use { channel ->
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
            }
            Files.move(temp, path, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally { Files.deleteIfExists(temp) }
    }

    @Suppress("UNCHECKED_CAST")
    private fun section(contents: MutableMap<String, Any?>, name: String): MutableMap<String, Any?> {
        if (!contents.containsKey(name)) contents[name] = linkedMapOf<String, Any?>()
        return contents[name] as? MutableMap<String, Any?> ?: throw IOException("Stored feed has an invalid section.")
    }

    companion object {
        private val IN_PROCESS = Any()
        const val MAX_POST_PHOTOS = 4
        private fun timestamp(value: Any?): Long? = (value as? String)?.toLongOrNull()?.takeIf { it > 0 }
        private fun decodePhoto(value: Any?): ByteArray {
            val base64 = value as? String ?: error("Invalid saved public photo.")
            require(base64.length <= (PhoneSentPhoto.MAX_BYTES + 2) / 3 * 4) { "Public photo exceeds its storage limit." }
            return PhoneSentPhoto.copyValidated(Base64.getDecoder().decode(base64))
        }

        private fun jsonObject(raw: String): Map<*, *> =
            PulseJson.parse(raw) as? Map<*, *> ?: error("Invalid saved Pulse definition.")

        private fun requireCompatibleRevision(old: String, edited: String) {
            fun identities(raw: String, section: String) =
                (jsonObject(raw)[section] as List<*>).filterIsInstance<Map<*, *>>()
                    .associate { it["id"] to it["platformId"] }
            val oldPlatforms = identities(old, "platforms")
            val newPlatforms = identities(edited, "platforms")
            require(newPlatforms.keys.containsAll(oldPlatforms.keys)) { "Keep every existing platform ID when revising a Feed Pack." }
            val oldAccounts = identities(old, "accounts")
            val newAccounts = identities(edited, "accounts")
            require(oldAccounts.all { (id, platform) -> newAccounts[id] == platform }) {
                "Keep existing account IDs on their original platforms to preserve posts, follows, and generated history."
            }
        }

        const val MAX_WORLD_BYTES = 16 * 1024 * 1024
        fun snapshotFilename(worldId: String): String = "${pulseDigest(worldId)}.json"

        /** Backups and World imports use the same public authored schema as a new pack. */
        fun validateArchivedDefinitions(raw: String) {
            require(raw.length <= MAX_WORLD_BYTES && raw.toByteArray(Charsets.UTF_8).size <= MAX_WORLD_BYTES) {
                "Archived Pulse state exceeds the local feed storage limit."
            }
            val root = PulseJson.parse(raw) as? Map<*, *> ?: error("Invalid saved Pulse state.")
            fun rows(value: Any?): Map<*, *> = if (value == null) emptyMap<Any, Any>()
                else value as? Map<*, *> ?: error("Invalid saved Pulse section.")
            val templates = rows(root["templates"])
            templates.forEach { (id, value) ->
                val template = PulseFeedPack.fromStored(value as? String ?: error("Invalid saved Pulse template."), null)
                require(template.templateId == id) { "Pulse template identity does not match its definition." }
            }
            val revisions = rows(root["templateRevisions"])
            revisions.forEach { (id, value) ->
                val original = templates[id] as? String ?: error("A revised Pulse template has no original.")
                val revised = value as? String ?: error("Invalid revised Pulse template.")
                PulseFeedPack.fromStored(revised, null)
                requireCompatibleRevision(original, revised)
            }
            rows(root["campaigns"]).values.forEach { campaign ->
                rows(campaign).forEach { (id, value) ->
                    val row = rows(value)
                    val template = templates[row["templateId"]] as? String
                        ?: error("A saved Pulse starter has no World template.")
                    val state = row["stateJson"] as? String ?: error("Invalid saved Pulse starter.")
                    val pack = PulseFeedPack.fromStored(template, state)
                    require(pack.starterId == id) { "Pulse starter identity does not match its public content." }
                    (revisions[row["templateId"]] as? String)?.let { PulseFeedPack.fromStored(it, state) }
                }
            }
            rows(root["social"]).values.forEach { campaign ->
                rows(campaign).values.forEach { feed ->
                    rows(feed).values.forEach { platform ->
                        rows(rows(platform)["posts"]).values.forEach { post ->
                            rows(post)["photos"]?.let { value ->
                                val photos = value as? List<*> ?: error("Invalid public photo list.")
                                require(photos.size in 1..MAX_POST_PHOTOS)
                                photos.forEach(::decodePhoto)
                            }
                        }
                    }
                }
            }
        }
    }
}
