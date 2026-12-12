---
name: integration-test-verification
description: Select, run, author and triage live Paper and Folia integration tests, Kotest specs, native fixtures and startup or API smoke probes for OldCombatMechanics.
---

# Integration test verification

- Select the smallest set of specs and server versions that exercises the changed behaviour and each relevant capability boundary. Use native gameplay for claims about native dispatch, physics or numerical results. Use the existing synthetic fixtures for isolated event and listener behaviour.
- Add new integration specs under `src/integrationTest/kotlin` and register them in `KotestRunner.withClasses(...)`. Autoscan is disabled. Drive state changes on the server thread or owning Folia region as appropriate. Restore fixture state and verify that asynchronous work has finished before asserting its effects.
- Start triage with Gradle’s compact result, the parsed case counts and `plugins/OldCombatMechanicsTest/test-failures.txt` within the affected run directory. Follow the repository’s log access and test integrity rules. Report capability skips separately from executed cases and tests excluded by a filter.
- For documentation-only changes, check the affected documents and links without starting a server.

## Choose a reference

- For Gradle commands, Java selection, Kotest filters, backend variants and compact results, see [Server matrix](references/server-matrix.md).
- For Java 8 startup, unsupported platform rejection, real network checks, API smoke or Folia observers, see [Platform probes](references/platform-probes.md).
- For fake players, native entity ticks, command damage and synthetic packet events, see [Native fixtures](references/native-fixtures.md).

## Related skills

- For linkage failures, public API selection or legacy fallbacks, use [compatibility-strategy](../compatibility-strategy/SKILL.md).
- For migration fixtures or tests that change modesets, permissions and module assignments, use [module-config-change](../module-config-change/SKILL.md).
- For expected damage, attack recharge or knockback, use [combat-calculations](../combat-calculations/SKILL.md).
- For real projectile flight, launch attribution or fishing fixtures, use [projectile-mechanics](../projectile-mechanics/SKILL.md).
- For sword blocking, offhand ownership or item component fixtures, use [item-mechanics](../item-mechanics/SKILL.md).
- For reload, startup, shutdown or Folia region ownership, use [plugin-lifecycle](../plugin-lifecycle/SKILL.md).
