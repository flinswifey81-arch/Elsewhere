package com.example.phonelab

import java.nio.file.Files
import org.junit.Test
import java.util.Comparator

private inline fun rejects(label: String, run: () -> Any?) {
    try { run(); error("Accepted $label") }
    catch (_: IllegalArgumentException) { /* expected */ }
}

class PulseImportTest {
@Test fun templateOnlyPersonaActivityCanGenerateWithoutCreatingPhantomStarters() {
    val path = Files.createTempDirectory("pulse-persona")
    try {
        val membership = object : PulseImportStore.Membership {
            override fun worldExists(worldId: String) = worldId == "world"
            override fun campaignBelongsToWorld(worldId: String, campaignId: String) = campaignId in setOf("story", "other")
        }
        val store = PulseImportStore(path, membership)
        val json = """{"format":"elsewhere.world-pulse.feed-pack","version":1,"name":"Town","platforms":[{"id":"timeline","name":"Board","style":"forum"}],"accounts":[{"id":"npc","platformId":"timeline","handle":"npc","displayName":"Clerk","role":"Community"}]}"""
        val feed = store.apply(store.preview(json.toByteArray(), "world", "story")).templateId
        val event = store.publishAsPersona("world", "story", feed, "timeline", "persona", "Casey", "The fair is open.", true)
        val request = PulseRefreshPlanner(store).prepareManualRefresh("world", "story", feed, "timeline", listOf(event))
        check(request.events.single().summary == "The fair is open.")
        val reply = PulseGeneratedBatch.parse("""{"posts":[{"accountId":"npc","eventId":"$event","kind":"reaction","text":"See you there."}]}""", request)
        check(store.publishReviewedBatch("world", "story", feed, "timeline", setOf(event), 4, reply) == 1)
        store.replyAsPersona("world", "story", feed, "timeline", event, "Great!", "Casey", "Thanks.")
        check(store.toggleLike("world", "story", feed, "timeline", event, "persona"))
        val reopen = PulseImportStore(path, membership)
        check(reopen.campaignStarters("world", "story").isEmpty())
        check(reopen.publishedPosts("world", "story", feed, "timeline").single().eventId == event)
        check(reopen.participation("world", "story", feed, "timeline").likes[event] == setOf("persona"))
        check(reopen.participation("world", "other", feed, "timeline").posts.isEmpty())
        rejects("other playthrough's post") { reopen.toggleLike("world", "other", feed, "timeline", event, "persona") }
    } finally {
        Files.walk(path).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
    }
}

@Test fun followsPersistOnlyForTheExactPersonaCampaignAndPlatform() {
    val home = Files.createTempDirectory("pulse-follows")
    try {
        val membership = object : PulseImportStore.Membership {
            override fun worldExists(worldId: String) = worldId == "world"
            override fun campaignBelongsToWorld(worldId: String, campaignId: String) =
                worldExists(worldId) && campaignId in setOf("a", "b")
        }
        val pack = """{"format":"elsewhere.world-pulse.feed-pack","version":1,"name":"Scoped","platforms":[{"id":"board","name":"Board","style":"forum"},{"id":"news","name":"News","style":"bulletin"}],"accounts":[{"id":"editor","platformId":"board","handle":"editor","displayName":"Editor","role":"News"}]}"""
        val store = PulseImportStore(home, membership)
        val id = store.apply(store.preview(pack.toByteArray(), "world", "a")).templateId
        check(store.participation("world", "a", id, "board").follows.isEmpty())
        store.setFollowing("world", "a", id, "board", "player-one", "editor", true)
        store.setFollowing("world", "a", id, "board", "player-one", "editor", true)
        rejects("following an account on a different platform") {
            store.setFollowing("world", "a", id, "news", "player-one", "editor", true)
        }
        val restored = PulseImportStore(home, membership)
        check(restored.participation("world", "a", id, "board").follows == mapOf("player-one" to setOf("editor")))
        check(restored.participation("world", "b", id, "board").follows.isEmpty())
        check(restored.participation("world", "a", id, "news").follows.isEmpty())
        restored.setFollowing("world", "a", id, "board", "player-two", "editor", false)
        check(restored.participation("world", "a", id, "board").follows.containsKey("player-one"))
        restored.setFollowing("world", "a", id, "board", "player-one", "editor", false)
        check(restored.participation("world", "a", id, "board").follows.isEmpty())
    } finally {
        Files.walk(home).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
    }
}

@Test fun verifiesSchemaPrivacyAndDurableScopedImports() {
    val sample = checkNotNull(javaClass.getResourceAsStream("/PulseAfterglow.feed-pack.json"))
        .bufferedReader().use { it.readText() }
    fun parse(source: String) = PulseFeedPack.parse(source.toByteArray())
    val pack = parse(sample)
    check(pack.platforms == 1 && pack.accounts == 3 && pack.posts == 1 && pack.replies == 2 && pack.publicEvents == 1)
    check("\"rumor\"" in requireNotNull(pack.starterJson))
    check("publicEvents" !in pack.templateJson)
    check(pack.starterId == parse(" $sample  ").starterId)
    check(pack.starterId == parse(sample.replace("\"version\": 1", "\"version\": 1.0")).starterId)

    rejects("private event") { parse(sample.replace("\"public\"", "\"private\"")) }
    rejects("string version") { parse(sample.replace("\"version\": 1", "\"version\": \"1\"")) }
    rejects("wrong version") { parse(sample.replace("\"version\": 1", "\"version\": 2")) }
    rejects("private notes") { parse(sample.replaceFirst("{", "{\"privateNotes\":[], ")) }
    val branded = sample.replace("\"style\": \"timeline\"", "\"style\": \"timeline\", \"icon\": \"music\", \"accentColor\": \"#224466\"")
    check("\"icon\":\"music\"" in parse(branded).templateJson)
    rejects("unknown platform icon") { parse(branded.replace("\"music\"", "\"unsupported\"")) }
    rejects("invalid platform accent") { parse(branded.replace("#224466", "#22446680")) }
    rejects("duplicate key") { parse(sample.replaceFirst("{", "{\"name\":\"first\", ")) }
    rejects("dangling public event") { parse(sample.replace("\"eventId\": \"teaser\"", "\"eventId\": \"not-found\"")) }
    rejects("dangling reply owner") { parse(sample.replace("\"accountId\": \"glow_subs\"", "\"accountId\": \"not-found\"")) }
    val otherPlatform = sample
        .replace("\"platforms\": [", "\"platforms\": [{\"id\":\"other\",\"name\":\"Other\",\"style\":\"forum\"},")
        .replace("\"id\": \"glow_subs\",\n      \"platformId\": \"encore\"", "\"id\": \"glow_subs\",\n      \"platformId\": \"other\"")
    check("\"id\": \"glow_subs\",\n      \"platformId\": \"other\"" in otherPlatform)
    rejects("cross-platform reply") { parse(otherPlatform) }
    rejects("trailing JSON root") { parse("$sample{}") }
    rejects("malformed UTF-8") { PulseFeedPack.parse(byteArrayOf(0xc3.toByte(), 0x28)) }
    rejects("oversize file") { PulseFeedPack.parse(ByteArray(PulseFeedPack.MAX_BYTES + 1)) }
    rejects("unpaired surrogate") { parse(sample.replace("Afterglow Idol AU", "\\ude00")) }

    val path = Files.createTempDirectory("phone-lab-pulse-smoke")
    try {
        val ownership = object : PulseImportStore.Membership {
            override fun worldExists(worldId: String) = worldId in setOf("a", "b")
            override fun campaignBelongsToWorld(worldId: String, campaignId: String) =
                if (worldId == "a") campaignId in setOf("one", "two") else campaignId == "three"
        }
        val store = PulseImportStore(path, ownership)
        val preview = store.preview(sample.toByteArray(), "a", "one")
        check(store.templates("a").isEmpty())
        rejects("foreign campaign") { store.preview(sample.toByteArray(), "b", "one") }
        rejects("unknown World") { store.preview(sample.toByteArray(), "missing") }
        rejects("starter without campaign") { store.apply(store.preview(sample.toByteArray(), "a"), true) }
        val template = store.apply(preview)
        check(template.addedTemplate && !template.addedStarter && store.campaignStarters("a", "one").isEmpty())
        val starter = store.apply(preview, true)
        check(!starter.addedTemplate && starter.addedStarter)
        check(!store.apply(preview, true).addedStarter)
        val reopen = PulseImportStore(path, ownership)
        check(reopen.templates("a").size == 1)
        check(reopen.campaignStarters("a", "one").size == 1)
        val row = reopen.campaignStarters("a", "one").getValue(requireNotNull(starter.starterId))
        check(row.templateId == pack.templateId && row.stateJson == pack.starterJson && row.templateId in reopen.templates("a"))
        val authored = reopen.exportDefinition("a", "one", starter.starterId)
        check(parse(authored).starterId == starter.starterId)
        check(parse(reopen.exportDefinition("a", "one", template.templateId)).starterId == null)
        rejects("exporting another playthrough's starter") { reopen.exportDefinition("a", "two", starter.starterId) }
        reopen.publishAsPersona("a", "one", starter.starterId, "encore", "player", "Player", "Synthetic runtime activity.", true)
        check(authored == reopen.exportDefinition("a", "one", starter.starterId))
        val snapshot = Files.readString(path.resolve(PulseImportStore.snapshotFilename("a")))
        PulseImportStore.validateArchivedDefinitions(snapshot)
        rejects("archive with a private starter event") {
            PulseImportStore.validateArchivedDefinitions(snapshot.replace("\\\"public\\\"", "\\\"private\\\""))
        }
        check(reopen.campaignStarters("a", "two").isEmpty() && reopen.campaignStarters("b", "three").isEmpty() && reopen.templates("b").isEmpty())
        val other = store.preview(sample.toByteArray(), "a", "two")
        check(store.apply(other, true).addedStarter)
        check(store.deleteCampaignStarters("a", "one") && store.campaignStarters("a", "one").isEmpty()
            && store.campaignStarters("a", "two").size == 1 && store.templates("a").size == 1)
    } finally {
        Files.walk(path).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }
    println("Pulse import smoke passed: format, boundary, idempotence, scope, persistence and cleanup.")
}
}
