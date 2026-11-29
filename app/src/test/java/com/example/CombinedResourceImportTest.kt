package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.model.ScenarioCodec
import com.example.domain.imports.CombinedResourceImport
import com.example.domain.imports.CombinedResourceImport.Kind
import com.example.domain.imports.CombinedResourceImport.Source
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CombinedResourceImportTest {
    private lateinit var db: AppDatabase
    private lateinit var importer: CombinedResourceImport
    private lateinit var coordinator: AppDataMaintenanceCoordinator
    private lateinit var characters: CharacterRepository

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        coordinator = AppDataMaintenanceCoordinator()
        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        characters = CharacterRepository(db.characterDao(), moshi, dataCoordinator = coordinator)
        importer = CombinedResourceImport(
            db, coordinator, characters, PersonaRepository(db.personaDao(), moshi, dataCoordinator = coordinator),
            LorebookRepository(db.lorebookDao(), moshi, coordinator), ScenarioRepository(db, coordinator),
            NpcRepository(db, moshi, coordinator), WorldRepository(db, coordinator), moshi,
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
        assertEquals(Kind.entries.toSet(), preview.entries.map { it.kind }.toSet())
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

    @Test fun typedJsonBundleSupportsLegacyCharacterAndRejectsPulseBeforeAnyWrite() = runBlocking {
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
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("Persona’s Phone"))
        val preview = importer.preview(listOf(valid))
        assertEquals("Legacy Character", preview.entries.first().label)
        assertNull(db.characterDao().getCharacterById("bundle-lead"))
        val applied = importer.apply(preview)
        assertEquals(3, applied.size)
        assertNotNull(db.characterDao().getCharacterById("bundle-lead"))
        assertNotNull(db.characterDao().getCharacterById(applied.first().id))
    }

    @Test fun replacementOfAppDataMakesOpenPreviewStale() = runBlocking {
        val preview = importer.preview(listOf(Source("lead.json", character("stale"))))
        coordinator.withDataReplacement { Unit }
        assertTrue(runCatching { importer.apply(preview) }.isFailure)
        assertNull(db.characterDao().getCharacterById("stale"))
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
