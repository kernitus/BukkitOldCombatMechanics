# Native fixtures

## Choose the fixture by what it can prove

- For native combat, item use or flight, trigger the server action and observe the resulting event, entity state or tick sequence. Record explicit capability skips when the server does not offer a fixture’s required feature.
- Existing cases in `GoldenAppleIntegrationTest`, `OldPotionEffectsIntegrationTest`, `OldArmourDurabilityIntegrationTest` and `SwordBlockingIntegrationTest` use synthetic events in places. `PlayerKnockbackIntegrationTest` and `SwordSweepIntegrationTest` also call module handlers directly. Treat these cases as coverage of the specific listener or calculation they exercise.
- `AttackCompat` can try a fallback attack when the public call yields no observable living-target hit. A cancelled or suppressed native hit can therefore trigger another attempt. When counting attacks or checking recharge or immunity, invoke the native attack exactly once and observe the result.
- Keep command targets valid and their chunks loaded until damage or other effects are observed. Restore the previous chunk state during cleanup. A true return from `dispatchCommand` only confirms command handling.
- Observe native recharge, login immunity, inventory transfers and item attributes at the event or tick boundary where they take effect. On Paper 1.12, `getNoDamageTicks` can expose login immunity even though `setNoDamageTicks` cannot clear it. Test native effects after confirming that login immunity has expired.

## Fake players and ticking

`FakePlayer` simulates login through an embedded channel. It remaps modern NMS names and uses a no-op remapper on legacy servers where mappings are absent. Its channel supplies dummy encoder and decoder handlers recognised by PacketEvents. Prefer the detected native join pipeline and ensure that the player is present in the world and valid before interacting with it. Clear invulnerability and instabuild for survival fixtures.

| Fixture | Ticking and cleanup |
| --- | --- |
| Modern `FakePlayer` | The fixture resolves `doTick`, `tick` or `baseTick`. Its shim can use base ticking while burning to preserve fire damage and normal ticking in water for extinguishing. For native movement and damage on servers with a player-load gate, send the genuine client-loaded acknowledgement. A fake connection may need its fixture chunk loaded and temporarily force-loaded, with its prior state restored on cleanup. |
| `VersionedFakePlayer` | Uses the detected Paper join finaliser on versioned NMS servers such as 1.16.5. Its connection runs in the native network phase. Unregister it and dispose of the channel during removal. |
| `LegacyFakePlayer12` | Cancels its scheduler-driven player tick before native removal and clears adapter references. Use the native connection phase where held-item updates or food processing must follow scheduler corrections. Require pickup events to name the intended living fixture. |
| `LegacyFakePlayer9` | Insert only if the real join pipeline left the entity invalid. Duplicate insertion can evict the joined player by UUID. Register the network manager in the native connection collection for held-item attributes and effects. Preserve legacy integer keepalive replies. Unregister the manager and release the embedded channel on removal. Netty 4.0 needs a finish-and-drain fallback. |

Scheduler-driven fake-player ticks and native connection ticks can observe different plugin corrections. When numerical assertions depend on native tick order, watch the actual event or native clock that establishes the outcome. A fixed wall-clock delay cannot show that the native phase ran.

## Packet fixtures

`PacketCancellationIntegrationTest` constructs a `PacketSendEvent` from a packet buffer with an explicit packet ID, type, server version, synthetic `User` and Bukkit player. Dispatch through the PacketEvents event manager and release test buffers after the call. This exercises cancellation and listener filtering without requiring a network client.

`PacketLifecycleIntegrationTest` injects backend failures, reloads OCM and runs a genuine native player attack. For backend wiring, exercise startup and shutdown against the real provider with [Platform probes](platform-probes.md). For translated protocols or resource-pack rendering, use real clients suited to the claim. Fake players and seeded PacketEvents protocol values cannot establish those behaviours.
