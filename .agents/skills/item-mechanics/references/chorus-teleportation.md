# Chorus teleportation

- Deferred nutrition follows the final food-level decision. Honour consume cancellation and item replacement.
- Respect the actual minimum build height and retain the destination angles when redirecting a Paper teleport. A delayed Folia move uses the player’s current view at the final decision. Reject landing volumes that intersect walls or fluids.
- On Folia, attribute custom distances, including zero, to native chorus-fruit consumption. Permission probes and other consumables leave a pending search untouched. Honour the original veto through HIGHEST.
- The native Folia connection can teleport a player without a Bukkit event. Check its teleport sequence from the owning region. Cancelling the native chorus event advances the sequence once to correct the client position. Walking leaves it unchanged. Keep the native destination if the server does not expose a compatible sequence.
- Check the full player bounding box for collisions and fluids in loaded chunks owned by the destination region. Use the native fallback if the player grows before the final decision. Dispatch a cancellable `CHORUS_FRUIT` event for the final destination.
- After a successful move, clear fall distance and wind-charge fall protection and emit the native effects on their owning regions. A remote departure game event on Folia omits the player as its source entity. Check effect counts after region work and client deliveries finish.
- For region ownership and reload interactions, read [Folia and reload](../../plugin-lifecycle/references/folia-and-reload.md). For live observer setup, read [integration-test-verification](../../integration-test-verification/SKILL.md).
