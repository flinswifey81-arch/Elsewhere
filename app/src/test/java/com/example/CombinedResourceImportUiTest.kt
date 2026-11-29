package com.example

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.domain.imports.CombinedResourceImport
import com.example.domain.repository.*
import com.example.ui.screens.CombinedResourceImportCard
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CombinedResourceImportUiTest {
    @get:Rule val ui = createComposeRule()

    @Test fun pasteReviewAndImportAllAddsResourcesOnlyAfterConfirmation() {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java
        ).allowMainThreadQueries().build()
        try {
            val coordinator = AppDataMaintenanceCoordinator()
            val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
            val importer = CombinedResourceImport(
                db, coordinator,
                CharacterRepository(db.characterDao(), moshi, dataCoordinator = coordinator),
                PersonaRepository(db.personaDao(), moshi, dataCoordinator = coordinator),
                LorebookRepository(db.lorebookDao(), moshi, coordinator),
                ScenarioRepository(db, coordinator), NpcRepository(db, moshi, coordinator),
                WorldRepository(db, coordinator), moshi
            )
            ui.setContent { MaterialTheme { CombinedResourceImportCard(importer) } }
            ui.onNodeWithTag("combined_import_paste_json").performClick()
            ui.onNodeWithTag("combined_import_json_text").performTextInput("""
                {"format":"elsewhere.resource-bundle","version":1,"resources":[
                 {"kind":"character","data":{"schema_version":1,"character_id":"ui-card","display_name":"Card","character_name":"Card"}},
                 {"kind":"persona","data":{"schema_version":1,"persona_id":"ui-persona","display_name":"Player","persona_name":"Player"}}]}
            """.trimIndent())
            ui.onNodeWithText("Review").performClick()
            ui.waitUntil(15_000) {
                ui.onAllNodesWithTag("combined_import_confirm").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText("Character: Card", substring = true).assertExists()
            ui.onNodeWithText("Persona: Player", substring = true).assertExists()
            runBlocking {
                assertNull(db.characterDao().getCharacterById("ui-card"))
                assertNull(db.personaDao().getPersonaById("ui-persona"))
            }
            ui.onNodeWithTag("combined_import_confirm").performClick()
            ui.waitUntil(15_000) {
                ui.onAllNodesWithText("Imported 2 resources together.").fetchSemanticsNodes().isNotEmpty()
            }
            runBlocking {
                assertNotNull(db.characterDao().getCharacterById("ui-card"))
                assertNotNull(db.personaDao().getPersonaById("ui-persona"))
            }
        } finally { db.close() }
    }
}
