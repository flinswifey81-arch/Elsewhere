package com.example.domain.repository

import com.example.data.ChatDao
import com.example.data.MessageDao
import com.example.data.model.ChatEntity
import com.example.data.model.ChatParticipantEntity
import com.example.data.model.ChatPersonaParticipantEntity
import com.example.data.model.ChatSettingsEntity
import com.example.data.model.ChatSummary
import com.example.data.model.ChatType
import com.example.data.model.MessageEntity
import com.example.data.model.SpeakerType
import com.example.data.model.EngineDefaultsEntity
import com.example.data.model.withEngineDefaults
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ChatRepository(
    private val chatDao: ChatDao,
    private val messageDao: MessageDao? = null,
    private val dataCoordinator: AppDataMaintenanceCoordinator = AppDataMaintenanceCoordinator.Global,
    private val coverImages: ProfileImageRepository? = null,
    private val onStoryDeleted: (suspend (String) -> Unit)? = null
) {
    fun getAllChats(): Flow<List<ChatEntity>> = chatDao.getAllChats()
    
    fun getAllChatSummaries(): Flow<List<ChatSummary>> = chatDao.getAllChatSummaries()
    
    fun getRecentChatSummaries(limit: Int = 3): Flow<List<ChatSummary>> = chatDao.getRecentChatSummaries(limit)
    
    suspend fun getChatSummaryById(id: String): ChatSummary? = withContext(Dispatchers.IO) {
        chatDao.getChatSummaryById(id)
    }

    suspend fun createSoloChat(
        displayName: String,
        personaId: String,
        characterId: String,
        characterDisplayName: String? = null,
        initialCharacterMessage: String? = null
    ): String = dataCoordinator.withMutation {
        withContext(Dispatchers.IO) {
            val chat = ChatEntity(displayName = displayName, chatType = ChatType.SOLO)
            chatDao.insertChat(chat)
            chatDao.insertChatPersonaParticipant(ChatPersonaParticipantEntity(chatId = chat.chatId, personaId = personaId))
            chatDao.insertChatParticipant(ChatParticipantEntity(chatId = chat.chatId, characterId = characterId))
            chatDao.insertChatSettings(ChatSettingsEntity(chatId = chat.chatId, useGlobalEngineDefaults = true))
            if (!initialCharacterMessage.isNullOrEmpty() && characterDisplayName != null) {
                requireNotNull(messageDao) { "MessageDao is required to persist an initial Character message" }
                    .insertMessage(
                    MessageEntity(
                        chatId = chat.chatId,
                        speakerType = SpeakerType.CHARACTER,
                        speakerId = characterId,
                        speakerDisplayNameSnapshot = characterDisplayName,
                        content = initialCharacterMessage,
                        orderIndex = chat.createdAt
                    )
                )
            }
            chat.chatId
        }
    }

    suspend fun createGroupChat(
        displayName: String,
        personaIds: List<String>,
        characterIds: List<String>
    ): String = dataCoordinator.withMutation {
        withContext(Dispatchers.IO) {
            val chat = ChatEntity(displayName = displayName, chatType = ChatType.GROUP)
            chatDao.insertChat(chat)
            personaIds.forEachIndexed { index, pId ->
                chatDao.insertChatPersonaParticipant(ChatPersonaParticipantEntity(chatId = chat.chatId, personaId = pId, sortPosition = index))
            }
            characterIds.forEachIndexed { index, cId ->
                chatDao.insertChatParticipant(ChatParticipantEntity(chatId = chat.chatId, characterId = cId, sortPosition = index))
            }
            chatDao.insertChatSettings(ChatSettingsEntity(chatId = chat.chatId, useGlobalEngineDefaults = true))
            chat.chatId
        }
    }

    suspend fun getChatSettings(chatId: String): ChatSettingsEntity? = withContext(Dispatchers.IO) {
        chatDao.getChatSettings(chatId)
    }

    suspend fun insertChatSettings(settings: ChatSettingsEntity) =
        dataCoordinator.withMutation {
            withContext(Dispatchers.IO) { chatDao.insertChatSettings(settings) }
        }

    fun getChatSettingsFlow(chatId: String): Flow<ChatSettingsEntity?> =
        chatDao.getChatSettingsFlow(chatId)

    /** Only a successfully saved new Persona reply should consume rebalance guidance. */
    suspend fun consumeCoLeadRebalanceTurn(chatId: String) = dataCoordinator.withMutation {
        withContext(Dispatchers.IO) { chatDao.consumeCoLeadRebalanceTurn(chatId) }
    }

    suspend fun getEngineDefaults(): EngineDefaultsEntity = withContext(Dispatchers.IO) {
        chatDao.getEngineDefaults() ?: EngineDefaultsEntity()
    }

    fun observeEngineDefaults(): Flow<EngineDefaultsEntity?> = chatDao.observeEngineDefaults()

    suspend fun saveEngineDefaults(defaults: EngineDefaultsEntity) = dataCoordinator.withMutation {
        withContext(Dispatchers.IO) { chatDao.upsertEngineDefaults(defaults.copy(defaultsId = EngineDefaultsEntity.GLOBAL_ID)) }
    }

    suspend fun getEffectiveChatSettings(chatId: String): ChatSettingsEntity? = withContext(Dispatchers.IO) {
        chatDao.getChatSettings(chatId)?.let { settings ->
            if (settings.useGlobalEngineDefaults) settings.withEngineDefaults(chatDao.getEngineDefaults() ?: EngineDefaultsEntity())
            else settings
        }
    }

    fun getParticipantsForChat(chatId: String): Flow<List<ChatParticipantEntity>> =
        chatDao.getParticipantsForChat(chatId)

    suspend fun getParticipantsForChatOnce(chatId: String): List<ChatParticipantEntity> =
        withContext(Dispatchers.IO) { chatDao.getParticipantsForChatOnce(chatId) }

    fun getPersonaParticipantsForChat(chatId: String): Flow<List<ChatPersonaParticipantEntity>> =
        chatDao.getPersonaParticipantsForChat(chatId)

    suspend fun setGroupCharacterActive(chatId: String, characterId: String, isActive: Boolean) =
        dataCoordinator.withMutation {
            withContext(Dispatchers.IO) {
                chatDao.setChatParticipantActive(chatId, characterId, isActive)
            }
        }

    suspend fun removeGroupCharacter(chatId: String, characterId: String) =
        dataCoordinator.withMutation {
            withContext(Dispatchers.IO) {
                chatDao.deleteChatParticipant(chatId, characterId)
            }
        }

    suspend fun addGroupCharacter(chatId: String, characterId: String) =
        dataCoordinator.withMutation {
            withContext(Dispatchers.IO) {
                chatDao.addChatParticipantAtEnd(chatId, characterId)
            }
        }

    suspend fun moveGroupCharacter(chatId: String, characterId: String, direction: Int) =
        dataCoordinator.withMutation {
            withContext(Dispatchers.IO) {
                chatDao.moveChatParticipant(chatId, characterId, direction)
            }
        }

    /** Solo spotlight changes only the selected responder ordering, never the history. */
    suspend fun selectSoloSpotlight(chatId: String, characterId: String) =
        dataCoordinator.withMutation {
            withContext(Dispatchers.IO) {
                chatDao.selectSoloSpotlight(chatId, characterId)
            }
        }
    
    suspend fun updateChat(chat: ChatEntity) = dataCoordinator.withMutation {
        withContext(Dispatchers.IO) { chatDao.updateChat(chat) }
    }

    /** Only the timestamp changes: never overwrite a Wack boundary from a
     * pre-reset chat snapshot during background generation completion.
     */
    suspend fun touchChatTimestamp(
        chatId: String,
        updatedAt: Long = System.currentTimeMillis()
    ): Int = dataCoordinator.withMutation {
        withContext(Dispatchers.IO) { chatDao.updateChatTimestamp(chatId, updatedAt) }
    }

    suspend fun establishContextReset(chatId: String, requestedBoundary: Long = System.currentTimeMillis()): ChatEntity? =
        dataCoordinator.withMutation {
            withContext(Dispatchers.IO) {
                chatDao.establishContextReset(chatId, requestedBoundary)
            }
        }

    suspend fun deleteChat(chatId: String) = dataCoordinator.withMutation {
        withContext(Dispatchers.IO) {
            chatDao.deleteChatAndOwnedData(chatId)
            onStoryDeleted?.invoke(chatId)
            runCatching { coverImages?.removeImage(ProfileImageKind.CHAT_COVER,chatId) }
            Unit
        }
    }
}
