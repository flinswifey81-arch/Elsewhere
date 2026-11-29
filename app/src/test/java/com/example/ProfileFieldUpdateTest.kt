package com.example

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.model.ManualPersonaFields
import com.example.data.model.CollectionIdentityKind
import com.example.domain.repository.IdentityCollectionRepository
import com.example.domain.repository.ProfileImageKind
import com.example.domain.repository.ProfileImageRepository
import java.io.File
import com.example.domain.repository.CharacterRepository
import com.example.domain.repository.ChatRepository
import com.example.domain.repository.DuplicateIdException
import com.example.domain.repository.PersonaRepository
import com.example.domain.repository.StaleProfileFieldUpdate
import com.squareup.moshi.Moshi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ProfileFieldUpdateTest {
    private lateinit var db: AppDatabase
    private lateinit var images: ProfileImageRepository
    private lateinit var characters: CharacterRepository
    private lateinit var personas: PersonaRepository

    @Before fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        images = ProfileImageRepository(context)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries().build()
        val moshi = Moshi.Builder().build()
        characters = CharacterRepository(db.characterDao(), moshi, images)
        personas = PersonaRepository(db.personaDao(), moshi)
    }

    @After fun cleanup() = db.close()

    @Test fun sameIdPatchKeepsManualBackstoryGreetingsAndLinkedChat() = runBlocking<Unit> {
        val id = characters.importCharacterJson("""{
            "character_id":"qa-mira","display_name":"Mira, saved card","character_name":"Mira",
            "backstory":{"summary":"Imported backstory"},
            "personality":{"summary":"Old personality","likes":["Rain"],"future":{"number":5}},
            "initial_message":"The first hello.","alternate_greetings":["The second hello.","The third hello."],
            "other_extension":{"keep":"Untouched"}
        }""")
        val imported = characters.getCharacterById(id)!!
        characters.updateManualCharacter(id, characters.getManualFields(imported).copy(
            personality = "Manually edited personality", shortBackstory = "Manual backstory"
        ))
        val before = characters.getCharacterById(id)!!
        val persona = personas.createManualPersona(ManualPersonaFields(name = "Reader"))
        val chats = ChatRepository(db.chatDao(), db.messageDao())
        val chatId = chats.createSoloChat(
            displayName = "Synthetic chat", personaId = persona, characterId = id,
            characterDisplayName = before.displayName, initialCharacterMessage = "Saved story turn."
        )
        val collections = IdentityCollectionRepository(db)
        collections.save(null, "QA cast", CollectionIdentityKind.CHARACTER, setOf(id), emptySet())
        val memberBefore = collections.observe().first().single()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val source = File.createTempFile("field-update-portrait-", ".png", context.cacheDir)
        val savedImage = try {
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).let { bitmap ->
                source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
            images.replaceImage(ProfileImageKind.CHARACTER, id, Uri.fromFile(source)).readBytes()
        } finally {
            source.delete()
        }
        val patch = """{"character_id":"qa-mira","personality":{"summary":"New personality"}}"""
        assertTrue(runCatching { characters.importCharacterJson(patch) }.exceptionOrNull() is DuplicateIdException)
        val review = characters.reviewCharacterFieldUpdate(id, patch)
        assertTrue(review.changes.any { it.current == "Manually edited personality" && it.incoming == "New personality" })
        assertFalse(review.changes.any { it.field.contains("greeting", ignoreCase = true) || it.field.contains("backstory", ignoreCase = true) })
        assertEquals(before, characters.getCharacterById(id))
        review.apply()
        val after = characters.getCharacterById(id)!!
        with(characters.getManualFields(after)) {
            assertEquals("New personality", personality)
            assertEquals("Manual backstory", shortBackstory)
            assertEquals("Rain", likes)
        }
        assertEquals(before.backstoryJson, after.backstoryJson)
        assertEquals(before.createdAt, after.createdAt)
        assertTrue(after.personalityJson!!.contains("future"))
        assertEquals(listOf("The first hello.", "The second hello.", "The third hello."), characters.getOpeningMessages(after))
        assertEquals("Saved story turn.", db.messageDao().getMessagesForChat(chatId).first().single().content)
        assertTrue(characters.exportCharacterJson(id).contains("other_extension"))
        assertEquals(memberBefore, collections.observe().first().single())
        assertArrayEquals(savedImage, images.resolveImage(ProfileImageKind.CHARACTER, id)!!.readBytes())
        images.removeImage(ProfileImageKind.CHARACTER, id)
    }

    @Test fun howToTextMapsFromJsonAndKeepsExplicitManualClear() = runBlocking {
        val id = characters.importCharacterJson("""{"character_id":"qa-phone","display_name":"Alex","character_name":"Alex",
            "voice":{"tone":"dry", "texting_style":"lowercase only"}}""")
        val imported = checkNotNull(characters.getCharacterById(id))
        assertEquals("lowercase only", characters.getManualFields(imported).howToText)
        assertFalse(com.example.data.model.ManualCharacterFieldsCodec.importedRemainderForPrompt(imported)
            .voiceJson.orEmpty().contains("lowercase only"))
        characters.updateManualCharacter(id, characters.getManualFields(imported).copy(howToText = "one emoji max"))
        assertEquals("one emoji max", characters.getManualFields(checkNotNull(characters.getCharacterById(id))).howToText)
        assertTrue(characters.exportCharacterJson(id).contains("one emoji max"))
        val review = characters.reviewCharacterFieldUpdate(id,
            """{"character_id":"qa-phone","how_to_text":"no punctuation"}""")
        review.apply()
        val edited = characters.getManualFields(checkNotNull(characters.getCharacterById(id)))
        assertEquals("no punctuation", edited.howToText)
        characters.updateManualCharacter(id, edited.copy(howToText = ""))
        assertEquals("", characters.getManualFields(checkNotNull(characters.getCharacterById(id))).howToText)
    }

    @Test fun commonCardPrimaryReplacementAndClearKeepAlternates() = runBlocking {
        val id = characters.importCharacterJson("""{
            "data":{"character_id":"qa-common","name":"Common","first_mes":"Old primary",
            "alternate_greetings":["Alt 1","Alt 2"],"description":"A backstory"}
        }""")
        val greeting = """{"data":{"character_id":"qa-common","first_mes":"New primary"}}"""
        val review = characters.reviewCharacterFieldUpdate(id, greeting)
        assertEquals("Old primary", review.changes.single { it.field == "Primary greeting" }.current)
        review.apply()
        val updated = characters.getCharacterById(id)!!
        assertEquals("New primary", characters.getManualFields(updated).initialMessage)
        assertEquals(listOf("New primary", "Alt 1", "Alt 2"), characters.getOpeningMessages(updated))
        val export = characters.exportCharacterJson(id)
        val copy = characters.importCharacterJson(export, importAsNew = true)
        assertEquals(listOf("New primary", "Alt 1", "Alt 2"), characters.getOpeningMessages(characters.getCharacterById(copy)!!))
        characters.reviewCharacterFieldUpdate(id, """{"character_id":"qa-common","initial_message":null}""").apply()
        val cleared = characters.getCharacterById(id)!!
        assertEquals("", characters.getManualFields(cleared).initialMessage)
        assertEquals(listOf("Alt 1", "Alt 2"), characters.getOpeningMessages(cleared))
    }

    @Test fun personaPatchPreservesOmittedManualFieldsAndRejectsStaleReview() = runBlocking {
        val id = personas.createManualPersona(ManualPersonaFields("Reader", "Manual instructions"))
        val patch = """{"persona_id":"$id","appearance":{"summary":"Blue scarf"}}"""
        val review = personas.reviewPersonaFieldUpdate(id, patch)
        personas.updateManualPersona(id, ManualPersonaFields("Reader", "Edited after review"))
        assertTrue(runCatching { review.apply() }.exceptionOrNull() is StaleProfileFieldUpdate)
        val refreshed = personas.reviewPersonaFieldUpdate(id, patch)
        refreshed.apply()
        val saved = personas.getPersonaById(id)!!
        assertEquals("Edited after review", personas.getManualFields(saved).backstoryInstructions)
        assertTrue(saved.appearanceJson!!.contains("Blue scarf"))
        val instructionPatch = """{"persona_id":"$id","roleplay_profile":{"instructions":"Imported instructions"}}"""
        personas.reviewPersonaFieldUpdate(id, instructionPatch).apply()
        assertEquals("Imported instructions", personas.getManualFields(personas.getPersonaById(id)!!).backstoryInstructions)
    }
}
