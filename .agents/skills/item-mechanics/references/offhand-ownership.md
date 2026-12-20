# Offhand ownership and equipment swaps

## Temporary shields

- Treat the temporary shield and the displaced item as owned state. Identify the shield by its OCM marker or, where persistent item data is unavailable, the exact captured native stack. Make it unbreakable with the public item metadata API or the public Spigot metadata extension on legacy Paper.
- Apply the ownership check before every restore, including timers, hotbar changes, quit and reload. Leave a foreign replacement in the offhand untouched. Disabling sword blocking must reconcile pending legacy restores independently of Paper component support.
- Keep transfer, death and quit handlers available until region-owned cleanup finishes after a Folia reload. On both Paper and Folia, decide death handling after HIGHEST listeners have settled cancellation and inventory retention. A veto retains the displaced item for restoration. On an accepted death, recognise only the owned temporary shield in the drops and preserve ordinary shields. Legacy native drops expose the captured shield through a stack mirror.
- Exercise late death cancellation where supported, late inventory retention, native drops containing a separate ordinary shield and a foreign replacement before both immediate and scheduled restoration.

## Offhand restrictions

- Check the item entering the offhand. Inventory F uses the clicked stack. A number-key exchange uses the hotbar stack. Check the cursor only for placement or cursor swaps. Block shield shift-click only when the offhand is empty. Preserve the fallback for APIs without `SWAP_OFFHAND`.
- Reconcile on join and reload even when the modeset has not changed. Return blocked items to the player's inventory and drop only the portion that did not fit. If a temporary shield occupies the offhand, apply the rule to the displaced item and preserve the owned shield.
- When return to inventory changes the selected material, refresh the held speed, range and damage tooltip immediately. Bukkit inserts the returned item without firing a held-item event.
- `DisableOffhandIntegrationTest` uses synthetic events with real inventory views. The reflective view setter bridges the class-to-interface change in `InventoryView`. Record explicit skips for unavailable shortcuts.

## Armour swapping

- `disable-armour-swapping` is opt-in. Veto the native equipment swap event when available. On earlier servers with vanilla swapping, deny held-item use for occupied slots. Take the swap slot from Paper's equippable data component, else from the equippable component in Bukkit item meta, else from the material, where block materials never swap. Preserve block interaction, empty-slot equipping and inventory transfers.
- Config version 80 assigns the module to `disabled_modules` when unassigned. On servers without a YAML comment API, a version 79 config can apply only the new assignment in memory unless a rewrite is forced. See [module-config-change](../../module-config-change/SKILL.md) before changing this migration.
