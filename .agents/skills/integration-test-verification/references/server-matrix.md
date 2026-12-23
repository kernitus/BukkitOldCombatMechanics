# Paper integration matrix

Gradle launches Paper with the `OldCombatMechanics-<version>-tests.jar` plugin. `OCMTestMain` invokes Kotest 6 through `KotestRunner` and `KotestProjectConfig`. The test servers bind to loopback. Use the Gradle wrapper with JDK 25 for compilation and let Gradle select each server JVM.

| Purpose | Command or option |
| --- | --- |
| Run the default matrix | `./gradlew integrationTest` |
| Choose versions | `./gradlew integrationTest -PintegrationTestVersions=1.19.2,1.21.11,1.12` |
| Run one registered version | `./gradlew integrationTest1_9_4` |
| Override the server jar for one version | `./gradlew integrationTest -PintegrationTestVersions=1.21.11 -PintegrationTestServerJar=build/test-servers/<server>.jar` |
| Pass spec and test filters through the wrapper | `scripts/run-integration-matrix.sh -v 1.21.11 -s '*SpecName*' -t '*case name*'` |
| Get a starting matrix from changed paths | `scripts/suggest-integration-matrix.sh [changed-path ...]` |

Individual task names replace version punctuation with underscores. Gradle registers them for the selected or default matrix. Each server binds to a free port chosen by the system, and one Gradle run starts up to three servers at once. With `integrationTest`, every version runs and reports even when another version fails. Set `-PintegrationTestParallelServers=<count>` to suit the available memory, allowing 3 GB per server. Separate Gradle runs reuse the same build outputs and per-version fixture directories, so put every version in one run and keep parallel compilation enabled.

Use Paper 1.9.4 to represent the 1.9 family. Include legacy and modern servers when a fallback changes. Choose a supported version capable of exercising the relevant API for packet adapters, item components or damage tags. Kotest needs Java 17 or newer. The test launcher defaults to Java 17 before Paper 1.20.5 and Java 25 from 1.20.5. Through 1.16, Gradle downloads the vanilla jar to `run/<version>/cache/mojang_<version>.jar` and prepares a patched Paper jar with Paperclip in patch-only mode. Choose an explicit server jar for compatible-fork runs or a prepared test fixture. Verify Java 8 startup separately with [Platform probes](platform-probes.md).

## Select cases and interpret results

- Combine alternatives in one quoted regex, for example `-Dkotest.filter.specs='*(First|Second)IntegrationTest'`. The active runner intersects comma-separated filters. Use `kotest.filter.tests` to narrow cases within a spec.
- The runner records selected, finished and skipped leaf cases in `test-counts.txt` and rejects zero selected cases in a filtered run. Verify nonzero counts and confirm the intended assertions executed. A case that returns early can count as finished. Distinguish such cases and explicit absent-capability skips from cases outside the filter.
- Under `run/<version>/plugins/OldCombatMechanicsTest/`, require `PASS` in `test-results.txt` and check `test-failures.txt` for compact failure details. `checkTestResults<version>` fails on a missing or non-passing result. `scripts/summarise-integration-results.sh` reads the compact result and failure files across run directories. Match results to the current invocation.
- If the compact output proves insufficient, follow the repository’s full log access rule. Gradle reports the path under `build/integration-test-logs/`.

## Select the packet backend

The default test jar relocates PacketEvents references to OCM’s bundled copy without including a second PacketEvents implementation. Add `-PintegrationTestStandalonePacketEventsJar=<jar>` to install the standalone plugin and package test classes with their original PacketEvents names. Run both backends when validating backend selection, reload or listener ownership. Use [Platform probes](platform-probes.md) to verify actual network dispatch.
