# Elsewhere — Persona Phone, Music, Texting & World Pulse

**Consolidated design decisions and implementation checkpoint — December 2, 2026**

This is the durable product handoff for Elsewhere's Persona Phone. It consolidates the owner's decisions across the original phone, texting, social-feed, redesign and immersion work. Read this before changing, reimplementing or integrating any of these features. Detailed implementation contracts remain in the linked documents and code. This is Elsewhere, not the single-character Riven 2.0 application.

## 1. Product direction and invariants

The Persona Phone is an **in-world device belonging to the active Persona**, not a second authoring dashboard or a simulated real-world account. It must work for original settings, fandoms, alternate universes, crossovers and different Persona identities.

- Preserve the literary Elsewhere identity outside the phone; inside the phone, use a credible, customizable device experience.
- Wallpaper, colors, light/dark appearance, profile pictures and other presentation preferences belong to the appropriate Persona or World. Display labels are not stable identity.
- Return to the same Story without losing its narrative position, draft or continuity.
- Keep management, authoring and debugging controls out of the ordinary immersive experience. No decorative apps that do nothing, fake unread badges, or invented delivery state.
- Preserve separate Character, Persona, Story, World, Campaign, contact, chapter and message identities. Do not merge scopes merely because names match.
- The phone's device clock is not evidence of fictional narrative time.
- Reuse existing provider, persistence, memory, context and import infrastructure. Keep networking and prompt construction outside Compose UI.
- No unnecessary model calls for browsing, settings, importing, music, photo organization or local state changes.
- No silent fallback, destructive migration, unreviewed overwrite, or leakage of one character's knowledge into another character's private/public view.
- All resources should ultimately be importable individually, together, or created manually with correct field mapping and identity preservation. Distinguish that target from today's supported import routes.

## 2. Verification checkpoint

Implementation baseline: [`c988e947a8b523129851113383d74578c781e082`](https://github.com/flinswifey81-arch/Elsewhere/commit/c988e947a8b523129851113383d74578c781e082), on `work/persona-phone-immersion`.

| Area | Status at checkpoint |
| --- | --- |
| Launcher / navigation | Implemented; offline CI passed; owner reported initial Pixel acceptance |
| Local Music | Implemented; offline CI passed; owner reported successful playback; follow-up compatibility tests still needed |
| Contacts / Messages redesign | Implemented; offline CI passed; owner reported successful installation and use |
| Recipient-aware Texting context | Implemented; offline coverage; live portrayal and historical cases still deserve acceptance testing |
| Double texts / check-ins | Implemented; offline coverage; background behavior needs device verification |
| Character Photo Bank / message attachments | Implemented with existing scoped vision and archive contracts |
| Gallery / camera roll | Implemented; latest CI passed; owner device acceptance not established |
| Automatic Phone Lab signing | Latest preview and separate signing jobs succeeded |
| World Pulse foundation | Implemented; account voice, scope and appearance refinements remain |
| Unified Test integration | Preview failed; not install-ready |

Evidence:
- [Contacts/Messages signed build, run 46815563442](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/46815563442), source `dd6af6e9129945ac3138bc9b2985d360f091fd78`.
- [Gallery and automatic signing, run 46817182263](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/46817182263), source `c988e947a8b523129851113383d74578c781e082`.
- [Signed Phone Lab APK artifact](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/46817182263/artifacts/15575125167) (verified unexpired at this checkpoint; Actions artifacts are temporary).
- [Unified Test preview, run 47028976570](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/47028976570), source `0ec2c4115b7e5410314c526fd455be52b187de1f`, failed while Robolectric fetched Maven dependency `org.robolectric:android-all-instrumented:14-robolectric-10818077-i7`. This establishes a dependency-fetch failure, not a demonstrated feature assertion regression. Other tests and assembly still need to pass after correction.

"Implemented" means code exists. CI passing is not proof of every live provider, Android background, audio or backup behavior. Do not describe these features as fully manually verified merely because the APK builds.

## 3. Launcher and appearance

**Decided:** make the device feel like a real customizable phone, with an actual launcher, icons, dock and individual apps. Different fictional Worlds may have different social apps and themes. Keep authoring controls in Settings or compact action menus.

**Implemented:**
- Wallpaper-filled launcher, localized date/device clock, app-specific sans-serif typography, compact exit, scrolling app area, and bottom dock.
- Working Messages, Contacts, Music, Gallery, World Pulse and Settings routes. Disabled Pulse is hidden.
- Recent conversation widget resolves the selected Persona's actual inbox and opens that stable contact without generating a reply.
- Active-World music widget and stored unread-conversation badge.
- Existing phone appearance preferences and wallpaper behavior; Gallery can create an independent wallpaper copy.

**Planned / brainstorming, not completed:**
- Fictional lock screen, swipe-to-unlock, independent lock-screen wallpaper and optional fictional PIN (not a security boundary).
- Notification shade, actual in-world Message/Pulse indicators and optional Story-overlay banners.
- Further world-configurable app icons, platform labels, appearance, and per-conversation customization.
- Notes and Calendar as fictional persistent Persona apps, not automatic access to the user's real calendar or notes.

## 4. Music

**Decided:** local-first audio player. A streaming bridge was explored and superseded. Apple MusicKit is deferred unless the owner explicitly revisits it and applicable terms support the integration.

### Implemented

- Android system document picker for explicitly selected audio; persist read-only content URI grants, no library scanning.
- Read tags and embedded artwork where supported, with filename fallback.
- Local libraries and named playlists isolated by stable World ID (standalone Story ID if no World exists).
- Create/rename/remove/reorder playlists and tracks; reuse a library track in multiple playlists.
- Play selected track or queue, play/pause, seek, skip, shuffle, repeat all/one/off and stop.
- Media3 ExoPlayer and MediaSessionService (1.9.4 at this checkpoint), foreground playback service, audio focus and unplugged-headphone handling; standard media notification and trusted controller integration.
- Compact launcher music widget, keeping the controller attached across phone subpages when needed.
- Fixed the earlier false failure message after successful playback; distinguish import of new library tracks from playlist membership.

### Boundaries and remaining acceptance

- Do not copy, alter or delete source audio. Removal affects library/playlist references, not original files.
- Only the app supplies new playback queues from persisted content URIs. System media controllers may control playback, not insert arbitrary items.
- Music playback has no model context, API charge, or Story mutation. It is not automatically synchronized with fictional events.
- Hiding Music neither deletes a library nor automatically stops user-started playback. Playback can continue while leaving the phone; opening another World does not implicitly replace the active queue.
- First iteration limits: 1,000 referenced tracks per World, 32 playlists, 400 new persisted grants app-wide.
- Device tests still needed for MP3/FLAC variants, tags, artwork, Bluetooth, headphones/audio focus, revoked grants and background playback.
- Outstanding: full-screen Now Playing, folder import, missing-file relinking and grant cleanup, custom covers, portable playlist/library backup, explicit queue resume after process death/reboot, and lossless-output verification.

See [Persona Phone immersion implementation](PERSONA_PHONE_IMMERSION.md), Phase 2.

## 5. Contacts and Messages

### Implemented experience

- Separate Contacts app and Messages inbox; stable one-to-one contact threads.
- Saved names, pinned contacts, search by original/saved name, conversation header, rounded bubbles, timestamps/delivery state, local typing indicator and existing draft/history controls.
- Nicknames and pins are presentation preferences scoped by exact Story ID, Persona ID and stable contact ID. A saved nickname never alters a canonical name, portrayal, thread identity or model prompt.
- Real unread-conversation badge counts eligible conversations, not individual messages. Read watermark uses database chapter/sequence position instead of device time. Opening a thread marks loaded current history read; a visible active thread advances the watermark as replies load.
- Contact details, Select texts, Check-ins and Context Inspector live in the conversation options menu rather than the immersive conversation itself.
- Contact portraits and conversation wallpapers are private, independent copies. Groups have their own stable owner, appearance, history, drafts and unread state. A membership change does not replay older messages; explicitly share one earlier message with a selected member if appropriate. Each request uses one participant’s eligible knowledge, never an omniscient group prompt.

### Texting portrayal

- Fresh Texting uses the **Story's configured model and routing**. A distinct per-thread model override is a possible future extension, not part of the verified contract.
- Character → Voice & Personality → **How to text** stores character-specific texting habits, including length, punctuation, slang, emojis and double texting.
- Import aliases: `how_to_text`, `texting_style`, `texting_instructions` at supported card locations. A Character-backed Scenario NPC may inherit the field.
- Send the field in a dedicated fresh Texting section; never turn it into general Story narrator instructions.
- No stage directions, narrator prose, invented Persona speech, thoughts or decisions. Three-dot typing bubble is local UI only.
- Strip exact model-authored opening typing cues or exact message headings as specified; do not rewrite ordinary text or historical/user-edited messages. An all-cue reply is incomplete.
- Double text: one provider request; reserved separator yields two individual stored bubbles, atomically committed. A photo attaches to the first bubble. No extra paid model call or invented Persona prompt.

### Recipient-aware context (critical fix)

A single text request must assemble the selected contact's appropriate portrayal, active Persona, pair-specific relationship, eligible Story memory, attributable scene evidence, public World context, and relevant private thread history.

Eligibility precedes relevance ranking:
- Character/NPC identity and relevant relationships stay stable.
- Scene evidence needs eligible speaker/Persona attribution, selected variant, and correct ordering after Wack.
- Story Memory respects owner, variant, lifecycle, branch, Wack, knowledge, chapter and explicit share gates. Pair-specific promises/relationship changes require the actual pair.
- World summaries, explicit Scenario public descriptions and active eligible Lorebook entries tagged `phone-public` may provide reader-known context. Active lore is not automatically public.
- Exclude author notes, general knowledge maps, another character's private thread or internal monologue, private beliefs/secrets, storyteller-only summaries, unapproved shares and arbitrary narrator prose.
- Historical Retry/Regenerate/Continue must not inject current edited cards or facts retroactively. Without a verified historical snapshot, restrict to eligible historical private-thread evidence.
- Context Inspector previews the same assembled/fitted request locally, with cached model window and 2,048-token output reserve. Generation Details reports actual provider metadata/usage/cost where available.
- Do not run a second generation, recap or extraction call just for Texting.

### Actions

Keep existing edit, delete, copy, selection, retry, regenerate, continue, Generation Details, Context Inspector, photo attachment and **Add to Story** paths. Regeneration and historical Continue have narrower support for double-text and initiated messages than ordinary single-bubble replies with a source Persona message. Never imply unsupported action parity.

Add to Story is explicit, reviewed text-only saving with provenance and existing memory/lore eligibility. It does not publish private texts to Pulse or automatically carry image bytes into the Story.

### Contact check-ins

Implemented:
- Per-contact, per-Persona, per-Story opt-in.
- Manual **Let them text first**, no fabricated user message.
- Android background check-in after at least four hours of inactivity, no more than once per day for the chat.
- No check-in if a Persona message needs a reply or a previous check-in is unanswered.
- No automatic retries; turning off blocks new attempts and prevents an in-flight reply from being saved.
- Uses selected Story model; opt-in stays device-local and is not restored from archives.
- Android controls scheduling/connectivity; no exact delivery promises and no OS notification currently.

See [Texting context contract](TEXTING_CONTEXT.md) and [Phone immersion Phase 3](PERSONA_PHONE_IMMERSION.md).

## 6. Photo Banks, message attachments and Gallery

### Separate three kinds of photo data

1. **Character Photo Bank:** manually curated images for one exact Character, device-local until sent.
2. **Message attachments:** independent saved copies tied to the exact private thread/chapter.
3. **Persona Gallery:** private in-world camera roll with independent copies and organizational state.

Do not conflate these or assume access to the user's real camera roll.

**Character Photo Bank and attachment behavior:**
- Explicit picker selection for one outgoing image and optional caption. Draft attachment is local until explicit Send/Retry/Regenerate.
- Send pixels to the Story model only if image input support is confirmed by the loaded catalog. Otherwise preserve the photo and caption locally, and tell the model that image content is unavailable. No extra vision-description call or resend of old unrelated attachments.
- Fresh text can include eligible Photo Bank labels, not the entire image bank. Model may select one valid listed photo or none. Resolve only within that request's bank; invalid/multiple/omitted selection attaches nothing. Historical replies cannot access today's bank.
- Use metadata-free bounded JPEG copies. Removing a bank entry cannot erase images already sent. Eligible sent photos have existing encrypted archive support within size limits.
- No generated selfies or automatic photo downloads in this feature. Do not import Riven-specific LoRA/voice behavior into Elsewhere.

### Gallery implementation (Phase 4)

- Separate launcher app, Camera Roll, Albums, favorites, Sent and Received.
- Import explicitly selected photos from system picker; independent normalized copies, deduplicate identical normalized bytes.
- Same photo may belong to multiple albums; deleting an album does not delete photos; deleting a gallery copy does not delete message attachments or source files.
- Scope camera roll by exact stable Story and Persona. Sent/Received respect exact eligible contacts and chapter windows; list bounded metadata and load thumbnails lazily.
- Save a separate gallery copy of a message image; use a gallery image as a separate Persona wallpaper copy; select a real contact and attach a photo to an **unsent** draft with the existing composer/vision contract.
- No model calls when browsing, importing, saving, favoriting, arranging albums, choosing wallpaper or preparing attachments.

| Current bound | Value |
| --- | --- |
| Saved photos per Story/Persona phone | 240 |
| Saved photos across installation | 1,200 |
| Albums per phone | 32 |
| Photos per picker batch | 20 |
| Source file size | 8 MB maximum |
| Normalized JPEG | 256 KB maximum, up to 960 px per edge |
| Sent/Received browsing | 100 most recent attachments in each direction |

**Outstanding:** standalone Gallery archive/restore integration, Story deletion lifecycle cleanup, larger/high-resolution originals, album renaming, historical paging and custom contact portraits. Current camera roll is local no-backup storage, not the sole safe copy of important pictures. Gallery CI passed; no owner acceptance established at this checkpoint.

## 7. World Pulse / Social Media

**Decided:** World Pulse is a reusable underlying fictional-social engine, not a compulsory in-world brand. HeroConnect (MHA) and Encore (idol AU) are example configurations only. Other Worlds, including Fast & Furious, Phantom Thieves, Avengers, Modern Genshin and original settings, must be able to author their own networks.

### Feed Packs and implemented interaction

- Versioned public-only Feed Pack import (`elsewhere.world-pulse.feed-pack`, v1) with platforms, stable IDs, handles, display names, roles, optional public bios and voice, public events and starter posts/replies.
- Supported styles: timeline, photo_feed, bulletin, forum. A style identifier does not imply every specialized layout or photo posting feature is finished.
- Persona posts/replies, likes, follow/unfollow, generated public reactions and unconfirmed rumors.
- Existing editing/deletion, generation details, regenerate/continue and reviewed Add to Story paths, with the eligibility restrictions of those actions.
- For You, Following and Trending. Following filters stored followed accounts; Trending ranks visible interactions (stored likes/replies), not invented engagement or extra model calls.
- Review and commit imported data and generated batches only after validation. Keep public state distinct from private texts.
- Platform/account IDs remain stable; imported display names and handles cannot silently break existing references.

### Independent generation configuration

The design deliberately separates social generation from expensive narrative generation while reusing the provider infrastructure and locally protected key.

| Area | Current contract |
| --- | --- |
| Story | Selected Story model and routing |
| Texting | Existing Story model/routing; possible per-thread override is not yet established |
| Pulse | Independent explicit Pulse model, no silent fallback to another model |
| Music / local Gallery | No model |

Pulse model selector is implemented. Full independent endpoint, sampling, inheritance and routing parity is a follow-up, not a verified capability. Preview limits generation to approved public events and eligible supplied accounts, validates the JSON response and saves nothing from a malformed/incomplete batch. No fake confirmations.

### Privacy and continuity

- Only deliberately public Story events and eligible public accounts may be used to generate public reactions. Private texts, narrator-only information, personal secrets, author notes and unapproved private Story material never become public implicitly.
- Treat rumors as unconfirmed, not a route to create official canon.
- Do not automatically infer real-world or fictional location/time from the device clock.
- Preserve provenance and explicit public sharing choices when saving Pulse content back to Story.

### Outstanding Pulse work

- **Account voice fidelity:** the import schema supports `publicBio` and `voice`, but the audited reaction payload currently supplies primarily account ID and name. Wire eligible authored public identity/voice into that generation context; don't just add a settings field.
- Configurable per-World platform labels, icons, branding, layout and full media/photo-oriented behavior.
- Verify World/Campaign/Story scope and event provenance during import, transfer and chronological replay.
- Improve Feed Pack creation/manual authoring, combined import/replacement support and archive coverage.
- In-world notification indicators and Story banners based on actual persisted feed activity.
- Test separate model choice, unavailable model behavior, explicit event visibility and account identity after integration.

Implementation references:
- [Pulse Feed Pack validator](../phone-core/src/main/kotlin/com/example/phonelab/PulseFeedPack.kt)
- [Pulse reply engine](../app/src/main/java/com/example/phone/PulseReplyEngine.kt)
- [Pulse feed views](../app/src/main/java/com/example/phone/PulseFeedViews.kt)
- [Story Phone actions](../app/src/main/java/com/example/phone/StoryPhoneActions.kt)

## 8. Import, export and persistence

**Owner's requirement:** import separately, import together, or enter manually; map every supported field and reference correctly. Import should be usable rather than forcing manual re-entry. Do not overwrite same-ID entities silently.

The current combined resource importer supports:
- Character
- Persona
- Lorebook
- NPC Library bank
- Scenario
- World Definition

Use actual validators and rollback preview, explicit replacement review where supported, transactional commit, collision checks and reference remapping. Embedded World resources keep normal World import scoping/copy semantics. Scenario template replacement must not rewrite existing playthroughs.

Current combined-import limits are 32 files/resources, 2 MB per file, 8 MB total. Images, credentials/settings, complete chat history and encrypted archives are not part of this definition importer. Pulse Feed Packs currently have their own World/playthrough-specific import path; they are **not** currently a seventh supported combined-import resource.

See [Combined import contract](ELSEWHERE_COMBINED_IMPORT.md).

### Backup matrix

| Data | Current portable coverage |
| --- | --- |
| Story conversations | Existing supported archive paths |
| Private texts | Existing supported archive paths |
| Eligible sent/received message photos | Existing archive support within bounds |
| Pulse state | Existing archive support; scope, restore and transfer acceptance required |
| Unsent Character Photo Banks | Device-local |
| Music libraries/playlists and audio grants | Device-local |
| Standalone Gallery camera roll/albums | Device-local, no-backup storage |
| Saved contact names/pins | Device-local |
| Read-state markers | Device-local |
| Check-in opt-in | Intentionally device-local |

Portable archives must not export API keys, signing material, grants that cannot survive transfer, or implicitly enable billable background activity. Review which presentation/content state should follow the user to another device versus which permissions should require renewed consent.

## 9. Next work — preserve and integrate rather than rebuild

Recommended ordering (not a claim that these are implemented):

1. Stabilize consolidated Elsewhere Test: resolve the Robolectric dependency failure and rerun the existing offline suite, compare feature behavior against Phone Lab, preserve local data and migrations, then device-test and sign the correct Test package.
2. Accept the Gallery/auto-signed Phone Lab build on device. Verify navigation, camera roll, album/favorites, sent/received filters, wallpaper copies, draft attachments and independent history.
3. Finish recipient/public context gaps (particularly Pulse account voice and scope) and correct import mapping/replacement errors.
4. Complete intentional portable data coverage and restore tests for Gallery, Photo Banks, Music references/playlists, contact presentation/read-state, and Pulse. Keep billable permissions local.
5. Add custom contact portraits and per-thread wallpapers; enhance music and photo management without rewriting their existing engines.
6. The separate lock screen, notification center, Story banners, private Notes and fictional Calendar are part of the Phone completion phase. See the development progress log for exact automated evidence and remaining physical checks.
7. Expand configurable Pulse branding, layouts and media formats; build out world-specific platform authoring and import.

The working phone, Music, Contacts, Texting, Photo Bank, Gallery and Pulse foundations must not be discarded and rewritten simply because they are moving into a unified build.

## 10. Branches, packaging, signing and ownership

The branch and signing details in this section describe the original immersion checkpoint. Use the [CI/APK approval policy](CI_APK_APPROVAL_POLICY.md) for current packaging.

| Branch | Role at checkpoint |
| --- | --- |
| `main` | Existing protected baseline; no release/merge authorized here |
| `work/elsewhere-redesign-2026-11-27` | Hazel's redesign foundation, base of the isolated immersion work |
| `work/persona-phone-immersion` | Working isolated Phone Lab |
| `work/unified-test-stabilization-2026-12-02` | Separate consolidated Test integration effort; failed preview at checkpoint |

Phone Lab package: `com.aistudio.elsewhere.abwzy.test.lab.immersion`; launcher label Elsewhere Phone Lab. Separate local database and application identity from ordinary Elsewhere Test. Do not assume a reverse archive import or shared live data.

The permanent Phone Lab certificate is pinned. The isolated signing job signs the same successful preview's verified unsigned input; the manual dispatch fallback remains available. Never use the production signing key, publish private signing material, generate a replacement key casually, or tell the owner to uninstall their existing app to fix a signature mismatch.

Build/regression entrypoint: `bash qa/verify-elsewhere-test.sh`. See [Phone Lab signing](PHONE_LAB_SIGNING.md) and [immersion implementation and acceptance](PERSONA_PHONE_IMMERSION.md). A signed artifact is not proof of complete runtime acceptance.

Keep this README linked when the Phone Lab work is integrated, and update its checkpoint with evidence rather than changing historical decisions by implication. No production merge, release, feature rewrite, or new data migration is authorized by this consolidation.

---

### Related source documents

- [Persona Phone immersion phases](PERSONA_PHONE_IMMERSION.md)
- [Texting context, Photos, double texts and check-ins](TEXTING_CONTEXT.md)
- [Combined resource import](ELSEWHERE_COMBINED_IMPORT.md)
- [Phone Lab signing](PHONE_LAB_SIGNING.md)
- [Repository development rules](../AGENTS.md)

This document consolidates the December 2 conversation and the audited repository contracts. Decisions labeled planned are not release promises. Where there is a mismatch, inspect the actual code, preserve the owner's intended behavior, and record the discrepancy explicitly.


### Persona Phone completion phase

- **Messages:** Select the Persona, open Messages or Contacts, and choose **New group** using eligible actors in this Story. Choose one reply speaker for a send or send without generation. Opening the group, inspecting context, browsing history, or sharing a saved older message within the fictional group does not call a provider. Group-to-Story is only a text copy you explicitly review.
- **Notifications:** The optional Phone lock screen is not an Android lock. Swipe or use the accessible unlock button. Choose an independent wallpaper and a preview privacy level in Phone Settings. The center lists recent eligible saved activity with read, dismiss, clear, and open controls. Story banners are opt-in.
- **Notes and Calendar:** Notes are private. Calendar uses fictional time set in Calendar when the Story does not provide it. It never reads the device calendar or treats the lock-screen clock as Story time. A local reminder depends on the explicitly known fictional time.
- **Pulse:** A platform can retain its identity, accounts, posts, and public history through supported branding and Feed Pack revisions. Attach photos only by deliberately publishing them. Generation, endpoint and budget controls stay separate from Story, using the same protected connection.
- **Music:** Playback remains local. Add supported folders through Android’s file picker, edit playlist covers, and relink missing originals. Portable metadata deliberately excludes audio, storage permission grants and device playback checkpoints.
- **Portability:** Full encrypted Phone v5 supports groups, organizer and notification state, without exporting paid check-in consent. Additive World Phone v3 supports selected conversation appearance and portable World Music while older archives remain readable. See [backup coverage](ELSEWHERE_BACKUP_COVERAGE.md) and [development progress](PERSONA_PHONE_DEVELOPMENT_PROGRESS.md) for limits and verification status.
