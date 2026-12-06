# Import resource definitions together

In the unified Elsewhere test build, open **Settings → Data management → Import resources together**. Choose one or more JSON files, or paste a resource definition or bundle. Standalone resource screens still support their existing workflows, including manual creation and their own explicit replacement choices.

Combined import accepts Character, Persona, Lorebook, NPC Library bank, Scenario, World Definition and World Pulse Feed Pack definitions. Preview uses the resource validators and a Room transaction that rolls back. **Import all** rechecks the batch. A recovery receipt links the Room commit to the staged Pulse snapshot so that a failed or interrupted import does not keep only part of a bundle.

If a Character, Persona, Lorebook or Scenario ID already exists, review the old and incoming names and explicitly select each replacement. To keep both versions, cancel the batch and use the standalone copy option where the resource supports it. The combined importer uses existing stable IDs for batch references. It rechecks the reviewed definitions before any write. A changed definition or new collision requires a fresh review. Two incoming definitions of the same type and ID must be resolved before review. Replacing a Character or Persona preserves their existing conversation references. Replacing a Lorebook removes entries omitted from the JSON. Replacing a Scenario template leaves existing playthroughs intact. World Definitions and NPC Library banks retain copy/new-bank semantics.

The picker can combine existing Elsewhere JSON exports. To put multiple resources in one file, wrap them in an object with exactly `format`, `version`, and `resources`. Every resource has a `kind`, a `data` object in its original format, and an optional `name` for the review screen or the new NPC Library bank. For example:

```json
{
  "format": "elsewhere.resource-bundle",
  "version": 1,
  "resources": [
    {
      "kind": "character",
      "data": {
        "schema_version": 1,
        "character_id": "lead-01",
        "display_name": "Rowan",
        "character_name": "Rowan"
      }
    },
    {
      "kind": "scenario",
      "data": {
        "scenario_id": "scene-01",
        "title": "A Favor",
        "premise": "A friend waits at the station.",
        "npcs": [{"name": "Rowan", "sourceCharacterId": "lead-01"}]
      }
    }
  ]
}
```

The supported kind values are `character`, `persona`, `lorebook`, `npc_library`, `scenario`, `world` and `pulse_feed_pack`. The bundle contains each resource's regular serialized definition as its `data`. Standalone scenarios can use the same definition shape with optional `scenario_id`. Explicit references to standalone Characters use their original IDs and can point at a Character in the same batch, even if that Character was picked later. Embedded World resources remain scoped to their own bundle and receive new IDs with their internal links remapped by the World importer.

Feed Packs use the public `elsewhere.world-pulse.feed-pack` version 1 definition. Choose an existing destination World by its saved identity. The entire batch uses that destination. To attach a pack to a newly imported World, complete the World import first. To include public starter events, posts and replies, select the exact Campaign and approve the starter material separately. A standalone Story can import and export within its own World Pulse screen. Exact pack reimports reuse the saved definition. An edited copy has a new pack identity and retains its authored platform and account IDs. Existing runtime social history stays attached to its original pack.

From **World Pulse → Feed Packs**, choose a JSON file, paste JSON, start from an editable example, or open an editable copy of the selected definition. **Export selected definition** saves authored platform and account fields and the selected pack's approved starter, when present. Live posts, likes, follows, private texts, and memories are excluded.

Limits are 32 files or resources, 2 MB per file and 8 MB total. Feed Packs have a stricter schema size limit. Use Data Management or Worlds transfer for encrypted archives and complete histories.
