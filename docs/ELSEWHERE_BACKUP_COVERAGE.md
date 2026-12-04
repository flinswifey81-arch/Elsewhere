# Elsewhere backup and definition coverage

Create an encrypted whole-app backup for a complete device transfer. Use a World archive to copy a selected World into a separate set of identities. Use JSON definitions to exchange authored resources. Read the review before applying either kind of archive.

| Data | Encrypted whole-app backup | Encrypted World archive | Standalone definition export | Device-local behavior |
| --- | --- | --- | --- | --- |
| Story messages, variants, attachments, drafts and memories | IMPLEMENTED | IMPLEMENTED for the selected scope, with IDs remapped | Definition formats omit history | Device acceptance of the new backup remains UNVERIFIED |
| Worlds, Campaigns, chapters, Scenario sessions and Lorebook links | IMPLEMENTED | IMPLEMENTED for the selected scope | World, Scenario and Lorebook JSON carry authored definitions | Scope and saved Scenario sessions stay tied to stable IDs |
| Persona Phone private texts and sent or received images | IMPLEMENTED, including dormant threads | IMPLEMENTED for selected Persona, contact and chapter scopes | Definition formats omit private messages | Historical vision eligibility stays scoped to the existing thread |
| Persona Gallery | IMPLEMENTED in Phone state v3, including photo IDs, independent JPEGs, albums, membership, favorites, timestamps and owner keys | Additive media remapping is deferred | No standalone format | Gallery copies stay independent of message images and wallpaper |
| Character Photo Banks | IMPLEMENTED in Phone state v3 for saved Characters, including labels, ordering, stable photo IDs and JPEGs | Additive media remapping is deferred | Character card JSON carries authored Character fields | Restoring a bank does not attach images to historical messages |
| Music | IMPLEMENTED in Phone state v3 for local and World track metadata and ordered playlists | Additive media remapping is deferred | No playlist export format | Audio stays in its original location. Use **Relink file** on an imported track to restore access |
| Contact aliases, pins and read positions | IMPLEMENTED. Phone state v2 and v3 preserve exact Story, Persona and contact keys | Device presentation preferences stay local to the original Stories | Definition formats omit receipt and read state | Missing read positions never create messages |
| Pulse platforms, accounts, events, posts, replies, likes and follows | IMPLEMENTED for saved World and playthrough snapshots | IMPLEMENTED for authorized copied scopes | Feed Pack JSON represents authored public definitions and optional original starter content | Runtime interactions and model settings have separate roles |
| API keys, signing material, document permissions and billable check-in opt-in | Excluded | Excluded | Excluded | Full replacement turns off automatic check-ins. Re-enable them from the affected conversation |

## Format and recovery

The encrypted archive container retains version 1. Older supported archives remain readable. Phone state v3 adds one media metadata object and individually checksummed JPEG entries for Gallery and Photo Banks. Phone state v1 and v2 lack this media section. Restoring either earlier version leaves the current Gallery, Photo Banks and Music libraries in place. A version 1 Phone state also retains local contact presentation preferences. Use Test 1037 or newer to read Phone state v3.

Gallery retains the existing hash of the exact Story and Persona IDs as its owner key. Photo Banks are scoped to saved Character IDs. Whole-app restore replaces media in its supported scopes and validates referenced assets, album membership, duplicate IDs, JPEG dimensions and archive limits before modifying the installation. The existing private rollback snapshot preserves same-installation Music source references. Exported backups contain neither those URI references nor the original audio files and grants.

There is one Room schema change in this assignment. Room 28→29 adds a receipt table for mixed definition and Feed Pack import recovery. It does not change existing app records. Phone, Photo Bank and Gallery storage formats on the device remain on their existing schemas.

## Test 1037 evidence

**AUTOMATED TESTED** in the consolidated gate for the signed-device candidate. Synthetic fixtures checked independent photos, retained albums and memberships, Photo Bank ownership and labels, Music track IDs and ordered playlists, explicit relinking, contact read positions, and scoped Pulse posts, replies, likes and follows. Fixtures also checked rejection of missing or duplicate media references, wrong passwords, corruption, cancellation rollback and legacy Phone state. The additive World history tests passed in the same gate. The owner accepted Test 1036. The signed Test 1037 device upgrade and restore remain **UNVERIFIED**. [Development progress and signing handoff](PERSONA_PHONE_DEVELOPMENT_PROGRESS.md)
