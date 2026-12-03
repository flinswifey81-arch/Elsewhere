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
- **BLOCKED** on access to Hazel's established Test signer. The [signer handoff change](https://github.com/flinswifey81-arch/Elsewhere/commit/207317b3c6273319f1a3114d697f0c6bb2628e2b) moved Test signing outside GitHub Actions, and the [Test 1031 source checkpoint](https://github.com/flinswifey81-arch/Elsewhere/commit/79f2191a62d2e27303696c18d1bbbb2efb1f9dce) records a locally signed Test build. This Cloud session has no access to that signer or its entry point. The integration branch's manual workflow assembles Sandbox (`com.aistudio.elsewhere.abwzy.test`), and the independent Phone Lab signer serves `com.aistudio.elsewhere.abwzy.test.lab.immersion`. The owner later supplied the signed reference APK below, which establishes the public certificate fingerprint for Test. No key or newly signed APK was produced.
- **UNVERIFIED** on device. Device acceptance for the CI code requires an in-place update and a check of the existing Story, World, and Phone data on the device. The installed 1034 baseline and the CI 1034 candidate share a version code, so the next candidate must increment it and use the verified certificate.

### Owner-provided signed Test 1034 baseline

- **AUTOMATED TESTED**. The owner identified `Elsewhere Test 1034.zip` as the archive used to install the current Test app on their phone. The downloaded archive matched Drive SHA-256 `352fe2e8b942e85a3d0eaa373e0bb1cc8d377e7ea4104727e20af196e01b3dcf` and passed the ZIP integrity test. Its sole entry, `Elsewhere-Test-1034.apk`, has SHA-256 `49e7e5d13d0370a0beacf3c6ca51b0d62480a6e4d45c5742db455f8258d3d6d7`.
- **AUTOMATED TESTED** with Android Build Tools 36.0.0. `aapt` confirmed package `com.aistudio.elsewhere.abwzy.test.lab`, version code `1034`, version name `1.6.0-test-lab`, and min SDK 33. `apksigner verify --verbose --print-certs` verified APK Signature Scheme v3 with one signer, `CN=Elsewhere Test, O=Elsewhere`. The certificate SHA-256 is `b790bb5b4b4b2af11ce0084285cbd7683c59df1d4692cd471e1256a2d2ae6896`. `zipalign -c -P 16 4` passed.
- **AUTOMATED TESTED** for CI provenance. The owner supplied a copy of the original CI ZIP after the Cloud proxy denied the direct Actions storage download. The local archive passed its ZIP integrity test and matched the Actions ZIP SHA-256 above. `SOURCE-COMMIT` was `cbff2010c93f1306b654d549251483cef6dfa89f`, `VERSION-CODE` was `1034`, and file verification against `SHA256SUMS` passed for the unsigned APK SHA-256 `4d989702195310a6ac57a928af816f51799d4ce805445e3d58bbf8e32c9d50e8`. Android Build Tools independently confirmed the package, version, and unsigned state.
- **AUTOMATED TESTED** for payload identity. The installed baseline and the CI candidate contain different payloads. Comparing every APK entry by SHA-256 and excluding signing metadata found 95 CI-only entries and 22 changed entries, including `AndroidManifest.xml`, `classes.dex`, and `resources.arsc`. Removing the v3 signing block from the owner APK gives SHA-256 `3b0d69a18060590df2991e7ee243f10195d879f83acace5053b90f4e32d650ea`, which also differs from the CI APK checksum. No rebuild or signing was performed for this comparison.
- **BLOCKED** for a monotonic upgrade from the owner baseline. Both APKs have version code `1034`. The existing CI APK cannot meet the increasing-version gate even with the correct signature. Build a verified candidate above `1034` and sign it through the established Test signer before attempting the in-place upgrade. Keep the owner installation and its data in place.
- **UNVERIFIED** on device beyond the owner-reported installation. The installed APK establishes the certificate baseline for future updates. A later in-place upgrade candidate must match this package and certificate and use a version code greater than `1034`. Persona Phone acceptance checks on the existing installation and data retention across a future update remain open.

## Test 1035 release pipeline and signing handoff

- **IMPLEMENTED** in `bc9134ad1f7eba7c9feafc982fd46ba32f0fff52`. Hazel reports that installed Test 1034 was built locally from `c7a0c73a4526b57ae0dca752f7f740e78c14251f`, with the same source tree as GitHub commit `829b18dba0aab758e8bc651648781360f4a2089d`. Git verified that the GitHub commit is an ancestor of the unified integration source. The main manifest and Room database source, including entities and migrations, match the installed source reference. No baseline feature merge was needed. The release pipeline change modifies only the Test build configuration, workflow, and version gate. The consolidated README still matches `234edb64f128535b3dc93544ee2fa16e5da9c423` byte for byte.
- **IMPLEMENTED**. `qa/elsewhere-test-version-code` is the version authority for `com.aistudio.elsewhere.abwzy.test.lab` on the unified branch. An authorized release advances that file in a fast-forward push. Gradle reads that exact value for the Test package. The Git history check starts from installed version `1034` and keeps the highest prior reservation, including when a build fails or the file is removed. Regular pushes still run the preview regressions. They produce a signing input only when the committed version advances. Hazel's signing handoff uses the versioned artifact from the unified branch.
- **AUTOMATED TESTED** locally. The shell fixtures passed for the initial `1035` reservation, unchanged-version pushes, rollback rejection, rollback recovery without reuse, successful advancement, a deleted version file, and an invalid version code. The real release commit reserved `1035` against the prior unified branch head.
- **AUTOMATED TESTED** on the first attempt of [CI run `47055380046`](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/47055380046). The version fixtures and existing offline regression gate passed, and `:app:assemblePhoneIntegration` succeeded. Android Build Tools 36.0.0 checked the package, version, debuggable flag, 16 KB alignment and unsigned state. `sha256sum -c SHA256SUMS` passed. The Actions upload log and artifact metadata agreed on the archive checksum. The GitHub connector retrieved the published archive.

| Handoff field | Verified value |
| --- | --- |
| Source commit | `bc9134ad1f7eba7c9feafc982fd46ba32f0fff52` |
| Package and version | `com.aistudio.elsewhere.abwzy.test.lab` · `1035` · `1.6.0-test-lab` |
| Unsigned APK | `Elsewhere-Test-UNSIGNED.apk` |
| APK SHA-256 | `a8a6406c120dfe8688ded29a531b5b7faeae310819fd4ab5fc55235c1d515c32` |
| ZIP SHA-256 | `2ce29fce9c790bd07d0d016b6db70c5bca54a61515888749bfceb094198d0b9c` |
| Signing input | [Artifact `15694907856`](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/47055380046/artifacts/15694907856), expires `2026-12-17 07:14:44 UTC` |

- **AUTOMATED TESTED** for the owner-provided signed `Elsewhere-Test-1035.apk`. The Drive ZIP passed the integrity and SHA-256 checks. APK SHA-256 is `ed04d8f5bcc201015976eb58b9bf8141edc462e5685ebdaefad94affe4f4ebdc`. Android Build Tools 36.0.0 verified the package and version above, a valid v3 signature, and 16 KB alignment. The single signer certificate SHA-256 is `b790bb5b4b4b2af11ce0084285cbd7683c59df1d4692cd471e1256a2d2ae6896`, which matches the signed 1034 baseline. The version code increases from `1034` to `1035` for the same package.
- **AUTOMATED TESTED** for exact CI provenance. On a separate copy in memory, removing the JAR signature entries and APK signing block and reversing the ZIP alignment representation restored the unsigned APK byte for byte. Its SHA-256 matched `a8a6406c120dfe8688ded29a531b5b7faeae310819fd4ab5fc55235c1d515c32` from CI. The signed APK was left intact.
- **UNVERIFIED** on device. The signed APK passed the artifact identity checks for an in-place update. Acceptance requires updating the existing 1034 installation in place and checking its Story, World and Persona Phone data and behavior.

## Multimodal repair and Test 1036

- **IMPLEMENTED** from baseline `985606e63ebff647900a6a53c811389bedb6cd05`. The supplied repair script's dry run matched all 13 proposed files before application. Story Chat, Scenario and Private Texting now resolve image capability from the same cached OpenRouter catalog on demand, including after cold launch. An explicit attachment stays saved when capability or image data cannot be confirmed, and generation stops with a visible error.
- **IMPLEMENTED**. Story and Private Texting preserve the originating Persona image through Send, Retry, Regenerate and Continue. Earlier photos are optional within the selected conversation, history and image budgets. Private Texting never replays other threads, later turns or photo-bank assets as historical inputs. Context Inspector reports the images in the fitted request and the historical images omitted. No release configuration, persistence schema, or consolidated README changed.
- **AUTOMATED TESTED** in the initial focused run. 52 app tests and 15 phone-core tests passed. The first consolidated run passed 228 of 229 app tests. The failing inspector parity assertion compared the unsaved draft's provisional ID with the saved turn's actual ID. The fixture now checks that saving assigns the real ID and every other request field still agrees.
- **AUTOMATED TESTED** on the vision worktree before release review. The focused rerun passed 53 app tests and reused the 15 passing phone-core results. A second standard consolidated run passed 228 of 229 app tests. `LorebookUiTest.scenarioInspectorShowsSavedDraftAndEstimatedInputWithoutSending` timed out after 15 seconds while using shared Robolectric workers. The full consolidated test selection then passed all 229 app tests with isolated workers and reused the 15 passing phone-core results. The isolated run had no failures or skips.
- **IMPLEMENTED** reproducible worker isolation. `qa/isolated-robolectric.gradle` applies `forkEvery = 1` and `maxParallelForks = 2` only to `:app:testPhoneIntegrationUnitTest`. The established Test CI workflow uses this script with three Gradle workers. The invocation below applies the same worker configuration locally with warmed dependency caches. Test selectors and Scenario Inspector assertions are unchanged. The release diff review retained the original photo-bank privacy assertions and corrected the Inspector's memory counts after fitting context.

```bash
bash qa/verify-elsewhere-test.sh bash ./gradlew --offline --no-daemon \
  --no-configuration-cache --max-workers=3 -I qa/isolated-robolectric.gradle \
  -Proborazzi.test.record=true
```

- **AUTOMATED TESTED** for the signed 1035 upgrade baseline. Android Build Tools 36.0.0 verified `com.aistudio.elsewhere.abwzy.test.lab`, version `1035`, with one valid v3 signer. Its certificate SHA-256 is `b790bb5b4b4b2af11ce0084285cbd7683c59df1d4692cd471e1256a2d2ae6896`. The version ledger reserves `1036` with the same Test application ID. The application manifests, database schemas and signing configuration are unchanged. The consolidated README still matches its reference byte for byte.
- **UNVERIFIED** on a device or with a live Sonnet 4.5 request. Regression coverage uses fake providers and HTTP interceptors. The official CI artifact is prepared unsigned for the established external Test signer. Signing, comparison with the installed certificate, and in-place device acceptance are separate checks.

### Test 1036 signing handoff

- **AUTOMATED TESTED** on `8b72532e71a7d433ee41e39e521fe11eecd8f4ca`. The offline focused run passed 54 app tests, including the Scenario Inspector and photo-bank privacy assertions. The independent offline consolidated run using the checked-in worker configuration passed all 229 app tests, including both selected Room migration tests. Gradle reused 15 passing phone-core results in both local runs. There were no failures or skips.
- **AUTOMATED TESTED** in the first attempt of [CI run `47157058660`](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/47157058660). The consolidated gate passed with the checked-in worker isolation, then `:app:assemblePhoneIntegration` succeeded. Android Build Tools 36.0.0 checked the package, version, debuggable flag, 16 KB alignment and unsigned state. The APK passed `sha256sum -c SHA256SUMS`, and the upload log and artifact metadata agreed on the ZIP checksum.

| Handoff field | Verified value |
| --- | --- |
| Source commit | `8b72532e71a7d433ee41e39e521fe11eecd8f4ca` |
| Package and version | `com.aistudio.elsewhere.abwzy.test.lab` · `1036` · `1.6.0-test-lab` |
| Unsigned APK | `Elsewhere-Test-UNSIGNED.apk` |
| APK SHA-256 | `a720fc03f35cc1cb17005b4fd4b22b600a7be77f34a4411aa92af3eff014e814` |
| ZIP SHA-256 | `a9dda050ecc8fbc16815405c0dfc645b1b333a87060d868c9e4608544716065e` |
| Signing input | [Artifact `15753555401`](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/47157058660/artifacts/15753555401), expires `2026-12-17 17:11:15 UTC` |

- **UNVERIFIED** for the signed candidate and on-device data retention. The package matches the signed 1035 reference and the version increases from `1035` to `1036`. Room remains at schema 28 and the Persona Phone database stays at schema 3. Hazel must sign the exact unsigned input with the established Test key. The returned APK needs the same certificate as 1035 and an exact CI payload comparison before an in-place upgrade, followed by device acceptance and the owner's live vision check.

## Resource integration and portability assignment

- **MANUALLY VERIFIED** by the owner at the scope reported. The owner installed Test 1036 and reports that the app works, including the visible UI changes. No individual device test results were supplied. The accepted recovery point is `8b72532e71a7d433ee41e39e521fe11eecd8f4ca`, package `com.aistudio.elsewhere.abwzy.test.lab`, with owner-supplied signed APK SHA-256 `3455e6fe6caa6fce98e096b62639795b592278f7b5eb52cc111d9b5254196438`. Its established Test certificate SHA-256 is `b790bb5b4b4b2af11ce0084285cbd7683c59df1d4692cd471e1256a2d2ae6896`.
- **IMPLEMENTED** for combined Feed Pack import. Room 28→29 adds an empty import-receipt table, with no change to existing rows, settings, relationships or media. A batch stages the next Pulse snapshot and retains the previous one before promoting anything. The receipt commits in the same Room transaction as the definitions. Recovery uses that receipt to resolve a process interruption between file promotion and the Room commit. Receipts stay outside portable backups. Feed Pack destinations use exact saved World or Campaign IDs, with an explicit Campaign starter option. Exact duplicate packs preserve the existing feed history. Edited packs have new immutable definitions, so they cannot overwrite the original feed or its posts.

## Remaining acceptance and backlog

- Resolve the remaining unfiltered JVM failures. Perform the device acceptance checks using the verified signed Test 1035 APK.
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
