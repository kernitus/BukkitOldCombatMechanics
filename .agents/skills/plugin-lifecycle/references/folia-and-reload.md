# Folia and reload

## Region ownership

- Keep Bukkit scheduling on ordinary Paper, including legacy versions. On Folia, use the owning region for entities and blocks. Use the existing `RegionTasks` paths for work that crosses platform scheduler boundaries.
- A player may move, quit, transfer an item or die after global reload publishes new settings but before region cleanup runs. Keep owned-state quit, inventory transfer and death cleanup available through that interval. Item-specific decisions live in [offhand ownership](../../item-mechanics/references/offhand-ownership.md).
- Release base attack speed and player hit delay only while the live value still matches OCM's last write. Modeset and API changes reconcile hit delay immediately. Reconcile attack speed after accepted inventory changes, weapon breakage, trident launches and respawn. Apply mob immunity when a mob arrives in a world, as [cooldown and immunity](../../combat-calculations/references/cooldown-and-immunity.md) describes, and restore only owned delays.

## Publication and listener lifetime

- Publish validated configuration, assignments and world rules together. Schedule attack-frequency scans only after validation. Recheck that OCM remains enabled on the owning region before visiting a chunk, since a queued visit can outlive a rejected reload. Keep world restrictions when an unload is cancelled and preserve operator-defined maps during upgrades.
- Keep configurable Bukkit and packet listeners registered while the configuration or an online player's force-enable override needs them. Clear overrides on quit. Preserve the established damage listener order whenever registration changes. See [combat-calculations](../../combat-calculations/SKILL.md) for damage stages and [module-config-change](../../module-config-change/SKILL.md) for assignment rules.
- Live multi-region checks cover immunity changes in both regions, outstanding native baselines after the final damage module is disabled and queued visits after rejected configuration. Use the observer's player cases for overlapping cooldowns, remote arrow knockback with native Punch controls and resistance, custom chorus moves, world transfers and reload. Use [integration-test-verification](../../integration-test-verification/SKILL.md) for the run procedure.
