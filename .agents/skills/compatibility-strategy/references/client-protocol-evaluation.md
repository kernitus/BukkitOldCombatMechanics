# Client protocol API evaluation

Keep the PacketEvents lookup for sword blocking until real connections establish which protocol the public API reports across the translation matrix.

## Public capability

[`NetworkClient.getProtocolVersion`](https://jd.papermc.io/paper/26.3/com/destroystokyo/paper/network/NetworkClient.html#getProtocolVersion()) returns an integer protocol identifier, with `-1` representing unknown. `Player` implements this interface. A future public provider can call it independently of PacketEvents readiness; missing API and `-1` must remain unknown, never the server protocol or proof of modern-client support.

The [Paper CraftPlayer implementation](https://github.com/PaperMC/Paper/blob/main/paper-server/src/main/java/org/bukkit/craftbukkit/entity/CraftPlayer.java) reads the connection's `protocolVersion` field, returning `-1` without a connection. Local bytecode inspection of `run/26.3/versions/26.3/paper-26.3.jar` confirms this implementation:

```sh
javap -c -classpath run/26.3/versions/26.3/paper-26.3.jar org.bukkit.craftbukkit.entity.CraftPlayer
```

This establishes the getter's implementation independently of PacketEvents. It does not establish whether a translator changes the field, or whether a proxy forwards the original client protocol. API presence and source inspection cannot settle that question.

## Available evidence and missing fixtures

The repository's `ConsumableComponentIntegrationTest` creates PacketEvents users and sets client-version enums explicitly. Its old, modern and unknown classifications exercise OCM branching. They do not represent actual handshakes or prove translation semantics. `FakePlayer` connections likewise cannot establish a real client's protocol or rendering.

Use real clients and the relevant translator or proxy for each observation. Bundled integration libraries cannot exercise those deployments on their own.

| Required connection | Old client observation | Current client observation | Provider comparison |
| --- | --- | --- | --- |
| Direct native connection | Not collected | Not collected | Not established |
| ViaVersion on the backend | Not collected | Not collected | Not established |
| Proxy-side translation | Not collected | Not collected | Not established |

A follow-up must record the actual client, backend, proxy and translator versions, translation location, public getter result and PacketEvents result for every applicable connection. Choose clients on both sides of the existing 1.20.5 animation threshold, with appropriate translation support. An unsupported direct old-client connection is not a successful classification observation. Repeat after disconnect, reconnect and OCM reload; do not infer rendering from protocol numbers.

## Retained semantics and lifecycle

`ModuleSwordBlocking.supportsPaperAnimation` still requires a ready packet backend, available Paper component adapter and enabled animation setting. Its reflective PacketEvents methods are resolved at module construction. It queries the current player manager on each classification and keeps no per-player protocol cache.

| Existing PacketEvents result | Existing animation decision |
| --- | --- |
| Missing backend, resolver, API, manager or threshold | False |
| Known version below 1.20.5 | False |
| Known version at or above 1.20.5 | True |
| Unknown enum with an existing User | False |
| Null version after attempted User fallback | True, established early-login allowance |
| Unknown enum with no User | True, established early-login allowance |
| Lookup throws | False, existing broad catch retained |

The early-login allowances are existing policy, not evidence of a modern client. They remain unchanged to avoid an unverified compatibility change. No public result, including `-1`, is consulted by this route. The existing broad catches have not been presented as a new provider design.

Reload cleans owned item state; quit restores legacy offhand state and strips owned consumable components without requiring a successful protocol lookup. Since OCM stores no client version, there is no new protocol cache to invalidate. Actual PacketEvents disconnect and reconnect freshness remains unverified by real-client observations.

## Focused coverage and limits

Existing `ConsumableComponentIntegrationTest` cases cover old-client shield fallback, unknown version with a User, a missing resolver, modern consumable activation, reload toggles and quit component cleanup. Those classifications and quit events are synthetic. `PacketLifecycleIntegrationTest` injects acquisition, load, initialisation, registration, unregistration and termination failures, then reloads and checks native combat. It does not assert original-client protocol discovery during those failures.

Before changing provider, test an absent public API and the unknown value `-1`, observe real reconnects and compare the reported protocols across the deployments above.
