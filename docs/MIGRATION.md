# Upgrading Vanadium

## Upgrading from Minecraft 26.3

Stop the game or server and copy the entire world, including `vanadium/`,
`dimensions/` and any `.vanadium-migration/` directory. Keep the backup
outside the active save folder. Use [matching mods](compatibility.md) and
open the copy with Vanadium 0.5.8 on 26.4 or 26.4.1. Restore the pre-upgrade
backup if you need to go back to 26.3.

Existing planets keep their settings, seeds and orbital history. Minecraft
26.4 changes how it places features, including ores, in newly generated
chunks. The same seed can therefore produce different decorations from 26.3.

## Cubism → Vanadium, migration v1

Vanadium uses `dev.vanadium` and `vanadium_worlds`. Its supported upgrade
inputs are Cubism 0.3.x saves on Minecraft 26.3. New files, registry writes,
resources, and networking use the Vanadium identity.

## On first load

Migration runs under Minecraft's world lock, before datapack selection and
world-generation decoding. It:

- Translates the saved `cubism` datapack name.
- Updates known dimension/type/generator references and the generator's
  `cubism` settings field in `data/minecraft/world_gen_settings.dat`.
- Moves `dimensions/cubism/moon` to `dimensions/vanadium_worlds/moon`, including
  region, entity, POI, and dimension data.
- Moves weather/celestial saved data and the orbital-surface cache.
- Moves `cubism-client.properties` and `cubism-presets.json` to their
  `vanadium-` filenames without changing their contents.

Exact, registry-specific aliases decode legacy blocks, items, effects, potions,
equipment, tags, recipes, worldgen entries, and dimension keys still present in
players, entities, containers, and chunks. They are written canonically when
saved. User text and unknown third-party identifiers are not rewritten.
The historical `cubism:core_patches` random salt remains fixed so the rebrand
does not change generation inputs.

World-generation decode errors stop loading instead of allowing Minecraft's
random-seed fallback. Existing seeds and saved customization remain authoritative.

## Recovery and conflicts

Each filesystem operation keeps an original copy, SHA-256 fingerprints, and a
versioned receipt in `.vanadium-migration/v1/<operation>/`. Files and receipts
are flushed before replacement; moves use same-filesystem atomic renames.
Directory metadata is also flushed where the Java filesystem provider supports
directory handles (Linux/macOS). Windows does not expose that operation.

An interrupted operation resumes on the next load, after its retained checksums
are verified. Repeating a completed migration leaves migrated data intact.
Cancellation, corrupt backups, changed in-progress files, and filesystem errors
propagate to the caller.

If both old and new paths exist, migration stops rather than choosing or
merging them. Keep both, identify the intended world/configuration, and move
the conflicting copy outside the active save/configuration before retrying.
The error names the paths. Retain the journal with the world; its originals
are recovery evidence, not an automatic downgrade mechanism.

Client and server must run matching Vanadium releases. Login rejects absent or
different Vanadium versions with an explanatory message. Fabric also rejects
an installation containing both Cubism and Vanadium.
