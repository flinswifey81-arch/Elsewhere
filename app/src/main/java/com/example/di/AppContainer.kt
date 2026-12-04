package com.example.di

import android.content.Context
import androidx.room.Room
import com.example.data.AppDatabase
import com.example.domain.generation.RetainedChatViewModelStores
import com.example.domain.generation.AndroidGenerationNotifications
import com.example.domain.repository.AppearanceRepository
import com.example.domain.repository.AppDataMaintenanceCoordinator
import com.example.domain.repository.CharacterRepository
import com.example.domain.repository.ChatRepository
import com.example.domain.repository.CoopRepository
import com.example.domain.repository.MessageRepository
import com.example.domain.repository.MemoryRepository
import com.example.domain.repository.MessageAttachmentRepository
import com.example.domain.repository.NpcRepository
import com.example.domain.repository.LorebookRepository
import com.example.domain.repository.PersonaRepository
import com.example.domain.repository.ProfileImageRepository
import com.example.domain.repository.SettingsRepository
import com.example.domain.coop.CoopDeviceIdentity
import com.example.domain.coop.CoopSessionManager
import com.example.domain.coop.AndroidCoopRoomIdentityStore
import com.example.domain.coop.AndroidCoopParticipantIdentityStore
import com.example.domain.npc.NpcStructuredOutputParser
import com.example.domain.backup.BackupRepository
import com.example.domain.world.WorldArchiveAdditiveRestorer
import com.example.domain.world.WorldArchiveTransferCoordinator
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory

interface AppContainer {
    val combinedResourceImport: com.example.domain.imports.CombinedResourceImport? get() = null
    val identityCollections: com.example.domain.repository.IdentityCollectionRepository? get() = null
    val pulseModelSettings: com.example.phone.PulseModelSettings? get() = null
    val storyPhone: com.example.phone.StoryPhoneActions? get() = null
    val retainedChatViewModelStores: RetainedChatViewModelStores? get() = null
    val generationNotifications: AndroidGenerationNotifications? get() = null
    val scenarioRepository: com.example.domain.repository.ScenarioRepository? get() = null
    val worldRepository: com.example.domain.repository.WorldRepository? get() = null
    val campaignRepository: com.example.domain.repository.CampaignRepository? get() = null
    val modelProvider: com.example.domain.provider.ModelProvider
    val characterRepository: CharacterRepository
    val personaRepository: PersonaRepository
    val settingsRepository: SettingsRepository
    val appearanceRepository: AppearanceRepository
    val chatRepository: ChatRepository
    val messageRepository: MessageRepository
    val memoryRepository: MemoryRepository
    val storyMemoryRepository: com.example.domain.repository.StoryMemoryRepository? get() = null
    val lorebookRepository: LorebookRepository? get() = null
    val coopRepository: CoopRepository? get() = null
    val coopSessionManager: CoopSessionManager? get() = null
    val messageAttachmentRepository: MessageAttachmentRepository? get() = null
    val profileImageRepository: ProfileImageRepository? get() = null
    val npcRepository: NpcRepository? get() = null
    val npcOutputParser: NpcStructuredOutputParser? get() = null
    val backupRepository: BackupRepository? get() = null
    val worldArchiveRestorer: WorldArchiveAdditiveRestorer? get() = null
    val worldArchiveTransfer: WorldArchiveTransferCoordinator? get() = null
}

class DefaultAppContainer(private val context: Context) : AppContainer {
    override val retainedChatViewModelStores = RetainedChatViewModelStores()
    override val generationNotifications by lazy {
        AndroidGenerationNotifications(context, retainedChatViewModelStores)
    }
    private val dataCoordinator = AppDataMaintenanceCoordinator.Global

    private val okHttpClient: okhttp3.OkHttpClient by lazy {
        okhttp3.OkHttpClient.Builder()
            .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    private val moshi: Moshi by lazy {
        Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()
    }

    private val database: AppDatabase by lazy {
        Room.databaseBuilder(context, AppDatabase::class.java, "elsewhere_database")
            .addMigrations(
                AppDatabase.MIGRATION_1_2,
                AppDatabase.MIGRATION_2_3,
                AppDatabase.MIGRATION_3_4,
                AppDatabase.MIGRATION_4_5,
                AppDatabase.MIGRATION_5_6,
                AppDatabase.MIGRATION_6_7,
                AppDatabase.MIGRATION_7_8,
                AppDatabase.MIGRATION_8_9,
                AppDatabase.MIGRATION_9_10,
                AppDatabase.MIGRATION_10_11,
                AppDatabase.MIGRATION_11_12,
                AppDatabase.MIGRATION_12_13,
                AppDatabase.MIGRATION_13_14,
                AppDatabase.MIGRATION_14_15,
                AppDatabase.MIGRATION_15_16,
                AppDatabase.MIGRATION_16_17,
                AppDatabase.MIGRATION_17_18,
                AppDatabase.MIGRATION_18_19,
                AppDatabase.MIGRATION_19_20,
                AppDatabase.MIGRATION_20_21,
                AppDatabase.MIGRATION_21_22,
                AppDatabase.MIGRATION_22_23,
                AppDatabase.MIGRATION_23_24,
                AppDatabase.MIGRATION_24_25,
                AppDatabase.MIGRATION_25_26,
                AppDatabase.MIGRATION_26_27,
                AppDatabase.MIGRATION_27_28,
                AppDatabase.MIGRATION_28_29
            )
            .addCallback(com.example.domain.imports.CombinedPulseJournal(context.noBackupFilesDir).roomCallback())
            .build()
    }

    override val combinedResourceImport by lazy {
        if (com.example.BuildConfig.BUILD_TYPE == "phoneIntegration")
            com.example.domain.imports.CombinedResourceImport(
                database, dataCoordinator, characterRepository, personaRepository, lorebookRepository,
                scenarioRepository, npcRepository, worldRepository, moshi, context
            )
        else null
    }

    override val identityCollections by lazy {
        if (com.example.BuildConfig.BUILD_TYPE == "phoneIntegration")
            com.example.domain.repository.IdentityCollectionRepository(database, dataCoordinator)
        else null
    }

    override val worldArchiveRestorer by lazy {
        WorldArchiveAdditiveRestorer(database, context.filesDir, dataCoordinator, context)
    }

    override val worldArchiveTransfer by lazy {
        WorldArchiveTransferCoordinator(
            context, database, messageAttachmentRepository, profileImageRepository,
            worldArchiveRestorer, dataCoordinator
        )
    }

    override val pulseModelSettings: com.example.phone.PulseModelSettings? by lazy {
        if (com.example.BuildConfig.BUILD_TYPE == "phoneIntegration") com.example.phone.PulseModelSettings(context)
        else null
    }
    override val storyPhone: com.example.phone.StoryPhoneActions? by lazy {
        if (com.example.BuildConfig.BUILD_TYPE == "phoneIntegration") {
            com.example.phone.StoryPhoneActions(database, context, dataCoordinator)
        } else null
    }

    override val scenarioRepository by lazy { com.example.domain.repository.ScenarioRepository(database, dataCoordinator) }
    override val worldRepository by lazy { com.example.domain.repository.WorldRepository(database, dataCoordinator, profileImageRepository) }
    override val campaignRepository by lazy { com.example.domain.repository.CampaignRepository(database, dataCoordinator, profileImageRepository) }

    override val characterRepository: CharacterRepository by lazy {
        CharacterRepository(database.characterDao(), moshi, profileImageRepository, dataCoordinator)
    }

    override val personaRepository: PersonaRepository by lazy {
        PersonaRepository(database.personaDao(), moshi, profileImageRepository, dataCoordinator)
    }

    override val settingsRepository: SettingsRepository by lazy {
        SettingsRepository(context)
    }

    override val appearanceRepository: AppearanceRepository by lazy {
        AppearanceRepository(context, dataCoordinator)
    }

    private val phoneStoryMediaCleanup: (suspend (String) -> Unit)? by lazy {
        if (com.example.BuildConfig.BUILD_TYPE == "phoneIntegration") {
            val cleanup = com.example.phone.PhoneStoryMediaCleanup(context, database.personaDao())
            cleanup::afterStoryDeleted
        } else null
    }

    override val chatRepository: ChatRepository by lazy {
        ChatRepository(database.chatDao(), database.messageDao(), dataCoordinator, profileImageRepository, phoneStoryMediaCleanup)
    }

    override val modelProvider: com.example.domain.provider.ModelProvider by lazy {
        com.example.data.remote.OpenRouterModelProvider(okHttpClient, moshi, settingsRepository)
    }

    override val messageRepository: MessageRepository by lazy {
        MessageRepository(database.messageDao(), dataCoordinator)
    }

    override val storyMemoryRepository by lazy { com.example.domain.repository.StoryMemoryRepository(database, dataCoordinator) }

    override val memoryRepository: MemoryRepository by lazy {
        MemoryRepository(database.memoryDao(), dataCoordinator)
    }

    override val lorebookRepository: LorebookRepository by lazy {
        LorebookRepository(database.lorebookDao(), moshi, dataCoordinator)
    }

    override val messageAttachmentRepository: MessageAttachmentRepository by lazy {
        MessageAttachmentRepository(context, database, dataCoordinator, phoneStoryMediaCleanup)
    }

    override val profileImageRepository: ProfileImageRepository by lazy {
        ProfileImageRepository(context, dataCoordinator)
    }

    override val npcRepository: NpcRepository by lazy {
        NpcRepository(database, moshi, dataCoordinator, profileImageRepository)
    }

    override val npcOutputParser: NpcStructuredOutputParser by lazy {
        NpcStructuredOutputParser(moshi)
    }

    override val backupRepository: BackupRepository by lazy {
        BackupRepository(
            context = context,
            database = database,
            appearanceRepository = appearanceRepository,
            messageAttachmentRepository = messageAttachmentRepository,
            profileImageRepository = profileImageRepository,
            moshi = moshi,
            dataCoordinator = dataCoordinator,
            beforeDataReplacement = { coopSessionManager.stopForDataReplacement() }
        )
    }

    override val coopRepository: CoopRepository by lazy {
        CoopRepository(database, moshi, messageAttachmentRepository, dataCoordinator)
    }

    override val coopSessionManager: CoopSessionManager by lazy {
        CoopSessionManager(
            coopRepository,
            CoopDeviceIdentity(context),
            AndroidCoopRoomIdentityStore(),
            AndroidCoopParticipantIdentityStore()
        )
    }
}
