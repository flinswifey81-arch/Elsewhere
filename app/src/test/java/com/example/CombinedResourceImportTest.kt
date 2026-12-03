package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.model.ScenarioCodec
import com.example.domain.imports.CombinedResourceImport
import com.example.domain.imports.CombinedResourceImport.Kind
import com.example.domain.imports.CombinedResourceImport.Source
import com.example.domain.imports.CombinedPulseJournal
import com.example.data.model.CampaignEntity
import com.example.data.model.WorldEntity
import com.example.phonelab.PulseImportStore
import com.example.domain.repository.AppDataMaintenanceCoordinator
import com.example.domain.repository.CharacterRepository
import com.example.domain.repository.LorebookRepository
import com.example.domain.repository.NpcRepository
import com.example.domain.repository.PersonaRepository
import com.example.domain.repository.ScenarioRepository
import com.example.domain.repository.WorldRepository
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CombinedResourceImportTest {
    private lateinit var db: AppDatabase
    private lateinit var importer: CombinedResourceImport
    private lateinit var coordinator: AppDataMaintenanceCoordinator
    private lateinit var characters: CharacterRepository
    private lateinit var context: Context

    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        coordinator = AppDataMaintenanceCoordinator()
        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        characters = CharacterRepository(db.characterDao(), moshi, dataCoordinator = coordinator)
        importer = CombinedResourceImport(
            db, coordinator, characters, PersonaRepository(db.personaDao(), moshi, dataCoordinator = coordinator),
            LorebookRepository(db.lorebookDao(), moshi, coordinator), ScenarioRepository(db, coordinator),
            NpcRepository(db, moshi, coordinator), WorldRepository(db, coordinator), moshi, context,
        )
    }

    @After fun teardown() = db.close()

    @Test fun mixedSelectionValidatesAllSixTypesWithoutWritesAndPreservesScenarioCharacterLink() = runBlocking {
        // Scenario deliberately precedes the Character file; dependencies are resolved before apply.
        val preview = importer.preview(listOf(
            Source("scene.json", scenario("new-lead")),
            Source("pc.json", """{"schema_version":1,"persona_id":"player","persona_name":"Player","display_name":"Player"}"""),
            Source("world.json", """{"format":"elsewhere_world_definition","schema_version":1,"world":{"world_id":"source-world","title":"Gardens","setting_summary":"A quiet garden."},"resources":{},"links":{}}"""),
            Source("cast.json", """{"schema_version":1,"npcs":[{"npc_id":"mara","display_name":"Mara"}]}"""),
            Source("lore.json", fixture("valid_lorebook_v1.json")),
            Source("lead.json", character("new-lead")),
        ))
        assertEquals(Kind.entries.toSet() - Kind.PULSE_FEED_PACK, preview.entries.map { it.kind }.toSet())
        assertNull(db.characterDao().getCharacterById("new-lead"))
        assertNull(db.scenarioDao().get("new-scene"))
        assertNull(db.personaDao().getPersonaById("player"))
        assertNull(db.lorebookDao().getLorebook("evermere-primer"))
        assertTrue(db.npcDao().getLibraryBanks().isEmpty())
        val ids = importer.apply(preview).associate { it.entry.kind to it.id }
        assertEquals(6, ids.size)
        assertEquals("new-lead", ids[Kind.CHARACTER])
        assertEquals("new-lead", ScenarioCodec.decode(db.scenarioDao().get("new-scene")!!.definitionJson).npcs.single().sourceCharacterId)
        assertEquals("Mara", db.npcDao().getLibraryEntries(ids.getValue(Kind.NPC_LIBRARY)).single().displayName)
        assertEquals("Gardens", db.worldDao().getWorld(ids.getValue(Kind.WORLD))?.title)
    }

    @Test fun repositoryValidationFailureRollsBackEarlierValidResource() = runBlocking {
        val result = runCatching {
            importer.preview(listOf(Source("lead.json", character("good")), Source("broken-scene.json", scenario("missing"))))
        }
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("broken-scene.json"))
        assertNull(db.characterDao().getCharacterById("good"))
        assertNull(db.scenarioDao().get("new-scene"))
    }

    @Test fun collisionAfterPreviewRollsBackApplyAndLeavesExistingResourceIntact() = runBlocking {
        val preview = importer.preview(listOf(Source("first.json", character("first")), Source("second.json", character("second"))))
        characters.importCharacterJson(character("second", "Existing"))
        val result = runCatching { importer.apply(preview) }
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("second.json"))
        assertNull(db.characterDao().getCharacterById("first"))
        assertEquals("Existing", db.characterDao().getCharacterById("second")?.displayName)
    }

    @Test fun typedJsonBundleSupportsLegacyCharacterAndRejectsMalformedPulseBeforeAnyWrite() = runBlocking {
        val valid = Source("bundle.json", """
            {"format":"elsewhere.resource-bundle","version":1,"resources":[
                {"kind":"character","data":{"name":"Legacy Character","voice":{"style":"plain"}}},
                {"kind":"character","data":${character("bundle-lead")}},
                {"kind":"scenario","data":${scenario("bundle-lead")}}
            ]}
        """.trimIndent())
        val result = runCatching {
            importer.preview(listOf(valid, Source("pulse.json", """{"format":"elsewhere.world-pulse.feed-pack","version":1}""")))
        }
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("pulse.json"))
        val preview = importer.preview(listOf(valid))
        assertEquals("Legacy Character", preview.entries.first().label)
        assertNull(db.characterDao().getCharacterById("bundle-lead"))
        val applied = importer.apply(preview)
        assertEquals(3, applied.size)
        assertNotNull(db.characterDao().getCharacterById("bundle-lead"))
        assertNotNull(db.characterDao().getCharacterById(applied.first().id))
    }

    @Test fun combinedFeedUsesExactCampaignAndPreservesExistingHistoryOnReimport() = runBlocking {
        db.worldDao().insertWorld(WorldEntity(worldId = "w1", title = "Namesake", settingSummary = "One"))
        db.worldDao().insertWorld(WorldEntity(worldId = "w2", title = "Namesake", settingSummary = "Another"))
        db.campaignDao().insertCampaign(CampaignEntity("c1", "w1", "Present"))
        db.campaignDao().insertCampaign(CampaignEntity("c2", "w1", "Sibling"))
        val bundle = Source("pack-and-card.json", """{"format":"elsewhere.resource-bundle","version":1,"resources":[
            {"kind":"pulse_feed_pack","data":$feedPack},{"kind":"character","data":${character("feed-lead")}}
        ]}""")
        assertTrue(runCatching { importer.preview(listOf(bundle)) }.exceptionOrNull() is CombinedResourceImport.PulseDestinationRequired)
        val destination = importer.pulseDestinations().single { it.campaignId == "c1" }
        val preview = importer.preview(listOf(bundle), destination)
        val store = pulseStore(File(context.noBackupFilesDir, "phone-pulse"))
        assertNull(db.characterDao().getCharacterById("feed-lead"))
        assertTrue(store.templates("w1").isEmpty())
        importer.apply(preview, approvedPublicStarters = true)
        assertNotNull(db.characterDao().getCharacterById("feed-lead"))
        val starter = store.campaignStarters("w1", "c1").entries.single()
        assertTrue(starter.value.stateJson.contains("Market opens"))
        assertTrue(store.templates("w1").values.single().contains("#A45678"))
        assertTrue(store.templates("w1").values.single().contains("Dry and factual"))
        assertTrue(store.publishAsPersona("w1", "c1", starter.key, "market", "player", "Rin", "Public hello", false).isNotBlank())
        val snapshot = File(context.noBackupFilesDir, "phone-pulse/${PulseImportStore.snapshotFilename("w1")}")
        val before = snapshot.readBytes()
        val repeated = importer.apply(importer.preview(listOf(Source("pack.json", feedPack)), destination), approvedPublicStarters = true)
        assertTrue(repeated.single().alreadyPresent)
        assertArrayEquals(before, snapshot.readBytes())
        assertTrue(store.campaignStarters("w1", "c2").isEmpty())
        assertTrue(store.templates("w2").isEmpty())
    }

    @Test fun invalidScopeDuplicateAndPostPreviewDeletionLeavePulseAndResourcesUntouched() = runBlocking {
        db.worldDao().insertWorld(WorldEntity(worldId = "w1", title = "First", settingSummary = "Local"))
        db.worldDao().insertWorld(WorldEntity(worldId = "w2", title = "Second", settingSummary = "Local"))
        db.campaignDao().insertCampaign(CampaignEntity("c1", "w1", "Present"))
        val destination = importer.pulseDestinations().single { it.campaignId == "c1" }
        val pack = Source("pack.json", feedPack)
        assertTrue(runCatching { importer.preview(listOf(pack), destination.copy(worldId = "w2", worldTitle = "Second")) }.isFailure)
        assertTrue(runCatching { importer.preview(listOf(pack, pack.copy(filename = "duplicate.json")), destination) }.isFailure)
        val preview = importer.preview(listOf(pack, Source("card.json", character("rollback"))), destination)
        db.campaignDao().deleteCampaign("c1")
        assertTrue(runCatching { importer.apply(preview, approvedPublicStarters = true) }.isFailure)
        assertNull(db.characterDao().getCharacterById("rollback"))
        assertTrue(pulseStore(File(context.noBackupFilesDir, "phone-pulse")).templates("w1").isEmpty())
    }

    @Test fun interruptedPulsePromotionRecoversPriorSnapshotOrKeepsCommittedReceipts() = runBlocking {
        val root = context.noBackupFilesDir
        val live = File(root, "phone-pulse").also { it.mkdirs() }
        val snapshot = File(live, PulseImportStore.snapshotFilename("w1"))
        snapshot.writeText("old snapshot")
        val journal = CombinedPulseJournal(root)
        fun stage() = checkNotNull(journal.stage("w1") { File(it, snapshot.name).writeText("new snapshot") })
        journal.promote(stage())
        journal.roomCallback().onOpen(db.openHelper.writableDatabase)
        assertEquals("old snapshot", snapshot.readText())
        val committed = stage()
        db.combinedImportReceiptDao().commit(com.example.data.CombinedImportReceipt(committed.id))
        journal.promote(committed)
        journal.roomCallback().onOpen(db.openHelper.writableDatabase)
        assertEquals("new snapshot", snapshot.readText())
        assertFalse(db.combinedImportReceiptDao().committed(committed.id))
        assertNull(journal.pending())
    }

    private fun pulseStore(dir: File) = PulseImportStore(dir.toPath(), object : PulseImportStore.Membership {
        override fun worldExists(worldId: String) = worldId in setOf("w1", "w2")
        override fun campaignBelongsToWorld(worldId: String, campaignId: String) = worldId == "w1" && campaignId in setOf("c1", "c2")
    })

    private val feedPack = """{"format":"elsewhere.world-pulse.feed-pack","version":1,"name":"Market feed",
        "platforms":[{"id":"market","name":"Market","style":"forum","icon":"newspaper","accentColor":"#A45678"}],
        "accounts":[{"id":"merchant","platformId":"market","handle":"@vendor","displayName":"Vendor","role":"Merchant","publicBio":"Runs stall 1","voice":"Dry and factual"}],
        "starterState":{"publicEvents":[{"id":"opens","visibility":"public","summary":"Market opens"}],
        "posts":[{"id":"first","accountId":"merchant","kind":"announcement","text":"Welcome","eventId":"opens",
        "replies":[{"id":"hello","accountId":"merchant","kind":"reaction","text":"See you soon"}]}]}}"""

    @Test fun replacementOfAppDataMakesOpenPreviewStale() = runBlocking {
        val preview = importer.preview(listOf(Source("lead.json", character("stale"))))
        coordinator.withDataReplacement { Unit }
        assertTrue(runCatching { importer.apply(preview) }.isFailure)
        assertNull(db.characterDao().getCharacterById("stale"))
    }

    @Test fun fourSupportedCollisionsRequireExactConsentKeepIdsAndLeaveStartedScenarioAlone() = runBlocking {
        val book = fixture("valid_lorebook_v1.json")
        val originalPersona = """{"schema_version":1,"persona_id":"replace-player","persona_name":"Before","display_name":"Before"}"""
        val original = importer.preview(listOf(
            Source("lead.json", character("lead", "Before")),
            Source("player.json", originalPersona),
            Source("lorebook.json", book),
            Source("scene.json", scenario("lead")),
        ))
        importer.apply(original)
        val sessionId = ScenarioRepository(db, coordinator).start("new-scene", "replace-player")
        val priorSession = db.scenarioDao().session(sessionId)
        val updated = importer.preview(listOf(
            Source("lead-edit.json", character("lead", "After")),
            Source("player-edit.json", originalPersona.replace("Before", "After")),
            Source("lore-edit.json", book.replace("Evermere Primer", "Revised Primer")),
            Source("scene-edit.json", scenario("lead").replace("Case 1", "Revised Scene")),
        ))
        assertEquals(setOf(Kind.CHARACTER, Kind.PERSONA, Kind.LOREBOOK, Kind.SCENARIO), updated.collisions.map { it.target.kind }.toSet())
        assertEquals("Before", db.characterDao().getCharacterById("lead")?.displayName)
        assertEquals("Evermere Primer", db.lorebookDao().getLorebook("evermere-primer")?.name)
        assertEquals(priorSession, db.scenarioDao().session(sessionId))
        assertTrue(runCatching { importer.apply(updated) }.isFailure)
        val approved = updated.collisions.map { it.target }.toSet()
        assertTrue(runCatching { importer.apply(updated, approved - approved.first()) }.isFailure)
        assertEquals("Before", db.personaDao().getPersonaById("replace-player")?.displayName)
        val results = importer.apply(updated, approved)
        assertTrue(results.all { it.replaced })
        assertEquals(setOf("lead", "replace-player", "evermere-primer", "new-scene"), results.map { it.id }.toSet())
        assertEquals("After", db.characterDao().getCharacterById("lead")?.displayName)
        assertEquals("After", db.personaDao().getPersonaById("replace-player")?.displayName)
        assertEquals("Revised Primer", db.lorebookDao().getLorebook("evermere-primer")?.name)
        assertEquals("Revised Scene", ScenarioCodec.decode(db.scenarioDao().get("new-scene")!!.definitionJson).title)
        assertEquals(priorSession, db.scenarioDao().session(sessionId))
    }

    @Test fun staleReviewedReplacementCannotOverwriteNewerChangesOrCommitAnotherRow() = runBlocking {
        characters.importCharacterJson(character("edit", "Original"))
        val preview = importer.preview(listOf(Source("add.json", character("add")), Source("edit.json", character("edit", "Incoming"))))
        characters.importCharacterJson(character("edit", "Locally edited"), replaceExisting = true)
        val approval = preview.collisions.map { it.target }.toSet()
        val message = runCatching { importer.apply(preview, approval) }.exceptionOrNull()?.message.orEmpty()
        assertTrue(message.contains("edit.json") && message.contains("changed after review"))
        assertEquals("Locally edited", db.characterDao().getCharacterById("edit")?.displayName)
        assertNull(db.characterDao().getCharacterById("add"))
    }

    @Test fun lorebookEntryEditStalesApprovalEvenWhenBookRowDidNotChange() = runBlocking {
        val book = fixture("valid_lorebook_v1.json")
        importer.apply(importer.preview(listOf(Source("book.json", book))))
        val preview = importer.preview(listOf(Source("new-book.json", book.replace("Evermere Primer", "Revised"))))
        val dao = db.lorebookDao()
        val before = dao.getLorebook("evermere-primer")
        val entry = requireNotNull(dao.getEntry("evermere-moonwell"))
        dao.updateEntry(entry.copy(canonContent = "Changed independently"))
        assertEquals(before, dao.getLorebook("evermere-primer"))
        val message = runCatching { importer.apply(preview, preview.collisions.map { it.target }.toSet()) }
            .exceptionOrNull()?.message.orEmpty()
        assertTrue(message.contains("changed after review"))
        assertEquals("Changed independently", dao.getEntry("evermere-moonwell")?.canonContent)
    }

    @Test fun duplicateIdWithinSelectionIsRejectedEvenIfAnExistingRecordCanBeReplaced() = runBlocking {
        characters.importCharacterJson(character("twice", "Original"))
        val message = runCatching {
            importer.preview(listOf(Source("one.json", character("twice", "First")), Source("two.json", character("twice", "Second"))))
        }.exceptionOrNull()?.message.orEmpty()
        assertTrue(message.contains("two.json") && message.contains("More than one"))
        assertEquals("Original", db.characterDao().getCharacterById("twice")?.displayName)
    }

    private fun character(id: String, name: String = "Lead") =
        """{"schema_version":1,"character_id":"$id","display_name":"$name","character_name":"$name"}"""

    private fun scenario(characterId: String) = """
        {"scenario_id":"new-scene","title":"Case 1","premise":"A door opens.",
        "npcs":[{"name":"Companion","sourceCharacterId":"$characterId"}]}
    """.trimIndent()

    private fun fixture(name: String) = requireNotNull(javaClass.classLoader?.getResourceAsStream(name))
        .bufferedReader().use { it.readText() }
}
