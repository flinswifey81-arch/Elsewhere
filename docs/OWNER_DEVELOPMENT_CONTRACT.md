# Elsewhere — Owner development contract
**Adopted:** December 4, 2026. **Status:** binding owner requirements for subsequent Elsewhere work; not a claim of implementation. **Baseline:** signed Test 1039 development checkpoint `3a64efedf2461be5d968711e2b73e38d9c0f36b5`.

## 1. Product mandate

Elsewhere is primarily a personal, native Android, local-first, noncommercial storytelling application, with possible private APK sharing with friends. Commercial distribution is not the current goal. Eventual public source availability is a possibility, not authorization to publish the repository or user data.

The owner's standard is **configure once, play, intervene only when something goes wrong**. The player controls their Persona; Elsewhere portrays the world and its inhabitants. Preserve Persona agency. The player must not become the casting director, memory administrator, continuity editor, or social-feed operator in order to play normally.

Required gameplay:
- Autonomous, coherent ensemble narrative: scene-driven participation, distinct characterization, independent motives, silence, interruptions, disagreement, NPC-to-NPC interaction, and meaningful consequences. No forced speaking rotation, universal emotional validation, obligatory primary-Character bookends, or compulsory Spotlight/pinning. Optional manual controls remain available by choice.
- Persistent living state: durable NPC identity, scene presence, relationships, beliefs, knowledge, motives, unresolved plot threads and consequential developments. Automatic source-linked memory capture and relevant retrieval; editing is corrective, not a prerequisite to recall. Hidden narrative developments must not override the Persona.
- Automatic episode continuity within the same Campaign. A recap is for reading/editing, not required input for remembering previous episodes. Independent Campaigns stay isolated; shared World canon remains user-approved.
- Bidirectional World Pulse, inspired by Status AI: when public narrative events occur, refreshing Pulse can naturally generate appropriate public reactions without manually writing/selecting the event or approving every routine post. Public social activity and private texting have subsequent narrative consequences. Preserve distinctions between events, rumors, observation, actual individual knowledge and private communications. No indiscriminate disclosure of private content.
- Native mobile independence: no need for the owner's laptop or a SillyTavern server to run. Preserve existing usable modes and data. The infrastructure must support the desired experience, not substitute configuration work for it.

Megumin Suite V11.5 is a formal engineering reference; Status AI is a gameplay reference. Study, benchmark, and reuse existing Elsewhere components where appropriate. Do not claim copied features are implemented or automatically superior. Any adaptation of Megumin material must comply with its CC BY-NC 4.0 license, record upstream commit/path, author credit, license link and modifications; distinguish original and adapted material. Do not imply endorsement. Do not publish Elsewhere without explicit owner authorization and a credential, signing-key, personal-data and third-party-license review.

## 2. Change control — no silent compromises

The owner approves product intent and material changes. Routine implementation decisions that preserve the agreed behavior may be delegated; the owner need not micromanage technical work.

When a technical blocker would require reducing, deferring, substituting, or materially altering an agreed requirement, or changing material costs, architecture/data safety, distribution, or behavior:
1. Stop that affected work before committing to the compromise.
2. Explain the blocker, what was tried and the evidence; distinguish known facts from hypotheses.
3. Explain exactly what would change for the player, including lost behavior, new manual steps, data/compatibility and cost impacts.
4. Give alternatives (including solving it another way or explicitly deferring it) and a recommendation with reasons.
5. Obtain the owner's explicit approval of the proposed deviation, record it in the relevant plan/decision log, and update acceptance criteria only as authorized. Continue unaffected work if appropriate.

Silence is not approval. Difficulty, budget pressure, passing tests, a partial implementation, or permission to develop is not permission to reduce scope. A newly requested idea discovered during play is normal iteration; it is not permission to omit an already agreed requirement. Do not silently change a default into an optional/manual workflow.

## 3. Mandatory PRE-BUILD approval gate

**Before ANY APK-producing build is started, the owner receives and explicitly approves a candidate-specific rundown.** This applies to local and CI paths, signed and unsigned, test/sandbox/debug and release, including workflows which implicitly assemble disposable QA APKs. No exception is implied by the artifact being temporary. Test/compile-only work may proceed within the approved scope without this gate if it does not package an APK. If APK-dependent validation is needed, identify it in the rundown and request approval for that named build/test scope before running it.

The rundown must include all of the following:
- Proposed branch, exact source commit, previous signed baseline and intended package/version/signing identity; distinguish proposed values from verified artifact values.
- Agreed scope, new functionality and what it does in ordinary gameplay, and changes to existing functionality/defaults.
- A requirement-by-requirement status: implemented, incomplete, deferred, blocked or out of scope; explicitly identify every agreed requirement not delivered in this candidate and why.
- All proposed or previously approved compromises, their user-visible consequences and the owner decisions authorizing them. Do not hide them in technical logs.
- Known bugs, limitations, and unverified behavior. Identify feature gaps before the player discovers them in an error message.
- Exact-head test results (commands/suites, passed/failed/skipped counts and reasons where available); distinguish offline/fixture tests, actual model quality, and on-device verification. Identify APK-dependent tests still pending and any known failures. Never fabricate test evidence.
- Data compatibility, migrations, rollback/backup and identity verification plan; paid API/cost implications and approvals.
- Explicit question for owner approval to build the identified candidate and any named package-producing QA tasks.

Approval must come from the owner after the rundown, identify the candidate and allowed packaging scope, and be recorded with its date/source and exact commit. An agent may document actual owner approval but may not invent it or approve its own work. Approval of a prior build, plan, implementation, CI run, signature, or APK handoff does not authorize a new build. If the source changes or material findings/scope/cost/data-safety conditions change after approval, present an updated rundown and obtain renewed approval before further packaging or delivery. Stop on failed gates; do not deliver a known incomplete build as complete.

No build is authorized by this document. It is a policy, not an approval receipt. Existing CI packaging paths must be inventoried and made to fail closed on missing candidate approval before the next APK build; do not dispatch an APK-producing workflow merely to test this policy. CI-only disposable APK verification is not an automatic exception. Until technical enforcement exists, every operator must observe the gate manually.

## 4. Evidence and release acceptance

A successful compile or green CI suite is not gameplay acceptance. Every handoff must distinguish implementation, automated verification, actual model testing, on-device/manual verification, and unverified work. Never weaken a test, invent a result, or revise a requirement merely to pass. Disclose blockers and decisions made without explicit owner guidance. No false completion or surprise APKs.

Minimum behavioral acceptance cases for the Living Worlds work, applicable when their corresponding phase is in scope:
- Natural ensemble scene: multiple NPCs with distinct goals, no compulsory speaker selection, no forced equal dialogue, no generic validation chorus. A quiet character remains physically present without repeated name mentions.
- Long-form continuity: consequential events, promises and relationships retained automatically; relevant historical context without manual memory capture. Three linked episodes lead into a fourth without a required user-written recap.
- Award-show scenario: an in-fiction public appearance leads to social reactions on Pulse refresh; participation influences later RP; a private text is known to its participants, not everyone.
- Hidden plot: foreshadowing and earned revelations without taking over the Persona.
- Branch and chronology integrity: regenerate/continue/variant selection/edit/delete/Wack and independent Campaigns do not leak stale, future, rejected or private state; preserve data and attachments through upgrade/rollback.
- Cost and mobile independence: predictable model/context use, no unauthorized extra calls, no dependence on a laptop-hosted server.
- End-to-end no-babysitting acceptance: ordinary play across multiple episodes and interfaces needs no administrative intervention. Manual overrides are optional.

Do not incur paid OpenRouter test calls without explicit informed owner approval of model, scope and cost ceiling. Future automated semantic extraction/worker calls require owner-approved opt-in and spending limits; no hidden expensive fallback. Keep private material appropriately scoped and preserve the existing Wack, provenance, signing/package and database migration contracts. Do not install, sign, merge to production or publish without the separate required approvals.

## 5. Session and handoff discipline

At the start of every development session, read the root AGENTS.md and this contract at the actual working branch; inspect the latest implementation plan, outstanding decisions and exact-head evidence before changing anything. Record accepted scope, approved deviations, completed and remaining requirements, tests and next step in repository documentation. Before changing a roadmap or gate, reconcile it with this contract; if it conflicts, stop and obtain the owner's decision. Do not rely on assistant chat history or a prior agent's optimistic completion report.

This contract governs all future Elsewhere development on branches carrying it. Older documentation remains useful for historical and technical context but cannot override the owner's current intent. Preserve this contract when carrying work into a new branch or merge. An agent cannot amend it on its own.

## 6. Repository lifecycle — existing owner instruction reaffirmed December 4, 2026

The owner previously required completed work to be merged into Test and cleaned up once handled. This is a standing requirement, not a new optional cleanup task.

- Use the existing unified Test integration branch (`work/unified-test-stabilization-2026-12-02` at adoption) as the single active integration line. Do not create another permanent development line for each milestone, audit, cleanup, feature, or agent.
- A short-lived topic branch is permitted only when technically needed to isolate work. Record its purpose, integration target and disposal condition before creating it. Do not create one merely because a new conversation or phase has started.
- When work is handled, reconcile and integrate its verified changes into Test; confirm the expected commits and functionality are contained there, resolve superseded draft PRs, and remove the temporary branch pointer after verifying no unique work will be lost. Preserve named recovery baselines and audit history; obtain the owner's decision before discarding unreconciled divergent work. If permission or tooling prevents cleanup, report the exact blocker and outstanding branch/PR rather than claiming cleanup complete.
- Do not leave branch cleanup as an optional future maintenance project. It is part of completing the work. Every handoff identifies any outstanding temporary branch and why it still exists.
- Preserve main and signed-release checkpoints. Integrating source into Test does NOT authorize an APK, signing, installation, or production merge. Automatic package-on-push paths must be separated/gated before normal development integration resumes. Do not bypass the pre-build gate to get a green check.
- The temporary Living Worlds branch created on December 4 is to be reconciled into Test and retired, not retained as a competing active line. Preserve the owner contract and its history during reconciliation.

## 7. Team roles and implementation ownership — owner-approved December 5, 2026

This division is binding for all Elsewhere work. It replaces the practice of multiple assistants independently implementing the same application. The owner approved this arrangement in conversation; it does not itself authorize a build, a new feature, or a release.

### Responsibilities

- **Owner / creative director:** defines the desired experience with Riven, approves the intended behavior before a new feature is assigned, decides material compromises and changes in scope, and gives final gameplay and APK approval. The owner is not expected to write technical prompts, prescribe implementation details, manage branches, chase task status or reconcile agent reports.
- **Riven / creative and product design:** collaborates with the owner on storytelling mechanics, UX, reference research and product intent; translates these into concrete behavior, architecture requirements, edge cases, preservation constraints and acceptance criteria. Riven independently reviews Codex's code and test evidence against the agreed experience, reports gaps and proposes corrections. Riven does not independently implement or patch application code while acting in this role; sends implementation findings back to Codex. May maintain product/specification documents in coordination with Hazel.
- **Hazel / project manager:** owns coordination, task handoffs, current-state records, progress/evidence tracking, repository hygiene, scope reconciliation, and verification that work follows this contract. Uses available scheduled/ongoing capabilities to monitor actual Codex task status and repository evidence and notify the owner about verified milestone completion, blockers and decisions requiring attention. Never represent unobserved progress or an unavailable monitoring capability as fact. Hazel may manage documentation, PRs and verified redundant refs within approved cleanup scope; does not independently implement application code or compete with Codex for source changes.
- **Codex / lead developer:** is the sole default application-code implementer. Owns technical implementation, debugging, migrations, integration, test additions and execution, and engineering fixes to build tooling under the agreed assignment. Reuses existing systems, preserves working behavior, and reports exact evidence and blockers. Codex does not independently change the product intent, acceptance criteria or approved scope to make implementation easier. Return a material tradeoff to the owner through Riven and Hazel before proceeding with it.

No agent may take over another role merely because an independent patch looks faster. A temporary exception to single implementation ownership requires explicit owner authorization and a recorded handoff, with the previous writer stopped. Repository coordination and independent review are not permission to edit application code.

### One assignment, one implementation owner

Hazel maintains the active assignment and its status in CURRENT_STATE.md, with links to any detailed approved specifications. Each assignment records its objective, acceptance criteria, in/out-of-scope behavior, required preservation and verification, source baseline/ref, implementation owner, outstanding approvals and dependencies. Codex checks the actual Test head before work and before integration. Riven and Hazel coordinate documentation edits, check current file revisions and do not overwrite another agent's updates. Do not start competing Codex assignments against the same application files; queue or explicitly reconcile dependent work. Preserve the single Test integration line and branch lifecycle in section 6.

### Handoff and review cycle

1. Owner and Riven establish the desired player experience. Riven translates it into a concrete specification: observable behavior, examples, defaults, automation/manual boundaries, edge cases, compatibility and acceptance tests. Hazel reconciles it with the current roadmap and outstanding requirements. Owner approves the interpretation; routine engineering details remain delegated.
2. Hazel records and hands the bounded assignment to Codex, referencing the approved specification, current Test ref and governing documents. Codex implements against those documents, reports any material blocker before compromising requirements, and performs approved non-APK verification. No surprise APK or paid model generation.
3. Codex returns the exact integrated commit, changed files, requirement-by-requirement status, test commands/results, skipped and pending checks, known limitations, compatibility/migrations, and proposed next steps. Hazel checks evidence, tracks unresolved items and verifies temporary branch/PR reconciliation; Riven reviews the implementation against the creative specification. Neither reviewer marks unmet requirements complete or silently writes a competing fix.
4. If review identifies a gap, Codex receives a bounded correction assignment. If a decision requires the owner, explain the impact and alternatives before asking; do not hand the owner an unexplained technical chore.
5. Before any APK-producing task, present the owner with the full candidate-specific rundown in section 3. Only explicit owner approval of that exact candidate and packaging scope permits the approved build procedure; the protected GitHub review and all other required safeguards still apply. Approval of the design, implementation, or this workflow is not APK approval.
6. The owner plays the approved build and gives feedback. New ideas discovered during play become future scoped assignments. Previously agreed but missing features remain defects or outstanding requirements, not new feature requests.

Status terms must distinguish planned, assigned, in progress, implemented, automated-tested, independently reviewed, owner-approved for build, packaged, and gameplay-accepted. Do not treat a task label or a green check as evidence for another stage. Only claim actual notifications, monitoring, assignment dispatch, review, or verification when the relevant action or evidence exists.

### First assignment under this arrangement

Phase 0A remains the prerequisite: Codex finishes the already agreed repository reconciliation and engineering enforcement work, Hazel manages the cleanup and evidence, and Riven reviews against the owner contract. Use the outstanding items in CURRENT_STATE.md and the CI/APK approval policy. Preserve all unique work, recovery checkpoints and test coverage; do not begin Living Worlds narrative implementation until Phase 0A's exit requirements are satisfied. No new branch, APK, version reservation, production application merge or paid call is authorized. Any additional owner decision must be requested with a plain-language explanation. This is the assignment definition, not evidence that Codex has been launched.
