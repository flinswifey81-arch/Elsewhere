# Persona Phone development progress

The [consolidated Persona Phone reference](PERSONA_PHONE_README.md) records the product decisions and the Phone Lab checkpoint. This log tracks the subsequent unified Test work.

| Status | Evidence required |
| --- | --- |
| IMPLEMENTED | Present in the source tree |
| AUTOMATED TESTED | A named automated run exercised the behavior |
| MANUALLY VERIFIED | Exercised on an Android device |
| UNVERIFIED | The relevant acceptance check is still open |
| BLOCKED | A specific prerequisite prevents verification or delivery |

## Unified Test baseline · 2026-12-03

- **IMPLEMENTED** in baseline `0ec2c4115b7e5410314c526fd455be52b187de1f`. Unified Test and Phone Lab share implementation commit `c988e947a8b523129851113383d74578c781e082`. Comparing the baseline to the Lab head `234edb64f128535b3dc93544ee2fa16e5da9c423` showed differences limited to the readmes and branch-specific workflows. The unified Test app, core, and regression fixtures already include the working Phone Lab source. Continue on the unified Test branch. The Cloud checkout was on an older `work` branch, so the integration work uses a separate local worktree from the verified remote ref.
- **BLOCKED** at baseline. The [unified preview](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/47028976570) reported eight phone-core results with one initialization failure. Robolectric could not fetch `org.robolectric:android-all-instrumented:14-robolectric-10818077-i7`. The run stopped before completing the app suite or producing a signing input.
- **AUTOMATED TESTED** at the earlier Lab checkpoint. The [Lab preview and signer](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/46817182263) passed at `c988e947a8b523129851113383d74578c781e082` and produced the [Phone Lab artifact](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/46817182263/artifacts/15575125167). That result covers the Lab package and signer.
- **MANUALLY VERIFIED** by the owner on earlier Phone Lab builds, as recorded in the consolidated reference. The owner reported an install, local Music playback, and use of Contacts and Messages. Unified Test acceptance and the later Gallery acceptance remain **UNVERIFIED**.

## Unified Test stabilization

- Commit `4b1a07215396910b436cde7ed781984e2898c6b0`.
- **IMPLEMENTED**. Carried over the original consolidated README and its repository link. Gradle resolves the four Robolectric 4.16.1 runtimes used by the tests, stages them as a test input, and runs the workers with Robolectric's local dependency resolver. This preserves the existing SDK matrix and test selection. The jars are test inputs and are outside the APK dependency graph.
- **AUTOMATED TESTED**. The documented regression command `bash qa/verify-elsewhere-test.sh bash ./gradlew --no-daemon --no-configuration-cache -Proborazzi.test.record=true` passed all 239 tests locally, including 15 in phone-core and 224 in the unified app. There were zero failures or skips. The [GitHub Actions preview](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/47032430304) also passed and produced the [unsigned Test signing input](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/47032430304/artifacts/15685540150) and [Robolectric screenshots](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/47032430304/artifacts/15684324231).
- **AUTOMATED TESTED**. An unfiltered run of `:app:testPhoneIntegrationUnitTest`, `:phone-core:testDebugUnitTest` and `:phone-lab:testDebugUnitTest` on the stabilization commit reported 856 app cases, with 21 failures and six skips. Phone-core passed 15 and standalone phone-lab passed one. The unsigned assembly task succeeded and its package, label and unsigned state were verified locally. The failed app cases include older navigation, editor and message-menu expectations plus Story generation, compiler and scenario schema expectations. This broader run remains a separate open gate.
- **BLOCKED** for a clean local unfiltered replay. A later run was stopped after seven `AppNotIdleException` timeouts across Campaigns, chat scroll, message reading and combined-import UI. The test worker was spinning in Robolectric's Compose idling checks. Those tests remain enabled in the repo.
- **BLOCKED** for a device-installable upgrade. The preview verified unsigned package `com.aistudio.elsewhere.abwzy.test.lab` at version code 1031. The existing Test signing identity must be available to the established separate signer. The permanent Phone Lab signer has a different package scope.
- **UNVERIFIED** on device. Confirm the Test package, version and existing signer before an in-place update. Exercise Story draft/navigation, isolated import and restore, fresh and historical texts, Attach photo, Add to Story, per-World Music, Gallery, and public-only Pulse on an Android device. Keep the existing installation and data during signature checks.

## Pulse portrayal and platform presentation

- Commit `3581b4801682020c6680bfde1f7cde213ccf1926`.
- **IMPLEMENTED**. A selected platform's eligible account bios and voice notes now reach the recording and live provider entry point as public source data. Bios guide perspective and voice guides wording. Event facts still come from separately approved public events. Platform names and formats keep their existing behavior. New Feed Packs can choose `icon` from `globe`, `camera`, `newspaper`, `forum` and `music` and set `accentColor` to an opaque `#RRGGBB` color. These are optional creation-time fields on the existing content-addressed pack. An in-place branding editor that keeps existing pack history is still open.
- **AUTOMATED TESTED**. All 15 phone-core tests and eight app tests passed. The app filters covered `PulseReplyEngineTest`, `PulseViewsUiTest`, `StoryPhoneActionsTest`, `PhoneTextStoryIntegrationTest`, and `PhoneNarrativeContextTest`. The recording provider verified the specific Pulse model, the directive disabling fallback, the exact public portrayal payload, safe errors and returned generation details. Texting regressions exercised selected-recipient and later-chapter context. The [GitHub Actions preview](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/47034480447) later reported one failure in the Story-to-phone test when the typing indicator overlapped a saved reply.
- **UNVERIFIED** on device. Review a branded feed and compare account portrayals in a synthetic World. Full routing controls, richer layouts and media interactions remain open.

## Contact presentation and encrypted restore

- Commit `526e9466ec18a839cbe361b134f77882d0768a70`.
- **IMPLEMENTED**. Full Phone state version 2 archives exact Story, Persona and contact preference keys with nicknames, pins and chapter/sequence read positions. Version 1 stays readable and retains local contact preferences. Restored read positions are still compared to persisted text order. No Room migration is needed.
- **IMPLEMENTED**. Full data replacement turns off the installed app's automatic check-ins when replacement starts, including recovery from the private safety copy. The confirmation explains that they require a fresh opt-in. Check-in settings stay outside portable backups and private recovery snapshots.
- **AUTOMATED TESTED**. All 35 tests in `BackupRepositoryTest`, `PhoneContactPreferencesTest` and `ProactivePhoneTest` passed locally. Coverage includes a full encrypted restore, injected rollback, a version 1 state fixture, exact contact scoping and the check-in reset on replacement.
- **UNVERIFIED** on device. On an installed Test build, restore a synthetic encrypted backup and check aliases, pins and unread state on two Personas. Confirm that the restored conversation requires a new check-in opt-in.

## Audio relinking and Gallery album renaming

- Audio commit `e5f4e01a79e92f4dd32115cd281071e06e90f0e8`. **IMPLEMENTED**. Music management includes **Relink file** through Android's document picker. This changes the local audio location and keeps track IDs, labels, playlist memberships and ordering. The reader still recognizes older URI-derived track identities. The portable Music catalog format remains open.
- Gallery commit `4eb163311f57e565b94d55b8bbd55ecd0f80c3c4`. **IMPLEMENTED**. Rename a selected album in place within its exact Story and Persona. Duplicate case-insensitive names are rejected. The existing album ID and photo membership stay intact.
- **AUTOMATED TESTED**. Seven tests passed locally in `PhoneMusicTest`, `PhoneMusicPageTest` and `PhoneGalleryStoreTest`. These cover relinking a legacy catalog, reimporting its former URI, retaining playlist ordering, and renaming a Gallery album without moving photos or changing a neighboring Story.
- **UNVERIFIED** on device. Revoke an audio document grant, relink the track through the picker and play it from two playlists. Rename an album containing a shared photo and verify that both albums retain the photo.

## Texting indicator and combined acceptance

- Commit `6790f38b8eb0f3fd491e306fbc4ba060a8a4ca21`.
- **IMPLEMENTED**. Texting reads the saved reply and optional second bubble before updating visible messages. This keeps the typing indicator from overlapping an already visible saved reply. The existing integration assertion remains in place.
- **AUTOMATED TESTED**. All four tests in `RedesignStoryPhoneTest` passed on the combined source with the restore, relinking, Gallery and Pulse changes. The 18-test combined run had 16 passes and two failures in navigation and Campaign test interactions. They are tracked separately from the passing Story-to-phone coverage.
- **AUTOMATED TESTED**. The [consolidated preview at `ae5df382844988eec885aedc696150c8c1be8a64`](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/47036269804) passed the offline gate and unsigned assembly. It produced the [Test signing input for version code 1033](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/47036269804/artifacts/15684979836) and [Robolectric screenshots](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/47036269804/artifacts/15687185307).

## Home navigation and existing regressions

- Navigation commit `a440191c6592b303360c04106f4d31cbaa04eb46`. **IMPLEMENTED**. The Home tab returns directly to Home when Settings was opened from Home. This avoids restoring the Settings destination as Home's saved navigation state. The existing primary-destination regression now exercises the redesigned Library and Settings and is included in the regular Test gate.
- Fixture commit `fbbaeb215cd19c11bdc479d2b8580ca5a7f0d25d`. **IMPLEMENTED**. Existing tests exercise the focused editors, current menu labels, and current continuation control turns. The Lorebook test waits for the first reply to settle before regenerating. The Scenario test checks the opened database version before and after editing the active snapshot.
- **AUTOMATED TESTED**. A 49-test focused rerun passed 48 cases after the navigation and Lorebook fixes. The remaining relationship-screen test timed out before interacting with its control. After scrolling the control into view before waiting for the actors, all eight `StoryMemoriesScreenTest` cases passed in an isolated run against the unchanged Story Memory code.
- **AUTOMATED TESTED**. The final local `bash qa/verify-elsewhere-test.sh bash ./gradlew --offline --no-daemon --no-configuration-cache --max-workers=3 -Proborazzi.test.record=true` run passed 228 app tests and 15 phone-core tests, with zero failures or skips.
- **AUTOMATED TESTED**. The [GitHub preview of `cbff2010c93f1306b654d549251483cef6dfa89f`](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/47040101753) passed the final Test gate and APK assembly. It verified package `com.aistudio.elsewhere.abwzy.test.lab`, version code 1034, and the unsigned state. It published the [Test signing input](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/47040101753/artifacts/15688435794) and [Robolectric screenshots](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/47040101753/artifacts/15688149679).
- **AUTOMATED TESTED**. The unfiltered local replay at `cbff2010c93f1306b654d549251483cef6dfa89f` completed with a temporary Gradle init script that forked one app test class per worker JVM and allowed two parallel workers. The app reported 858 cases, 851 passed, one failed and six skipped. Phone-core passed 15 and standalone phone-lab passed one. The sole app failure was a timeout waiting for the list in `ChatLorebooksScreenTest.chatScreenAttachesBookAndPersistsManualActivation`. The same test passed when run by itself. A clean unfiltered run remains **UNVERIFIED**. The repository's worker configuration and test selection are unchanged by this local replay.
- **BLOCKED** for clean broad UI acceptance on the local worker. Campaign regressions passed in the earlier focused run after the editor-path repair. Attempts to run the larger set with them hit Compose idling timeouts and an out-of-memory error in Robolectric's resource shadow. The baseline Test selectors are preserved, with the Home navigation test added. Campaign and other broader cases remain enabled in the unfiltered app suite.

## Test 1034 signing and upgrade gate

- App and CI artifact source commit `cbff2010c93f1306b654d549251483cef6dfa89f`. This checkpoint reuses the existing [Test 1034 signing input](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/47040101753/artifacts/15688435794). No build or signing workflow was started for this checkpoint.
- **AUTOMATED TESTED** in the [original CI job](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/47040101753/job/144026000834). The successful signing-input task using Android Build Tools 36.0.0 reported package `com.aistudio.elsewhere.abwzy.test.lab`, version code `1034`, version name `1.6.0-test-lab`, and the expected debuggable, unsigned state. The upload log and GitHub artifact metadata agreed on ZIP SHA-256 `a67a5af8c22b1f5d5b593c6c2e6c07363cd6f4030946952fdd03651a188e1d29`. This is the archive checksum. GitHub reported artifact expiry at `2026-12-06 05:13:45 UTC`.
- **AUTOMATED TESTED** for documentation integrity. A byte comparison against `234edb64f128535b3dc93544ee2fa16e5da9c423` passed for `docs/PERSONA_PHONE_README.md`, with SHA-256 `e215c0d22a6f3042abc0268278493abbbd9e92fdd745a9601ca16e8770693ce5`.
- **BLOCKED** on access to Hazel's established Test signer. The [signer handoff change](https://github.com/flinswifey81-arch/Elsewhere/commit/207317b3c6273319f1a3114d697f0c6bb2628e2b) moved Test signing outside GitHub Actions, and the [Test 1031 source checkpoint](https://github.com/flinswifey81-arch/Elsewhere/commit/79f2191a62d2e27303696c18d1bbbb2efb1f9dce) records a locally signed Test build. This Cloud session has no access to that signer or its entry point. The integration branch's manual workflow assembles Sandbox (`com.aistudio.elsewhere.abwzy.test`), and the independent Phone Lab signer serves `com.aistudio.elsewhere.abwzy.test.lab.immersion`. The previous signed Test APK, its public certificate fingerprint, and the device's installed version were unavailable for comparison. No key or signed APK was produced.
- **UNVERIFIED** in the Cloud shell. The GitHub connector retrieved a copy of the archive, and the workspace download was denied at the GitHub Actions artifact storage redirect. CI inspected the APK manifest and wrote the enclosed APK checksum. The local archive checksum, embedded manifest and APK checksum still need an independent file-level check before signing.
- **UNVERIFIED** on device. Use the established signer for the exact CI APK once its entry point is available. Verify the signed APK with Android Build Tools against the public signing certificate SHA-256 and version code from a previous signed Test APK or the installed APK. Release for device acceptance only after verifying the package, a matching certificate, and a higher version code. Device acceptance requires an in-place update and a check of the existing Story, World, and Phone data on the device.

## Remaining acceptance and backlog

- Resolve the remaining unfiltered JVM failures. Confirm the established signer for the installed Test package before making an installable update available.
- Verify Texting knowledge boundaries and historical actions. Exercise the independent Pulse model, authored public account voice, error reporting and generation details. Extend platform presentation and public-event checks.
- Extend combined imports to reviewed Feed Packs and exercise conflict handling. Complete portable Gallery, Photo Bank, Music, contact/read-state and Pulse restore coverage. Require explicit audio relinking and keep check-in opt-in device-local.
- Extend contact and conversation appearance, Gallery organization and history, Music controls and recovery, and operation-specific history controls.
- Add the fictional lock screen, notification experiences driven by persisted activity, and local Notes and Calendar.
- Implement group Texting against the participant and context contract below. Extend Pulse media interactions with stable identities and public event provenance.

## Group Texting participant and context contract

**UNVERIFIED** until a group implementation exercises these rules. The one-to-one message and contact keys continue to be used for existing conversations.

- Give each group an independent stable ID scoped to its owning Story and Persona. Membership uses exact resolved Persona, Character or NPC identities. Persist when each participant joins or leaves in the group's ordered history, with chapter and branch provenance.
- Attribute each saved bubble to one stable sender with a display-name snapshot. Persist which participants received or were explicitly shown each message. Joining a group grants access to new deliveries. Earlier history requires an explicit share.
- Compile each reply for one selected participant from that participant's portrayal and relationships, the messages they received, and the Story context their identity is already eligible to know. A one-to-one text, another participant's knowledge, or a private Lorebook or memory requires its own eligibility. Group membership alone grants no additional knowledge.
- Historical actions use the target message's position, visibility and membership. Later arrivals, card edits and newly shared information cannot be treated as known at the original turn. A reply, edit or deletion preserves neighboring speakers and message IDs.
- The initial generation flow requests one selected speaker at a time and commits only that speaker's result. Any future multi-speaker sequence needs a separate, explicit action. Group activity is private unless the user deliberately authors a public Pulse contribution.
