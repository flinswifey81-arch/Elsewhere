# CI and APK approval — current Test integration policy (2026-12-05)

The [owner contract](OWNER_DEVELOPMENT_CONTRACT.md) is authoritative. This replaces the packaging-trigger portions of the November 24 CI policy on the active Test branch. It does not reduce any test or identity requirement.

## Development versus packaging

- Source pushes to the unified Test branch run the existing consolidated offline suite and version-reservation checks; reserving a version **does not** package an APK.
- Eight existing workflows which contain explicit APK assembly now require a manual dispatch and candidate-specific approval inputs before packaging. Mixed test/package workflows default to test-only; pure packaging/actual-emulator workflows are dispatch-only. Existing assembly, artifact and identity-verification steps are retained behind these gates.
- Each packaging dispatch requires the actual owner approval reference and exact 40-character source SHA. The guard rejects mismatched checkout, non-manual event, missing reference, or rerun. Actual owner authorization must precede dispatch and be recorded independently; the input is an attestation, not cryptographic proof of who approved it. Do not fabricate it.
- The unified Test builder additionally requires the exact last signed handoff commit as previous reference and the approved new version code; it validates the existing high-water reservation checker and rejects codes <= the signed 1039 baseline. The existing package, unsigned input, alignment, checksum and external signing handoff stay unchanged.
- An approved candidate can request package-dependent disposable emulator/identity checks before delivery. Do not describe unrun package-dependent checks as passed. Do not confuse a temporary sandbox APK with the installed unified Test identity.
- A new dispatch and new owner approval are required for an APK-producing rerun; do not use the rerun button to bypass approval.

## Protected owner review (2026-12-05)

Owner authorization: CI-only changes to main for the pre-build gate; no application-code merge or APK build. Main CI commit `2cc74666d374ebbce41bca44f1f42d2bd1cf4dfc`; Test CI commit `fd098ddd75d7d0f25caaab4ca590126821943065`. Each changes only nine workflow paths. GitHub readback confirms the Test preview and reusable owner-approval workflow are registered and active; zero Actions runs for both commits at verification. No package, signer, version reservation or application source change.

All eight APK-capable workflow definitions require the reusable protected approval job before packaging. It checks the exact approved source SHA, manual dispatch, allowed ref, first attempt, approval reference and readiness marker. Actual packaging jobs check checkout and first attempt as well. Ordinary non-packaging tests do not require approval; packaging-dependent tests do. Phone Lab packaging is manual-only from unified Test. Existing assembly and signing checks are retained.

**Required one-time environment setup:** repository Settings > Environments > create or inspect `elsewhere-apk-approval`. Set Required reviewers to the repository owner alone (`flinswifey81-arch`), disable administrator bypass, allow self-review if the owner initiates the run, and restrict deployment branches to `main` and `work/unified-test-stabilization-2026-12-02`. After verifying these protections, create the **environment-level** secret `ELSEWHERE_APK_APPROVAL_READY` with value `enabled`. This is a non-sensitive setup marker, not an authorization credential or signing key. Do not create a repository-level equivalent or set it before configuring reviewer protection. The connector cannot inspect or configure environments; actual settings are unverified. Public visibility already exists by owner decision; no visibility change or subscription purchase.

Future packaging requires the complete pre-build rundown, actual owner authorization recorded for the exact candidate, explicit manual dispatch and the owner's GitHub environment review. Test additionally requires previous signed reference and approved new version. Configuration approval does not authorize packaging. Do not trigger a build to test setup.

## Evidence and remaining limits

- Exact original guard blob `d3765051e96791c10a1cdfc74247f8bc7c7c45f1`: 10/10 local synthetic checks.
- Exact reusable workflow blob `079812b5d3eb28ec1a0970bf3d184bf83ed1145d`: local YAML parse, bash syntax check and 13/13 synthetic checks covering valid main/Test, automatic events, rerun, stale refs/tags, missing/wrong marker, invalid/mismatched SHA, empty/whitespace approval.
- Explicit test and assembly commands preserved. No actual Actions review, Android test or APK build was run.
- This historical verification preceded the Gradle changes below. Environment settings, the live review path and retained legacy workflow refs still require confirmation. The owner contract requires a candidate rundown and explicit approval before any packaging.

## Gradle packaging enforcement on unified Test

Gradle checks a candidate's approval before running an Android application or instrumentation APK producer. The check follows the producer when it is selected through assemble, install, connected tests or an IDE. Ordinary JVM tests and compile-only tasks stay available. Robolectric uses a resource-only AGP `.ap_` archive on the JVM.

After the owner explicitly approves the exact commit and named local packaging scope, use a clean checkout of that commit and set these environment variables for the approved invocation:

- `APPROVED_SOURCE_SHA` holds the exact 40-character commit.
- `OWNER_APPROVAL_REFERENCE` is a reference to the recorded owner approval.
- `ELSEWHERE_APPROVED_APK_TASKS` lists the exact Gradle producer paths approved, separated by spaces. App candidates use `:app:package<Variant>`. Instrumentation that requires both app and test APKs also needs the corresponding `:app:package<Variant>AndroidTest` in scope. The separate Phone Lab uses `:phone-lab:packageDebug`.

The local inputs record approval and scope. They rely on the operator to obtain real approval from the owner. GitHub jobs pass an explicit producer list to Gradle after protected review and the existing dispatch and checkout validation. The pinned historical QA checkouts still run their historical Gradle files from within those reviewed jobs. The upgrade job's staged instrumentation source must match the bytes tracked in the reviewed candidate.

Use the complete Gradle invocation for the approved scope. APK-producing invocations reject task exclusions so the producer's prerequisite check cannot be skipped with `-x`.

Retained Git refs with older workflow definitions and historical checkouts are outside this Gradle enforcement. Treat them as recovery sources and resolve workflow access before any legacy build or dispatch. The [engineering handoff](PHASE_0A_ENGINEERING_HANDOFF.md) records the legacy ref inventory and remaining gate work.
