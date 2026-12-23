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

Fine‑tune Minecraft combat, movement, and item balance without breaking your server. OldCombatMechanics is a free, open‑source toolkit for Paper, its forks and Spigot that lets you mix 1.8‑style snappiness with modern features, per world and per player. It is built for PvP networks, minigames, BedWars/SkyWars-style games, duels, KitPvP, practice arenas, and mixed PvP/PvE worlds that need different combat rules in different places.

**Why servers pick OCM** ✨
- 🧩 **Modular:** enable only what you need: cooldowns, tool damage, knockback, shields, potions, reach, sounds, more.
- 🚀 **Performant:** lean listeners only enabled as needed; reflection lookups are cached and recurring tasks are minimised (shared where possible) to keep tick time low on busy PvP servers.
- 🗺️ **Modesets:** ship different rules for different worlds or players; perfect for PvP networks, BedWars/SkyWars-style minigames, duels, KitPvP, FFA, practice arenas, and mixed PvP/PvE.
- 🔌 **Plugin-friendly API:** integrate OCM with game logic by applying session-only per-player module overrides, managing player modesets, and checking whether modules are effectively enabled.
- ⏪ **Backwards‑friendly:** supports Minecraft 1.9 to latest, with Java 8 plugin bytecode; integrates cleanly with PlaceholderAPI and PacketEvents.
- ✅ **Tested for you:** integration tests run on real Paper servers across old and new Minecraft versions for every release.
- 💸 **Zero cost:** fully open source, optional basic telemetry (bStats only), no paywalls.

**Quick start** ⚡
1. Drop the jar into `plugins/` (Paper, a Paper fork or Spigot, Minecraft 1.9+).
2. Restart and edit `config.yml` to pick your modules and modesets.
3. Use `/ocm reload` to apply changes.
4. Players can use `/ocm mode <name>` to choose their ruleset.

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

<hr/>

## 🧰 Modesets
- A modeset is a named list of modules. Each world has a list of allowed modesets, and the first is its default.
- Players check their modeset with `/ocm mode` and change it with `/ocm mode <name>`, so you can offer 1.8-style PvP in an arena and keep vanilla rules in survival.
- Optional permissions control which modesets each player can choose.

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
Features are grouped in `module`s as listed below, and can be individually configured and disabled. Disabled modules will have no impact on server performance. Every option is explained in `config.yml`.

#### ⚔ Combat
*Tweak timing, damage, and reach.*
- **Attack cooldown:** adjust or remove 1.9+ cooldown
- **Attack frequency:** set hit delays for players and mobs
- **Tool damage:** pre-1.9 weapon values
- **Attack range (Paper 1.21.11+):** 1.8-style reach
- **Critical hits:** set the multiplier and allow or block sprinting crits
- **Player regen:** tune regen rates

#### 🤺 Armour
*Balance defence and wear.*
- **Armour strength:** scale armour protection
- **Armour durability:** change durability loss
- **Armour swapping:** stop right-clicks replacing worn armour

#### 🛡 Swords & Shields
*Control block and sweep behaviour.*
- **Sword blocking:** right-click to block, with the native animation on Paper 1.21.2+
- **Shield damage reduction:** scale shield protection
- **Sword sweep:** enable or disable sweeps
- **Sword sweep particles:** hide or show sweep visuals

#### 🌬 Knockback
*Shape knockback per source.*
- **Player knockback:** adjust PvP knockback
- **Fishing knockback:** fishing-rod knockback
- **Fishing rod velocity:** pull speed
- **Projectile knockback:** arrows and other projectiles

#### 🏹 Projectiles
*Restore 1.8 launch behaviour.*
- **Projectile trajectory:** 1.8 spread, direction and launch speed; full support needs Paper
- **Projectile shoot offset:** 1.8 launch position; thrown projectiles need Paper
- **Relative projectile velocity:** launches ignore the shooter's movement; full support needs Paper
- **Bow boosting (Paper):** run into your own Punch arrow for a speed boost

#### 🧙 Gapples & Potions
*Change consumable power.*
- **Golden apples:** customise effects and restore the enchanted golden apple recipe
- **Potion effects and duration:** old-style values
- **Potion throwing:** 1.8 splash potion launch speed, angle and position
- **Chorus fruit:** set teleport range, hunger and saturation

#### ❌ New feature disabling
*Toggle later-version mechanics.*
- **Item crafting:** block selected items from being crafted
- **Offhand:** restrict which items players can hold in their offhand
- **New attack sounds:** mute new swing sounds
- **Ender pearl cooldown:** set or remove the delay between throws
- **Brewing stand refuel:** alter fuel use
- **Burn delay:** adjust fire tick delay

## 🔌 Compatibility
- Runs on Paper, Paper forks such as Purpur, and Spigot, on Minecraft 1.9 to latest. Paper is recommended: some modules need it, as marked in `config.yml`.
- Folia is supported.
- Use the Java version your server requires; the plugin itself needs only Java 8.
- PacketEvents is bundled. OCM uses the server's standalone PacketEvents instead when it is compatible.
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
