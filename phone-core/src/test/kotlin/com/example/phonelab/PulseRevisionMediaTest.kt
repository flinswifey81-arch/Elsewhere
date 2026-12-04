package com.example.phonelab

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import javax.imageio.ImageIO
import org.junit.Assert.*
import org.junit.Test

class PulseRevisionMediaTest {
    private val owner = object : PulseImportStore.Membership {
        override fun worldExists(worldId: String) = worldId in setOf("world", "other-world")
        override fun campaignBelongsToWorld(worldId: String, campaignId: String) =
            worldExists(worldId) && campaignId in setOf("first", "second")
    }
    private val starterPack get() = checkNotNull(javaClass.getResourceAsStream("/PulseAfterglow.feed-pack.json"))
        .bufferedReader().use { it.readText() }

    @Test fun changingLayoutAndRevisingPackNeverChangesIdentityOrCampaignHistory() = withDirectory { dir ->
        val pulse = PulseImportStore(dir, owner)
        val pack = starterPack
        val first = pulse.apply(pulse.preview(pack.toByteArray(), "world", "first"), reviewedUseStarter = true)
        val second = pulse.apply(pulse.preview(pack.toByteArray(), "world", "second"), reviewedUseStarter = true)
        val feed = checkNotNull(first.starterId)
        assertEquals(feed, second.starterId)
        val post = pulse.publishAsPersona("world", "first", feed, "encore", "persona", "Casey", "We opened the café.", true)
        val preview = PulseRefreshPlanner(pulse).prepareManualRefresh("world", "first", feed, "encore", listOf(post))
        val account = preview.accounts.first().id
        val generated = PulseGeneratedBatch.parse(
            """{"posts":[{"accountId":"$account","eventId":"$post","kind":"reaction","text":"Popped in."}]}""", preview)
        pulse.publishReviewedBatch("world", "first", feed, "encore", setOf(post), 4, generated)
        pulse.setFollowing("world", "first", feed, "encore", "persona", account, true)
        pulse.toggleLike("world", "first", feed, "encore", post, "persona")
        pulse.replyAsPersona("world", "first", feed, "encore", post, "persona", "Casey", "Thank you!")
        val before = pulse.participation("world", "first", feed, "encore")
        val source = pulse.exportDefinition("world", "first", feed)
        val current = PulseJson.parse(source) as Map<*, *>
        val platform = (current["platforms"] as List<*>).single() as Map<*, *>
        val expected = PulseImportStore.Branding(platform["name"] as String, platform["style"] as String,
            platform["icon"] as? String, platform["accentColor"] as? String)
        pulse.editPlatform("world", "first", feed, "encore",
            PulseImportStore.Branding("Café Snapshots", "photo_feed", "camera", "#2306AB"), expected)
        assertTrue(runCatching {
            pulse.editPlatform("world", "first", feed, "encore", expected, expected)
        }.isFailure)
        val edited = pulse.exportDefinition("world", "first", feed)
        assertTrue(edited.contains("Café Snapshots"))
        val revised = edited.replace("Afterglow Idol AU", "Afterglow Revised").replace("Café Snapshots", "The Bulletin")
        pulse.revise(pulse.preview(revised.toByteArray(), "world", "first"), feed, edited)
        assertTrue(runCatching { pulse.revise(pulse.preview(edited.toByteArray(), "world", "first"), feed, edited) }.isFailure)
        val now = pulse.exportDefinition("world", "first", feed)
        val templateOnly = PulseFeedPack.parse(now.toByteArray()).templateJson
        val droppedAccount = (PulseJson.parse(templateOnly) as Map<*, *>).entries.associate { it.key.toString() to it.value }
            .let { root -> PulseJson.canonical(root + ("accounts" to (root["accounts"] as List<*>).dropLast(1))) }
        assertTrue(runCatching { pulse.revise(pulse.preview(droppedAccount.toByteArray(), "world", "first"), feed, now) }.isFailure)
        val reopened = PulseImportStore(dir, owner)
        assertEquals(setOf(first.templateId), reopened.templates("world").keys)
        assertEquals(setOf(feed), reopened.campaignStarters("world", "first").keys)
        assertTrue(reopened.exportDefinition("world", "second", feed).contains("The Bulletin"))
        assertEquals(before, reopened.participation("world", "first", feed, "encore"))
        assertEquals(post, reopened.publishedPosts("world", "first", feed, "encore").single().eventId)
        assertTrue(reopened.participation("world", "second", feed, "encore").posts.isEmpty())
        assertTrue(reopened.publishedPosts("world", "second", feed, "encore").isEmpty())
        assertTrue(reopened.templates("other-world").isEmpty())
        PulseImportStore.validateArchivedDefinitions(Files.readString(dir.resolve(PulseImportStore.snapshotFilename("world"))))
    }

    @Test fun publicCopiesAreOrderedScopedAndNeverBecomeGenerationInputsOrExportedDefinitions() = withDirectory { dir ->
        val pulse = PulseImportStore(dir, owner) { 812L }
        val feed = pulse.apply(pulse.preview(starterPack.toByteArray(), "world", "first")).templateId
        val jpgs = listOf(0xff0000, 0x00ff00, 0x0000ff, 0x2500ad).map(::jpeg)
        val expected = jpgs.map(ByteArray::copyOf)
        val photos = pulse.publishAsPersona("world", "first", feed, "encore", "persona", "Casey", "", false, jpgs)
        jpgs.first().fill(0)
        val reopened = PulseImportStore(dir, owner)
        assertEquals(4, reopened.participation("world", "first", feed, "encore").posts.single().photoCount)
        assertEquals(812L, reopened.participation("world", "first", feed, "encore").posts.single().savedAtMs)
        expected.forEachIndexed { i, bytes ->
            assertArrayEquals(bytes, reopened.readPublicPhoto("world", "first", feed, "encore", photos, i))
        }
        assertNull(reopened.readPublicPhoto("world", "second", feed, "encore", photos, 0))
        assertNull(reopened.readPublicPhoto("world", "first", feed, "encore", photos, 4))
        assertTrue(runCatching { reopened.readPublicPhoto("world", "first", feed, "other", photos, 0) }.isFailure)
        assertTrue(runCatching {
            PulseRefreshPlanner(reopened).prepareManualRefresh("world", "first", feed, "encore", listOf(photos))
        }.isFailure)
        val event = pulse.publishAsPersona("world", "first", feed, "encore", "persona", "Casey",
            "A new color exhibition opened.", true, expected)
        assertEquals("A new color exhibition opened.",
            PulseRefreshPlanner(reopened).prepareManualRefresh("world", "first", feed, "encore", listOf(event))
                .events.single().summary)
        assertFalse(reopened.exportDefinition("world", "first", feed).contains("photos"))
        assertTrue(runCatching { pulse.publishAsPersona("world", "first", feed, "encore", "persona", "Casey",
            "An invalid public post", false, List(5) { expected.first() }) }.isFailure)
        assertTrue(runCatching { pulse.publishAsPersona("world", "first", feed, "encore", "persona", "Casey",
            "An invalid public post", false, listOf(ByteArray(24))) }.isFailure)
        val archived = Files.readString(dir.resolve(PulseImportStore.snapshotFilename("world")))
        PulseImportStore.validateArchivedDefinitions(archived)
        val corrupt = archived.replace(java.util.Base64.getEncoder().encodeToString(expected[0]), "corrupt")
        assertTrue(runCatching { PulseImportStore.validateArchivedDefinitions(corrupt) }.isFailure)
        pulse.editMessage("world", "first", feed, "encore", photos, null, "", "Optional caption")
        pulse.editMessage("world", "first", feed, "encore", photos, null, "Optional caption", "")
        assertArrayEquals(expected[0], reopened.readPublicPhoto("world", "first", feed, "encore", photos, 0))
        pulse.editMessage("world", "first", feed, "encore", photos, null, "", null)
        assertNull(reopened.readPublicPhoto("world", "first", feed, "encore", photos, 0))
        assertArrayEquals(expected[0], reopened.readPublicPhoto("world", "first", feed, "encore", event, 0))
    }

    private fun jpeg(rgb: Int): ByteArray = ByteArrayOutputStream().use { output ->
        ImageIO.write(BufferedImage(5, 5, BufferedImage.TYPE_INT_RGB).also {
            for (x in 0..4) for (y in 0..4) it.setRGB(x, y, rgb)
        }, "jpg", output)
        output.toByteArray()
    }

    private fun withDirectory(block: (java.nio.file.Path) -> Unit) {
        val directory = Files.createTempDirectory("pulse-revision")
        try { block(directory) }
        finally {
            Files.walk(directory).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
    }
}
