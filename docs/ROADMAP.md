# Elsewhere — Living Worlds roadmap

**Current priority:** Phase 0A cleanup first. This is the working sequence derived from the December 4 deep narrative and Megumin comparative audits, subject to the binding [owner development contract](OWNER_DEVELOPMENT_CONTRACT.md). It supersedes the dedicated-branch suggestion in the original proposed plan. Keep all other established requirements; no silent omissions, scope reduction or manual substitute. See [current state](CURRENT_STATE.md). No implementation or release approval is implied by this document.

| Phase | Scope | Exit gate |
| --- | --- | --- |
| 0A | Repository reconciliation, one Test branch, accurate docs and technical pre-build approval enforcement | No surprise builds; retired branches/PRs reconciled without losing unique work; blockers explicitly resolved |
| 0B | Protect signed Test 1039, reproduce and fix historical/derived-state risks, regression matrix, additive migration and backup checks | Branch/replay/cutoff correctness, data recoverability; no weakened tests |
| 1 | Native narrator-owned ensemble, reuse Scenario and NPC paths; persistent scene membership and relevant World cast | Magpie fixture: natural differentiated cast, no required Spotlight/pins, quiet NPC present after 30+ turns, no Persona takeover; live quality only with approved budget |
| 2 | Typed source-linked state changes, automatic memory capture, local historical retrieval, tiered memory, relationships and basic agendas/hidden plot | Important old facts/promise/relationship/secret survive long chat with no manual memory actions; 500/2,000/10,000 message fixtures, restart and source-mutation coverage |
| 3 | Persistent Campaign continuity across Episodes; optional recaps | Three Episodes and restart into fourth without manual summaries/sharing; private knowledge and sibling Campaign isolation preserved |
| 4 | Bidirectional narrative/Pulse/texting shared state; automatic observable event projection; actor-scoped texts | Award-show narrative → one Pulse refresh → relevant netizen/media reactions → public interactions affect later story when actor can know; private backstage/texts remain private |
| 5 | Optional independently routed worker, batched bounded jobs, cost/usage budget, dynamic context, tested loadouts and set-once configuration | Sustained multi-episode mobile play, zero routine administrative interventions, no hidden spend; compare actual measured costs/quality with explicit approval |

## Historical correctness regression matrix (before refactor)

All static risks must be reproduced before declaring a fix. Preserve selected variants, Wack, identity, source hashes, imports, backup and schema continuity.

| Finding | Regression |
| --- | --- |
| R1 — historical memory upper cutoff | A secret/relationship/event established at turn 100 must not leak when regenerating or continuing turn 20; exercise Character, Scenario and later episode paths |
| R2 — state projection order | An old location remains available when a newer change/clear lies after replay target; filter eligible revisions before picking latest |
| R3 — source edits | Editing/removing source outcome invalidates/rebuilds derived NPC state, summary, memories and public events; selected alternate and deletion also repair derived state |
| Pulse snapshot provenance | Edit/delete the originating post after Story capture; stale old snapshot cannot silently remain a current fact |
| Relevance before candidate limits | Relevant older linked-episode memory outside latest candidate cap remains eligible; no cross-Campaign or private leakage |
| FTS stability | Test local transcript index consistency on migration/rebuild and selected-source retrieval before model context use |

## Source review references

Elsewhere audit checkpoint [3a64efe](https://github.com/flinswifey81-arch/Elsewhere/commit/3a64efedf2461be5d968711e2b73e38d9c0f36b5). Findings N1–N4 (Character-anchor asymmetry, ephemeral presence/fixed cast selection, partial NPC automation, duplicated Scenario responsibilities); M1–M2 (manual capture, reader-only FTS); C1 (episode silo); P1–P2 (manual Pulse, asymmetric Phone); R1–R3 (replay/source mutation risks); B1 (cost ceiling); T1 (gameplay acceptance gap). These are not fixed by repository cleanup.

Megumin Suite V11.5 source checkpoint [215d15b](https://github.com/Arif-salah/Megumin-Suite/commit/215d15b6c8bf5baf70f0f9bd3f18ce66b9cd175d), KazumaONIISAN, CC BY-NC 4.0. Study neutral narration, persistent scene state, journal/projectors, differentiated NPCs, tiered memory, hidden truths, modular prompt assembly and optional worker batching; retain Elsewhere's stable identities and stronger scope/provenance policies. No upstream material imported yet. Before copying/adapting code/prompts, record license, upstream path/commit, changes, credit; no safety-bypass instructions, no commercial/public distribution authorization.

## Implementation constraints

Reuse local Room/provider/NPC/Scenario components when practical. A single story runtime projects scope, history and actor knowledge across Narrative, Pulse and Phone; validated incremental changes are source/revision-bound, never replace authored identity or destroy usable prose. Public event, rumor, post, private truth and individual observation are distinct. Routine automation is default; optional correction tools remain. Worker interface and cost controls designed early, additional paid calls off unless explicitly opted in under a bounded policy; no expensive fallback or auto retry without authorization. Preserve direct single-character and explicit Group/co-op modes, existing authored resources, JSON replacement, chats, variants, attachments, PDF/export, and Phone features. Defer unrelated expansion, advanced Notebook UI, image generation and broad beautification until core narrative acceptance; basic hidden plot and character agendas remain in phases 1–2. Do not cancel prior approved work by calling it deferred without the owner's decision.

Offline fixtures do not prove prose quality. Record intervention count, actual model behavior, costs and device acceptance separately. Each APK has an owner-approved pre-build rundown on exact source, including every missing requirement. Prior PR #58 checkboxes remain outstanding until reconciled against evidence.
