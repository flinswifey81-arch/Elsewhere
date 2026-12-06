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

- Codex integrated the local Gradle APK-producer approval checks, wired the eight protected workflows, repaired the Phone Lab SQL verifier, and removed reviewed temporary scripts and historical release exports from the working tree in [`f68d810`](https://github.com/flinswifey81-arch/Elsewhere/commit/f68d810dfb6a9e7710bb684f7c079c211dbb08a1). Recovery commits, exact ref inventory, and the PR #58 evidence matrix are in the [engineering handoff](PHASE_0A_ENGINEERING_HANDOFF.md). Codex reports 309 consolidated JVM tests and one standalone Phone Lab test passed locally. Hazel verified [exact-commit test-only CI](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/47504463191) passed with packaging and signing handoff skipped. No new version, APK, or production merge.

## Remaining cleanup — do not call Phase 0A complete

1. **Packaging enforcement:** unified Test's Gradle APK-producer guard and eight protected workflow gates are in place. Still confirm the `elsewhere-apk-approval` environment with the sole owner reviewer, no admin bypass, restricted branches and the readiness marker. Live protected review and legacy workflow eligibility remain unverified. No APK until the blockers are resolved and the exact candidate is approved.
2. **Branch pointers:** 23 remote refs remain. The three verified redundant refs in the handoff below are removed, and all three exact tips are still in unified Test. The previously absent Living Worlds ref remains absent. Keep `main`, unified Test, recovery baselines, and the separate Phone Lab; keep the redesign branch while PR #58 uses it. Review all unresolved refs for unique patches and dependencies before further retirement.
3. **PR #58:** remains the single open draft tracking unified Test, with unchecked historical stabilization and 15-prototype redesign requirements. Review each checkbox against actual code/evidence; carry unresolved requirements forward without marking them done. Older redesign branch remains referenced by it.
4. **Repository clutter:** the reviewed one-off root files and historical release exports are removed from the Test tree and recoverable from Git. Codex reviewed active dependency declarations without removing resolved dependencies; stale legacy triggers remain a separate open item. No visibility change. Full Git history secret/signing/private-test-data/third-party review is still required before APK distribution.
5. **Audit documents:** the three original December 4 project documents have been located privately. They have not been imported into the public repository. Review their contents and publication scope before any copy; preserve their historical status and keep the current owner contract and [roadmap](ROADMAP.md) authoritative.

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

**Next assignment: finish Phase 0A.** Assigned role: Codex (engineering); Hazel (coordination/repo hygiene); Riven (independent requirements review). Status: **engineering patch integrated and test-only CI verified; Phase 0A remains open.** Codex's first engineering turn and authorized push are finished at [`f68d810`](https://github.com/flinswifey81-arch/Elsewhere/commit/f68d810dfb6a9e7710bb684f7c079c211dbb08a1). GitHub approval settings, legacy ref reconciliation, audit handoff, and Riven's independent review remain open. Work from the existing unified Test branch; inspect its latest head and current governing documents first. Resolve the outstanding Phase 0A items above, preserving unique work, recovery checkpoints, all previously agreed requirements and tests. Report exactly which blockers still require owner action, with specific instructions. Do not commence Phase 0B or Living Worlds until the cleanup exit gate is reviewed. No application feature implementation, new branch, APK, version reservation, production application merge, or paid model generation authorized by this handoff. Test-only verification must not produce an APK.

Hazel owns the active assignment/progress record and notification coordination; do not claim continuous monitoring or a Codex launch until it is actually configured or observed. Riven and Hazel should not independently patch application source. Codex returns exact commit and verification evidence for review. The owner does not need to write engineering prompts or manage the agent-to-agent workflow.

### Cloud-only reconciliation checkpoint (2026-12-05)

- Reviewed the 23 remote refs against unified Test `1178c0123d0676c33fc7d25ec8d58360f1886da7`. No additional ref is ready to retire. The Stage 1 memory tip `6e14bc73b0729355beed12840625c77c42a046d0` is an ancestor, but the Stage 2A workflow still names it as a PR base and filters for old feature branches. Reconcile that workflow on Test with its three existing non-packaging test selectors intact, then recheck ancestry and dependencies. Keep PR #58 and its redesign base, signed-recovery refs, and the independent Phone Lab.
- Read-only comparison found current source or fixtures for Continue, background reply ownership, terminal-stream handling, saved-reply warnings, and the image-import race. Before retiring associated refs, run the focused Continue/provider/notification/retained-owner/warning/image cases without packaging; verify current navigation, warning combinations and deterministic import callback order separately. Existing selector lists and source matches are not fresh test results.
- Stage 0's four benchmark fixtures, the Stage 1 Room isolation fixtures, and the NPC co-lead fixture are byte-identical at the pinned checkpoint. The encrypted v15 restore test body also matches. Preserve the divergent refs pending focused repeat JVM checks, current NPC attribution and Persona agency review, and recovery review. Preserve the signed Phone immersion reference; its recorded identity and checkpoint are not a new APK or signer verification.
- Shai requires cloud-only development. Hazel can steer the review task; no native cloud Codex session was started because its launch failed in the available environment before admission. Codex remains the sole engineering implementer; no replacement application or workflow changes were made. Repository environment protections and legacy dispatch eligibility remain unverified. No branch deletion, APK, paid request, or Phase 0B work.
