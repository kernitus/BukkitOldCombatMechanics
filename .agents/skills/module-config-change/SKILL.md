---
name: module-config-change
description: Change or verify config.yml, module assignments, options, modesets, world rules, permissions, player overrides and configuration migrations.
---

# Module configuration

Identify whether the change affects defaults for new installations, upgrades of existing files, runtime behaviour or all three. Check the [bundled configuration](../../../src/main/resources/config.yml), `OCMConfigHandler`, `Config` and the module that consumes the setting. Update defaults, comments and user documentation together.

## Assignment and migration

- Assign every configurable module to exactly one category among `always_enabled_modules`, `disabled_modules` and the aggregate `modesets`. A module may occur in multiple alternative modesets. Reject duplicates within one list, conflicts between categories and missing assignments. Invalid assignments must fail startup or reload.
- Keep `modeset-listener`, `attack-cooldown-tracker` and `entity-damage-listener` always enabled and out of configurable lists. Never introduce a per-module `enabled` switch for assignment.
- Preserve explicit settings, inherited assignments and operator-defined maps on upgrade. Distinguish a missing value from an explicit zero or false. Check upgrades from older files as well as a fresh installation. Verify that repeating a reload preserves the result.
- When changing metrics, exclude internal modules. The bStats `enabled_modules` chart counts servers per module. The `enabled_modules_count` pie and `enabled_modules_count_bar` count servers by number of enabled modules, including zero.

## Effective rules

- Resolve the world's allowed modesets and default, including `__default__` for unlisted worlds. Reject duplicate modeset names after case normalisation. Validate assignment lists, world lists (including unloaded worlds), apple effects and potion duration mappings before publishing or migrating settings. Filter unknown names when loading the world. An explicitly empty list permits all modesets, while a list of only unknown names leaves only global modules and explicit API overrides active. Preserve restrictions on a cancelled world unload. On reload, choose a permitted fallback for players with no selection or a selection their world no longer allows. Apply player permissions when choosing the fallback. Use the same permission checks on join, world change, commands and completion. An explicit denial of a named mode takes precedence over `oldcombatmechanics.modeset.*`.
- With mode permissions enabled, a player without a selected mode must not acquire modeset-only modules through the world fallback. Preserve global rules and explicit API overrides. Distinguish player selection from trusted assignments through the [plugin API](../../../API.md).
- Publish validated settings, assignments and world rules together. Follow [plugin lifecycle](../plugin-lifecycle/SKILL.md) for listener changes, stored data, temporary overrides and work scheduled during reload.

## Verification

Run `scripts/validate-module-assignments.sh` to check the bundled lists. Exercise startup and reload to catch missing assignments and migration errors. For stateful options check enabled, disabled and modeset-specific behaviour, including cleanup and restoration. Use [integration testing](../integration-test-verification/SKILL.md) for registration, matrix selection and live tests.

For changes to the effect of an option, consult [combat calculations](../combat-calculations/SKILL.md) for damage, cooldowns and regeneration, [item mechanics](../item-mechanics/SKILL.md) for equipment and consumables, or [projectile mechanics](../projectile-mechanics/SKILL.md) for launches and flight. Use [compatibility strategy](../compatibility-strategy/SKILL.md) when the option depends on server capabilities.
