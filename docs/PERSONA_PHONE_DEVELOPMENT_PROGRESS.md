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

- **IMPLEMENTED**. Carried over the original consolidated README and its repository link. Gradle resolves the four Robolectric 4.16.1 runtimes used by the tests, stages them as a test input, and runs the workers with Robolectric's local dependency resolver. This preserves the existing SDK matrix and test selection. The jars are test inputs and are outside the APK dependency graph.
- **AUTOMATED TESTED**. The phone-core portion of `bash qa/verify-elsewhere-test.sh bash ./gradlew --no-daemon --no-configuration-cache -Proborazzi.test.record=true` passed all 15 tests locally, including `PhoneStoreIntegrationTest`. The app regression and packaging results are tracked separately below as they complete.
- **UNVERIFIED** on device. Confirm the Test package, version and existing signer before an in-place update. Exercise Story draft/navigation, isolated import and restore, fresh and historical texts, Attach photo, Add to Story, per-World Music, Gallery, and public-only Pulse on an Android device. Keep the existing installation and data during signature checks.

## Remaining acceptance and backlog

- Complete the unified offline suite and verify the unsigned Test signing input. Confirm the established signer for the installed Test package before making an installable update available.
- Verify Texting knowledge boundaries and historical actions. Exercise the independent Pulse model, authored public account voice, error reporting and generation details. Extend platform presentation and public-event checks.
- Extend combined imports to reviewed Feed Packs and exercise conflict handling. Complete portable Gallery, Photo Bank, Music, contact/read-state and Pulse restore coverage. Require explicit audio relinking and keep check-in opt-in device-local.
- Extend contact and conversation appearance, Gallery organization and history, Music controls and recovery, and operation-specific history controls.
- Add the fictional lock screen, notification experiences driven by persisted activity, and local Notes and Calendar.
- Document group participants, attribution, historical membership and per-participant visibility before implementing group Texting. Extend Pulse media interactions with stable identities and public event provenance.
