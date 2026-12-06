# Persona Phone immersion lab

This is the historical isolated immersion checkpoint. Its branch and packaging steps are recovery evidence. Current packaging follows the [CI/APK approval policy](CI_APK_APPROVAL_POLICY.md).

## Goal
Treat the phone as an in-world device owned by the selected Persona, not as a second Elsewhere dashboard. Preserve the existing narrative engine, stable IDs, model routing, private/public knowledge boundaries, and phone persistence.

## Isolated baseline
- Development branch: `work/persona-phone-immersion`.
- Base: `0a6dd0cc5d7059079cc35777bbe495a56f8eab6e` on `work/elsewhere-redesign-2026-11-27`. GitHub compare identified this as eight commits ahead of the synchronized Test 1031 checkpoint, including phone photo, double-text, and check-in work. Exact installed APK provenance has not been confirmed.
- Do not push to main, the consolidated Test branch, or Hoshizora. Merge only after owner review.

## Phase 1: launcher and navigation
- Wallpaper fills the launcher; app-specific sans-serif typography, localized date and device clock, compact exit control, scrollable app area, bottom dock.
- Existing Messages, World Pulse, and Settings routes remain real. The Pulse toggle still hides its icon. No decorative dead apps or invented unread badges.
- Recent conversation widget uses only the selected Persona's resolved inbox, shows the latest stored conversation, and opens that exact stable contact. No generation request is made by opening the widget.
- Contact list no longer presents NPC/story-character metadata to the Persona.
- This is a presentation change; no database migration, model prompts, story saves, or backup schema edits. Device time is not story time.

## Build and verification
- Run `bash qa/verify-elsewhere-test.sh` to execute the existing offline regression suite with the added launcher tests. No live providers are needed.
- The branch-specific Persona Phone Immersion Preview workflow runs that suite, records visual-review screenshots, and prepares a checked unsigned signing input. After preview succeeds, its independent signing job uses the same permanent Phone Lab certificate and uploads Elsewhere-Phone-Lab-APK. Manual dispatch remains a fallback; automatic signing itself requires CI acceptance.
- Opt in with `ELSEWHERE_PHONE_IMMERSION=1 ELSEWHERE_LAB_UNSIGNED=1 bash ./gradlew :app:assemblePhoneIntegration`. The separate application ID is `com.aistudio.elsewhere.abwzy.test.lab.immersion` and the intended launcher label is Elsewhere Phone Lab. Normal builds retain the previous Test package and label.
- The unsigned artifact is NOT installable. Use the owner-controlled test signer only after CI passes. Do not use production signing credentials or the ephemeral CI debug key.
- The isolated app does not share live data with the consolidated Test app. Its backup import source is explicitly the consolidated Test package for the preview build. Confirm actual import and restoration on a device before using a real backup; a reverse full backup import into Test is not assumed.
- Added regression coverage: narrow screen launcher and callbacks; disabled Pulse; empty and populated recent widget; existing story-to-phone send and return; no extra model call; screenshot capture with real stored text. Baseline source at b629b94a3446bfcc8f8620722900a5300a09a16d passed CI in [run 46340507876](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/46340507876). Subsequent signed builds were installed and accepted on the owner's Pixel.

## Phase 2: Local Music (CI passed; initial Pixel acceptance reported)

Owner decision: keep the player local-first; Apple MusicKit may be revisited later. The previous streaming-link/media-session bridge prototype compiled but its link editor UI regression timed out in run 46346713964. Its screen, tests and notification-listener registration are superseded by this local-only implementation; the prototype remains in Git history.

- Media3 ExoPlayer and MediaSessionService, pinned to 1.9.4. The app owns its own playback; no streaming SDK, notification-listener access, or audio library scanning. Playback is not synchronized to story events. Foreground media service handles playback when leaving the phone, plus audio focus and unplugged headphones. Standard Android media notification and Bluetooth transport are intended to work.
- System document picker selects audio files explicitly. Persist read-only content URI grants; don't copy, modify or delete originals. Metadata is read from file tags, with a filename fallback. The current track's embedded cover is decoded to a bounded UI image where supported. Missing or revoked files require reselection. Files from a document provider may be remotely hosted by that provider; no streaming catalog or network audio URL is implemented.
- Stable World ID (or standalone Story ID) separates libraries and named playlists. Create, rename, remove and reorder playlists/tracks; play a selected track, a playlist, or a shuffled queue. Reuse library tracks in playlists. Seek, skip, play/pause, shuffle toggle, repeat all/one/off, stop, and a compact launcher widget for the active World. Hiding Music does not delete the library or stop user-initiated playback. Other World playback continues unless explicitly replaced or stopped using Android controls.
- Local playback UI and its action boundary are separate from the service. The service accepts only this app's new playback queues of persisted content URIs. It uses a content-only data source; trusted system controllers can control playback but not insert new items. No model context, API calls or story mutations.
- Device-local settings, not part of manual archives. References to removed audio files are removed from the current library/playlist; persisted URI grants are retained so other playlists or an active queue do not break. Original files always remain intact. First iteration caps a World library at 1,000 referenced tracks, 32 playlists, and new file grants at 400 total app-wide (headroom below the OS limit). Folder import, grant cleanup/relinking UI, queue restoration after process death/reboot, custom cover editing and lossless-output verification remain follow-ups.
- Reference: [Media3 foreground playback](https://developer.android.com/media/media3/session/background-playback), [SAF document access](https://developer.android.com/training/data-storage/shared/documents-files), [Media3 release notes](https://developer.android.com/jetpack/androidx/releases/media3).
- Verify: offline model and Compose tests, existing Story Phone tests, unsigned preview build. Real-device acceptance: multi-select/import MP3 and FLAC, tags and artwork, playback queue/seek/shuffle/repeat, audio focus/headphones, background playback, missing files, isolation between worlds, and no notification-listener request. No release or merge before owner acceptance.

## Phase 3: Contacts and Messages (CI and initial Pixel acceptance passed)

- Separate Contacts launcher entry and Messages inbox; user-selected saved names and pins. The editor stores only presentation preferences keyed to the exact Story ID, Persona ID, and stable contact ID. Nicknames never replace canonical character identity, prompt content, or thread identifiers. Pins persist locally; Contacts can search original and saved names.
- A real unread-conversation indicator uses the last eligible contact message and its database chapter/sequence position, not device time. Opening a conversation marks its loaded current history read; while the conversation is active/resumed, new loaded replies advance the watermark. The launcher badge counts conversations, not individual messages. Existing latest incoming messages with no read marker are initially considered unread. Markers and nicknames are device-local, not in current encrypted archives; imported histories may need read-state refinement. There are no new OS notifications, simulated messages, or extra generation calls.
- Messages has one conversation-options menu for Contact details, Select texts, Check-ins, and Context Inspector. Per-message edit, delete, regeneration, historical inspection, Add to Story, photo and generation paths retain their existing semantics.
- Pixel acceptance of the first signed local Music build was owner-reported successful. Screenshots exposed a false error on successful playback: the nullable success result was accidentally handled as a missing world. The new callback distinguishes those cases. Import feedback now differentiates new library tracks from playlist membership. Keep the local playback controller attached across Phone subpages when a library exists; recheck the launcher widget on device. No playback engine or file format change.
- Tests cover saved-name and pin persistence/isolation, stored-order unread policy, exact thread/chapter position lookups, separate Contacts navigation, nickname not leaking into provider requests, and Context Inspector access through the new menu. Verify against the full offline suite before signing.

## Phase 4: Gallery (implementation awaiting CI and device acceptance)

- Gallery is a separate launcher app. A system photo picker imports explicitly selected images, normalized with the existing metadata-free, 256 KB Phone JPEG contract (up to 960 pixels per edge). Nothing scans the real camera roll or offers the contents to the model. The Gallery database is device-local in no-backup storage, scoped by stable Story and Persona IDs.
- Camera roll holds independent saved copies. A single photo may belong to multiple named albums and be marked a favorite; identical normalized bytes reuse the existing copy. Delete a photo only from the camera roll; delete an album without deleting photos or messages. Initial limits: 240 saved photos per phone, 1,200 across the installation, 32 albums per phone, 20 images per picker batch. The existing normalizer limits individual source files to 8 MB.
- Sent and Received show up to the 100 most recent stored message attachments in each direction across the exact contacts and chapter window resolved by StoryPhoneActions. Metadata-only listing and lazy bounded thumbnail reads preserve historical boundaries. These are not auto-imported into the roll; save a separate copy from Gallery or a message's image viewer.
- Set a photo as the selected Persona's existing wallpaper using an independent copy; wallpaper settings remain persona-wide as before. Share in Messages selects a real contact and attaches the selected photo to an unsent draft, using the same composer and vision contract. No generation is initiated by browsing, importing, favoriting, saving, selecting a contact, or choosing wallpaper.
- Archive integration, lifecycle cleanup for deleted Stories, high-resolution originals, album renaming, paginated historical attachment browsing and custom contact portraits remain follow-up work. The Gallery is not an external photo backup. Avoid relying on it as the sole copy of important pictures.
- Regressions cover owner scope, duplicate copies, multiple storage operations, album boundaries, independent wallpaper and device original, visible sent/received metadata, and launcher navigation. Run the complete preview suite before accepting a new signed build.

## Subsequent phases (not implemented here)
1. Messages follow-up: custom contact portraits and conversation wallpapers; exact unread-message counts if needed, read-state archive lifecycle and device testing; group chats require a separately designed identity/context contract.
2. Music follow-up: real-device compatibility, folder import, reusable catalog and grant cleanup, explicit resume after process death, portable playlist backup/import, and full-screen Now Playing. Apple MusicKit only if the owner revisits the option and its terms permit the integration.
3. Gallery follow-up: custom contact portraits, album rename, archive integration and larger/paginated libraries. Notes and Calendar: persistent, persona-scoped fictional data; no access to the real calendar without explicit import.
4. World Pulse: configurable app names, icons and layouts; preserve world-specific feed definitions and public knowledge controls.
5. Verify merge against the then-current consolidated Test branch and run the offline suite plus real device keyboard, navigation, appearance, storage, and backup checks.

No production release or merge is authorized by this document.
