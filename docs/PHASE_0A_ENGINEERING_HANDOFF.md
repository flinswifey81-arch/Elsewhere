# Phase 0A engineering handoff

**Integration source reviewed** `b57024d67c907e07f3be992796a33ca0ab9a9928` on `work/unified-test-stabilization-2026-12-02`. The previous head `20f1c9491433d3cd20b10dd479d469e09fbff92e` differs only in Hazel’s observed handoff entry in `CURRENT_STATE.md`. This records the engineering patch authorized for unified Test. Independent review remains pending. [Owner contract](OWNER_DEVELOPMENT_CONTRACT.md) · [Current state](CURRENT_STATE.md) · [CI/APK policy](CI_APK_APPROVAL_POLICY.md)

## Repository changes

- Gradle gates Android app and instrumentation APK producers and checks the approved SHA, reference, scope and worktree. Eight protected workflows pass fixed producer lists to the existing validation script. Their test and package verification commands, version ledger, and signing configuration are preserved.
- The Phone Lab SQL verifier now loads all eight core DDL definitions in production order, including generation and photo tables. Its scoped foreign-key rejection and deletion assertions still run.
- Removed 17 one-off root patch and test-generation files from the workspace tree after checking repository references. The generated `Stage3SoloRoleplayTests.kt` remains part of the suite. The removed files are recoverable from `c904cc3` or the integration baseline. Removed the historical APK, metadata and two exported profile files from `app/release/`. The original four files are recoverable from `99017a8c9a7f5d451e618237d850d12cc279cc54:app/release/`. Release exports and module build outputs are ignored.
- Linked the current approval policy from the immersion, signing, progression, Scenario and standalone Lab documentation. Corrected the obsolete sandbox workflow ref and signing-secret name in the sandbox instructions. Kept the signed immersion identity, setup helper, historical recovery procedure and tracked avatar mockups.
- Reviewed the Gradle catalog against active build-script declarations. Ten aliases had no active declarations (Coil Compose, Accompanist permissions, Play Services Location, four CameraX aliases, two Credentials aliases and Google ID). They are catalog metadata and were left intact. No resolved dependencies were removed.

## Ref and workflow reconciliation

The table compares each remote tip with unified Test. “Ahead” counts commits outside Test ancestry, while “Unmatched patches” excludes Git's patch-equivalent commits. Patch equivalence alone does not prove that later changes preserve a feature. No refs or PRs changed during this engineering pass.

| Remote ref | Tip | Ahead | Unmatched patches | Legacy APK definitions |
| --- | --- | ---: | ---: | --- |
| `archive/paused-narrator-work` | `172fbc4a77291faefe48b5054f40587babbc369a` | 1 | 1 | None found by source scan |
| `chore/stage0-cleanup-pass1-2026-11-10` | `76c6a46c29d4be4e1d1549494776b3ddc7d8b8ab` | 12 | 12 | `build-debug-apk`, `build-testing-apk`, `build-v15-release-apk`, `stage0-sandbox-review` |
| `chore/stage1-chat-harness-stabilization-2026-11-10` | `00acfe3ab4fcf71bf9336fe77a52f80449b34ae5` | 10 | 9 | `build-debug-apk`, `build-testing-apk`, `build-v15-release-apk` |
| `experiment/chat-harness-main-dispatcher-2026-11-10` | `9fbe254796954f7a749d2d622c6c870f1d3f9d5e` | 11 | 10 | `build-debug-apk`, `build-testing-apk`, `build-v15-release-apk` |
| `feature/background-chat-lifecycle-2026-11-04` | `2c1bcd242707616f99a07e9c977efe5185ba4b0d` | 6 | 5 | `build-debug-apk`, `build-testing-apk`, `build-v15-release-apk` |
| `feature/background-reply-notifications-2026-11-04` | `82f126b0a3f0624067118fd5323c8206a0132406` | 19 | 13 | `build-debug-apk`, `build-testing-apk`, `build-v15-release-apk` |
| `feature/npc-speakers-without-narrator` | `1b1aa668c6c91930cc3446ddeeabf6cf4305be6b` | 1 | 1 | `build-debug-apk`, `build-testing-apk`, `build-v15-release-apk` |
| `feature/stage1-memory-storage-v16-2026-11-10` | `6e14bc73b0729355beed12840625c77c42a046d0` | 0 | 0 | `build-debug-apk`, `build-testing-apk`, `build-v15-release-apk` |
| `fix/continue-director-turn-2026-11-04` | `a84ff6e52b98870264297403eae095b5327338df` | 7 | 4 | `build-debug-apk`, `build-testing-apk`, `build-v15-release-apk` |
| `fix/nonfatal-generation-warning-2026-11-05` | `a3566f70106cbcae399b380d4360aad1c5fd7f9b` | 3 | 3 | `build-debug-apk`, `build-testing-apk`, `build-v15-release-apk` |
| `fix/solo-ensemble-persona-agency-2026-11-22` | `5567c7e43c755b816e908ee09270216a0a2e4b02` | 1 | 0 | `build-debug-apk`, `build-testing-apk`, `build-v15-release-apk` |
| `fix/stage1-image-import-error-race-2026-11-10` | `b1229da479595a01a231ec179a6ade03809afb9b` | 2 | 1 | `build-debug-apk`, `build-testing-apk`, `build-v15-release-apk` |
| `fix/stream-terminal-evidence-2026-11-04` | `4eacd5cfbeeee3597804ede5b70c1f7536d416d8` | 4 | 3 | `build-debug-apk`, `build-testing-apk`, `build-v15-release-apk` |
| `legacy/v1.0` | `13276861fd8a5fd503ad38ce140501d9635b85d8` | 0 | 0 | `build-debug-apk`, `build-testing-apk` |
| `main` | `2cc74666d374ebbce41bca44f1f42d2bd1cf4dfc` | 2 | 2 | Existing protected workflows |
| `personal/local-backup-restore` | `af4b8e019e36a804e288241bbaa25625eb7755a8` | 0 | 0 | None found by source scan |
| `release/prepare-1-6-0-candidate-2026-11-20` | `93126f8f6135ac60d25e92f60dbe124cbf02aac1` | 0 | 0 | `android-emulator-v15-v21-upgrade`, `apk-identity-safety`, `build-debug-apk`, `build-testing-apk`, `build-v15-release-apk`, `memory-v2-validation` |
| `test/continue-with-background-2026-11-05` | `92c2821903655535a7dbf59e8cd54a38e88ba2dd` | 35 | 25 | `build-debug-apk`, `build-testing-apk`, `build-v15-release-apk`, `continue-focused-sandbox` |
| `test/stage1-v15-backup-compat-2026-11-10` | `39a649ce7f7fb66804b0aa40f8fb5dc765ae8e71` | 4 | 4 | `build-debug-apk`, `build-testing-apk`, `build-v15-release-apk` |
| `work/elsewhere-redesign-2026-11-27` | `0a6dd0cc5d7059079cc35777bbe495a56f8eab6e` | 0 | 0 | `android-emulator-v15-v21-upgrade`, `apk-identity-safety`, `build-debug-apk`, `build-testing-apk`, `build-v15-release-apk`, `elsewhere-redesign-preview`, `memory-v2-validation`, `phone-lab-apk` |
| `work/persona-phone-immersion` | `234edb64f128535b3dc93544ee2fa16e5da9c423` | 1 | 1 | `android-emulator-v15-v21-upgrade`, `apk-identity-safety`, `build-debug-apk`, `build-v15-release-apk`, `elsewhere-redesign-preview`, `memory-v2-validation`, `persona-phone-immersion-preview`, `phone-lab-apk` |
| `work/phone-lab-2026-11-27` | `f40a8b836dda5164fb5e39b2c6c57258e9799126` | 0 | 0 | `android-emulator-v15-v21-upgrade`, `apk-identity-safety`, `build-debug-apk`, `build-testing-apk`, `build-v15-release-apk`, `memory-v2-validation`, `phone-lab-apk` |
| `work/unified-test-stabilization-2026-12-02` | `b57024d67c907e07f3be992796a33ca0ab9a9928` | 0 | 0 | Existing protected workflows |

- Keep main, unified Test, named release/backup/legacy recovery refs and the separate Phone Lab. Keep the redesign ref while it serves as the base of draft PR #58.
- `feature/stage1-memory-storage-v16-2026-11-10` is an ancestor and remains named as a base trigger in the Stage 2 memory workflow. Reconcile that workflow dependency before retirement. `fix/solo-ensemble-persona-agency-2026-11-22` has one commit outside Test ancestry with a patch equivalent on Test. Verify retention of the original commit and design evidence as part of Hazel's ref cleanup.
- The sole outside commit on `work/persona-phone-immersion` is documentation. Test carries the Phone README with newer, expanded guidance. Retain the ref pending reconciliation of its distinct signed immersion recovery path and old signing instructions.
- Older refs include push and PR packaging definitions as well as manual ones. The scan is static and finds explicit Gradle/signing commands. It does not prove current trigger registration or run eligibility. Freeze recovery refs from writes and verify the manual-dispatch restriction with Hazel and the owner before closing the gate. Updating those branches in place can itself trigger the older workflow and alter named recovery pointers.

## Draft PR #58 checklist

PR #58 is the only open PR observed. Its head is unified Test and its base is the November 27 redesign branch. All original checkboxes are still open. Source and fixture matches below account for progress without certifying acceptance.

| PR requirement | Evidence and missing checks |
| --- | --- |
| Relevant World cast and prompt budget | `PromptOptionalContextFitterTest` and the natural Solo cast test cover part of the requirement. Verify ranking beyond the old cap with a crowded World, including retained authored rules, relationships and secrets. |
| Stable, safe World/resource revisions | World Archive additive restore, import receipt migration and same-ID JSON tests cover parts. Verify end-to-end revision across stories, variants, memory and phone data. |
| World/Story/Campaign scope and Lorebook defaults | Campaign scope, Lorebook screen and Scenario tests exist. Compare enrollment and scope across every mode and sibling Campaign. |
| Pulse public identity, private boundaries, and reusable definitions | Pulse UI/Reply tests and Phone context parity cover pieces. Authored identity and isolated playthrough activity still require combined acceptance. |
| Combined import and feed revision diagnostics | Combined-resource tests and Phone/Pulse fixtures exist. Review a fitted prompt and diagnostics after a combined revision and same-ID conflict. |
| Consolidated and complex regression cases | Consolidated selector includes import, backup, migration, archive, Phone and generation cases. Rerun it and execute the Phase 0B long-history, source mutation, Wack and sibling Campaign matrix independently. |
| Actual identity and in-place upgrade | Historical signed 1039 evidence is recorded. Current signed candidate and real-device compatibility require separate approvals and observed evidence. |
| Owner acceptance | Still pending. |
| Prototypes 01–04 | Home, library and identity picker fixtures exist. Compare doorway, Chats actions/pagination, greetings, Library collections and scoped bulk controls against the original references. |
| Prototypes 05–06 | Campaign Worlds and Story/Phone fixtures exist. Device usability, reading position, full message actions and navigation parity remain open. |
| Prototypes 07–08 | Phone launcher, appearance, Messages, Contacts, Gallery, Music, proactive Phone and Pulse fixtures exist. Review actual native flows and World-specific configuration together. |
| Prototype 09 | Navigation/Settings coverage exists. Review shared connection, separate Story/Pulse settings, data management and accessibility against the specification. |
| Prototypes 10–11 | Long-text and profile field/JSON tests exist. Review parent Save, stable greetings, import/manual parity and draft retention across editors. |
| Prototype 12 | Context inspector, cast/Spotlight, Scenario and memory fixtures exist. Review the real provenance, scope, omissions and recovery affordances together. |
| Prototypes 13–14 | Individual, batch, combined, same-ID and World Archive fixtures exist. Review conflict and restore previews plus linked identity through normal workflows. |
| Prototype 15 | Independent Phone/Pulse preferences and redraw tests only cover parts. Verify theme tokens, large fonts, contrast, accessible controls and system insets/back on-device. |
| Per-screen screenshots and owner acceptance | Pending original 15-prototype reference set and approved native verification. |

[Draft PR #58](https://github.com/flinswifey81-arch/Elsewhere/pull/58)

## Automated engineering evidence

- `bash qa/test-apk-approval.sh` passed 13 synthetic cases, including CI scope export and newline rejection. The Gradle approval task accepted a clean synthetic fixture and rejected four real-worktree cases covering missing SHA, missing reference, wrong scope and a dirty checkout. No producer was invoked to exercise the approval checks.
- Gradle dry runs showed the prerequisite on eight producer paths across Sandbox, Release, Phone Integration, Worlds Preview, Debug, app instrumentation, Phone Core instrumentation and Phone Lab. The consolidated JVM dry run selected no installable APK producer.
- `bash qa/test-elsewhere-test-version.sh` passed nine reservation assertions on a temporary fixture. The real ledger remains 1039. The APK identity and disposable-upgrade Python fixtures passed 60 and 9 tests respectively. The Phone Lab SQL fixture passed. All eight modified workflows parsed and retained their existing jobs and verification steps.
- `:phone-lab:testDebugUnitTest` passed 1/1 with no skips. The app, Phone Core and standalone Phone Lab test graphs each used AGP's resource-only host-test archive. Inspection confirmed that the archives contained no DEX code. The pre-existing October 17 debug APK in the ignored build directory predates this assignment.
- The consolidated `qa/verify-elsewhere-test.sh` suite passed 309/309 (282 App Phone Integration and 27 Phone Core), with zero failures and skips. The initial offline run stopped at dependency resolution. Retrying with Maven access resolved the Robolectric SDKs and ran the full fixture suite. Command on this Cloud image after sourcing `/workspace/toolchains/elsewhere-env.sh` was `bash qa/verify-elsewhere-test.sh bash ./gradlew --no-configuration-cache --max-workers=3 -I /tmp/elsewhere-google-mirror.init.gradle -I qa/isolated-robolectric.gradle`. The mirror was a temporary init file outside the repository. Repeating that command with `--offline` against the final Gradle changes succeeded with all 62 tasks up to date.
- Device acceptance, live model quality, GitHub protected review and actual APK operations remain unverified. The patch covers repository engineering and documentation. The signed Test 1039 history, data schemas, package configuration and signer references are preserved.

## Outstanding Phase 0A exit items

1. Confirm the GitHub environment protection and readiness marker with the owner, then verify the protected review path without dispatching a packaging run. Resolve legacy workflow eligibility while preserving the recovery refs and the PR #58 base.
2. Review the remaining divergent commits file by file, reconcile applicable unique work, and preserve the recovery checkpoints before retiring branches. Route a material product or recovery tradeoff to the owner.
3. Obtain the reviewed December 4 Elsewhere audit, Megumin comparative audit, and Living Worlds proposal from the project files. No copies were found in this checkout or shared downloads. Keep the source-pinned roadmap references until the originals can be copied without substitution.
4. Obtain independent review of the engineering changes and reconcile the PR #58 evidence with Hazel and Riven. The narrative refactor remains gated on Phase 0A and Phase 0B.
