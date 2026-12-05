# Elsewhere — current engineering state

**Date:** 2026-12-05. **Phase:** 0A repository cleanup, before narrative implementation. **Integration branch:** `work/unified-test-stabilization-2026-12-02`. No second active development line. The [owner contract](OWNER_DEVELOPMENT_CONTRACT.md) controls requirements; this file is an evidence/continuation record, not build approval.

## Frozen baseline

- Last signed handoff recorded in [Persona Phone development progress](PERSONA_PHONE_DEVELOPMENT_PROGRESS.md): Test 1039, source `e514620526e4617971129ca4bdda0c2867c91820`, handoff record `3a64efedf2461be5d968711e2b73e38d9c0f36b5`. Package `com.aistudio.elsewhere.abwzy.test.lab`, certificate SHA-256 `b790bb5b4b4b2af11ce0084285cbd7683c59df1d4692cd471e1256a2d2ae6896`. Signed source/CI/artifact evidence is historical; actual installed Pixel version and in-place device acceptance remain unverified here.
- Version reservation file remains 1039. No next version reserved.
- Main application source remains unchanged from `24f3815ab0fb1da15d31b1db1e9e3c05ce199d8f`; owner-approved CI-only main head is `2cc74666d374ebbce41bca44f1f42d2bd1cf4dfc`. No app source, schema, signer, or package configuration changes.
- Owner contract and Test branch lifecycle integrated at `205779e47e3bb53faf8cb1a4f262dca7cef7b917`.

## Completed in Phase 0A so far

- Closed superseded draft PRs [#55](https://github.com/flinswifey81-arch/Elsewhere/pull/55), [#56](https://github.com/flinswifey81-arch/Elsewhere/pull/56), [#57](https://github.com/flinswifey81-arch/Elsewhere/pull/57). Exact heads were verified ancestors of unified Test (0 commits ahead). Each closure records source integration, not main merge or gameplay acceptance. No branch pointer was directly deleted by this session. Subsequent readback showed the redundant Living Worlds pointer absent; its commit is preserved in Test history.
- Eight explicit APK-producing workflow definitions separated into test-only and approved manual packaging paths in `ba9f6b5f9c2adae6af44cf6962de6d1890dc32ea`. See [CI/APK policy](CI_APK_APPROVAL_POLICY.md). Retain test lists, artifact identity checks and version ledger. Guard blob verified and exercised locally with 10 synthetic checks; no Android build or Actions run.
- Owner-approved CI-only changes register the Test packaging workflow and protected owner-review job. CI commits: main `2cc74666d374ebbce41bca44f1f42d2bd1cf4dfc`, Test `fd098ddd75d7d0f25caaab4ca590126821943065`. Exact guard tests 23/23 passed locally; zero Actions runs observed for both commits. See [CI/APK approval policy](CI_APK_APPROVAL_POLICY.md) for required environment setup. No build authorized.
- Current README and roadmap point at the owner contract. The previous plan's suggestion to create a dedicated refactor branch is superseded by the owner's reaffirmed single-Test integration rule.

## Remaining cleanup — do not call Phase 0A complete

1. **Packaging enforcement:** manual Test workflow registration and eight protected workflow gates are now in place. The owner must configure/confirm the `elsewhere-apk-approval` environment with sole owner reviewer, no admin bypass and readiness marker; real review is untested. Local Gradle and retained legacy workflow paths remain outstanding. No APK until blockers are resolved and candidate rundown approved. Do not bypass the gate.
2. **Branch pointers:** 23 remote refs remain. The three verified redundant refs in the handoff below are removed, and all three exact tips are still in unified Test. The previously absent Living Worlds ref remains absent. Keep `main`, unified Test, recovery baselines, and the separate Phone Lab; keep the redesign branch while PR #58 uses it. Review all unresolved refs for unique patches and dependencies before further retirement.
3. **PR #58:** remains the single open draft tracking unified Test, with unchecked historical stabilization and 15-prototype redesign requirements. Review each checkbox against actual code/evidence; carry unresolved requirements forward without marking them done. Older redesign branch remains referenced by it.
4. **Repository clutter:** review one-off root fix scripts, tracked historical `app/release/app-release.apk`, generated artifacts, stale workflow triggers, dependencies and documentation links. Preserve recovery materials and tests; verify usages/unique contents before removal. No repository visibility change. Repository is already public by owner decision; full Git history secret/signing/private-test-data/third-party review remains required before APK distribution.
5. **Audit documents:** full December 4 audits and proposed Living Worlds plan exist in the project files; source-pinned findings and phase gates are summarized in [ROADMAP.md](ROADMAP.md). Copy the complete reviewed audit documents into repo if tooling permits; summaries are not replacements for detailed source evidence.

No release authorized, no paid calls, no APK produced. Next: finish cleanup and enforce approval path, then Phase 0B historical-correctness fixtures. Do not start the narrator refactor before this prerequisite is satisfied.

### Branch-retirement handoff (2026-12-05)

Using unified Test `fd098ddd75d7d0f25caaab4ca590126821943065`, verified zero unique commits for all three exact tips and no open PR dependencies. Removed only these redundant GitHub refs and verified their absence from the remote branch list. The other 23 refs match the pre-removal inventory exactly. No application files, versions, build workflows, or APKs were changed or produced by this handoff; main remained at `2cc74666d374ebbce41bca44f1f42d2bd1cf4dfc` (the separate owner-approved CI-only change).

| Retired branch | Verified tip preserved in unified Test |
| --- | --- |
| `work/continuity-budget-2026-11-26` | [`15d8ada64d4412794dfc6a299dd3f3de3359626c`](https://github.com/flinswifey81-arch/Elsewhere/commit/15d8ada64d4412794dfc6a299dd3f3de3359626c) |
| `work/npc-portraits-natural-cast-2026-11-27` | [`247e6e76483f60d07e6dade641dc055ad93e12af`](https://github.com/flinswifey81-arch/Elsewhere/commit/247e6e76483f60d07e6dade641dc055ad93e12af) |
| `work/profile-json-greeting-edit-2026-11-27` | [`1db9eeed329b49d2ee1aec4b4aeb94de16abfad6`](https://github.com/flinswifey81-arch/Elsewhere/commit/1db9eeed329b49d2ee1aec4b4aeb94de16abfad6) |

PR #58 remains open. All other refs remain for recovery, open dependencies, or reconciliation. The existing public repository setting was not changed.

## Active assignment and role handoff — December 5, 2026

**Owner-approved team arrangement:** owner + Riven = creative/product design and specification; Hazel = project management, ongoing status tracking when supported, repository reconciliation and evidence; Codex = sole default application-code implementer. Riven independently reviews against the agreed gameplay; Hazel verifies delivery and keeps the owner informed. See section 7 of [the owner contract](OWNER_DEVELOPMENT_CONTRACT.md).

**Next assignment: finish Phase 0A.** Assigned role: Codex (engineering); Hazel (coordination/repo hygiene); Riven (independent requirements review). Status: **assigned; Codex turn observed in progress on December 5, 2026.** The assignment was already running when Hazel checked; no duplicate assignment was launched. Unified Test head at handoff verification: [`20f1c949`](https://github.com/flinswifey81-arch/Elsewhere/commit/20f1c9491433d3cd20b10dd479d469e09fbff92e). This is the observed repository baseline, not yet Codex’s confirmed checkout or a completion result. Work from the existing unified Test branch; inspect its latest head and current governing documents first. Resolve the outstanding Phase 0A items above, preserving unique work, recovery checkpoints, all previously agreed requirements and tests. Report exactly which blockers still require owner action, with specific instructions. Do not commence Phase 0B or Living Worlds until the cleanup exit gate is reviewed. No application feature implementation, new branch, APK, version reservation, production application merge, or paid model generation authorized by this handoff. Test-only verification must not produce an APK.

Hazel owns the active assignment/progress record and notification coordination; do not claim continuous monitoring or a Codex launch until it is actually configured or observed. Riven and Hazel should not independently patch application source. Codex returns exact commit and verification evidence for review. The owner does not need to write engineering prompts or manage the agent-to-agent workflow.
