# Damage pipeline

## Offensive reconstruction

- Use the original public damage-type key to recognise native melee, with a cause-based fallback when that API is unavailable. Attributed command damage can report `ENTITY_ATTACK`. Non-melee sources keep their incoming offensive amount while custom OCM event dispatch, immunity and defence continue. Commands using native melee types remain indistinguishable by this classification.
- Keep Sharpness, Smite and Bane of Arthropods bonuses at full strength on the custom damage event. Apply attack strength once when reversing the native calculation and once when rebuilding it. Use public target tags where available and isolate their linkage on older servers, where undead horses can share the ordinary horse type.
- Reverse the actual native Weakness modifier before applying configured potion effects. When the held attribute already compensates for that Weakness modifier, its contribution to reconstruction is zero. Refresh compensation on world changes even when the stored selection remains valid. Keep the native control in the regression to distinguish these two routes.
- Use Purpur's live per-world critical multiplier when its optional configuration API is present, including after a Purpur reload. Preserve incoming damage when that multiplier is non-positive or non-finite.
- Convert fractional potion durations to ticks by multiplying by 20 and rounding once. Preserve integer durations.
- Adjust player splash and lingering potion effects on the native projectile at launch. Leave held items and plugin-created projectiles unchanged. Legacy Paper needs a separate payload setter because its public API only exposes the getter.

## Defence and armour wear

- `DamageTypeTags` reads live tags through cached API accessors. Fall back to the Bukkit cause when the API or relevant tag is unavailable. Use the original damage source for armour, Resistance, enchantments and shield projectile rules. Vanilla `in_fire` retains legacy armour protection. Shield settings still require native blocking.
- Roll Protection uniformly from half the capped total rounded up through the capped total, inclusive. Cap the result at 20. Legacy general Protection covers burning, drowning, suffocation, elytra collisions and entity cramming.
- A live armour modifier can intentionally reduce protection to zero. If the attribute has yet to populate, read effective item modifiers before falling back to material values. An explicitly empty or removed component grants no armour.
- Read defence Resistance through `PotionEffects`, which can enumerate active effects on Bukkit 1.9. Replace the `MAGIC` damage modifier even when remaining damage is zero. A stale native modifier can otherwise produce excess damage.
- Route explosion wear by the original source's live `is_explosion` tag. Paper can report a tagged explosion as `CUSTOM`. Fall back to explosion causes when tag information is absent. Preserve native explosion wear and configured ordinary wear across cancelled and mixed same-tick hits.
- Preserve the native Unbreaking result when Paper reports raw wear equal to the configured amount. For each whole multiple of the original amount, repeat the native result. Sample the remaining points without replacement. Legacy Paper without raw wear can also report fully prevented hits. Verify both event paths.
- Keep legacy blocking reductions signed for positive damage. The default maps 0.25 to 0.625 and leaves zero at zero. Exempt the default 0.0001 injection only when OCM attributed it to this event and the current pre-block damage still has the injected value. Equal foreign damage and later adjustments use ordinary reduction. For component and permission rules, read [item mechanics](../../item-mechanics/SKILL.md).

## Sword sweeps

- Keep recognised native sweep damage as the offensive starting value and leave the neutral tool, potion and critical components unchanged. The shared pipeline still dispatches the custom OCM event and applies defence, blocking, immunity and overdamage. Custom base edits apply. Cancelling the custom event leaves the original Bukkit damage unchanged.
- Native Sweeping Edge retains the server's weapon basis even when OCM changes primary hit damage. Servers without a distinct sweep damage cause retain the legacy reconstruction. The 1.9 shared-cause path can miscalculate secondary damage with Strength or Weakness. Keep native controls and strict assertions.
- Spigot builds from at least 1.21.11 have the sweep cause but report secondary sweep hits as `ENTITY_ATTACK`, so the damage pipeline treats them as primary melee hits. Off Paper, until the server marks a sweep that follows a recorded primary hit, `disable-sword-sweep` also cancels a sword hit on a different victim that follows the attacker's first uncancelled hit before their next arm swing and within the same tick. It does not compare damage, because modern sweep damage depends on attack strength, attributes and damage enchantments, and it neither records nor cancels hits dealt through Bukkit's damage API, OCM's rod damage included. Paper marks sweep hits itself, so the cause alone decides there and the Paper integration suite does not reach this path; verify it on a real Spigot server.

## Numerical controls

- For the native diamond sword Weakness control on Paper 1.19.2 and 1.21.11, reverse 3.0 raw damage to 7.0 before applying configured effects. The legacy potion control yields 4.125. Configured sword damage of 4.625 yields 0.625 with Weakness.
- On 1.9 the native sweep control deals 1.0 with Strength or Weakness. The shared-cause fallback has produced 0.0 with default Strength, 2.0 with additive Strength and 4.5 with Weakness. Keep the native expectation.
- The configured iron axe control deals 4.5 normally and 5.625 on a non-sprinting critical hit at 1.25. For the diamond armour command fixture, `old-armour-strength` reduces protected custom damage from 1.5 to 0.3.

## Useful checks

- Under `plugins/OldCombatMechanicsTest`, consult `weapon-baseline-capabilities.txt` and `weapon-weakness-diagnostics.txt` for weapon controls. `damage-tag-results.txt` appends records across runs, so isolate the current run.

- `WeaponDamageBaselineIntegrationTest` covers configured weapon families, native attribute modifiers, implicit attack speed, held-item transfers, immunity and foreign event edits. Verify modifier identity, operation, amount and slot when the legacy fixture uses `WeaponBaselineNativeCompat`. Its hotbar notifications are synthetic. Native player ticks establish held attributes.
- `OldCriticalHitsIntegrationTest` spawns its target after the recharge wait so legacy gravity cannot remove it before the attack. Use a single native attack per attempt and observe validity and charge before the hit. Keep sprinting and non-sprinting cases distinct. The general helper can fall back to compatibility damage, so use the native-only case for server multipliers.
- In `InvulnerabilityDamageIntegrationTest`, native command damage with fixtures for custom damage types exercises the distinction between cause and source. Disable legacy enchantment randomness for deterministic numeric checks. Verify health loss, event modifiers and armour wear separately. For shield cases verify that the native shield actually entered blocking.
