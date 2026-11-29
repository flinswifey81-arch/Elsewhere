# Import resource definitions together

In the unified Elsewhere test build, open **Settings → Data management → Import resources together**. Choose one or more JSON files, or paste a resource definition or bundle. Standalone resource screens still support their existing workflows, including manual creation and their own explicit replacement choices.

Supported in a combined import: Character, Persona, Lorebook, NPC Library bank, Scenario, and World Definition. Preview uses the actual resource validators and a Room transaction that always rolls back. After review, **Import all** rechecks the batch and commits in one transaction. If any resource fails, no part of the batch is added. If a Character, Persona, Lorebook or Scenario ID already exists, review the old and incoming names and explicitly select each replacement. The app rechecks the reviewed definitions before any write, so an intervening change or new collision requires a fresh review. Two files with the same type and ID must be resolved before review. Replacing a Lorebook removes entries omitted from the JSON; replacing a Scenario template does not change a started playthrough. World Definitions and NPC Library banks retain copy/new-bank semantics.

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

The supported kind values are `character`, `persona`, `lorebook`, `npc_library`, `scenario` and `world`. Use existing serialized definition fields for each type; the bundle is a container, not a new card schema. Standalone scenarios can use the same definition shape with optional `scenario_id`. Explicit references to standalone Characters use their original IDs and can point at a Character in the same batch, even if that Character was picked later. Embedded World resources retain the regular World import behavior: they are scoped to their own bundle and get new IDs, with their internal links remapped by the World importer.

Limits: 32 files/resources, 2 MB per file, 8 MB total. Images, application credentials/settings, complete chats, and encrypted World archives/backups are not part of this import. Imported authored fields can still contain private story material. Use the backup or Worlds transfer flow for encrypted archives, and the Persona Phone import flow for Pulse Feed Packs where a World and playthrough must be selected.
