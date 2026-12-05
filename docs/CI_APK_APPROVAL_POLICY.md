# CI and APK approval — current Test integration policy (2026-12-05)

The [owner contract](OWNER_DEVELOPMENT_CONTRACT.md) is authoritative. This replaces the packaging-trigger portions of the November 24 CI policy on the active Test branch. It does not reduce any test or identity requirement.

## Development versus packaging

- Source pushes to the unified Test branch run the existing consolidated offline suite and version-reservation checks; reserving a version **does not** package an APK.
- Eight existing workflows which contain explicit APK assembly now require a manual dispatch and candidate-specific approval inputs before packaging. Mixed test/package workflows default to test-only; pure packaging/actual-emulator workflows are dispatch-only. Existing assembly, artifact and identity-verification steps are retained behind these gates.
- Each packaging dispatch requires the actual owner approval reference and exact 40-character source SHA. The guard rejects mismatched checkout, non-manual event, missing reference, or rerun. Actual owner authorization must precede dispatch and be recorded independently; the input is an attestation, not cryptographic proof of who approved it. Do not fabricate it.
- The unified Test builder additionally requires the exact last signed handoff commit as previous reference and the approved new version code; it validates the existing high-water reservation checker and rejects codes <= the signed 1039 baseline. The existing package, unsigned input, alignment, checksum and external signing handoff stay unchanged.
- An approved candidate can request package-dependent disposable emulator/identity checks before delivery. Do not describe unrun package-dependent checks as passed. Do not confuse a temporary sandbox APK with the installed unified Test identity.
- A new dispatch and new owner approval are required for an APK-producing rerun; do not use the rerun button to bypass approval.

## Outstanding enforcement limits

This is source-level CI gating on the active Test branch, not repository-wide authorization or proof that the owner approved an input. Local Gradle commands, older branch workflow definitions and default-branch workflow definitions are not automatically changed by this commit. Do not execute them before the owner gate. A later cleanup pass must reconcile/retire older refs, audit indirect Gradle packaging tasks, and establish owner-controlled approval enforcement (e.g. a protected GitHub environment if supported by the repository's plan). Do not weaken the owner contract while doing so. Do not dispatch workflows to test this policy without the required approval. Main remains unchanged.

**Dispatch registration blocker:** the Test-specific `elsewhere-redesign-preview.yml` is not present on default branch `main` at `24f3815ab0fb1da15d31b1db1e9e3c05ce199d8f`. GitHub Actions normally requires a manually dispatched workflow to be registered on the default branch. Therefore manual Test packaging is NOT verified or ready. Resolve registration and owner-controlled approval before any candidate build; a narrowly scoped default-branch CI-only change would require the owner's separate approval. Do not use a legacy builder, switch package identity, or bypass the gate as a workaround.

**Evidence:** the guard blob `d3765051e96791c10a1cdfc74247f8bc7c7c45f1` passed 10 local synthetic acceptance/rejection checks (valid fixture, push, PR, rerun, empty/malformed SHA, mismatched workflow SHA, empty/whitespace approval, mismatched checkout). The actual guard bytes were verified using the Git blob hash. Workflow conditions were reviewed statically; no live Actions dispatch or Android tests/builds were run. The same fixture is now tracked at `qa/test-apk-approval.sh`.
