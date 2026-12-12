---
name: compatibility-strategy
description: Choose and verify Java 8, Paper and fork compatibility paths, including optional APIs, NMS, reflection, PacketEvents, legacy servers and fake players.
---

# Compatibility strategy

Identify the operation the plugin needs and the earliest runtime that will load the affected class. Check the pinned API and the actual server implementations on either side of the capability boundary. Backports make version numbers unreliable evidence.

## Choosing an implementation

1. Use a supported public API when it provides the required behaviour. Check the [public API audit](references/public-api-audit.md) before changing native projectile insertion, launch identity or movement, damage and regeneration attribution, or blocking recalculation. Recheck the documented gaps against the target runtime.
2. On types present everywhere, prefer a direct call with a cached, narrow linkage fallback such as `NoSuchMethodError`. Keep reflective invocation off hot paths when a direct call is safe.
3. Isolate optional classes and incompatible signatures behind adapters so legacy JVMs can load the caller. Prefer `utilities.reflection.Reflector` for native access. Avoid hard-coded versioned class names where discovery works. Document the missing public operation and preserve working legacy adapters.
4. Select each capability independently. A public success must never initialise its internal fallback. Only fall back after a compatibility failure. As in `SpigotFunctionChooser`, propagate ordinary logic failures without attempting the action twice. Contain unavailable adapters and give actionable diagnostics.
5. Keep Java compilation at `--release 8` and Kotlin at `-Xjdk-release=1.8` for production. Avoid newer JDK APIs such as collection factories and `Stream.toList()` even when the build JDK provides them.

## When to follow another route

- For client detection behind proxies or protocol translators, check the [client protocol evaluation](references/client-protocol-evaluation.md). Unknown protocol and missing PacketEvents users require distinct handling. For provider selection and cleanup, follow [plugin lifecycle](../plugin-lifecycle/SKILL.md).
- For Folia ownership or startup checks, use [plugin lifecycle](../plugin-lifecycle/SKILL.md). For version-dependent configuration defaults, use [module configuration](../module-config-change/SKILL.md).
- For fake players, read [native fixtures](../integration-test-verification/references/native-fixtures.md). For live verification, use [integration testing](../integration-test-verification/SKILL.md) to cover the public path and a representative fallback. Check native effects before claiming that a synthetic event demonstrates gameplay.
- For dependency compatibility, use [dependency review](../dependabot-pr-review/SKILL.md). For advertised platform coverage, use [release readiness](../release-readiness-review/SKILL.md).
