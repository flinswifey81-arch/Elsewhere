# Elsewhere — current engineering state

**Date:** 2026-12-05. **Phase:** 0A repository cleanup, before narrative implementation. **Integration branch:** `work/unified-test-stabilization-2026-12-02`. No second active development line. The [owner contract](OWNER_DEVELOPMENT_CONTRACT.md) controls requirements; this file is an evidence/continuation record, not build approval.

## Frozen baseline

- Last signed handoff recorded in [Persona Phone development progress](PERSONA_PHONE_DEVELOPMENT_PROGRESS.md): Test 1039, source `e514620526e4617971129ca4bdda0c2867c91820`, handoff record `3a64efedf2461be5d968711e2b73e38d9c0f36b5`. Package `com.aistudio.elsewhere.abwzy.test.lab`, certificate SHA-256 `b790bb5b4b4b2af11ce0084285cbd7683c59df1d4692cd471e1256a2d2ae6896`. Signed source/CI/artifact evidence is historical; actual installed Pixel version and in-place device acceptance remain unverified here.
- Version reservation file remains 1039. No next version reserved.
- Main at `24f3815ab0fb1da15d31b1db1e9e3c05ce199d8f` is unchanged. No app source, schema, signer, or package configuration changes in cleanup.
- Owner contract and Test branch lifecycle integrated at `205779e47e3bb53faf8cb1a4f262dca7cef7b917`.

## Completed in Phase 0A so far

- Closed superseded draft PRs [#55](https://github.com/flinswifey81-arch/Elsewhere/pull/55), [#56](https://github.com/flinswifey81-arch/Elsewhere/pull/56), [#57](https://github.com/flinswifey81-arch/Elsewhere/pull/57). Exact heads were verified ancestors of unified Test (0 commits ahead). Each closure records source integration, not main merge or gameplay acceptance. No branch pointer was directly deleted by this session. Subsequent readback showed the redundant Living Worlds pointer absent; its commit is preserved in Test history.
- Eight explicit APK-producing workflow definitions separated into test-only and approved manual packaging paths in `ba9f6b5f9c2adae6af44cf6962de6d1890dc32ea`. See [CI/APK policy](CI_APK_APPROVAL_POLICY.md). Retain test lists, artifact identity checks and version ledger. Guard blob verified and exercised locally with 10 synthetic checks; no Android build or Actions run.
- Current README and roadmap point at the owner contract. The previous plan's suggestion to create a dedicated refactor branch is superseded by the owner's reaffirmed single-Test integration rule.

## Remaining cleanup — do not call Phase 0A complete

1. **Packaging enforcement:** manual Test workflow registration on default branch is absent; local Gradle and legacy branch paths still need enforcement. Required owner-controlled approval mechanism is not established. No APK until resolved and pre-build rundown approved. Do not alter main or create an alternate package to evade the blocker.
2. **Branch pointers:** prior inventory identified 27 total refs; latest readback shows 26 and the redundant `work/living-worlds-2026-12-04` pointer is absent (cause not independently verified). Its commit is preserved in Test. Remaining recent ancestry-confirmed cleanup candidates, after checking fresh tips and open PR dependencies: `work/continuity-budget-2026-11-26`, `work/npc-portraits-natural-cast-2026-11-27`, `work/profile-json-greeting-edit-2026-11-27`. No branch-delete action available in the current GitHub connector; retain until an authorized operator with branch deletion capability can remove exact verified refs. Preserve `main`, unified Test, signed/recovery baselines, separate Phone Lab history and any unique divergent work until reviewed. Do not force-delete based on branch age. The remaining 15 divergent refs from the inventory require patch-by-patch disposition, not blind merge/deletion.
3. **PR #58:** remains the single open draft tracking unified Test, with unchecked historical stabilization and 15-prototype redesign requirements. Review each checkbox against actual code/evidence; carry unresolved requirements forward without marking them done. Older redesign branch remains referenced by it.
4. **Repository clutter:** review one-off root fix scripts, tracked historical `app/release/app-release.apk`, generated artifacts, stale workflow triggers, dependencies and documentation links. Preserve recovery materials and tests; verify usages/unique contents before removal. No repository visibility change. Full Git history secret/signing/private-test-data/third-party review is required before public release.
5. **Audit documents:** full December 4 audits and proposed Living Worlds plan exist in the project files; source-pinned findings and phase gates are summarized in [ROADMAP.md](ROADMAP.md). Copy the complete reviewed audit documents into repo if tooling permits; summaries are not replacements for detailed source evidence.

No release authorized, no paid calls, no APK produced. Next: finish cleanup and enforce approval path, then Phase 0B historical-correctness fixtures. Do not start the narrator refactor before this prerequisite is satisfied.

### Branch-retirement handoff (2026-12-05)

Readback: 26 branch refs. No branch was removed in this handoff. The previous Living Worlds ref is already absent and its commit is retained in Test. The following previously identified candidates are exact ancestors of unified Test `05d17aec07bcd357ebfaa9fdb65f8de4aa27158c` (zero unique commits). Neither end of the sole open draft, #58, uses any candidate; keep both of its refs.

| Candidate | Verified tip | Status |
| --- | --- | --- |
| `work/continuity-budget-2026-11-26` | `15d8ada64d4412794dfc6a299dd3f3de3359626c` | Redundant; still present |
| `work/npc-portraits-natural-cast-2026-11-27` | `247e6e76483f60d07e6dade641dc055ad93e12af` | Redundant; still present |
| `work/profile-json-greeting-edit-2026-11-27` | `1db9eeed329b49d2ee1aec4b4aeb94de16abfad6` | Redundant; still present |

GitHub connector has no ref-delete operation, and no authenticated branch-delete session was available for this handoff. An authorized operator should recheck the listed tips, ancestry, and PR dependencies immediately before deletion and read back afterward. No other refs, recovery points or unreconciled work are cleared for retirement here. No build, version reservation, or change to main. The owner confirmed existing Public repository visibility is intentional; this does not authorize distributing an APK or private data.
