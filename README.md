<!--
     This Source Code Form is subject to the terms of the Mozilla Public
     License, v. 2.0. If a copy of the MPL was not distributed with this
     file, You can obtain one at https://mozilla.org/MPL/2.0/.
-->

<p align="center">
<img src="res/ocm-icon.png" width=320>
<img src="res/ocm-banner.png" width=1000>
</p>

## by kernitus and Rayzr522 [![Aggregate downloads](https://img.shields.io/endpoint?url=https://kernitus.github.io/BukkitOldCombatMechanics/downloads.json)](https://kernitus.github.io/BukkitOldCombatMechanics/download-stats.json)

Fine‑tune Minecraft combat, movement, and item balance without breaking your server. OldCombatMechanics is a free, open‑source toolkit for Paper and compatible forks that lets you mix 1.8‑style snappiness with modern features, per world and per player. It is built for PvP networks, minigames, BedWars/SkyWars-style games, duels, KitPvP, practice arenas, and mixed PvP/PvE worlds that need different combat rules in different places.

**Why servers pick OCM** ✨
- 🧩 **Modular:** enable only what you need: cooldowns, tool damage, knockback, shields, potions, reach, sounds, more.
- 🚀 **Performant:** lean listeners only enabled as needed; reflection lookups are cached and recurring tasks are minimised (shared where possible) to keep tick time low on busy PvP servers.
- 🗺️ **Modesets:** ship different rules for different worlds or players; perfect for PvP networks, BedWars/SkyWars-style minigames, duels, KitPvP, FFA, practice arenas, and mixed PvP/PvE.
- 🔌 **Plugin-friendly API:** integrate OCM with game logic by applying session-only per-player module overrides, managing player modesets, and checking whether modules are effectively enabled.
- ⏪ **Backwards‑friendly:** supports Paper 1.9 to latest, with Java 8 plugin bytecode; integrates cleanly with PlaceholderAPI and PacketEvents.
- ✅ **Tested for you:** targeted integration tests run on real Paper servers across legacy and modern versions.
- 💸 **Zero cost:** fully open source, optional basic telemetry (bStats only), no paywalls.

**Quick start** ⚡
1. Drop the jar into `plugins/` (Paper or a compatible fork, Minecraft 1.9+).
2. Restart and edit `config.yml` to pick your modules and modesets.
3. Use `/ocm reload` to apply changes.
4. Players can use `/ocm mode <name>` to choose their ruleset.

To delegate `/ocm reload`, grant both `oldcombatmechanics.commands` and `oldcombatmechanics.reload`. The full `oldcombatmechanics.*` grant includes both.

<p align="center">
  <a href="https://hangar.papermc.io/kernitus/OldCombatMechanics">
    <img src="res/paper.png" alt="Paper" height="100">
  </a>
  <a href="https://www.spigotmc.org/resources/19510/">
    <img src="res/spigot.png" alt="SpigotMC downloads" height="100">
  </a>
  <a href="https://dev.bukkit.org/projects/oldcombatmechanics">
    <img src="res/bukkit.png" alt="BukkitDev downloads" height="100">
  </a>
</p>

SpigotMC and BukkitDev are download venues; their listings do not imply support for plain Spigot or CraftBukkit from version 2.8.0 onwards.

<hr/>

## 🧰 Modesets
- Give each world a list of allowed modesets, even for one choice such as `[old]`. For example, you can offer 1.8-style PvP in an arena and keep vanilla rules in survival.
- Modeset names must be unique regardless of case. List the modules in each modeset, even if it contains just one. The first valid name in a world’s list is its default. An empty list allows all modesets. If every name is unknown, only global modules and explicit plugin overrides apply.
- Players can check their current modeset with `/ocm mode` and change it with `/ocm mode <name>`.
- If a player has no modeset or a reload removes their current modeset from the world, OCM selects the first modeset they can use there or clears their selection if none is permitted.
- With `mode-permissions.enabled` set to `true`, grant `oldcombatmechanics.modeset.<name>` for one modeset or `oldcombatmechanics.modeset.*` for all modesets. An explicit denial for a named modeset takes precedence. If no modeset is permitted on join or world change, only globally enabled modules and explicit plugin overrides apply to the player.

## 🏟 Built for minigames and PvP networks
- Run old-style combat in competitive arenas while keeping modern mechanics in lobbies, survival, or event worlds.
- Tailor rules for BedWars, SkyWars, duels, KitPvP, FFA, practice arenas, tournaments, and temporary events without splitting your network across extra plugins.
- Keep configuration readable for staff: combine world defaults, player-selected modesets, and targeted plugin overrides for special match phases.

## 🔌 Developer API
- OCM registers its API through Bukkit's services manager, so other plugins can look it up without depending on internal implementation classes.
- The current API supports session-only per-player module overrides, player modeset queries/changes, and events for reacting to OCM state changes.
- Plugins can also check whether a module is effectively enabled for a player after world rules, player choices, and overrides have been considered.
- Overrides are not persisted across restarts or reconnects; reapply them from your game state when needed.
- See [API.md](API.md) for dependency setup, `plugin.yml` guidance, method details, and Java/Kotlin examples.

## ⚙ Configurable Features
Features are grouped in `module`s as listed below, and can be individually configured and disabled. Disabled modules will have no impact on server performance.

#### ⚔ Combat
*Tweak timing, damage, and reach.*
- **Attack cooldown:** adjust or remove 1.9+ cooldown
- **Attack frequency:** set separate hit delays for players and mobs. On ordinary Paper, disabling OCM restores the previous delay for loaded mobs unless another plugin has changed it.
- **Tool damage:** pre-1.9 weapon values
- **Attack range (Paper 1.21.11+):** 1.8-style reach
- **Critical hits:** set the damage multiplier. Set `old-critical-hits.allow-sprinting` to `false` to prevent critical hits while sprinting.
- **Player regen:** tune regen rates

#### 🤺 Armour
*Balance defence and wear.*
- **Armour strength:** scale armour protection
- **Armour durability:** set wear from ordinary damage. When Paper reports wear before and after Unbreaking, OCM scales the server’s result to the configured amount without rerolling the enchantment.
- **Armour swapping** (`disable-armour-swapping`) prevents right-clicking armour or elytra from replacing worn equipment. Players can still fill empty slots and change gear in their inventory. The module is disabled by default.

#### 🛡 Swords & Shields
*Control block and sweep behaviour.*
- **Sword blocking:** right-click to block using the defender’s modeset. Paper 1.21.2+ can show the native blocking animation. When `sword-blocking.use-permission` is enabled, the defender needs `oldcombatmechanics.swordblock`.
- **Shield damage reduction:** scale shield protection
- **Sword sweep:** enable or disable sweeps
- **Sword sweep particles:** hide or show sweep visuals

#### 🌬 Knockback
*Shape knockback per source.*
- **Player knockback:** adjust PvP knockback
- **Fishing knockback:** fishing-rod knockback
- **Fishing rod velocity:** pull speed
- **Projectile knockback:** arrows and other projectiles
- **Bow boosting** lets unmounted players run into a short shot from their own main-hand Punch bow. Enable `relative-projectile-velocity` for those players and set `projectile-launch.bow-boost` to `true` in `config.yml`, then run `/ocm reload`. The option is off by default and requires Paper's shooter collision API. Native collision, damage and Punch still apply, and plugins can cancel the hit.

#### 🧙 Gapples & Potions
*Change consumable power.*
- **Golden apples:** customise effects and restore the enchanted golden apple recipe. Use `{}` for an empty effect mapping. Player crafting tables follow the player’s settings even after a reload. Automated crafters follow the world’s default modeset and `old-golden-apples.enchanted-golden-apple-crafting` for OCM’s recipe. Enabling `old-golden-apples.no-conflict-mode` bypasses these recipe checks.
- **Potion effects and duration:** restore old-style values. Use `{}` for an empty duration mapping. Throwing a splash or lingering potion changes the effects on the projectile and leaves any potions still in hand unchanged. Active Weakness follows the destination world’s combat rules when a player changes worlds.
- **Chorus fruit:** customise teleport range. The search considers ground above and below the player, respects the world’s minimum height, checks for walls and fluids around the player and preserves the player’s viewing direction. Older servers use stricter landing checks. If no safe spot is found, the original destination is kept.

#### ❌ New feature disabling
*Toggle later-version mechanics.*
- **Item crafting:** block selected items in player crafting grids and automated crafters. Crafters follow the rules for their world.
- **Offhand:** restrict which items players can hold in their offhand. On join or reload, blocked items return to the inventory. Any excess drops at the player’s feet.
- **New attack sounds:** mute new swing sounds
- **Ender pearl cooldown:** set the full interval between throws in seconds or remove the delay. On older servers that require a replacement pearl, successful throws keep the original velocity, play the throw sound and count towards pearl use.
- **Brewing stand refuel:** alter fuel use
- **Burn delay:** adjust fire tick delay

## 🔌 Compatibility & Testing
- Version 2.8.0 onwards requires Paper or a compatible fork such as Purpur, with the required Paper capabilities. Plain Spigot and CraftBukkit are rejected before configuration or combat modules initialise.
- Folia has been tested on Minecraft 1.21.11 and 26.3. Use `/ocm reload` to change settings or stop the server normally to remove OCM. A plugin manager that disables OCM while other regions are ticking cannot restore every online player’s inventory and attributes.
- When an arrow’s shooter is outside the victim’s Folia region, the server applies native knockback with Punch and the victim’s knockback resistance.
- With a custom chorus-fruit distance on Folia, protection plugins can veto the original teleport. OCM checks that the player fits at the destination without touching a wall or fluid. It searches loaded chunks and falls back to the native destination if it finds no safe candidate. A second `CHORUS_FRUIT` event lets plugins cancel or redirect the chosen move. Players can walk during the search, and an intervening teleport discards it. A successful move clears fall distance and wind-charge fall protection and restores the teleport particles, departure game event and arrival sound. Setting the distance to zero prevents chorus-fruit teleports and lets other consumables teleport normally. The default distance of eight blocks uses the normal server teleport.
- The supported Minecraft range remains 1.9 to latest. Paper 1.9.4 represents the 1.9 family in validation. Targeted checks include Paper 1.9.4, 1.12, 1.19.2, 1.21.11 and 26.3.
- Version 2.8.0 was the first stable release requiring Paper. Version 2.7.0 is the last release advertising Spigot support.
- Plugin classes retain Java 8 bytecode. Run the Java version required by your chosen server; modern Paper requires a newer JVM. Building OCM requires JDK 25, independently of the server JVM.
- Supported public APIs take priority, with optional capabilities detected independently. Legacy adapters remain where public APIs cannot preserve the required behaviour. See the [public API audit](.agents/skills/compatibility-strategy/references/public-api-audit.md).
- OCM uses the server’s standalone PacketEvents when it provides the required API and starts successfully. Otherwise OCM starts its bundled copy. The startup log identifies the selected version and explains any fallback. Attack-sound suppression, sweep-particle suppression and sword-blocking client detection use that copy across `/ocm reload`.
- Real-client sword animation and translated client protocol detection still need manual verification; server-side integration tests do not establish those results.
- Most plugins work fine with OCM. Targeted compatibility includes PlaceholderAPI (see [wiki](https://github.com/kernitus/BukkitOldCombatMechanics/wiki/PlaceholderAPI)) and MythicMobs no-knockback damage skills with old-player-knockback.

## 🧾 Licence
- Source code in this repository is under the Mozilla Public License 2.0 (MPL‑2.0).
- Pre-built jars bundle PacketEvents (GPLv3). Those binary distributions are provided under GPLv3 terms due to the included dependency.
- If you build a jar without PacketEvents, you may distribute that build under MPL‑2.0, subject to its terms.

## ⚡ Development Builds
Oftentimes a particular bug fix or feature has already been implemented, but a new version of OCM has not been released
yet. You can find the most up-to-date version of the plugin
on [Hangar](https://hangar.papermc.io/kernitus/OldCombatMechanics/versions?channel=Snapshot&platform=PAPER).


## 🤝 Contributions
If you are interested in contributing, please [check this page first](.github/CONTRIBUTING.md).

## 🍺 Donations
If this project has helped you in any way, consider sending over a beer. The project will always remain free!

[![ko-fi](https://ko-fi.com/img/githubbutton_sm.svg)](https://ko-fi.com/kernitus)
<hr/>

<a href="https://bstats.org/plugin/bukkit/OldCombatMechanics">
    <img src="https://bstats.org/signatures/bukkit/OldCombatMechanics.svg" alt="bStats">
</a>
