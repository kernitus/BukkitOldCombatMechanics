---
name: combat-calculations
description: Use when reviewing or changing melee damage, armour, Resistance, enchantments, critical hits, sword sweeps, attack cooldown, damage immunity, knockback, potion durations or natural regeneration.
---

# Combat calculations

Trace the native hit, Bukkit modifiers, custom OCM event and health change separately. Resolve offensive modules from the attacker and defensive modules from the affected player or world. Preserve foreign adjustments and native behaviour when the evidence needed to reconstruct a hit is unavailable.

## References

- For offensive reconstruction, potion durations, blocking reductions, defence, enchantments, critical hits, armour wear and sword sweeps, read [damage pipeline](references/damage-pipeline.md).
- For held-item attack speeds, attack strength sampling, hit delay, immunity baselines and overdamage, read [cooldown and immunity](references/cooldown-and-immunity.md).
- For player knockback, arrow attribution, Punch and resistance, read [knockback](references/knockback.md).
- For food-driven healing, exhaustion and restoring native regeneration settings, read [regeneration](references/regeneration.md).

## Related skills

- For projectile launch, fishing impact or chip damage attribution, read [projectile mechanics](../projectile-mechanics/SKILL.md).
- For sword or shield activation and held-item ownership, read [item mechanics](../item-mechanics/SKILL.md).
- For module settings or modesets, read [module configuration](../module-config-change/SKILL.md).
- For version-dependent APIs or Folia ownership, read [compatibility strategy](../compatibility-strategy/SKILL.md) or [plugin lifecycle](../plugin-lifecycle/SKILL.md) as applicable.
- For choosing, writing or running the live checks mentioned in these references, read [integration test verification](../integration-test-verification/SKILL.md).
