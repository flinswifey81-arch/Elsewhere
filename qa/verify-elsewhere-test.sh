#!/usr/bin/env bash
# Offline acceptance for the consolidated Elsewhere Test app. Provider-facing
# tests use local stand-ins and this command never signs or publishes an APK.
# The phone.* filter includes Story-to-Texting planner/identity and Context
# Inspector parity regressions in the phoneIntegration test source set.
set -euo pipefail
cd "$(dirname "$0")/.."
if [ "$#" = 0 ]; then
  set -- bash ./gradlew --no-daemon --no-configuration-cache
fi
"$@" :phone-core:testDebugUnitTest :app:testPhoneIntegrationUnitTest \
  --tests 'com.example.redesign.*' \
  --tests 'com.example.phone.*' \
  --tests 'com.example.AppNavigationTest' \
  --tests 'com.example.ProfileImageRepositoryTest' \
  --tests 'com.example.ProfileFieldUpdateTest' \
  --tests 'com.example.ProfileJsonImportWorkflowTest' \
  --tests 'com.example.BatchJsonImportTest' \
  --tests 'com.example.CombinedResourceImport*Test' \
  --tests 'com.example.ManualCharacterTest' \
  --tests 'com.example.ManualPersonaTest' \
  --tests 'com.example.SoloGreetingPickerUiTest' \
  --tests 'com.example.NpcLibraryPortraitTest' \
  --tests 'com.example.SoloSpotlightControlsTest' \
  --tests 'com.example.ScenarioModeTest' \
  --tests 'com.example.LorebookUiTest.scenarioInspectorShowsSavedDraftAndEstimatedInputWithoutSending' \
  --tests 'com.example.ChatLorebooksScreenTest' \
  --tests 'com.example.LocalGroupGenerationTest.groupCharactersRegenerateAndContinueReuseOriginImage' \
  --tests 'com.example.StoryMemoriesScreenTest.playerRecordsAndClosesSpecificPromiseFromStoryMemoriesScreen' \
  --tests 'com.example.WorldDefinitionBundleTransferTest' \
  --tests 'com.example.WorldArchive*Test' \
  --tests 'com.example.MessageAttachmentRepositoryTest' \
  --tests 'com.example.domain.backup.BackupRepositoryTest' \
  --tests 'com.example.domain.backup.BackupCryptoTest' \
  --tests 'com.example.OpenRouterModelProviderTest.oneHttpGenerationKeepsAllFourImagePartsInOrder' \
  --tests 'com.example.OpenRouterModelProviderTest.coldStartImageRequestRefreshesCatalogAndSendsActualImage' \
  --tests 'com.example.OpenRouterModelProviderTest.missingAndUnsupportedCapabilitiesNeverSendCaptionOnly' \
  --tests 'com.example.domain.PromptOptionalContextFitterTest' \
  --tests 'com.example.AppDatabaseMigrationTest.migrationFrom27To28OpensExistingRoomDatabaseAndKeepsStory' \
  --tests 'com.example.AppDatabaseMigrationTest.migrationFrom28To29KeepsExistingStoryAndCreatesOnlyAnEmptyImportReceiptTable' \
  --tests 'com.example.AppDatabaseMigrationTest.migrationFrom26To27KeepsExistingSettingsAndDefaultsToSpotlight' \
  --tests 'com.example.ChatDetailGenerationTest.retryRegenerateAndContinueReuseOriginImageAndLaterTurnsCanReferToIt' \
  --tests 'com.example.ChatDetailGenerationTest.knownTextOnlyModelBlocksImageGenerationBeforeProviderRequest' \
  --tests 'com.example.ChatDetailGenerationTest.unknownImageCapabilityFailsClosedBeforeProviderRequest' \
  --tests 'com.example.ChatDetailGenerationTest.naturalSoloCastAcceptsNpcOnlyReplyWithoutReassigningPriorSpotlightHistory' \
  --tests 'com.example.ChatDetailGenerationTest.dedicatedStoryRequestUsesOnlyExplicitlySavedPhoneAndPulseContent'
