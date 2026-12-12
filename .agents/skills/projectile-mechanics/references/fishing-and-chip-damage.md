# Fishing and projectile chip damage

## Hook attribution and knockback

- Use the native hit-entity event when available. Legacy target attribution clips the hook's motion segment at block collisions and selects the first intersecting native target before applying eligibility. Keep cached reflective access confined to servers without the public event.
- Fishing mob knockback defaults to true when missing and respects explicit false. Self, creative and NPC exclusions apply independently.
- On both enable and reload, register fishing provenance and projectile chip injection before the damage, shield and armour consumers. Attribute a rod hit only at the expected Bukkit listener dispatch depth. Earlier LOWEST listeners can cause a nested hit with the same attacker and victim. Clear the captured attempt in a finally block.
- Calculate rod knockback from the pre-damage velocity and rodder position. Only the attributed event bypasses melee knockback. See [damage pipeline](../../combat-calculations/references/damage-pipeline.md) for the calculation and foreign adjustment rules.

## Gravity and tests

- `fishing-rod-velocity.gravity` defaults to 0.04. The 1.8 and 1.9 hook used 0.04, and the rewritten hook already present in 1.12 uses 0.03. Read each hook's baseline with public `getDefaultGravity` where available. `getGravity` reports zero when gravity is disabled and cannot serve as that baseline.
- Select tick order independently through the public native hook-state API. Lazily inspect the legacy enum only when needed. Hooked-entity access has its own lazy fallback. Keep native water handling, age checks and one shared gravity scheduler.
- For fishing water tests, observe the actual scheduled gravity runnable before and after its execution, record native age and velocity at those boundaries and restore the runnable afterwards. Registration order cannot establish the order of same-tick tasks on 1.9.4.
- During native hook cleanup, call the legacy removal lifecycle to free the owner's active hook. For fixtures using an active shield, read [item mechanics](../../item-mechanics/SKILL.md).
