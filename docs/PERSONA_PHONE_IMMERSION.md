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
- Added regression coverage: narrow screen launcher and callbacks; disabled Pulse; empty and populated recent widget; existing story-to-phone send and return; no extra model call; screenshot capture with real stored text. Compilation, CI results, APK signing and on-device visual acceptance still need verification.

## Subsequent phases (not implemented here)
1. Messages: quiet in-world UI, author tools in a separate contextual menu, unread state and pins grounded in stored events, optional contact aliases/portraits. Preserve stable identity and historical replay.
2. Music: optional per-world playlists, explicit user-selected provider links/local audio, optional Android media-session controls with separate consent and a provider-independent adapter. Do not treat device metadata as canon, silently request notification access, start music in the background without user action, or depend on unauthorized streaming integrations. Investigate Android Media3 and provider policies before implementing.
3. Optional Gallery, Notes and Calendar: persistent, persona-scoped fictional data; no access to real calendar or photo library without an explicit import action.
4. World Pulse: configurable app names, icons and layouts; preserve world-specific feed definitions and public knowledge controls.
5. Verify merge against the then-current consolidated Test branch and run the offline suite plus real device keyboard, navigation, appearance, storage, and backup checks.

No production release or merge is authorized by this document.
