# Platform probes

## Startup and PacketEvents

Run `./gradlew platformTest` when changing the platform gate, Java 8 startup or the PacketEvents lifecycle. The independent observer runs even if OCM rejects the server. It checks backend acquisition and readiness, backend and storage release on disable, and absence of backend and API acquisition on rejection.

- Set `-PplatformTestVersion=<version>` to choose Paper. Use `-PplatformTestVersion=1.9.4 -PplatformTestJavaVersion=8` for Java 8 startup.
- Supply `-PplatformTestServerJar=<jar>` for a specific server build. For an unsupported platform check, supply the Spigot or CraftBukkit jar and set `-PplatformTestExpectedPaper=false`.
- The observer requires fresh OCM data under `run/platform-<run-name>`. The run name defaults to the server version. Set `-PplatformTestRunName=<run-name>` for a fresh fixture and `-PplatformTestServerPort=<port>` if the loopback port conflicts.
- For a real network check with standalone PacketEvents, set `-PplatformTestPacketEventsJar=<jar> -PplatformTestExpectedStandalonePacketEvents=true`. Without those properties the observer tests OCM’s bundled backend.
- Read the Gradle verdict and the observer’s `plugins/OldCombatMechanicsPlatformObserver/test-results.txt` file in the corresponding run directory.

## Public API smoke

Run `./gradlew apiSmokeTest` to check the published API from a separate Java plugin. Set `-PapiSmokeTestMinecraftVersion=<version>` to change the server. The run uses `run/api-smoke-<version>`, excludes the integration-test plugin jar and checks `plugins/OldCombatMechanicsApiSmokeTest/test-results.txt`.

## Folia

Run the observer with a matching Folia jar and version.

~~~sh
./gradlew foliaTest -PfoliaTestServerJar=<jar> -PfoliaTestVersion=<version>
~~~

Add `-PfoliaTestPacketEventsJar=<jar>` to require the standalone PacketEvents backend. The mob cases exercise region ownership, reload across two regions, preservation of the accepted native immunity baseline when the last damage module is disabled, and queued visits that must leave mobs untouched after a rejected configuration disables OCM.

For the player cases, add `-PfoliaTestWithPlayers=true` and connect real clients named `OCMFoliaLow` and `OCMFoliaHigh` to the loopback server on port 25576 by default. Keep them online through shutdown. The cases cover overlapping attack cooldowns, remote arrow knockback against native Punch controls with resistance, custom-distance chorus teleports, reload and world changes.

For offhand cleanup, `FoliaObserverPlayers.withPendingShieldRestore` forces the restore timer due and checks that a replacement from another plugin survives before queued region cleanup. Include late death cancellation and inventory retention decisions in the player checks. See [offhand ownership](../../item-mechanics/references/offhand-ownership.md).

Use `-PfoliaTestRunName=<run-name>` for an isolated `run/folia-<run-name>` fixture or `-PfoliaTestServerPort=<port>` for a port conflict. Confirm the Gradle verdict and the observer summary in `plugins/OldCombatMechanicsFoliaObserver/test-results.txt`. Report whether the player cases ran. For implementation constraints on region work, see [plugin-lifecycle](../../plugin-lifecycle/SKILL.md).
