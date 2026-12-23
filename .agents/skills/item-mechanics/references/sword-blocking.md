# Sword blocking

## Permission, configuration and damage

- `sword-blocking.paper-animation` defaults to true. Disabling it forces the offhand shield fallback. Paper sword blocking follows the defender's modeset and module override. Check the optional sword-blocking permission both when preparing the item and when reducing damage. Strip stale owned components when permission is denied. Preserve the guard for offline player-shaped damagers independently of the modeset check.
- Each missing sword-blocking reduction amount or percentage inherits the corresponding shield setting. Config upgrades preserve explicitly supplied overrides, including zero, and leave omitted keys absent. For the arithmetic and damage stages, use [combat-calculations](../../combat-calculations/SKILL.md).

## Native component and active use

- The consumable animation requires Paper, a ready packet backend, the Paper component adapter and `sword-blocking.paper-animation`. Clients known to be older than 1.20.5 use the temporary shield. Follow the established unknown-client and resolver-failure policy in the protocol reference below.
- Select the public APIs for component operations, active-use detection and activation independently. Success on the public component path leaves native patch and use adapters lazy. Invoke activation once. Report ordinary errors and reserve fallback for compatibility failures.
- The owned sword consumable uses a 2,592,000-second duration, the `BLOCK` animation and no consumption particles or effects. Both component adapters leave the sound at the builder's default. The stored form must not name a registry sound, because a Minecraft version can remove one and a serialised sword that names it then fails to load. The default sound stays inaudible, because consumption sounds and particles start only after 21.875% of the use duration.
- Mark the owned consumable and clear it only if its value is recognised as an OCM write. On a marked sword, the public adapter recognises the exact 1.6-second bread-derived component and any component with the 2,592,000-second duration, the `BLOCK` animation and no consume effects, whatever its sound and particles. The native adapter recognises its long-duration forms with the default sound, with or without particles, and with the silent sound and no particles. Application replaces a recognised component that differs from the current form, and cleanup resets it. Preserve explicit removals, defaults and changed foreign overrides. Equal-valued foreign writes are indistinguishable. Return whether application changed the stack so lifecycle listeners can avoid unnecessary inventory writes.
- Keep PacketEvents for client protocol lookup while the original-client semantics of `NetworkClient.getProtocolVersion` remain unverified across native, backend-translated and proxy-translated clients. Treat `-1` as unknown. The existing early-login allowance for a missing PacketEvents user provides no evidence of the client version. See [client protocol evaluation](../../compatibility-strategy/references/client-protocol-evaluation.md).
- Keep inventory-click and drag mutations minimal. Reconcile stale consumables through lifecycle and item-transition listeners, including mode and world changes, reload, join, quit, held-slot changes and swaps.

## Validation

- Exercise native survival use with fresh swords and swords carrying the exact older marked component. Hold use for at least 45 entity ticks to catch consumption at the older duration. Check animation, sound, particles and duration separately. Resource-pack rendering requires a real client.
- For permission changes, exercise a denied non-operator selecting a sword, native use after a grant and damage reduction after revocation while the item is still raised.
- Fixtures that replace an actively used sword or shield should stop native use first. Check that the activated replacement remains the actual held native stack after entity ticks. See [offhand ownership](offhand-ownership.md) for temporary shields and restores.
