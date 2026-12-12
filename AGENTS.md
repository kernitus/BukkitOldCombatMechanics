# OldCombatMechanics

Keep guidance current in the same change as the behaviour it describes. Put repository-wide rules and skill routing here, workflow decisions in the relevant `SKILL.md`, and specialist detail in a linked reference. Give each rule one home. Leave completed investigations, run reports and temporary release instructions out of maintained guidance.

**Update [README.md](README.md) in the same change** whenever you add, change or remove user-facing features, configuration options, commands or supported platforms. Include new modules in the configurable features list.

## Repository rules

- Use British English. Follow [the contribution guide](.github/CONTRIBUTING.md) and prefer Kotlin for new classes where practical.
- Keep changes simple. Reuse existing modules and adapters, avoid repeated work on hot paths and measure performance claims against the expected workload.
- OldCombatMechanics requires Paper or a compatible fork. Plain Spigot and CraftBukkit are rejected at startup. Use Bukkit scheduling on ordinary Paper and the owning region for entity and block operations on Folia.
- Build with JDK 25 using the Gradle wrapper and pinned Paper API. Production Java and Kotlin must compile against the Java 8 API. Keep parallel Kotlin code generation enabled.
- Prefer supported public Bukkit, Spigot or Paper APIs. Detect capabilities independently because forks can backport them. Use NMS, reflection or packets only for documented gaps. Load fallbacks lazily and isolate failures so working public paths and unrelated features remain available.
- Keep PacketEvents types behind the adapters shared by the standalone plugin and the relocated bundled copy.
- Resolve paths relative to the repository, plugin data folder or server run directory. Never hard-code absolute paths in production code or tests.
- Development targets `master`. Use a single Conventional Commit subject with a useful scope and include the ticket number for issue-driven work. Release Please uses the subject in the changelog, so make it understandable without the prefix.

## Mandatory skill routing

Read each matching skill before doing that part of the task. Follow a link to another skill or reference only when its stated condition applies. When several areas overlap, start with the one that owns the behaviour and consult the others as needed. A link does not authorise additional work.

| When the task involves | Read |
| --- | --- |
| GitHub issue triage, issue selection, reproduction or planning regression coverage | [github-issue-investigation](.agents/skills/github-issue-investigation/SKILL.md) |
| Damage, immunity, armour, enchantments, critical hits, attack speed, knockback, healing or effect calculations | [combat-calculations](.agents/skills/combat-calculations/SKILL.md) |
| Projectile launches and flight, thrown potions, ender pearls, fishing hooks or chip damage | [projectile-mechanics](.agents/skills/projectile-mechanics/SKILL.md) |
| Sword blocking, shields, equipment swaps, offhand items, reach, tooltips, crafting or consumables | [item-mechanics](.agents/skills/item-mechanics/SKILL.md) |
| Startup, shutdown, reload sequencing, listeners, plugin hooks, storage, the plugin updater or Folia scheduling | [plugin-lifecycle](.agents/skills/plugin-lifecycle/SKILL.md) |
| `config.yml`, module assignments, options, modesets, permissions, player overrides or migrations | [module-config-change](.agents/skills/module-config-change/SKILL.md) |
| Java 8, server differences, feature detection, NMS, reflection, PacketEvents, fake players or legacy fallbacks | [compatibility-strategy](.agents/skills/compatibility-strategy/SKILL.md) |
| Choosing, writing, registering, running or diagnosing integration tests and live server checks | [integration-test-verification](.agents/skills/integration-test-verification/SKILL.md) |
| Dependabot, dependency or GitHub Actions updates, dependency release notes, dependency licences or dependency validation | [dependabot-pr-review](.agents/skills/dependabot-pr-review/SKILL.md) |
| Formatting, linting, Spotless, hooks, pre-commit validation, staging or commit messages | [commit-preparation](.agents/skills/commit-preparation/SKILL.md) |
| PR titles, descriptions, change summaries, reviewer notes, risks or validation sections | [pr-draft-summary](.agents/skills/pr-draft-summary/SKILL.md) |
| Changelog entries, GitHub release notes or Release Please release prose | [user-facing-changelog](.agents/skills/user-facing-changelog/SKILL.md) |
| Release workflows, supported versions, project licensing, assets or release handoffs for GitHub, Hangar, CurseForge, BukkitDev or Spigot | [release-readiness-review](.agents/skills/release-readiness-review/SKILL.md) |

## Implementation and validation

1. Plan the behaviour and the narrowest meaningful check. In the red phase change only tests, then in the green phase change only production code. Refactor separately while keeping behaviour and tests intact.
2. Run focused checks and inspect the result. Parallelise independent tests with bounded concurrency. Isolate mutable fixtures and order server runs that share a port.
3. Use `./gradlew check` for formatting, test compilation and unit tests. CI runs `./gradlew build` to include the shaded plugin. Live tests run separately with `./gradlew integrationTest` or a selected task such as `./gradlew integrationTest1_21_11`.
4. Never disable, skip, weaken or version-gate tests to obtain a pass. Fix the cause or report the blocker unless the user explicitly approves reduced coverage. Check actual test counts before accepting filtered results.
5. Root and user-facing agents must never open `build/integration-test-logs/*.log` directly. Start with console summaries and `plugins/OldCombatMechanicsTest/test-failures.txt`. Only sub-agents may inspect those logs, and only for necessary integration test triage or when explicitly requested.
