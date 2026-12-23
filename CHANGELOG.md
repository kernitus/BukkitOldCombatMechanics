# Changelog

## [2.9.0](https://github.com/kernitus/BukkitOldCombatMechanics/compare/v2.8.1...v2.9.0) (2026-12-23)


### Features

* **armour:** add an option to prevent right-click armour swaps ([#723](https://github.com/kernitus/BukkitOldCombatMechanics/issues/723)) ([8d46b8b](https://github.com/kernitus/BukkitOldCombatMechanics/commit/8d46b8b6e18229291819974e8402cd613d899510))
* **compatibility:** support Minecraft 26.4 and 26.4.1 ([bf56573](https://github.com/kernitus/BukkitOldCombatMechanics/commit/bf565730d8a31371b8864148e3de604d7f20197f))
* **folia:** run combat mechanics on Folia servers ([#708](https://github.com/kernitus/BukkitOldCombatMechanics/issues/708)) ([19d0268](https://github.com/kernitus/BukkitOldCombatMechanics/commit/19d0268e1be4c43ad88edf1fb06235a7960cce49))
* **packets:** reuse the server's PacketEvents when compatible ([#998](https://github.com/kernitus/BukkitOldCombatMechanics/issues/998)) ([7687da8](https://github.com/kernitus/BukkitOldCombatMechanics/commit/7687da836ace7a2ac85e37beda4384dd17d3d9ae))
* **projectiles:** restore optional 1.8-style running bow boosts ([#721](https://github.com/kernitus/BukkitOldCombatMechanics/issues/721)) ([c7ccffe](https://github.com/kernitus/BukkitOldCombatMechanics/commit/c7ccffe113128fdf451a026a1797d86436258c19))
* support Spigot again and label features that need Paper ([5fe3319](https://github.com/kernitus/BukkitOldCombatMechanics/commit/5fe33194872480bb278d8ed46d3fa1d33adbb05e))


### Bug Fixes

* **api:** deliver events to force-enabled player modules ([618a0b7](https://github.com/kernitus/BukkitOldCombatMechanics/commit/618a0b7c4b001d03522c9ff3c4313be9efb530fb))
* **apples:** apply effects and cooldowns after consumption is accepted ([2c0b4fd](https://github.com/kernitus/BukkitOldCombatMechanics/commit/2c0b4fdada0e569c4420da03cf5739b174e5cd70))
* **apples:** discard effects and cooldowns when another listener replaces the apple ([672d5dd](https://github.com/kernitus/BukkitOldCombatMechanics/commit/672d5dde92f0b7f8ad33cde9623acfa1e6ec9dd3))
* **apples:** distinguish enchanted apples in legacy cooldown checks ([48d4fb4](https://github.com/kernitus/BukkitOldCombatMechanics/commit/48d4fb42fa6e54d83300547077c618f7e89c24b9))
* **apples:** preserve potion changes made by other plugins ([f8af77f](https://github.com/kernitus/BukkitOldCombatMechanics/commit/f8af77f54af074ecf645ffa98e2193fe805501b6))
* **apples:** report shared cooldowns from the latest consumption ([b25eae9](https://github.com/kernitus/BukkitOldCombatMechanics/commit/b25eae9b697c26c2058b874c506a7bf4b6415530))
* **armour:** apply Protection to burning, drowning and suffocation on legacy servers ([174bafd](https://github.com/kernitus/BukkitOldCombatMechanics/commit/174bafd8415085536fe24d8d1122e1d0e6ecb026))
* **armour:** apply Protection to elytra collisions and cramming on legacy servers ([91fa215](https://github.com/kernitus/BukkitOldCombatMechanics/commit/91fa2159590acda2c249f1278a09f7dc38943812))
* **armour:** combine custom and stock modifiers on legacy Paper ([9a53ec6](https://github.com/kernitus/BukkitOldCombatMechanics/commit/9a53ec6701ca9eb7114f355d0ff538d685396f74))
* **armour:** honour modifiers that reduce armour protection to zero ([de52746](https://github.com/kernitus/BukkitOldCombatMechanics/commit/de52746a865847f20ff124669e7a249289b519db))
* **armour:** preserve native Unbreaking outcomes when scaling durability loss ([da38988](https://github.com/kernitus/BukkitOldCombatMechanics/commit/da38988756ed21c20f4efd3de1e5dff983077154))
* **armour:** respect removed and customised armour components ([e017d95](https://github.com/kernitus/BukkitOldCombatMechanics/commit/e017d958e38586f600e8a55e6ac7e71a1e747fb0))
* **armour:** roll Protection points uniformly across the legacy range ([f1449a7](https://github.com/kernitus/BukkitOldCombatMechanics/commit/f1449a7090d5c630ee9d2d40c23747ed5ca9de03))
* **build:** prepare legacy Paper for Kotest and run only requested servers ([a635ab0](https://github.com/kernitus/BukkitOldCombatMechanics/commit/a635ab04f586b876f97d09272dd365170b33dfb9))
* **chorus-fruit:** check the full landing area and preserve facing across build heights ([233420f](https://github.com/kernitus/BukkitOldCombatMechanics/commit/233420fa7e4dfa36f6caa6a7406c98ba3c888527))
* **chorus:** honour food event vetoes and later nutrition changes ([b8b9caf](https://github.com/kernitus/BukkitOldCombatMechanics/commit/b8b9caff580f92569b02ef1cf3487c83d75edb06))
* **chorus:** withhold nutrition for cancelled or replaced fruit ([4f12ebe](https://github.com/kernitus/BukkitOldCombatMechanics/commit/4f12ebe8e06a19423e10455828ce5a3e804fc5d2))
* **combat:** restore mob hit delays when Paper disables the plugin ([c983f30](https://github.com/kernitus/BukkitOldCombatMechanics/commit/c983f30a5c5c563131f376ca450a95579658c3ee))
* **config:** keep the active settings when a reload fails ([5ab2fb1](https://github.com/kernitus/BukkitOldCombatMechanics/commit/5ab2fb1e0db2295ec7dd3a76fe0a0be904ce24bd))
* **config:** preserve custom map entries during upgrades ([5993d10](https://github.com/kernitus/BukkitOldCombatMechanics/commit/5993d1031cd691e39d1b2a42fc9c9c868b85def8))
* **config:** reject duplicate module entries on reload ([5ce997b](https://github.com/kernitus/BukkitOldCombatMechanics/commit/5ce997b313b0200173627f3bc727c741bde421fa))
* **config:** stop failed upgrades without retrying recursively ([0748063](https://github.com/kernitus/BukkitOldCombatMechanics/commit/0748063e2dc661f8714ae3e126e4ed4818467c60))
* **cooldown:** preserve attack speed after cancelled hand and hotbar swaps ([dc951b8](https://github.com/kernitus/BukkitOldCombatMechanics/commit/dc951b80ead7ffd7276b52e0e36fbf7df51dea20))
* **cooldown:** preserve custom attack speed on unrelated module overrides ([80de6de](https://github.com/kernitus/BukkitOldCombatMechanics/commit/80de6de3fd7bf9e689804dfa203c3e88a5806007))
* **cooldown:** recalculate attack speed from the held item after respawn ([a1cf3da](https://github.com/kernitus/BukkitOldCombatMechanics/commit/a1cf3da66cc438ce6a5b01bdf6cb6f081ea39f7a))
* **cooldown:** restore generic attack speed when a held weapon breaks ([ef2a0f1](https://github.com/kernitus/BukkitOldCombatMechanics/commit/ef2a0f19d65b0411e6467d7f468266d9c3bc6813))
* **cooldown:** restore the attack speed displaced by the plugin on Paper ([a96b513](https://github.com/kernitus/BukkitOldCombatMechanics/commit/a96b513cfbec9ec0760b49731f35685fda0d1135))
* **cooldown:** update attack speed after inventory transfers and drops ([7272317](https://github.com/kernitus/BukkitOldCombatMechanics/commit/72723172ec4b88f7b85f4dab4ee5eaa4ae179edc))
* **cooldown:** update attack speed after throwing a trident ([97118cd](https://github.com/kernitus/BukkitOldCombatMechanics/commit/97118cdb28e9f8b17a49428316ff083f2309a504))
* **crafting:** enforce enchanted golden apple restrictions after reload ([58fc7c5](https://github.com/kernitus/BukkitOldCombatMechanics/commit/58fc7c54a1198a73c3d2c16fbac06c487cafc899))
* **crafting:** enforce item and enchanted golden apple restrictions in automated crafters ([ef4e3a9](https://github.com/kernitus/BukkitOldCombatMechanics/commit/ef4e3a969bf77b29c925094ca039979f52f8e119))
* **critical-hits:** honour the sprinting setting on melee attacks ([375bd0e](https://github.com/kernitus/BukkitOldCombatMechanics/commit/375bd0eca69d7f26e7980f6ecc7fdbd888e5725e))
* **damage:** apply attack strength once to enchantment bonuses ([00a8129](https://github.com/kernitus/BukkitOldCombatMechanics/commit/00a812970e3111644775957e38b93d95c6257b87))
* **damage:** recognise undead horse variants on legacy Paper ([786445b](https://github.com/kernitus/BukkitOldCombatMechanics/commit/786445b9d0afe96aeb2a0860bde5a48d33f84f54))
* **damage:** separate Smite and Bane of Arthropods bonuses from weapon damage ([fb8407f](https://github.com/kernitus/BukkitOldCombatMechanics/commit/fb8407fa03c8c674985d81742e451f61f4702c4a))
* **folia:** honour chorus teleport vetoes and preserve offhand items during reload ([#708](https://github.com/kernitus/BukkitOldCombatMechanics/issues/708)) ([1247ae6](https://github.com/kernitus/BukkitOldCombatMechanics/commit/1247ae6695391f4863fe0602b7d2d9cccce587d0))
* **folia:** preserve offhand items, combat immunity and safe chorus landings ([#708](https://github.com/kernitus/BukkitOldCombatMechanics/issues/708)) ([6038e8c](https://github.com/kernitus/BukkitOldCombatMechanics/commit/6038e8c808a4da8e61d46b993e9e7f02a9199300))
* **folia:** restore chorus teleport effects, offhand items and attack speed ([#708](https://github.com/kernitus/BukkitOldCombatMechanics/issues/708)) ([a9ad65c](https://github.com/kernitus/BukkitOldCombatMechanics/commit/a9ad65cbfc85a12a09489b5e31890a510c39e9a6))
* **hooks:** unregister PlaceholderAPI before closing player storage ([c86f014](https://github.com/kernitus/BukkitOldCombatMechanics/commit/c86f01471e10f63e658c36e3547b9bc62c63b126))
* **immunity:** preserve custom mob hit delays across reloads and world changes ([a6fd832](https://github.com/kernitus/BukkitOldCombatMechanics/commit/a6fd832898988b84667c72df6db1cc48fea032bf))
* **immunity:** update player hit delays when modesets or overrides change ([253df37](https://github.com/kernitus/BukkitOldCombatMechanics/commit/253df37baa56c44ffe29671dd04721b427801812))
* **knockback:** preserve arrow knockback after same-tick melee on Paper 1.12.2 ([#708](https://github.com/kernitus/BukkitOldCombatMechanics/issues/708)) ([296af97](https://github.com/kernitus/BukkitOldCombatMechanics/commit/296af97299a4ac07c2a8e46ab3471ba384c7da8f))
* **modesets:** retain world restrictions when an unload is cancelled ([c2eb0e2](https://github.com/kernitus/BukkitOldCombatMechanics/commit/c2eb0e2e340a649b66ef171feffb81beff07ef7d))
* **modesets:** validate configuration and reconcile online selections on reload ([b79ff2f](https://github.com/kernitus/BukkitOldCombatMechanics/commit/b79ff2f3e0bae53f0285b11ac9bd2d25238a763b))
* **offhand:** enforce restrictions on join and reload and refresh returned weapons ([f52ad03](https://github.com/kernitus/BukkitOldCombatMechanics/commit/f52ad0392df738d9ffdc12720306b72955dde4bf))
* **packets:** decode named sound identifiers on legacy servers ([13594c6](https://github.com/kernitus/BukkitOldCombatMechanics/commit/13594c661b77c10363b41e64af472244e3389ab3))
* **pearls:** preserve launch effects and enforce cooldowns only on successful throws ([0a580fa](https://github.com/kernitus/BukkitOldCombatMechanics/commit/0a580faf4e8ea87e607fc95950dd76606d4c96e0))
* **pearls:** preserve native throws when removing the cooldown ([c1ba51b](https://github.com/kernitus/BukkitOldCombatMechanics/commit/c1ba51b4e335428cd9050d86e27956424c5de497))
* **permissions:** honour modeset restrictions and wildcard grants for modesets and reload ([2416fb1](https://github.com/kernitus/BukkitOldCombatMechanics/commit/2416fb1583052a4fdbf078f1a3ce91e9ea7063c4))
* **potions:** adjust thrown potions without changing held items and refresh Weakness across worlds ([5ce25c4](https://github.com/kernitus/BukkitOldCombatMechanics/commit/5ce25c41983dad1c86d8a73ea1ef2d9cdf16da85))
* **projectiles:** resolve namespaced bow materials on legacy Paper ([a50808a](https://github.com/kernitus/BukkitOldCombatMechanics/commit/a50808a75cce185631e9821202a99d915f919e00))
* **range:** apply custom reach when a weapon enters an empty hand on pickup ([724ec1c](https://github.com/kernitus/BukkitOldCombatMechanics/commit/724ec1c8860313ee74bdd5b585a46f39cc4ac6d8))
* **range:** clear custom reach when weapons leave the selected slot ([ac1fd57](https://github.com/kernitus/BukkitOldCombatMechanics/commit/ac1fd579c2b4c588a6489edcc71aa2167176eaa3))
* **stats:** retain download counts after timeouts and incomplete responses ([09711bf](https://github.com/kernitus/BukkitOldCombatMechanics/commit/09711bf40592d7243585f8f73ae32f8727c97faa))
* **storage:** coalesce scheduled player saves ([ce1d742](https://github.com/kernitus/BukkitOldCombatMechanics/commit/ce1d742e96b7d47ce09d66d8c914b38d558cb16b))
* **storage:** preserve unreadable player data on startup ([a6e40a2](https://github.com/kernitus/BukkitOldCombatMechanics/commit/a6e40a22ab56e469de65022916f93a7c776b9e47))
* **storage:** replace player data only after a complete save ([29e5fa3](https://github.com/kernitus/BukkitOldCombatMechanics/commit/29e5fa3f8fd59fbba4105edda93ad5304b91cc83))
* **storage:** save consistent player snapshots in write order ([9b968a1](https://github.com/kernitus/BukkitOldCombatMechanics/commit/9b968a1757dc2a32e39b937b2122a6cf13dba67a))
* **sword-blocking:** respect defender permissions and modesets and protect offhand items ([6dab268](https://github.com/kernitus/BukkitOldCombatMechanics/commit/6dab2688a2bf73a0bcdf942a5b245bfaf5b907c5))
* **test:** suggest valid Kotest filters without excluding changed gameplay modules ([3bd756b](https://github.com/kernitus/BukkitOldCombatMechanics/commit/3bd756b4dcfebb45449b1208281a17cc89e55548))
* **updater:** notify the permitted player who triggered the update check ([76b24fe](https://github.com/kernitus/BukkitOldCombatMechanics/commit/76b24fe272e0c05ce2d4bdafaf5e08519f789ae0))
* **updater:** validate downloaded plugins before staging them for installation ([6064677](https://github.com/kernitus/BukkitOldCombatMechanics/commit/60646778684909e16e5b960c1d9073179d072da4))


### Performance

* **armour:** avoid unnecessary modifier lookups and debug calculations ([4097720](https://github.com/kernitus/BukkitOldCombatMechanics/commit/4097720b89c07820b18f3ea2d0ef926fd78fcfc5))
* **damage:** skip preattack capture while damage processing is inactive ([688a1dd](https://github.com/kernitus/BukkitOldCombatMechanics/commit/688a1ddf4a583425b7357b5be55b0c3790a362ed))
* **modesets:** read active player modesets directly from memory ([8a73b0e](https://github.com/kernitus/BukkitOldCombatMechanics/commit/8a73b0e81cec39a865bcd3202e42e6efbbdffc0c))
* **projectiles:** skip launch attribution when no correction applies ([3e6f635](https://github.com/kernitus/BukkitOldCombatMechanics/commit/3e6f6359fb8a883051bc114377ff8182f76d8844))

## [2.8.1](https://github.com/kernitus/BukkitOldCombatMechanics/compare/v2.8.0...v2.8.1) (2026-11-16)


This release fixes sword blocking, offhand inventory transfers and compatibility with custom attack-range components. Paper or a compatible fork remains required.

### Fixes

- Fixed swords being consumed while blocking on modern Paper. Blocking is silent, produces no eating particles and repairs affected swords created by earlier OCM builds. [#976](https://github.com/kernitus/BukkitOldCombatMechanics/issues/976).
- Fixed `disable-offhand` blocking permitted items when using the swap-hand shortcut inside an inventory. Inventory clicks and drags now respect the configured item restrictions. [#986](https://github.com/kernitus/BukkitOldCombatMechanics/issues/986).
- Attack-range updates and cleanup now preserve custom item components supplied by other plugins. OCM restores the material's default range only while the item still carries OCM's unchanged range settings.

Report issues on [GitHub](https://github.com/kernitus/BukkitOldCombatMechanics/issues).

## [2.8.0](https://github.com/kernitus/BukkitOldCombatMechanics/compare/v2.7.0...v2.8.0) (2026-10-26)

This release requires Paper or a compatible fork and adds projectile launch options, golden apple cooldown indicators and improved damage tooltips, alongside combat and compatibility fixes.

### Breaking compatibility change

- **Paper or a compatible fork is now required.** Plain Spigot and CraftBukkit are no longer supported and the plugin stops with an explanatory message before loading combat modules. The Minecraft support range remains 1.9 to latest, with Paper 1.9.4 used for the 1.9 family. Folia support is not included.

### Features and configuration

- Added three independently selectable projectile modules: `old-projectile-trajectory` restores legacy launch trajectories, `projectile-shoot-offset` restores legacy launch positions, and `relative-projectile-velocity` removes inherited shooter movement. All three are disabled by default. Enabled `old-potion-throwing` continues to control splash-potion launches independently. Unsupported servers preserve native launches; the launch-position fallback may approximate the first collision.
- Added `projectile-launch.custom-bows` for additional native bow materials registered by server forks. Vanilla bows remain eligible, and the setting does not turn other items into bows. [#970](https://github.com/kernitus/BukkitOldCombatMechanics/issues/970).
- Added optional golden apple cooldown overlays through `old-golden-apples.cooldown.show-item-cooldown`, disabled by default. On supported servers with separate normal and enchanted apple materials, the native indicator shows the remaining cooldown and prevents eating that apple type until it expires. [#966](https://github.com/kernitus/BukkitOldCombatMechanics/issues/966).
- Tool damage tooltips can now show the configured damage in the native attack-damage line on supported Paper versions, without changing combat attributes. `old-tool-damage.tooltip.enabled` controls both native display and lore; `tooltip.native-attribute` selects the native display where available. Custom attribute components retain their existing display and use the lore fallback. [#962](https://github.com/kernitus/BukkitOldCombatMechanics/issues/962).
- Added independent Paper sword-blocking reduction settings, `sword-blocking.generalDamageReductionAmount` and `generalDamageReductionPercentage`. Each omitted setting inherits its shield counterpart; actual shields and the legacy temporary-shield fallback retain their existing settings. [#975](https://github.com/kernitus/BukkitOldCombatMechanics/pull/975).

### Fixes

- Fixed incorrect melee and critical-hit damage on newer Paper builds, including 26.3, when the server resets attack cooldown before damage is processed.
- Corrected stronger repeated hits during damage immunity on newer Paper, including armour and absorption calculations, while preserving other plugins' damage adjustments.
- Fixed `old-armour-durability` applying ordinary-hit armour wear to explosions reported as custom damage on newer Paper. Explosions retain native armour wear, while ordinary hits still use the configured reduction.
- Fixed repeated player-attributed custom damage, such as `/damage ... by <player>`, incorrectly increasing when the damage type bypasses hit immunity. Custom damage also retains its supplied amount instead of being recalculated as a weapon attack. [#968](https://github.com/kernitus/BukkitOldCombatMechanics/issues/968).
- Fixed fractional potion durations being truncated to whole seconds. Durations now retain fractional seconds and round to the nearest game tick. [#973](https://github.com/kernitus/BukkitOldCombatMechanics/issues/973).
- Corrected blocking calculations for fractional damage and prevented OCM's tiny fishing and projectile knockback hits from being amplified by blocking.
- Corrected fishing-rod knockback direction and strength, prevented duplicate melee knockback, and preserved cancellation by other plugins.
- Restored legacy arrow base knockback where the server exposes the required knockback events, while preserving native Punch enchantment effects. Older servers without those events retain native arrow knockback.
- Corrected configured health-regeneration intervals and exhaustion handling, while preserving other plugins' changes to regeneration rates and healing events.
- Fixed temporary sword-blocking shields remaining after a reload disables the feature, without replacing unrelated offhand items.
- Fixed Paper sword blocking falling back unnecessarily when public item APIs work but internal compatibility code is unavailable. This addresses a related compatibility problem identified during [#976](https://github.com/kernitus/BukkitOldCombatMechanics/issues/976); the reported resource-pack visual glitch remains unverified.

### Compatibility

- Unrelated combat modules now remain available if PacketEvents fails. Warnings identify affected attack-sound suppression, sweep-particle suppression or sword client detection.
- Fishing-hook gravity and hooked targets now use available public APIs, retaining older-server fallbacks and the existing scheduled gravity correction.
- Known legacy limitations remain: on Paper 1.12, attacks triggered inside another damage handler and synthetic damage events can confuse attack-cooldown tracking. Paper 1.9.4 also retains known same-tick cooldown and potion-affected sword-sweep inaccuracies.

Report issues on [GitHub](https://github.com/kernitus/BukkitOldCombatMechanics/issues).

## [2.7.0](https://github.com/kernitus/BukkitOldCombatMechanics/compare/v2.6.0...v2.7.0) (2026-10-03)

This release adds configurable splash-potion throwing, fishing gravity and knockback friction, improves combat damage calculations, and restores compatibility with Minecraft 26.3.

### Configuration

- Added `old-potion-throwing` to restore 1.8-style player splash-potion launches independently of `old-potion-effects`. Configure launch speed, angles, position offsets, gravity and whether potions inherit player movement. The module is included in the default `old` modeset; lingering potions, witches and dispensers keep their native launches. [#844](https://github.com/kernitus/BukkitOldCombatMechanics/issues/844).
- Added `fishing-rod-velocity.gravity`, defaulting to the 1.8 value of `0.04`, to adjust how quickly fishing hooks fall while preserving native water behaviour.
- Added `old-player-knockback.knockback-friction` to control how much existing velocity remains before each hit adds knockback. The default `2.0` retains half the velocity on each axis and preserves the previous behaviour. [#847](https://github.com/kernitus/BukkitOldCombatMechanics/issues/847).

### Fixes

- Fixed Weakness reducing attack damage twice when OCM recalculates damage. Related to [#890](https://github.com/kernitus/BukkitOldCombatMechanics/issues/890).
- Preserved native sword-sweep damage on servers that identify sweep attacks separately, while retaining OCM's defence and hit-immunity handling. Sweeping Edge still uses the server's native weapon damage, so it may differ from OCM's configured primary-hit damage. Bukkit 1.9 retains the previous sweep handling. Related to [#890](https://github.com/kernitus/BukkitOldCombatMechanics/issues/890).
- Corrected legacy attack-cooldown tracking between attacks in the same tick on servers that identify sweep attacks separately. Bukkit 1.9 retains its existing per-tick fallback. Related to [#890](https://github.com/kernitus/BukkitOldCombatMechanics/issues/890).
- Fixed critical-hit calculations when Purpur uses a custom critical multiplier, including after a Purpur reload. [#833](https://github.com/kernitus/BukkitOldCombatMechanics/issues/833).
- Made armour, protection enchantments, Resistance and shield projectile settings respect damage-source tags where the server exposes them, including custom damage types. Related to [#864](https://github.com/kernitus/BukkitOldCombatMechanics/issues/864).
- Fixed excess damage when Resistance should fully absorb a hit, and restored Resistance calculations on Bukkit 1.9. Related to [#621](https://github.com/kernitus/BukkitOldCombatMechanics/issues/621) and [#864](https://github.com/kernitus/BukkitOldCombatMechanics/issues/864).
- Fixed defence calculations after shield damage reduction.
- Preserved hit-immunity history when a later damage event is cancelled, and corrected combat-cache expiry after cleanup tasks restart.
- Fixed damage-handler ordering after reloading with different modules enabled.
- Prevented fishing-rod knockback when its damage event is cancelled.
- Preserved exhaustion changes made by other plugins during legacy regeneration.

### Compatibility

- Restored Minecraft 26.3 compatibility. [#955](https://github.com/kernitus/BukkitOldCombatMechanics/pull/955).

Report issues on [GitHub](https://github.com/kernitus/BukkitOldCombatMechanics/issues).

## [2.6.0](https://github.com/kernitus/BukkitOldCombatMechanics/compare/v2.5.1...v2.6.0) (2026-09-01)

This release adds optional per-modeset permissions and improves item handling when players change hotbar slots or swap hands. It also fixes inventory compatibility errors and prevents sword item data from disconnecting players when shared through chat plugins.

### Configuration

- Added optional access control for individual modesets. Enable `mode-permissions.enabled` and grant `oldcombatmechanics.modeset.<modeset>` to decide which modesets each player may select. Tab completion, commands, joining, and changing worlds respect these permissions. The option is disabled by default, preserving existing behaviour. Related to [#905](https://github.com/kernitus/BukkitOldCombatMechanics/issues/905).

### Fixes

- Fixed attack-range and per-item attack cooldown handling when players change hotbar slots or swap hands. OCM now applies settings to the new main-hand item and restores a spear's native reach after removing its range override. Fixes [#925](https://github.com/kernitus/BukkitOldCombatMechanics/issues/925) and [#939](https://github.com/kernitus/BukkitOldCombatMechanics/pull/939).

- Fixed inventory compatibility errors that could produce repeated stack traces when `disable-offhand` processed inventory clicks on some server versions. Sword-blocking hand swaps also use safer inventory-view tracking. Fixes [#911](https://github.com/kernitus/BukkitOldCombatMechanics/issues/911).

- Fixed Paper sword-blocking item data using an invalid duration when serialised by item-chat plugins. Sharing a sword through plugins such as InteractiveChat no longer disconnects recipients because of a negative consumable duration. Fixes [#937](https://github.com/kernitus/BukkitOldCombatMechanics/issues/937) via [#938](https://github.com/kernitus/BukkitOldCombatMechanics/pull/938).

## [2.5.1](https://github.com/kernitus/BukkitOldCombatMechanics/compare/v2.5.0...v2.5.1) (2026-07-02)

This release focuses on compatibility and crash fixes for newer Paper/Purpur versions, NPC-style entities, sword blocking, armour calculations, and per-item attack cooldowns.

### Fixes

- Fixed sword blocking on Paper/Purpur 26.1.x, where the Paper data component path could fail and OCM would fall back to the shield-swap behaviour instead of the intended sword blocking animation and damage reduction. Fixes [#892](https://github.com/kernitus/BukkitOldCombatMechanics/issues/892) via [#898](https://github.com/kernitus/BukkitOldCombatMechanics/pull/898).

- Fixed crashes and error spam when other plugins expose offline or NPC-like `HumanEntity`/player-shaped entities during combat, potion, shield, knockback, and module lookups. OCM now ignores those offline player-shaped entities instead of treating them as online players. Fixes [#893](https://github.com/kernitus/BukkitOldCombatMechanics/issues/893).

- Fixed explosion and armour-strength calculations on newer versions by falling back to equipped armour modifiers when the expected damage modifier data is unavailable. This prevents armour/explosion damage from being reduced incorrectly in worlds or modes where OCM should not be applying old armour behaviour. Fixes [#861](https://github.com/kernitus/BukkitOldCombatMechanics/issues/861).

- Restored legacy compatibility for old armour strength and old fishing knockback handling, including cases where older server APIs do not expose newer damage or projectile data in the same way.

- Fixed spear attack cooldowns so configured spear speeds no longer produce negative or stuck cooldown values. Fixes [#904](https://github.com/kernitus/BukkitOldCombatMechanics/issues/904).

- Fixed damage pipeline registration so old armour strength, sword blocking, and vanilla damage types that bypass cooldown continue to be handled correctly when only the relevant modules are enabled. Related to [#864](https://github.com/kernitus/BukkitOldCombatMechanics/issues/864).

- Improved Minecraft/Paper version parsing so OCM tolerates noisy server version strings instead of failing compatibility checks on unusual fork/version formats.

## [2.5.0](https://github.com/kernitus/BukkitOldCombatMechanics/compare/v2.4.0...v2.5.0) (2026-05-23)


### Highlights

* Added per-item attack cooldown support for items such as maces and spears, closing [#856](https://github.com/kernitus/BukkitOldCombatMechanics/issues/856).
* Added default world modesets, including migration for existing configurations, to make configuration quicker and easier when you have lots of worlds.
* Added build commit details to version output to make support reports and deployed builds easier to identify.


### API and integrations

* Added API controls for per-player module overrides and modesets, plus player state change events, documentation, and examples for integrations that need to react to combat-mode changes.
* Validated bulk module override updates before applying them, avoiding partial or inconsistent per-player override state.


### Compatibility

* Improved attack-range support on Paper by detecting data component availability instead of relying on version assumptions.
* Reworked compatibility checks and optional API fallbacks to use capability detection and safer version comparisons.


### Fixes

* Fixed mixed-mode combat handling so armour strength and shield blocking use the defender's modeset, while tool damage uses the attacker's modeset.
* Fixed explosion defence applying the wrong modeset ([#861](https://github.com/kernitus/BukkitOldCombatMechanics/issues/861)).
* Fixed no-knockback handling for MythicMobs damage ([#860](https://github.com/kernitus/BukkitOldCombatMechanics/issues/860)).
* Fixed damage types with `bypasses_cooldown` incorrectly interacting with attack cooldown logic ([#864](https://github.com/kernitus/BukkitOldCombatMechanics/issues/864)).
* Fixed stale stored world modesets being reused after world or configuration changes ([#865](https://github.com/kernitus/BukkitOldCombatMechanics/issues/865)).

## [2.4.0](https://github.com/kernitus/BukkitOldCombatMechanics/compare/v2.3.0...v2.4.0) (2026-03-08)


### Features

* togglable paper sword blocking ([5d3887d](https://github.com/kernitus/BukkitOldCombatMechanics/commit/5d3887d5b18849ec150cabbd459e66104708dda3))


### Bug Fixes

* don't overwrite swords on every click [#843](https://github.com/kernitus/BukkitOldCombatMechanics/issues/843) ([4323853](https://github.com/kernitus/BukkitOldCombatMechanics/commit/432385320c418c0e46df6869e56af051629bfdab))
* **inventory:** harden stale deferred item mutation paths ([a92664d](https://github.com/kernitus/BukkitOldCombatMechanics/commit/a92664d293af0dd5fd445ca7db47e078386affd7))
* **reflection:** tighten chooser compatibility fallback ([f383340](https://github.com/kernitus/BukkitOldCombatMechanics/commit/f3833406e4b471a3d89f5e1c5ed8ada9d1d3e1ae))
* strip sword consumable component ([4624ac0](https://github.com/kernitus/BukkitOldCombatMechanics/commit/4624ac0c422d7f05835cd511b701026769917292))
* **sword-blocking:** clear sword consumable components on reload when disabled ([b887a28](https://github.com/kernitus/BukkitOldCombatMechanics/commit/b887a28a95b07efa5ec641660aee590207a0d50d)), closes [#845](https://github.com/kernitus/BukkitOldCombatMechanics/issues/845)
* **sword-blocking:** fall back to shield for pre-1.20.5 clients ([388bee5](https://github.com/kernitus/BukkitOldCombatMechanics/commit/388bee573169a45a27c41558a946e493880677e7)), closes [#842](https://github.com/kernitus/BukkitOldCombatMechanics/issues/842)
* **sword-blocking:** harden inventory fail-safes to prevent ghosting ([8889bfe](https://github.com/kernitus/BukkitOldCombatMechanics/commit/8889bfeb467c9f64f4d35a2d35e8456f179c35d1))
* **sword-blocking:** harden legacy death shield drop reconciliation ([2bb730e](https://github.com/kernitus/BukkitOldCombatMechanics/commit/2bb730e5c223da5c1cd73c91a093c86d3dedefbb))
* **sword-blocking:** prevent GUI click/drag item rewrites & fallback unknown clients to shield ([cfc596c](https://github.com/kernitus/BukkitOldCombatMechanics/commit/cfc596c3d674fd99a9c07b4c7c07c354d58fc755))
* **sword-blocking:** prevent legacy fallback from cancelling unrelated shield interactions ([727fa97](https://github.com/kernitus/BukkitOldCombatMechanics/commit/727fa97b4e904ac06514170aae27ba1bc91dbb8b))
* **sword-blocking:** restore offhand item for pre-1.20.5 fallback clients ([68073e8](https://github.com/kernitus/BukkitOldCombatMechanics/commit/68073e876dffa853329c414d156086fe1c76b3fd))
* **sword-blocking:** sweep stale consumable state on join/quit/world ([96d6981](https://github.com/kernitus/BukkitOldCombatMechanics/commit/96d698145e9d8f1543b272adf87d5026076de927))

## [2.3.0](https://github.com/kernitus/BukkitOldCombatMechanics/compare/v2.2.0...v2.3.0) (2026-01-24)


### Features

* 1.8 hitbox ([5cbd93d](https://github.com/kernitus/BukkitOldCombatMechanics/commit/5cbd93d89dde101dd7e750d4ee13e733b6dfd4a2)), closes [#69](https://github.com/kernitus/BukkitOldCombatMechanics/issues/69)
* always & disabled modules lists ([5f7bf12](https://github.com/kernitus/BukkitOldCombatMechanics/commit/5f7bf127412e2675294d27703ac6562a4c8e0c9d))
* always & disabled modules lists ([18dd6e1](https://github.com/kernitus/BukkitOldCombatMechanics/commit/18dd6e17aeb5e391fbb5704c0726d05e0b676971))
* copper tools support [#822](https://github.com/kernitus/BukkitOldCombatMechanics/issues/822) [#823](https://github.com/kernitus/BukkitOldCombatMechanics/issues/823) ([47ffa96](https://github.com/kernitus/BukkitOldCombatMechanics/commit/47ffa963ecc8619f064b98054d35df81f89a682d))
* custom trident & mace damage ([be70c5b](https://github.com/kernitus/BukkitOldCombatMechanics/commit/be70c5bb7756699fe4e3cb5bced450df3308f195)), closes [#757](https://github.com/kernitus/BukkitOldCombatMechanics/issues/757)
* item damage lore ([0ca855a](https://github.com/kernitus/BukkitOldCombatMechanics/commit/0ca855a21634c933ab0626770a74f756e57849fe)), closes [#775](https://github.com/kernitus/BukkitOldCombatMechanics/issues/775)
* kotlin integration tests ([c63c940](https://github.com/kernitus/BukkitOldCombatMechanics/commit/c63c940fcc292d4db3a27185a613a01e7c5c04f0))
* switch from protocollib to packetevents ([44afce1](https://github.com/kernitus/BukkitOldCombatMechanics/commit/44afce1a0f01a0ad54b39662e3597a8e371c5454)), closes [#790](https://github.com/kernitus/BukkitOldCombatMechanics/issues/790)
* sword blocking animation [#769](https://github.com/kernitus/BukkitOldCombatMechanics/issues/769) ([8596c9d](https://github.com/kernitus/BukkitOldCombatMechanics/commit/8596c9da58dc2167d05ac878d4a7809014ff02d8))
* warn on unknown effects, enchants, etc ([fa828d3](https://github.com/kernitus/BukkitOldCombatMechanics/commit/fa828d3469ca18b51ffd0871bd8e510f0c831d1c))


### Bug Fixes

* 'disable-offhand' module working even if disabled ([ecca0b5](https://github.com/kernitus/BukkitOldCombatMechanics/commit/ecca0b56d6f8c1d9b2e96d190ae2098dfeb10fc4))
* `disable-offhand` handling on modeset change ([54aaf0c](https://github.com/kernitus/BukkitOldCombatMechanics/commit/54aaf0c1a0a812c89c39ae0c49fe6300760a8ecc))
* apply old tool damage to all mobs ([91b121f](https://github.com/kernitus/BukkitOldCombatMechanics/commit/91b121ff009971586c877778e6a75309088ba667)), closes [#735](https://github.com/kernitus/BukkitOldCombatMechanics/issues/735)
* chorus fruit tp into blocks ([bba1ecb](https://github.com/kernitus/BukkitOldCombatMechanics/commit/bba1ecb62ec9faf1526189f308798d3b25f43cf9)), closes [#748](https://github.com/kernitus/BukkitOldCombatMechanics/issues/748)
* clear modules list on reload ([ebdfd10](https://github.com/kernitus/BukkitOldCombatMechanics/commit/ebdfd101ae1393dbf97c431726b09ea797cc267d))
* double strength effect when old-potion-effects disabled ([4cecb64](https://github.com/kernitus/BukkitOldCombatMechanics/commit/4cecb649c8e03c0c2fd593b907da778e3f7dc453)), closes [#781](https://github.com/kernitus/BukkitOldCombatMechanics/issues/781)
* fire damage overwriting lastDamage ([9af8a0f](https://github.com/kernitus/BukkitOldCombatMechanics/commit/9af8a0fa796513ab88588612f5551c5bf582db32)), closes [#707](https://github.com/kernitus/BukkitOldCombatMechanics/issues/707)
* legacy (pre-1.11) sweep detection ([2825b35](https://github.com/kernitus/BukkitOldCombatMechanics/commit/2825b35b4c6b0b879389da170e6d85b9441d9799))
* negative last damage ([1321717](https://github.com/kernitus/BukkitOldCombatMechanics/commit/1321717288ec9624065d86b00aa441f9a1404b52)), closes [#765](https://github.com/kernitus/BukkitOldCombatMechanics/issues/765)
* only strip consumable on swords ([e01faea](https://github.com/kernitus/BukkitOldCombatMechanics/commit/e01faea183d8387371dbd62e89fb847deb2fc38e)), closes [#841](https://github.com/kernitus/BukkitOldCombatMechanics/issues/841)
* reflection error on weapon enchant ([10ff4ce](https://github.com/kernitus/BukkitOldCombatMechanics/commit/10ff4ceead5147b87c13ffea1401ef716596b80c)), closes [#840](https://github.com/kernitus/BukkitOldCombatMechanics/issues/840)
* skip unknown sound packets ([cfa1e58](https://github.com/kernitus/BukkitOldCombatMechanics/commit/cfa1e58b5b5e481e1427458d22a98e487b32a621))
* unknown particles. ([1408720](https://github.com/kernitus/BukkitOldCombatMechanics/commit/140872008929ecc49918bdf0cc8e40d226957054)), closes [#825](https://github.com/kernitus/BukkitOldCombatMechanics/issues/825)
* weakness calc on &gt;=1.20 ([f502adb](https://github.com/kernitus/BukkitOldCombatMechanics/commit/f502adbbece03875e491bd1f39e4a45d1f498802))
* weakness calculations for amplifier &gt; 1 ([d866015](https://github.com/kernitus/BukkitOldCombatMechanics/commit/d86601504eb6d16481e18946cf07e7432039cd92))


### Performance

* **attack-cooldown-tracker:** gate sampler by API presence and use HashMap for stable caching ([b605501](https://github.com/kernitus/BukkitOldCombatMechanics/commit/b605501b40d350457d5227ce24c9c9a9522ed1f9))
* **disable-enderpearl-cooldown:** use HashMap and lazily drop expired cooldown entries ([83ff726](https://github.com/kernitus/BukkitOldCombatMechanics/commit/83ff726c5a9a2c2e6cc16571ce6e2d37123341ab))
* **fishing-rod-velocity:** replace per-hook gravity tasks with single shared tick runner ([5856bed](https://github.com/kernitus/BukkitOldCombatMechanics/commit/5856bed51830c51b0b6c205cb010fcb8dd9be0ac))
* **old-armour-durability:** replace per-explosion suppression task with shared 1-tick expiry cleaner ([c7932d6](https://github.com/kernitus/BukkitOldCombatMechanics/commit/c7932d6f0b32966ad38cdb81f8c83b14ca438478))
* **old-player-regen:** switch to tick-based interval tracking with shared counter task ([4f8df3c](https://github.com/kernitus/BukkitOldCombatMechanics/commit/4f8df3c5d0781240a46a4ed7e1ce10043aafb8d1))
* **player-knockback:** replace per-hit cleanup tasks with shared 1-tick expiry cleaner ([9667ef5](https://github.com/kernitus/BukkitOldCombatMechanics/commit/9667ef539e033ede2b97fadf309cd805df6900c5))
* **shield-damage-reduction:** replace per-hit fully-blocked cleanup tasks with shared 1-tick expiry cleaner ([a18b1ef](https://github.com/kernitus/BukkitOldCombatMechanics/commit/a18b1efec039c35b12f2c7c53dcc2be875545b29))
* **sword-block:** reduce amount of recurring tasks ([a08b5b4](https://github.com/kernitus/BukkitOldCombatMechanics/commit/a08b5b47bc5c1645db885ffca794e3ac7d9592ba))
* use one task to clear EDBEE map ([11ec51b](https://github.com/kernitus/BukkitOldCombatMechanics/commit/11ec51bd609339b8e41d74ef2d8697c3083a7d5f))

## [2.2.0](https://github.com/kernitus/BukkitOldCombatMechanics/compare/v2.1.0...v2.2.0) (2025-10-14)


### Features

* add fallback sound reflection logic ([1592dc2](https://github.com/kernitus/BukkitOldCombatMechanics/commit/1592dc249870ad3113b924cdebd41cbc36b68ad5))


### Bug Fixes

* ocm mode permissions ([e2f0369](https://github.com/kernitus/BukkitOldCombatMechanics/commit/e2f0369f294e250e8cfc474bbd1121498ecf09fe)), closes [#818](https://github.com/kernitus/BukkitOldCombatMechanics/issues/818)
* update checker versioning logic ([8d88a49](https://github.com/kernitus/BukkitOldCombatMechanics/commit/8d88a49d0fa1e8c7dfa7c48cf66c8399c766d6e0))
* use reflection for inventory view ([462e536](https://github.com/kernitus/BukkitOldCombatMechanics/commit/462e536628f3df544c9cf0fe42705eff46b7d4f6)), closes [#812](https://github.com/kernitus/BukkitOldCombatMechanics/issues/812)


### Documentation

* update issue templates ([5927729](https://github.com/kernitus/BukkitOldCombatMechanics/commit/5927729ea5fcca44a6218b10f40cec3f8ce3d4a3))
* update issue templates ([09fd3c5](https://github.com/kernitus/BukkitOldCombatMechanics/commit/09fd3c556ad02d25caa875e7dfe5854888a920cf))
* use yaml issue forms ([fc51924](https://github.com/kernitus/BukkitOldCombatMechanics/commit/fc51924504e3718b9829f4a7deca7a8701000f9f))

## [2.1.0](https://github.com/kernitus/BukkitOldCombatMechanics/compare/v2.0.4...v2.1.0) (2025-08-21)


### Features

* compat with 1.21.8 enums ([68c51ab](https://github.com/kernitus/BukkitOldCombatMechanics/commit/68c51ab8803da56f477660af247c37e5171bc581))
* make config upgrader remove deprecated keys ([e728374](https://github.com/kernitus/BukkitOldCombatMechanics/commit/e72837462fb8c512c9971c1e7d9376c82f37e741))
* remove deprecated modules ([da3d5f0](https://github.com/kernitus/BukkitOldCombatMechanics/commit/da3d5f0b28990d8f654b8557e68f54f41e8b5a60))


### Bug Fixes

* check fishing knockback module enabled when reeling in ([31e3877](https://github.com/kernitus/BukkitOldCombatMechanics/commit/31e3877330cdd820173a5d89e021919b153c6988)), closes [#803](https://github.com/kernitus/BukkitOldCombatMechanics/issues/803)
* disable attack sounds not working in &gt;1.21 ([b355322](https://github.com/kernitus/BukkitOldCombatMechanics/commit/b355322f9b3f5e1c2b1e889684d6242f08ceee92)), closes [#794](https://github.com/kernitus/BukkitOldCombatMechanics/issues/794)
* ExceptionInInitialiserError in enchantment compat ([b2379cc](https://github.com/kernitus/BukkitOldCombatMechanics/commit/b2379cc17e309b035c2acb396392723f15ed3ee2)), closes [#782](https://github.com/kernitus/BukkitOldCombatMechanics/issues/782)
* improve sound packet compatibility ([4ef28fb](https://github.com/kernitus/BukkitOldCombatMechanics/commit/4ef28fb7bd63631fa4b6f0366d23dd1e159aa115)), closes [#780](https://github.com/kernitus/BukkitOldCombatMechanics/issues/780)
* null pointer in potion compat ([b30e27d](https://github.com/kernitus/BukkitOldCombatMechanics/commit/b30e27ddb32d210371152feee8d337f27ea8f495)), closes [#791](https://github.com/kernitus/BukkitOldCombatMechanics/issues/791)
* unmentioned worlds modesets not allowed [#792](https://github.com/kernitus/BukkitOldCombatMechanics/issues/792) ([95c9446](https://github.com/kernitus/BukkitOldCombatMechanics/commit/95c9446edbd0fe56bce0864798cf8d1c70865f8b))


### Refactoring

* improve fishing knockback cross-version compat ([d119c9f](https://github.com/kernitus/BukkitOldCombatMechanics/commit/d119c9f35e1a89be8fb8d03573041cfc2ae2d418))

## [2.0.4](https://github.com/kernitus/BukkitOldCombatMechanics/compare/2.0.3...v2.0.4) (2024-10-28)


### Bug Fixes

* avoid ghost items after sword block restore ([822fb1f](https://github.com/kernitus/BukkitOldCombatMechanics/commit/822fb1fa147fc49266cb9f0668869959e341982e)), closes [#749](https://github.com/kernitus/BukkitOldCombatMechanics/issues/749)
* don't prevent moving shield to chests in disable offhand module ([b299df2](https://github.com/kernitus/BukkitOldCombatMechanics/commit/b299df2d21ace1c7e88b1ee8fafb297e2a9347e8))
* error when right clicking air while holding block in &lt;1.13 ([cbc0c4b](https://github.com/kernitus/BukkitOldCombatMechanics/commit/cbc0c4bc8bf0afd56005699ce70f86ec9b637646)), closes [#754](https://github.com/kernitus/BukkitOldCombatMechanics/issues/754)
* listen to dynamically loaded worlds for modesets ([f5b59d7](https://github.com/kernitus/BukkitOldCombatMechanics/commit/f5b59d7537d410fac35fbb4e0181a61a485ae1a5)), closes [#747](https://github.com/kernitus/BukkitOldCombatMechanics/issues/747)
* resolve elytras always unequipped by removing out-of-scope module ([07106e6](https://github.com/kernitus/BukkitOldCombatMechanics/commit/07106e61a220ec4137a3de200a393cf6aaa50be7)), closes [#725](https://github.com/kernitus/BukkitOldCombatMechanics/issues/725)
* fix sword blocking shield ending up in inventory on world change ([8aa3fa3](https://github.com/kernitus/BukkitOldCombatMechanics/commit/8aa3fa33081c1e1b1a48baa484fd6946b275362b)), closes [#753](https://github.com/kernitus/BukkitOldCombatMechanics/issues/753)

Report issues on [GitHub](https://github.com/kernitus/BukkitOldCombatMechanics/issues).
