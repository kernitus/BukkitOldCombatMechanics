# Consumables and crafting

## Golden apples

- Reverse only effects matching the native grant and restore the displaced effect of the same type. Identical grants are indistinguishable.
- Commit pending logical cooldowns, effects and optional native indicators after the final consume decision. Require an uncancelled event that retains the original apple type. Use the same material and metadata classification and timestamp for enforcement, messages and placeholders.
- Native cooldown indicators require distinct normal and enchanted apple materials. Compare the countdown with OCM's last write before changing or clearing it. Preserve existing or changed foreign countdowns. Same-valued writes remain indistinguishable.
- Reconcile wall-clock expiry and release owned restrictions on reload, shutdown, quit or inactive player settings. Retain the shared Paper task and the owning-player scheduling on Folia. `GoldenAppleIntegrationTest` uses synthetic consumes and observes real native countdown ticks.

## Crafting

- Apply the configured item restriction to player crafting and to automated crafting on servers exposing the crafter event. For an automated crafter, use the world settings.
- OCM's enchanted golden apple recipe can remain in the server registry after its module is disabled. Keep both player and automated crafting checks registered in that case. For automated crafting apply the world's default modeset and the crafting option to the OCM recipe. Honour `no-conflict-mode` and preserve foreign recipes.
- Validate a powered crafter against both allowed and denied recipes. Observe the completed craft and check the remaining ingredients and destination inventory.
