# Attack range and tooltips

## Range components

- `attack-range` defaults to disabled and requires the range component API introduced in Paper 1.21.11. Use the isolated public `PaperAttackRangeAdapter`. A versioned persistent item data record stores the exact float bits of all six fields written by OCM. Acquire ownership only for default-derived items. Preserve explicit foreign overrides and removals, including unmarked items from older releases.
- Relinquish ownership without resetting the range if the live value changes or the record is malformed. Equal-valued foreign writes are indistinguishable. Clean up owned data by restoring the live material default.
- Keep the cleanup listeners registered while the module is disabled. Apply the component only when the module is enabled for the player. Reconcile stored items and the held slot on reload. Clear owned range before a selected stack leaves the hand in a transfer and reconcile the held slot after accepted transfers, drops and pickups on the next owning tick.
- Test serialised stacks, reload and lifecycle events through the registered listeners. Vary each of the six fields independently to check that changed foreign values survive.

## Damage display

- `old-tool-damage.tooltip.enabled` governs native display and lore. Set `native-attribute` to false to force lore. Native display modifies only default-derived Paper attribute components. Preserve foreign components and use lore for their display.
- Preserve numeric attributes and restore the default component state during cleanup. Clear owned display data when an item leaves the active hand.
- Config version 78 adds the native tooltip option after the version 77 golden apple upgrade. Keep those migrations in order when adding later changes.
