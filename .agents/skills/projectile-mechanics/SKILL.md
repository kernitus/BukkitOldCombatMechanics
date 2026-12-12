---
name: projectile-mechanics
description: Use when reviewing or changing projectile launch attribution, trajectories, launch offsets, inherited shooter movement, potion or fishing flight, fishing impacts, projectile chip damage or ender pearl cooldowns.
---

# Projectile mechanics

Trace the actual item use and projectile lifecycle before changing the launch or impact. Keep native physics and effects outside the behaviour the enabled module owns. Preserve native launches when the server cannot establish the required attribution.

## References

- For throwable or bow dispatch, launch snapshots, insertion, custom gravity for splash potions and ender pearl cooldowns, read [launch and flight](references/launch-and-flight.md).
- For fishing target selection, hook gravity, chip damage provenance and shared listener ordering, read [fishing and chip damage](references/fishing-and-chip-damage.md).

## Related skills

- For arrow knockback, damage and immunity after impact, read [combat calculations](../combat-calculations/SKILL.md).
- For optional events, native handles and fallbacks, read [compatibility strategy](../compatibility-strategy/SKILL.md). Its [public API audit](../compatibility-strategy/references/public-api-audit.md) records the remaining gaps in insertion, inherited movement and stack identity.
- For defaults, migrations, modesets and settings, read [module configuration](../module-config-change/SKILL.md).
- For harness commands, version selection and fake player setup, read [integration test verification](../integration-test-verification/SKILL.md).
