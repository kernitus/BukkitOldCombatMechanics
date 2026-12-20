# Startup and shutdown

## Platform and packets

- OCM loads on Paper and Spigot. Without Paper's public `EntityAddToWorldEvent` marker, discovered without class initialisation, it logs one warning that names the modules and hit immunity as limited. Each module that needs a Paper API detects that API itself and fails closed. Keep handlers for events that a supported server may lack, such as Paper events or `EntitiesLoadEvent`, in nested listeners registered only when the event class loads, because Bukkit drops every handler on a listener class with a missing event type.
- `PacketSupport` checks the standalone API during load and checks its readiness during enable. On failure it starts the bundled backend and logs the reason. Keep PacketEvents types behind the adapters. Both adapters share the same source, and the bundled copy is relocated.
- OCM owns only its listeners on a shared backend. `PacketLifecycle` tracks listeners by identity and contains failures across reload. Packet-dependent sword client detection requires a ready backend. See [client protocol evaluation](../../compatibility-strategy/references/client-protocol-evaluation.md).
- The independent platform observer checks packet acquisition and readiness, release of readiness and storage on disable, the Paper notice and absence of listener registration failures. Use Paper 1.9.4 for Java 8 startup coverage of the 1.9 range.
- `PacketLifecycleIntegrationTest` injects backend failures, reloads OCM and exercises a genuine native player attack. Packet cancellation fixtures use synthetic events.

## Storage, hooks and updates

- Reset the static module list on initialisation so a plugin re-enable cannot duplicate registrations.
- Decode BSON player data at load and read active modesets from memory. Scheduled and shutdown writes share one ordered writer and replace the file atomically. An unreadable existing store prevents startup.
- Unregister plugin hooks before closing storage. In particular, a registered PlaceholderAPI expansion can still read player data while PlaceholderAPI stays enabled. Clear the hook list during teardown and contain failures so storage and packet cleanup proceed.
- Validate downloaded updates as JARs before placing them atomically in the update directory. Perform the network check asynchronously and recheck permission and online status before notifying a player. Use the Bukkit main thread on Paper and the owning region on Folia for the player checks.
