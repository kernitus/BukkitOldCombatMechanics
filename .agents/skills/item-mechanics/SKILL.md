---
name: item-mechanics
description: Work on sword blocking, equipment and offhand ownership, attack range and tooltips, crafting, golden apples and chorus fruit in OldCombatMechanics.
---

# Item mechanics

Identify which player and item own the behaviour. Check effective module enablement and the final event decision before making changes. Track OCM's writes so cleanup preserves foreign items, components and cooldowns. Test native use when a synthetic event cannot establish what the server does with the item.

## Choose a reference

- For the sword component, optional permission and native active use, read [sword blocking](references/sword-blocking.md).
- For temporary shields, offhand restrictions, armour swapping and inventory hand-offs, read [offhand ownership and equipment swaps](references/offhand-ownership.md).
- For range components and attack damage displays, read [attack range and tooltips](references/attack-range-and-tooltips.md).
- For golden apple effects, cooldowns and recipes, or general crafting restrictions, read [consumables and crafting](references/consumables-and-crafting.md).
- For custom chorus fruit destinations, deferred nutrition and Folia teleport effects, read [chorus teleportation](references/chorus-teleportation.md).

## Related skills

- For shield reductions, damage modifiers or attack-speed calculations, read [combat-calculations](../combat-calculations/SKILL.md).
- For reload, shutdown or Folia ownership, read [plugin-lifecycle](../plugin-lifecycle/SKILL.md).
- For optional server APIs or native fallbacks, read [compatibility-strategy](../compatibility-strategy/SKILL.md).
- For configuration, defaults or migrations, read [module-config-change](../module-config-change/SKILL.md).
- For fixture design or live validation, read [integration-test-verification](../integration-test-verification/SKILL.md).
