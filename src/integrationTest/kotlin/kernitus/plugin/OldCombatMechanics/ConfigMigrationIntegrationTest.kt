/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package kernitus.plugin.OldCombatMechanics

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.common.ExperimentalKotest
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kernitus.plugin.OldCombatMechanics.module.ModuleFishingRodVelocity
import kernitus.plugin.OldCombatMechanics.utilities.CompatibilityCapabilities
import kernitus.plugin.OldCombatMechanics.utilities.Config
import kernitus.plugin.OldCombatMechanics.utilities.ConfigUtils
import kernitus.plugin.OldCombatMechanics.utilities.damage.WeaponDamages
import kernitus.plugin.OldCombatMechanics.utilities.potions.PotionKey
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.world.WorldUnloadEvent
import org.bukkit.plugin.java.JavaPlugin
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Callable

@OptIn(ExperimentalKotest::class)
class ConfigMigrationIntegrationTest :
    FunSpec({
        val testPlugin = JavaPlugin.getPlugin(OCMTestMain::class.java)
        val ocm = JavaPlugin.getPlugin(OCMMain::class.java)

        extensions(MainThreadDispatcherExtension(testPlugin))

        fun runSync(action: () -> Unit) {
            if (Bukkit.isPrimaryThread()) {
                action()
            } else {
                Bukkit
                    .getScheduler()
                    .callSyncMethod(
                        testPlugin,
                        Callable {
                            action()
                            null
                        },
                    ).get()
            }
        }

        fun withConfigFile(block: () -> Unit) {
            val dataFolder = ocm.dataFolder
            val configFile = File(dataFolder, "config.yml")
            val backupFile = File(dataFolder, "config-backup.yml")
            val originalConfig = if (configFile.exists()) configFile.readText() else ""
            val hadBackup = backupFile.exists()
            val originalBackup = if (hadBackup) backupFile.readText() else null

            try {
                block()
            } finally {
                if (!configFile.parentFile.exists()) {
                    configFile.parentFile.mkdirs()
                }
                configFile.writeText(originalConfig)
                if (hadBackup) {
                    backupFile.writeText(originalBackup ?: "")
                } else if (backupFile.exists()) {
                    backupFile.delete()
                }
                Config.reload()
            }
        }

        for (assignedPath in listOf(null, "disabled_modules", "always_enabled_modules", "modesets.old")) {
            test("version 79 upgrade preserves settings and the armour swap assignment in $assignedPath") {
                runSync {
                    withConfigFile {
                        val file = File(ocm.dataFolder, "config.yml")
                        val config = YamlConfiguration.loadConfiguration(file)
                        val currentVersion = config.getInt("config-version")
                        val module = "disable-armour-swapping"
                        config.set("config-version", 79)
                        config.set("force-below-1-18-1-config-upgrade", false)
                        config.set("message-prefix", "&aCustom prefix")
                        val disabled = config.getStringList("disabled_modules").filterNot { it == module }
                        config.set("disabled_modules", disabled)
                        if (assignedPath != null) {
                            config.set(assignedPath, config.getStringList(assignedPath) + module)
                        }
                        config.save(file)
                        val original = file.readText()

                        Config.reload()

                        ocm.config.getString("message-prefix") shouldBe "&aCustom prefix"
                        ocm.config.getInt("config-version") shouldBe currentVersion
                        Config.isModuleDisabled(module) shouldBe
                            (assignedPath == null || assignedPath == "disabled_modules")
                        Config.isModuleAlwaysEnabled(module) shouldBe (assignedPath == "always_enabled_modules")
                        Config.isModuleInAnyModeset(module) shouldBe (assignedPath == "modesets.old")
                        if (CompatibilityCapabilities.canPreserveYamlComments()) {
                            YamlConfiguration.loadConfiguration(file).getInt("config-version") shouldBe currentVersion
                        } else {
                            file.readText() shouldBe original
                        }
                    }
                }
            }
        }

        test("version 79 upgrade ignores obsolete toggles when rewriting assignment lists") {
            runSync {
                withConfigFile {
                    val file = File(ocm.dataFolder, "config.yml")
                    val config = YamlConfiguration.loadConfiguration(file)
                    config.set("config-version", 79)
                    config.set("force-below-1-18-1-config-upgrade", true)
                    config.set("disabled_modules", config.getStringList("disabled_modules") - "disable-armour-swapping")
                    config.set("sword-blocking.enabled", false)
                    config.save(file)
                    Config.reload()

                    Config.isModuleDisabled("disable-offhand") shouldBe true
                    Config.isModuleDisabled("disable-armour-swapping") shouldBe true
                    Config.isModuleInAnyModeset("sword-blocking") shouldBe true
                }
            }
        }

        test("version 79 upgrade retains inherited module assignments") {
            runSync {
                withConfigFile {
                    val file = File(ocm.dataFolder, "config.yml")
                    val config = YamlConfiguration.loadConfiguration(file)
                    config.set("config-version", 79)
                    config.set("force-below-1-18-1-config-upgrade", false)
                    config.set("disabled_modules", null)
                    config.set("always_enabled_modules", null)
                    config.set("modesets", null)
                    config.save(file)
                    Config.reload()

                    Config.isModuleDisabled("disable-offhand") shouldBe true
                    Config.isModuleDisabled("disable-armour-swapping") shouldBe true
                    Config.isModuleAlwaysEnabled("old-armour-durability") shouldBe true
                    Config.isModuleInAnyModeset("old-armour-strength") shouldBe true
                }
            }
        }

        test("version 79 upgrade preserves global assignments without adding modesets") {
            runSync {
                withConfigFile {
                    val file = File(ocm.dataFolder, "config.yml")
                    val config = YamlConfiguration.loadConfiguration(file)
                    config.set("config-version", 79)
                    config.set("force-below-1-18-1-config-upgrade", false)
                    val modes = checkNotNull(config.getConfigurationSection("modesets"))
                    val global =
                        config.getStringList("always_enabled_modules") +
                            modes.getKeys(false).flatMap { modes.getStringList(it) }
                    config.set("always_enabled_modules", global.distinct())
                    config.set("disabled_modules", config.getStringList("disabled_modules") - "disable-armour-swapping")
                    config.set("modesets", null)
                    config.save(file)
                    Config.reload()

                    Config.getModesets().isEmpty() shouldBe true
                    Config.isModuleAlwaysEnabled("old-armour-strength") shouldBe true
                    Config.isModuleDisabled("disable-armour-swapping") shouldBe true
                }
            }
        }

        test("reload after version 79 migration rejects missing assignments for existing modules") {
            runSync {
                withConfigFile {
                    val file = File(ocm.dataFolder, "config.yml")
                    val config = YamlConfiguration.loadConfiguration(file)
                    config.set("config-version", 79)
                    config.set("force-below-1-18-1-config-upgrade", false)
                    config.set("disabled_modules", config.getStringList("disabled_modules") - "disable-armour-swapping")
                    config.save(file)
                    Config.reload()

                    val edited = YamlConfiguration.loadConfiguration(file)
                    edited.set("disabled_modules", edited.getStringList("disabled_modules") - "disable-offhand")
                    edited.save(file)
                    val original = file.readText()

                    val failure = shouldThrow<IllegalStateException> { Config.reload() }

                    failure.message?.contains("Module not assigned to any list: disable-offhand") shouldBe true
                    Config.isModuleDisabled("disable-offhand") shouldBe true
                    file.readText() shouldBe original
                }
            }
        }

        for (bows in listOf(null, listOf("BOW", "OCM_CUSTOM_BOW"))) {
            test("version 78 upgrade adds bow defaults and preserves configured entries $bows") {
                runSync {
                    withConfigFile {
                        val configFile = File(ocm.dataFolder, "config.yml")
                        val oldConfig = YamlConfiguration.loadConfiguration(configFile)
                        val currentVersion = oldConfig.getInt("config-version")
                        oldConfig.set("config-version", 78)
                        oldConfig.set("force-below-1-18-1-config-upgrade", true)
                        oldConfig.set("projectile-launch.custom-bows", bows)
                        oldConfig.set("old-tool-damage.tooltip.native-attribute", false)
                        oldConfig.save(configFile)
                        Config.reload()
                        val upgraded = YamlConfiguration.loadConfiguration(configFile)
                        upgraded.getInt("config-version") shouldBe currentVersion
                        upgraded.contains("projectile-launch.custom-bows") shouldBe true
                        upgraded.getStringList("projectile-launch.custom-bows") shouldBe (bows ?: emptyList())
                        upgraded.getBoolean("old-tool-damage.tooltip.native-attribute") shouldBe false
                    }
                }
            }
        }

        test("version 77 upgrade adds native tooltip option and preserves disabled master switch") {
            runSync {
                withConfigFile {
                    val configFile = File(ocm.dataFolder, "config.yml")
                    val oldConfig = YamlConfiguration.loadConfiguration(configFile)
                    val currentVersion = oldConfig.getInt("config-version")
                    oldConfig.set("config-version", 77)
                    oldConfig.set("force-below-1-18-1-config-upgrade", true)
                    oldConfig.set("old-tool-damage.tooltip.enabled", false)
                    oldConfig.set("old-tool-damage.tooltip.native-attribute", null)
                    oldConfig.save(configFile)
                    Config.reload()
                    val upgraded = YamlConfiguration.loadConfiguration(configFile)
                    upgraded.getInt("config-version") shouldBe currentVersion
                    upgraded.getBoolean("old-tool-damage.tooltip.native-attribute") shouldBe true
                    upgraded.getBoolean("old-tool-damage.tooltip.enabled") shouldBe false
                }
            }
        }

        for ((amount, percentage) in listOf(
            null to null,
            2 to null,
            0 to null,
            null to 25,
            null to 0,
            2 to 25,
            0 to 0,
        )) {
            test("config upgrade preserves optional sword overrides amount=$amount percentage=$percentage") {
                runSync {
                    withConfigFile {
                        val configFile = File(ocm.dataFolder, "config.yml")
                        val oldConfig = YamlConfiguration.loadConfiguration(configFile)
                        val currentVersion = oldConfig.getInt("config-version")
                        val amountKey = "sword-blocking.generalDamageReductionAmount"
                        val percentageKey = "sword-blocking.generalDamageReductionPercentage"
                        oldConfig.set("config-version", currentVersion - 1)
                        oldConfig.set("force-below-1-18-1-config-upgrade", true)
                        oldConfig.set(amountKey, amount)
                        oldConfig.set(percentageKey, percentage)
                        oldConfig.save(configFile)
                        Config.reload()
                        val upgradedConfig = YamlConfiguration.loadConfiguration(configFile)
                        upgradedConfig.getInt("config-version") shouldBe currentVersion
                        for ((key, value) in listOf(amountKey to amount, percentageKey to percentage)) {
                            upgradedConfig.contains(key) shouldBe (value != null)
                            upgradedConfig.get(key) shouldBe value
                            ocm.config.contains(key) shouldBe (value != null)
                            ocm.config.get(key) shouldBe value
                        }
                    }
                }
            }
        }

        for (explicit in listOf(false, true)) {
            test("fishing mob migration preserves explicit false=$explicit") {
                runSync {
                    withConfigFile {
                        val configFile = File(ocm.dataFolder, "config.yml")
                        val oldConfig = YamlConfiguration.loadConfiguration(configFile)
                        oldConfig.set("config-version", oldConfig.getInt("config-version") - 1)
                        oldConfig.set("force-below-1-18-1-config-upgrade", true)
                        oldConfig.set("old-fishing-knockback.knockbackNonPlayerEntities", if (explicit) false else null)
                        oldConfig.set("old-fishing-knockback.hitCooldown", 1000)
                        oldConfig.save(configFile)
                        Config.reload()
                        ocm.config.getBoolean("old-fishing-knockback.knockbackNonPlayerEntities") shouldBe !explicit
                        ocm.config.contains("old-fishing-knockback.hitCooldown") shouldBe false
                    }
                }
            }
        }

        test("config upgrade migrates module buckets and preserves modesets") {
            runSync {
                withConfigFile {
                    val configFile = File(ocm.dataFolder, "config.yml")
                    val oldConfig = YamlConfiguration.loadConfiguration(configFile)
                    val currentVersion = oldConfig.getInt("config-version")
                    // Version 68 predates the assignment lists and uses per-module toggles.
                    val oldVersion = 68

                    oldConfig.set("config-version", oldVersion)
                    oldConfig.set("force-below-1-18-1-config-upgrade", true)

                    oldConfig.set(
                        "modesets",
                        linkedMapOf(
                            "custom" to listOf("disable-offhand"),
                            "alt" to listOf("old-golden-apples"),
                        ),
                    )
                    oldConfig.set("worlds.__default__", null)
                    oldConfig.set("worlds.world", listOf("custom", "alt"))
                    oldConfig.set("worlds.nether", listOf("alt"))

                    oldConfig.set("disable-offhand.enabled", false)
                    oldConfig.set("old-golden-apples.enabled", true)
                    oldConfig.set("old-potion-effects.enabled", true)
                    oldConfig.set("disable-attack-cooldown.enabled", false)

                    oldConfig.save(configFile)

                    Config.reload()

                    val upgradedConfig = ocm.config
                    upgradedConfig.getInt("config-version") shouldBe currentVersion

                    val alwaysEnabled = upgradedConfig.getStringList("always_enabled_modules")
                    val disabledModules = upgradedConfig.getStringList("disabled_modules")

                    alwaysEnabled.shouldContain("old-potion-effects")
                    disabledModules.shouldContain("disable-offhand")
                    disabledModules.shouldContain("disable-attack-cooldown")
                    disabledModules.shouldNotContain("old-golden-apples")

                    val modesetsSection =
                        upgradedConfig.getConfigurationSection("modesets")
                            ?: error("Modesets section missing after migration")
                    modesetsSection.getKeys(false).shouldContain("custom")
                    modesetsSection.getKeys(false).shouldContain("alt")

                    upgradedConfig.getStringList("modesets.custom").shouldNotContain("disable-offhand")
                    upgradedConfig.getStringList("modesets.alt").shouldContain("old-golden-apples")
                    upgradedConfig.getStringList("worlds.world") shouldBe listOf("custom", "alt")
                    upgradedConfig.getStringList("worlds.nether") shouldBe listOf("alt")
                    upgradedConfig.getStringList("worlds.__default__") shouldBe listOf("custom", "alt")
                }
            }
        }

        test("modern config upgrade rejects duplicate and conflicting assignments") {
            runSync {
                for (conflict in listOf(false, true)) {
                    withConfigFile {
                        val configFile = File(ocm.dataFolder, "config.yml")
                        val oldConfig = YamlConfiguration.loadConfiguration(configFile)
                        oldConfig.set("config-version", oldConfig.getInt("config-version") - 1)
                        oldConfig.set("force-below-1-18-1-config-upgrade", true)
                        ModuleLoader.getModules().forEach { oldConfig.set("${it.configName}.enabled", null) }
                        if (conflict) {
                            oldConfig.set(
                                "disabled_modules",
                                oldConfig.getStringList("disabled_modules") + "fishing-rod-velocity",
                            )
                        } else {
                            oldConfig.set(
                                "always_enabled_modules",
                                oldConfig.getStringList("always_enabled_modules") + "fishing-rod-velocity",
                            )
                        }
                        oldConfig.save(configFile)
                        shouldThrow<IllegalStateException> { Config.reload() }
                    }
                }
            }
        }

        test("config upgrade preserves entries in open-ended maps and discards obsolete fixed settings") {
            runSync {
                withConfigFile {
                    val configFile = File(ocm.dataFolder, "config.yml")
                    val config = YamlConfiguration.loadConfiguration(configFile)
                    val version = config.getInt("config-version")
                    val speeds = "disable-attack-cooldown.held-item-attack-speeds"
                    val effects = "old-golden-apples"
                    val potionDurations = "old-potion-effects.potion-durations"
                    config.set("config-version", version - 1)
                    config.set("force-below-1-18-1-config-upgrade", true)
                    config.set(speeds, null)
                    config.set("$speeds.DIAMOND_SWORD", 2.75)
                    config.set("old-tool-damage.damages.STICK", 6.25)
                    config.set("$effects.golden-apple-effects", null)
                    config.set("$effects.golden-apple-effects.speed.duration", 10)
                    config.set("$effects.golden-apple-effects.speed.amplifier", 2)
                    config.set("$effects.enchanted-golden-apple-effects.jump_boost.duration", 12)
                    config.set("$effects.enchanted-golden-apple-effects.jump_boost.amplifier", 1)
                    config.set("$potionDurations.drinkable.SPEED", 1.75)
                    config.set("$potionDurations.splash.SPEED", 0.75)
                    config.set("old-fishing-knockback.hitCooldown", 1000)
                    config.save(configFile)

                    Config.reload()

                    ocm.config.getInt("config-version") shouldBe version
                    val loadedSpeeds = ConfigUtils.loadMaterialDoubleMap(ocm.config.getConfigurationSection(speeds))
                    loadedSpeeds shouldBe mapOf(Material.DIAMOND_SWORD to 2.75)
                    WeaponDamages.getDamage(Material.STICK) shouldBe 6.25
                    ocm.config.getConfigurationSection("$effects.golden-apple-effects")!!.getKeys(false) shouldBe
                        setOf("speed")
                    ocm.config.contains("$effects.golden-apple-effects.regeneration.duration") shouldBe false
                    ocm.config.getInt("$effects.golden-apple-effects.speed.duration") shouldBe 10
                    ocm.config.getInt("$effects.golden-apple-effects.speed.amplifier") shouldBe 2
                    ocm.config.getInt("$effects.enchanted-golden-apple-effects.jump_boost.duration") shouldBe 12
                    ocm.config.getInt("$effects.enchanted-golden-apple-effects.jump_boost.amplifier") shouldBe 1
                    val potions =
                        ConfigUtils.loadPotionDurationsList(
                            ocm.config.getConfigurationSection("old-potion-effects"),
                        )
                    val speed = checkNotNull(potions[PotionKey.fromConfigKey("SPEED").get()])
                    speed.drinkable() shouldBe 35
                    speed.splash() shouldBe 15
                    ocm.config.contains("old-fishing-knockback.hitCooldown") shouldBe false

                    val written = YamlConfiguration.loadConfiguration(configFile)
                    written.getConfigurationSection(speeds)!!.getKeys(false) shouldBe setOf("DIAMOND_SWORD")
                    written.getConfigurationSection("$effects.golden-apple-effects")!!.getKeys(false) shouldBe
                        setOf("speed")
                    Config.reload()
                    ocm.config.contains("$effects.golden-apple-effects.regeneration.duration") shouldBe false
                }
            }
        }

        for (explicit in listOf(false, true)) {
            test("migration uses attack speed defaults only for an absent map with explicit=$explicit") {
                runSync {
                    withConfigFile {
                        val file = File(ocm.dataFolder, "config.yml")
                        val config = YamlConfiguration.loadConfiguration(file)
                        val speeds = "disable-attack-cooldown.held-item-attack-speeds"
                        val bundledSpeed = config.getDouble("$speeds.TRIDENT")
                        config.set("config-version", config.getInt("config-version") - 1)
                        config.set("force-below-1-18-1-config-upgrade", true)
                        config.set(speeds, null)
                        if (explicit) config.createSection(speeds)
                        config.save(file)

                        Config.reload()

                        val written = YamlConfiguration.loadConfiguration(file)
                        for (view in listOf(written, ocm.config)) {
                            val map = checkNotNull(view.getConfigurationSection(speeds))
                            if (explicit) {
                                map.getKeys(false) shouldBe emptySet()
                                view.contains("$speeds.TRIDENT") shouldBe false
                            } else {
                                view.getDouble("$speeds.TRIDENT") shouldBe bundledSpeed
                            }
                        }
                    }
                }
            }
        }

        test("failed migration keeps the original file and active configuration until retry") {
            runSync {
                withConfigFile {
                    val configFile = File(ocm.dataFolder, "config.yml")
                    val backup = File(ocm.dataFolder, "config-backup.yml")
                    val currentVersion = ocm.config.getInt("config-version")
                    val config = YamlConfiguration.loadConfiguration(configFile)
                    config.set("config-version", currentVersion - 1)
                    config.set("force-below-1-18-1-config-upgrade", true)
                    config.set("old-tool-damage.damages.DIAMOND_SWORD", 12.5)
                    config.save(configFile)
                    val originalFile = configFile.readText()
                    val oldDamage = WeaponDamages.getDamage(Material.DIAMOND_SWORD)
                    if (backup.exists()) check(backup.delete())
                    check(backup.mkdir())
                    val blocker = File(backup, "prevent-replacement")
                    blocker.writeText("occupied")

                    try {
                        val failure = shouldThrow<IllegalStateException> { Config.reload() }
                        (failure.cause is IOException) shouldBe true
                        ocm.config.getInt("config-version") shouldBe currentVersion
                        WeaponDamages.getDamage(Material.DIAMOND_SWORD) shouldBe oldDamage
                        configFile.readText() shouldBe originalFile
                    } finally {
                        check(blocker.delete())
                        check(backup.delete())
                    }

                    Config.reload()
                    backup.readText() shouldBe originalFile
                    ocm.config.getInt("config-version") shouldBe currentVersion
                    WeaponDamages.getDamage(Material.DIAMOND_SWORD) shouldBe 12.5
                }
            }
        }

        test("rejected reload keeps the last config, module behaviour and world rules") {
            runSync {
                withConfigFile {
                    val configFile = File(ocm.dataFolder, "config.yml")
                    val world = Bukkit.getWorlds().first()
                    val config = YamlConfiguration.loadConfiguration(configFile)
                    config.set("worlds.${world.name}", listOf("old"))
                    config.save(configFile)
                    Config.reload()

                    val activePrefix = ocm.config.getString("message-prefix")
                    val activeDamage = WeaponDamages.getDamage(Material.DIAMOND_SWORD)
                    val registered =
                        HandlerList.getRegisteredListeners(ocm).filter {
                            it.listener is ModuleFishingRodVelocity
                        }
                    registered.isNotEmpty() shouldBe true
                    Config.moduleEnabled("fishing-rod-velocity") shouldBe true

                    config.set("message-prefix", "rejected")
                    config.set("old-tool-damage.damages.DIAMOND_SWORD", 25)
                    config.set("worlds.${world.name}", listOf("new"))
                    config.set("disabled_modules", config.getStringList("disabled_modules") + "fishing-rod-velocity")
                    config.save(configFile)
                    shouldThrow<IllegalStateException> { ocm.reloadConfig() }

                    ocm.config.getString("message-prefix") shouldBe activePrefix
                    WeaponDamages.getDamage(Material.DIAMOND_SWORD) shouldBe activeDamage
                    Config.getAllowedModesets(world) shouldBe setOf("old")
                    Config.moduleEnabled("fishing-rod-velocity") shouldBe true
                    HandlerList
                        .getRegisteredListeners(ocm)
                        .filter {
                            it.listener is ModuleFishingRodVelocity
                        }.toSet() shouldBe registered.toSet()

                    config.set(
                        "always_enabled_modules",
                        config.getStringList("always_enabled_modules") - "fishing-rod-velocity",
                    )
                    config.save(configFile)
                    ocm.reloadConfig()

                    ocm.config.getString("message-prefix") shouldBe "rejected"
                    WeaponDamages.getDamage(Material.DIAMOND_SWORD) shouldBe 25.0
                    Config.getAllowedModesets(world) shouldBe setOf("new")
                    Config.moduleEnabled("fishing-rod-velocity") shouldBe false
                    HandlerList.getRegisteredListeners(ocm).any {
                        it.listener is ModuleFishingRodVelocity
                    } shouldBe false
                }
            }
        }

        for ((path, invalid) in listOf(
            "old-golden-apples.golden-apple-effects" to emptyList<String>(),
            "old-golden-apples.enchanted-golden-apple-effects" to emptyList<String>(),
            "modesets.arena" to "old-tool-damage",
            "old-potion-effects.potion-durations.drinkable" to emptyList<String>(),
            "old-potion-effects.potion-durations.splash" to emptyList<String>(),
            "worlds" to listOf("old"),
        )) {
            test("rejects malformed $path on reload and upgrade") {
                runSync {
                    withConfigFile {
                        val file = File(ocm.dataFolder, "config.yml")
                        val active = ocm.config
                        val config = YamlConfiguration.loadConfiguration(file)
                        config.set(path, invalid)
                        for (upgrade in listOf(false, true)) {
                            if (upgrade) {
                                config.set("config-version", config.getInt("config-version") - 1)
                                config.set("force-below-1-18-1-config-upgrade", true)
                            }
                            config.save(file)

                            val failure = shouldThrow<IllegalStateException> { Config.reload() }
                            check(failure.message.orEmpty().contains(path))
                            check(ocm.config === active)
                            YamlConfiguration.loadConfiguration(file).get(path) shouldBe invalid
                        }
                    }
                }
            }
        }

        test("reload rejects scalar world rules before applying any changes") {
            runSync {
                withConfigFile {
                    val file = File(ocm.dataFolder, "config.yml")
                    val world = Bukkit.getWorlds().first()
                    ocm.config.set("worlds.${world.name}", listOf("old"))
                    ocm.saveConfig()
                    Config.reload()
                    for (key in listOf(world.name, "__default__", "unloaded_arena")) {
                        val config = YamlConfiguration.loadConfiguration(file)
                        config.set("worlds.${world.name}", listOf("new"))
                        config.set("worlds.$key", "old")
                        if (key == "unloaded_arena") {
                            config.set("config-version", config.getInt("config-version") - 1)
                            config.set("force-below-1-18-1-config-upgrade", true)
                        }
                        config.save(file)

                        val failure = shouldThrow<IllegalStateException> { Config.reload() }
                        check(failure.message.orEmpty().contains("worlds.$key"))
                        Config.getAllowedModesets(world) shouldBe setOf("old")
                        ocm.saveConfig()
                    }
                }
            }
        }

        test("reload rejects duplicate modeset names regardless of case") {
            runSync {
                withConfigFile {
                    val file = File(ocm.dataFolder, "config.yml")
                    val config = YamlConfiguration.loadConfiguration(file)
                    val original = Config.getModesets().getValue("old")
                    config.set("modesets.Old", emptyList<String>())
                    config.save(file)

                    val failure = shouldThrow<IllegalStateException> { Config.reload() }
                    check(failure.message.orEmpty().contains("'old' and 'Old'"))
                    Config.getModesets().getValue("old") shouldBe original
                }
            }
        }

        for (path in listOf("always_enabled_modules", "disabled_modules", "modesets.old")) {
            test("reload rejects duplicate module entries in $path regardless of case") {
                runSync {
                    withConfigFile {
                        val file = File(ocm.dataFolder, "config.yml")
                        val config = YamlConfiguration.loadConfiguration(file)
                        val entries = config.getStringList(path)
                        config.set(path, entries + entries.first().uppercase(Locale.ROOT))
                        config.save(file)

                        val failure = shouldThrow<IllegalStateException> { Config.reload() }
                        check(failure.message.orEmpty().contains(path))
                        ocm.config.getStringList(path) shouldBe entries
                    }
                }
            }
        }

        test("world unload cancellation leaves restrictions in place") {
            runSync {
                withConfigFile {
                    val world = Bukkit.getWorlds().first()
                    ocm.config.set("worlds.${world.name}", listOf("old"))
                    ocm.saveConfig()
                    Config.reload()
                    val listener =
                        object : Listener {
                            @EventHandler(priority = EventPriority.HIGHEST)
                            fun cancelUnload(event: WorldUnloadEvent) {
                                if (event.world == world) event.isCancelled = true
                            }
                        }
                    Bukkit.getPluginManager().registerEvents(listener, testPlugin)
                    try {
                        val cancelled = WorldUnloadEvent(world)
                        Bukkit.getPluginManager().callEvent(cancelled)
                        cancelled.isCancelled shouldBe true
                        Config.getAllowedModesets(world) shouldBe setOf("old")
                    } finally {
                        HandlerList.unregisterAll(listener)
                    }

                    Bukkit.getPluginManager().callEvent(WorldUnloadEvent(world))
                    Config.getAllowedModesets(world) shouldBe Config.getModesetNames()
                }
            }
        }

        test("config upgrade preserves explicitly empty modern modesets") {
            runSync {
                withConfigFile {
                    val configFile = File(ocm.dataFolder, "config.yml")
                    val oldConfig = YamlConfiguration.loadConfiguration(configFile)
                    oldConfig.set("config-version", oldConfig.getInt("config-version") - 1)
                    oldConfig.set("force-below-1-18-1-config-upgrade", true)
                    val section = oldConfig.getConfigurationSection("modesets")!!
                    val modesetModules = section.getKeys(false).flatMap { section.getStringList(it) }
                    val always =
                        (oldConfig.getStringList("always_enabled_modules") + modesetModules)
                            .distinct()
                            .filter { it != "old-potion-throwing" }
                    oldConfig.set("always_enabled_modules", always)
                    oldConfig.set("modesets", emptyMap<String, Any>())
                    oldConfig.save(configFile)
                    Config.reload()
                    ocm.config
                        .getConfigurationSection("modesets")!!
                        .getKeys(false)
                        .isEmpty() shouldBe true
                    Config.getModesets().isEmpty() shouldBe true
                    ocm.config.getStringList("always_enabled_modules") shouldBe always
                    ocm.config.getStringList("disabled_modules").shouldContain("old-potion-throwing")
                }
            }
        }

        test("config upgrade preserves modern assignments and safely introduces potion throwing") {
            runSync {
                withConfigFile {
                    val configFile = File(ocm.dataFolder, "config.yml")
                    val oldConfig = YamlConfiguration.loadConfiguration(configFile)
                    oldConfig.set("config-version", oldConfig.getInt("config-version") - 1)
                    oldConfig.set("force-below-1-18-1-config-upgrade", true)
                    ModuleLoader.getModules().forEach { oldConfig.set("${it.configName}.enabled", null) }
                    val oldModes = oldConfig.getStringList("modesets.old").filter { it != "old-potion-throwing" }
                    oldConfig.set("modesets.custom", oldModes)
                    oldConfig.set("modesets.old", null)
                    val always = oldConfig.getStringList("always_enabled_modules") + "attack-range"
                    val disabled = oldConfig.getStringList("disabled_modules").filter { it != "attack-range" }
                    oldConfig.set("always_enabled_modules", always)
                    oldConfig.set("disabled_modules", disabled)
                    oldConfig.save(configFile)
                    Config.reload()
                    ocm.config.getStringList("always_enabled_modules") shouldBe always
                    ocm.config.getStringList("disabled_modules").toSet() shouldBe
                        (disabled + "old-potion-throwing").toSet()
                    ocm.config.getStringList("modesets.custom") shouldBe oldModes
                }
            }
        }

        test("config upgrade preserves existing default world modesets") {
            runSync {
                withConfigFile {
                    val configFile = File(ocm.dataFolder, "config.yml")
                    val oldConfig = YamlConfiguration.loadConfiguration(configFile)
                    val currentVersion = oldConfig.getInt("config-version")
                    val oldVersion = currentVersion - 1

                    oldConfig.set("config-version", oldVersion)
                    oldConfig.set("force-below-1-18-1-config-upgrade", true)

                    oldConfig.set(
                        "modesets",
                        linkedMapOf(
                            "custom" to listOf("disable-offhand"),
                            "alt" to listOf("old-golden-apples"),
                        ),
                    )
                    // Keep this modern assignment valid while testing preservation of the world default.
                    oldConfig.set(
                        "disabled_modules",
                        oldConfig.getStringList("disabled_modules").filter {
                            it !=
                                "disable-offhand"
                        },
                    )
                    oldConfig.set("worlds.__default__", listOf("legacy-default"))
                    oldConfig.set("worlds.world", listOf("custom"))

                    oldConfig.save(configFile)

                    Config.reload()

                    val upgradedConfig = ocm.config
                    upgradedConfig.getInt("config-version") shouldBe currentVersion
                    upgradedConfig.getStringList("worlds.__default__") shouldBe listOf("legacy-default")
                    upgradedConfig.getStringList("worlds.world") shouldBe listOf("custom")
                }
            }
        }
        test("version 75 upgrade disables unassigned launch modules and preserves explicit assignments") {
            runSync {
                for (legacyToggles in listOf(false, true)) {
                    withConfigFile {
                        val file = File(ocm.dataFolder, "config.yml")
                        val old = YamlConfiguration.loadConfiguration(file)
                        val currentVersion = old.getInt("config-version")
                        val launchModules =
                            listOf(
                                "old-projectile-trajectory",
                                "projectile-shoot-offset",
                                "relative-projectile-velocity",
                            )
                        old.set("config-version", 75)
                        old.set("force-below-1-18-1-config-upgrade", true)
                        old.set(
                            "disabled_modules",
                            old.getStringList("disabled_modules").filterNot {
                                it in
                                    launchModules
                            },
                        )
                        old.set(
                            "always_enabled_modules",
                            old.getStringList("always_enabled_modules") + launchModules[0],
                        )
                        old.set("modesets.old", old.getStringList("modesets.old") + launchModules[1])
                        if (legacyToggles) {
                            old.set("${launchModules[0]}.enabled", false)
                            old.set("${launchModules[1]}.enabled", false)
                            old.set("${launchModules[2]}.enabled", true)
                        }
                        old.save(file)
                        Config.reload()
                        ocm.config.getInt("config-version") shouldBe currentVersion
                        ocm.config.getStringList("always_enabled_modules").shouldContain(launchModules[0])
                        ocm.config.getStringList("modesets.old").shouldContain(launchModules[1])
                        ocm.config.getStringList("disabled_modules").shouldContain(launchModules[2])
                        ocm.config.getStringList("disabled_modules").shouldNotContain(launchModules[0])
                        ocm.config.getStringList("disabled_modules").shouldNotContain(launchModules[1])
                    }
                }
            }
        }
    })
