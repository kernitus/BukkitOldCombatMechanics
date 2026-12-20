---
name: plugin-lifecycle
description: Work on OldCombatMechanics startup, shutdown, reload, Folia scheduling, storage, listener registration, hooks, PacketEvents lifecycle or the updater.
---

# Plugin lifecycle

Trace when the affected state is acquired, published and released. Check both ordinary Paper and Folia when work crosses a scheduler boundary. Keep cleanup in place until the owning thread or region can apply it.

## Choose a reference

- For platform detection, the PacketEvents backend, plugin hooks, player storage or updater, read [startup and shutdown](references/startup-and-shutdown.md).
- For region ownership, config publication, listener registration or disable and reload races, read [Folia and reload](references/folia-and-reload.md).

## Related skills

- For class loading, optional APIs or native fallbacks, read [compatibility-strategy](../compatibility-strategy/SKILL.md).
- For assignment validation, migrations or modeset rules, read [module-config-change](../module-config-change/SKILL.md).
- For owned item state, read [item-mechanics](../item-mechanics/SKILL.md).
- For damage listener order and immunity, read [combat-calculations](../combat-calculations/SKILL.md).
- For platform startup and live region validation, read [integration-test-verification](../integration-test-verification/SKILL.md).
