# Persona Phone immersion lab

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
- The branch-specific Persona Phone Immersion Preview workflow runs that suite, records visual-review screenshots, and prepares a checked unsigned signing input.
- Opt in with `ELSEWHERE_PHONE_IMMERSION=1 ELSEWHERE_LAB_UNSIGNED=1 bash ./gradlew :app:assemblePhoneIntegration`. The separate application ID is `com.aistudio.elsewhere.abwzy.test.lab.immersion` and the intended launcher label is Elsewhere Phone Lab. Normal builds retain the previous Test package and label.
- The unsigned artifact is NOT installable. Use the owner-controlled test signer only after CI passes. Do not use production signing credentials or the ephemeral CI debug key.
- The isolated app does not share live data with the consolidated Test app. Its backup import source is explicitly the consolidated Test package for the preview build. Confirm actual import and restoration on a device before using a real backup; a reverse full backup import into Test is not assumed.
- Added regression coverage: narrow screen launcher and callbacks; disabled Pulse; empty and populated recent widget; existing story-to-phone send and return; no extra model call; screenshot capture with real stored text. Baseline source at b629b94a3446bfcc8f8620722900a5300a09a16d passed CI in [run 46340507876](https://github.com/flinswifey81-arch/Elsewhere/actions/runs/46340507876). APK signing and device acceptance remain outstanding.

## Phase 2: Music (implemented; pending new CI and device acceptance)

- Music has its own app icon, saved playlist library and an optional live Now Playing widget on the launcher. Add/edit/remove up to 24 named HTTPS playlist links. Open a link explicitly in Android's normal app/browser resolver. Removing a link never alters the playlist at its source.
- Playlist settings are device-local and keyed to the resolved World ID, so multiple campaigns in a World share its soundtrack. A standalone Story has its own synthetic World ID. The Settings switch hides Music for that scope without deleting playlists. Current manual archives intentionally do not include Music settings; no backup/schema migration or provider calls.
- Playback remains in the user's chosen music app, not in Elsewhere. It may continue when the Phone is closed. Android's active media sessions expose title/artist and supported play/pause/previous/next operations; availability depends on the player. No autoplay, shuffle, seeking, playlist browsing inside a streaming provider, or local audio player is implemented yet.
- Links work with no special access. For live controls, enable Android media controls, open Android notification access settings explicitly, grant the media listener if desired, start a track, return, and select the active source. The service has no notification-reading implementation and requests no delivered notification types. Notification access is a broad OS permission and can be revoked in Android settings. The bridge checks the grant and selected session token again on every command; only the selected source's metadata is shown. Refresh is foreground-only, on the visible launcher or Music screen. No metadata is persisted, sent to models, or written into narrative state.
- Official APIs: [MediaSessionManager](https://developer.android.com/reference/android/media/session/MediaSessionManager), [NotificationListenerService](https://developer.android.com/reference/android/service/notification/NotificationListenerService), [NotificationManager](https://developer.android.com/reference/android/app/NotificationManager), [ACTION_VIEW links](https://developer.android.com/training/package-visibility/use-cases). No proprietary streaming SDK or synchronization to story/game events.
- Added offline coverage: world isolation, URL validation, controls-disabled and permission-denied commands, supported-action masks, playlist add/open/remove UI, Music navigation from real Story, and screenshot capture. The actual device/provider acceptance test must confirm the sideloaded app can grant access, choose an active media session, send transport commands, handle revocation and paused/ended sessions, and leave the user's playback running when returning to RP.

## Subsequent phases (not implemented here)
1. Messages: quiet in-world UI, author tools in a separate contextual menu, unread state and pins grounded in stored events, optional contact aliases/portraits. Preserve stable identity and historical replay.
2. Music follow-up: actual-device player compatibility, real artwork where supplied, local audio playback via Media3 if desired, playlist backup/import, and refinement of the Now Playing widget. Do not depend on unauthorized streaming integrations.
3. Optional Gallery, Notes and Calendar: persistent, persona-scoped fictional data; no access to real calendar or photo library without an explicit import action.
4. World Pulse: configurable app names, icons and layouts; preserve world-specific feed definitions and public knowledge controls.
5. Verify merge against the then-current consolidated Test branch and run the offline suite plus real device keyboard, navigation, appearance, storage, and backup checks.

No production release or merge is authorized by this document.
