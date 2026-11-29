package com.example.phone

import androidx.room.withTransaction
import com.example.data.AppDatabase
import com.example.data.model.ChatType
import com.example.data.model.MessageEntity
import com.example.data.model.ScenarioCodec
import com.example.data.model.ScenarioDefinition
import com.example.data.model.SpeakerType
import com.example.data.model.WorldResourceType
import com.example.domain.lore.LorebookActivationEngine
import com.example.domain.memory.StoryActorKind
import com.example.domain.memory.StoryActorRef
import com.example.domain.memory.StoryMemoryClaim
import com.example.domain.memory.StoryMemoryLifecycle
import com.example.domain.memory.StoryMemoryOwnerScope
import com.example.domain.memory.StoryMemoryVisibility
import com.example.domain.npc.NpcStructuredOutputParser
import com.example.domain.repository.StoryMemoryRepository
import com.example.domain.story.StoryResponseCodec
import com.example.domain.story.StorySegmentType
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import java.security.MessageDigest
import java.util.Locale

/**
 * Read-only Story context for a one-to-one in-world text. A Story model can see
 * omniscient material; a texting character may only see their own safely
 * projected scene evidence, conversation facts shared with this Persona, and
 * explicitly phone-public authored setting/lore. Presence is never guessed by name.
 */
internal class PhoneNarrativeContext(private val database: AppDatabase) {
    data class Eligible(
        val sharedTurns: List<String> = emptyList(),
        val memories: List<String> = emptyList(),
        val world: List<String> = emptyList(),
        val lore: List<String> = emptyList(),
        val scope: List<String> = emptyList()
    )

    private data class Contact(val actor: StoryActorRef, val names: Set<String>)

    suspend fun retrieve(
        chatId: String,
        personaId: String,
        contactId: String,
        currentText: String,
        historical: Boolean = false
    ): Eligible {
        if (historical) return Eligible(scope = listOf(
            "Story context withheld for a historical text: an exact past Story snapshot cannot be verified."
        ))
        return database.withTransaction {
            val chats = database.chatDao()
            val chat = chats.getChatById(chatId) ?: return@withTransaction notShared()
            val personas = chats.getPersonaParticipantsForChat(chatId).first()
            val persona = StoryActorRef(StoryActorKind.PERSONA, personaId)
            if (personas.none { it.personaId == personaId && it.isActive }) return@withTransaction notShared()
            val session = database.scenarioDao().session(chatId)
            val definition = session?.let { runCatching { ScenarioCodec.decode(it.definitionJson) }.getOrNull() }
            val contact = resolveContact(chatId, contactId, definition) ?: return@withTransaction notShared()

            val recent = database.messageDao().getPhoneSelectedTurns(
                chatId, chat.contextResetOrderIndex, MAX_SCANNED_TURNS
            ).asReversed()
            // A Persona's written internal monologue is never conversation. We can only
            // establish even an outward quote as received when an exact thread pair is
            // supported by persisted participant IDs AND this contact immediately replies.
            val uniquePersonaPair = personas.map { it.personaId }.toSet() == setOf(personaId) &&
                !database.messageDao().hasOtherPersonaStoryAuthors(chatId, personaId)
            val provenSoloPair = chat.chatType == ChatType.SOLO && uniquePersonaPair &&
                contact.actor.kind == StoryActorKind.CHARACTER &&
                chats.getParticipantsForChatOnce(chatId).map { it.characterId }.toSet() == setOf(contact.actor.stableId)
            val ambiguous = database.messageDao().getAmbiguousPhoneVariantGroups(chatId).toSet()
            val shared = projectRecent(recent, persona, contact, provenSoloPair, ambiguous)
            val query = (currentText.takeLast(4_000) + "\n" + shared.joinToString("\n")).takeLast(8_000)
            val personaChats = chats.getActivePersonaChatIds(personaId).toSet()
            val memory = StoryMemoryRepository(database).retrieveForGeneration(
                chatId = chatId, recipient = contact.actor, sceneText = query,
                activeActors = setOf(contact.actor, persona), maxMemories = 5,
                maxSelectedTextCharacters = 2_000,
                eligibleForChannel = { entry ->
                    val pair = setOf(persona, contact.actor)
                    val currentRelationship = entry.claim in setOf(StoryMemoryClaim.RELATIONSHIP, StoryMemoryClaim.PROMISE)
                    entry.sourceChatId in personaChats &&
                        // Authored Scenario NPC IDs belong to a particular session. Even explicitly
                        // shared Campaign knowledge must not treat similarly keyed NPCs as one person.
                        (entry.scope != StoryMemoryOwnerScope.CAMPAIGN ||
                            contact.actor.kind != StoryActorKind.SCENARIO_NPC ||
                            entry.visibility == StoryMemoryVisibility.PUBLIC) &&
                        entry.claim !in setOf(StoryMemoryClaim.SECRET, StoryMemoryClaim.BELIEF, StoryMemoryClaim.CONTRADICTION) &&
                        entry.perspectives.isEmpty() && !entry.privatePhoneExchange &&
                        (!currentRelationship || entry.actors == pair) &&
                        when (entry.visibility) {
                            StoryMemoryVisibility.PUBLIC -> true
                            StoryMemoryVisibility.NAMED_ACTORS -> entry.knownBy.containsAll(pair)
                            // Existing UI grants Character knowledge, not separate Persona grants.
                            // This cannot be inherited from a sibling or discussed with another Persona.
                            StoryMemoryVisibility.CHARACTER_ONLY -> uniquePersonaPair && entry.sourceChatId == chatId &&
                                contact.actor in entry.knownBy
                            else -> false
                        }
                }
            ).selected.mapNotNull { entry ->
                val body = boundedLine(entry.content, MAX_MEMORY_LENGTH) ?: return@mapNotNull null
                val status = if (entry.lifecycle == StoryMemoryLifecycle.RESOLVED) " (resolved)" else ""
                val source = if (entry.scope == StoryMemoryOwnerScope.CAMPAIGN) "Earlier approved Campaign recollection" else "Approved Story recollection"
                "$source: ${entry.claim.name.lowercase(Locale.ROOT).replace('_', ' ')}$status — $body"
            }

            val scope = mutableListOf(
                "Read-only scene evidence, not a continuation of the in-person scene. It does not grant new knowledge.",
                "Private notes, unverified speakers, and storyteller-only World, Campaign or Lorebook text are omitted."
            )
            if (chat.contextResetOrderIndex != null) scope += "Only context permitted after the Story’s Wack reset is eligible."
            val chapter = database.campaignDao().chapterForChat(chatId)
            if (chapter != null) scope += "Current playthrough chapter number: ${chapter.ordinal}."
            if (ambiguous.isNotEmpty()) scope += "Ambiguously selected Story variants are not evidence for this text."
            if (shared.isEmpty()) scope += "No attributable recent in-person lines were found."
            val knownWorld = publicWorld(chatId, chapter?.campaignId, definition)
            Eligible(shared, memory, knownWorld, publicLore(chatId, query), scope)
        }
    }

    private suspend fun resolveContact(chatId: String, contactId: String, definition: ScenarioDefinition?): Contact? {
        val raw = contactId.substringAfter(':', "")
        if (raw.isBlank()) return null
        return when (contactId.substringBefore(':')) {
            "character" -> {
                if (database.chatDao().getChatParticipant(chatId, raw)?.isActive != true) return null
                val card = database.characterDao().getCharacterById(raw) ?: return null
                if (card.isArchived) return null
                Contact(StoryActorRef(StoryActorKind.CHARACTER, raw), setOf(card.characterName, card.displayName))
            }
            "npc" -> {
                val npc = database.npcDao().getDossier(raw)?.takeIf { it.chatId == chatId } ?: return null
                Contact(StoryActorRef(StoryActorKind.NPC, raw), setOf(npc.displayName))
            }
            "scenario" -> {
                val npc = definition?.npcs?.singleOrNull { authoredHash(chatId, it.npcId) == raw } ?: return null
                Contact(StoryActorRef(StoryActorKind.SCENARIO_NPC, npc.npcId), setOf(npc.name))
            }
            else -> null
        }
    }

    private fun projectRecent(
        rows: List<MessageEntity>, persona: StoryActorRef, contact: Contact, provenSoloPair: Boolean,
        ambiguous: Set<String>
    ): List<String> {
        val result = mutableListOf<String>()
        var provenAudience = false
        rows.forEachIndexed { index, row ->
            if (row.variantGroupId in ambiguous) {
                provenAudience = false
                return@forEachIndexed
            }
            when (row.speakerType) {
                SpeakerType.PERSONA -> {
                    provenAudience = row.speakerId == persona.stableId
                    // No raw Persona prose, director markup or internal monologue.
                    val next = rows.getOrNull(index + 1)
                    if (provenAudience && provenSoloPair && next != null && next.variantGroupId !in ambiguous &&
                        next.speakerType == SpeakerType.CHARACTER && next.speakerId == contact.actor.stableId &&
                        selfEvidence(next, contact).isNotEmpty()
                    ) {
                        safeAuthoredLines(row.content).mapNotNull(::spokenLine)
                            .take(2).forEach { result += "Persona said in the Story: $it" }
                    }
                }
                SpeakerType.CHARACTER, SpeakerType.NARRATOR ->
                    if (provenAudience) selfEvidence(row, contact).forEach { result += it }
                SpeakerType.SYSTEM, SpeakerType.DIRECTOR -> provenAudience = false
            }
        }
        return result.takeLast(6)
    }

    private fun selfEvidence(row: MessageEntity, contact: Contact): List<String> {
        val body = NpcStructuredOutputParser.finalVisibleStoryText(row.content)
        if (body.length > MAX_RAW_MESSAGE) return emptyList()
        val encoded = StoryResponseCodec.decode(body)
        val sections = when {
            encoded != null -> encoded.segments.filter { section ->
                section.speakerId == contact.actor.stableId && when (contact.actor.kind) {
                    StoryActorKind.CHARACTER -> section.type == StorySegmentType.CHARACTER &&
                        row.speakerType == SpeakerType.CHARACTER && row.speakerId == contact.actor.stableId
                    StoryActorKind.NPC, StoryActorKind.SCENARIO_NPC -> section.type == StorySegmentType.NPC
                    else -> false
                }
            }.map { it.content }
            StoryResponseCodec.isEncoded(body) -> emptyList() // Corrupted markup isn't evidence.
            contact.actor.kind == StoryActorKind.CHARACTER && row.speakerType == SpeakerType.CHARACTER &&
                row.speakerId == contact.actor.stableId && !MULTI_SPEAKER_MARKUP.containsMatchIn(body) -> listOf(body)
            else -> emptyList()
        }
        val names = (contact.names + listOfNotNull(row.speakerDisplayNameSnapshot.takeIf {
            row.speakerType == SpeakerType.CHARACTER && row.speakerId == contact.actor.stableId
        })).filter { it.isNotBlank() && it.length <= 120 && it != "Narrator" }.toSet()
        return sections.asSequence().flatMap(::safeAuthoredLines)
            .mapNotNull { line ->
                spokenLine(line)?.let { "You said in the Story: $it" }
                    ?: actionLine(line, names)?.let { "Your recorded scene action: $it" }
            }.take(3).toList()
    }

    private suspend fun publicWorld(chatId: String, campaignId: String?, scenario: ScenarioDefinition?): List<String> {
        val worlds = database.worldDao()
        val worldId = campaignId?.let { database.campaignDao().getCampaign(it)?.worldId }
            ?: worlds.getMembershipsForResource(WorldResourceType.CHAT.name, chatId).singleOrNull()?.worldId
        val world = worldId?.let { worlds.getWorld(it) }
        return buildList {
            // Public Description is explicitly audience-facing. Never use the hidden
            // Scenario premise, World Cast bios, accepted secrets, or GM instructions.
            boundedLine(scenario?.publicDescription.orEmpty(), 450)?.let { add("Public scenario setting: $it") }
            if (world != null && phonePublicWorld(world.genreTagsJson)) {
                boundedLine(world.settingSummary, 450)?.let { add("Public World setting: $it") }
            }
        }
    }

    private suspend fun publicLore(chatId: String, eligibleScanText: String): List<String> {
        val dao = database.lorebookDao()
        val overlays = dao.getOverlays(chatId).associateBy { it.entryId }
        return buildList {
            for (attachment in dao.getAttachments(chatId).filter { it.isEnabled }) {
                val book = dao.getLorebook(attachment.lorebookId) ?: continue
                if (!book.enabled) continue
                for (entry in dao.getEntries(book.lorebookId)) {
                    if (!entry.enabled || entry.tags.none { it.equals(PUBLIC_TAG, ignoreCase = true) }) continue
                    val overlay = overlays[entry.entryId]
                    if (overlay?.hasCurrentOverride == true) continue // Overrides lack their own public approval.
                    val matches = when (entry.activationMode) {
                        "always" -> true
                        "manual" -> overlay?.manualActive == true
                        "keyword" -> LorebookActivationEngine.keywordMatches(entry, eligibleScanText)
                        else -> false
                    }
                    if (matches) boundedLine(entry.currentContent, 400)?.let { add(entry.priority to it) }
                }
            }
        }.sortedByDescending { it.first }.take(3).map { it.second }
    }

    private fun notShared() = Eligible(scope = listOf(
        "No recipient-safe Story context is available for this Persona and contact."
    ))

    private companion object {
        const val MAX_SCANNED_TURNS = 28
        const val MAX_RAW_MESSAGE = 32_000
        const val MAX_MEMORY_LENGTH = 500
        const val MAX_LINES_PER_TURN = 32
        const val PUBLIC_TAG = "phone-public"

        val QUOTE = Regex("^[\"“]([^\"“”]{1,450})[\"”]$")
        val MULTI_SPEAKER_MARKUP = Regex(
            "(?m)^\\s*(?:---+|\\[|<|\\*{1,2}[^*\\n]{1,80}:\\*{1,2}|[\\p{L}][\\p{L} .’'-]{0,60}:)"
        )
        val PRIVATE_OR_DIRECTIVE = Regex(
            "\\b(?:secret(?:ly)?|privat(?:e|ely)|think(?:s|ing)?|thoughts?|wonder(?:s|ed|ing)?|" +
                "imagin(?:e|es|ed|ing)|fantas\\w*|wish(?:es|ed)?|muses?|mentally|inner monologue|" +
                "to (?:myself|herself|himself|themself)|behind your back|only I know|system prompt|director note|out of character)\\b",
            RegexOption.IGNORE_CASE
        )
        val VISIBLE_ACTION = Regex(
            "\\b(?:leav(?:e|es|ing)|left|head(?:s|ing|ed)?|walk(?:s|ed|ing)?|step(?:s|ped|ping)?|" +
                "driv(?:e|es|ing)|drove|arriv(?:e|es|ed|ing)|meet(?:s|ing)?|return(?:s|ed|ing)?|" +
                "go(?:es|ing)?|went|clock(?:s|ed|ing)? (?:in|out)|(?:am|is|was|stand) (?:at|in|outside)|check(?:s|ed)? the clock)\\b",
            RegexOption.IGNORE_CASE
        )
        val UNREALIZED = Regex("\\b(?:plan(?:s|ned)?|about to|pretend(?:s|ed)?|might|would|could)\\b", RegexOption.IGNORE_CASE)
        val SENTENCE_END = Regex("(?<=[.!?])\\s+")
        val NON_PRINTABLE = Regex("[\\p{Cc}&&[^\\n\\t]]")

        fun authoredHash(chat: String, npc: String): String = MessageDigest.getInstance("SHA-256")
            .digest((chat + "\u0000" + npc).toByteArray()).joinToString("") { "%02x".format(it) }

        fun boundedLine(body: String, max: Int): String? = body.trim().takeIf {
            it.isNotEmpty() && it.length <= max && !NON_PRINTABLE.containsMatchIn(it)
        }

        fun safeAuthoredLines(text: String): Sequence<String> = sequence {
            if (text.length > MAX_RAW_MESSAGE || MULTI_SPEAKER_MARKUP.containsMatchIn(text)) return@sequence
            var privateLeadIn = false
            for (line in text.lineSequence().take(MAX_LINES_PER_TURN)) {
                if (line.isBlank()) continue
                val containsPrivateMarker = PRIVATE_OR_DIRECTIVE.containsMatchIn(line)
                if (!containsPrivateMarker && (!privateLeadIn || spokenLine(line) == null)) yield(line)
                privateLeadIn = containsPrivateMarker
            }
        }

        fun spokenLine(line: String): String? {
            val candidate = line.trim().trim('*').trim()
            val speech = QUOTE.matchEntire(candidate)?.groupValues?.get(1) ?: return null
            return boundedLine(speech, 450)?.takeUnless { PRIVATE_OR_DIRECTIVE.containsMatchIn(it) }
        }

        fun actionLine(line: String, names: Set<String>): String? {
            // Italic scene action, not an unquoted stray narration/thought block.
            val marked = line.trim()
            if (!marked.startsWith("*") || !marked.endsWith("*") || marked.startsWith("**") || marked.length > 1000) return null
            val actorName = names.joinToString("|") { Regex.escape(it) }
            val actor = Regex("^(?:I\\b" + if (actorName.isNotBlank()) "|(?:$actorName)(?:\\s|$))" else ")",
                RegexOption.IGNORE_CASE)
            val sentence = marked.trim('*').trim().split(SENTENCE_END).singleOrNull { item ->
                actor.containsMatchIn(item) && VISIBLE_ACTION.containsMatchIn(item) &&
                    !PRIVATE_OR_DIRECTIVE.containsMatchIn(item) && !UNREALIZED.containsMatchIn(item) && '"' !in item && '“' !in item
            } ?: return null
            return boundedLine(sentence, 450)
        }

        fun phonePublicWorld(tags: String): Boolean = runCatching {
            val value = JSONArray(tags)
            (0 until value.length()).any { value.optString(it).equals(PUBLIC_TAG, ignoreCase = true) }
        }.getOrDefault(false)
    }
}
