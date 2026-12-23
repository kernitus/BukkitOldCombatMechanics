/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package kernitus.plugin.OldCombatMechanics

import com.cryptomorin.xseries.XAttribute
import com.cryptomorin.xseries.XMaterial
import io.kotest.assertions.withClue
import io.kotest.common.ExperimentalKotest
import io.kotest.core.spec.style.FunSpec
import io.kotest.core.test.TestScope
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kernitus.plugin.OldCombatMechanics.module.ModuleOldCriticalHits
import kernitus.plugin.OldCombatMechanics.module.ModuleOldToolDamage
import kernitus.plugin.OldCombatMechanics.utilities.Config
import kernitus.plugin.OldCombatMechanics.utilities.damage.DamageUtils
import kernitus.plugin.OldCombatMechanics.utilities.damage.NewWeaponDamage
import kernitus.plugin.OldCombatMechanics.utilities.damage.OCMEntityDamageByEntityEvent
import kernitus.plugin.OldCombatMechanics.utilities.damage.ServerCriticalMultiplier
import kernitus.plugin.OldCombatMechanics.utilities.damage.WeaponDamages
import kernitus.plugin.OldCombatMechanics.utilities.reflection.Reflector
import kernitus.plugin.OldCombatMechanics.utilities.storage.PlayerStorage.getPlayerData
import kernitus.plugin.OldCombatMechanics.utilities.storage.PlayerStorage.setPlayerData
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.attribute.AttributeModifier
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.util.Vector
import java.io.File
import java.util.UUID
import java.util.concurrent.Callable
import kotlin.math.abs

@OptIn(ExperimentalKotest::class)
class OldCriticalHitsIntegrationTest :
    FunSpec({
        val testPlugin = JavaPlugin.getPlugin(OCMTestMain::class.java)
        val ocm = JavaPlugin.getPlugin(OCMMain::class.java)
        val criticalModule =
            ModuleLoader
                .getModules()
                .filterIsInstance<ModuleOldCriticalHits>()
                .firstOrNull() ?: error("ModuleOldCriticalHits not registered")
        val toolDamageModule =
            ModuleLoader
                .getModules()
                .filterIsInstance<ModuleOldToolDamage>()
                .firstOrNull() ?: error("ModuleOldToolDamage not registered")

        lateinit var attacker: Player
        lateinit var fakeAttacker: FakePlayer

        extensions(MainThreadDispatcherExtension(testPlugin))

        val isLegacy = !Reflector.versionIsNewerOrEqualTo(1, 13, 0)
        var attackApiUnavailable = false
        val legacySpeedModifierId = UUID.fromString("c1f6010f-4d2e-4b2e-9a2f-3f0d0f1b2e3c")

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

        fun setOnGround(
            player: Player,
            onGround: Boolean,
        ) {
            val handle = player.javaClass.getMethod("getHandle").invoke(player)
            val field =
                generateSequence(handle.javaClass) { it.superclass }
                    .mapNotNull { klass ->
                        runCatching { klass.getDeclaredField("onGround") }.getOrNull()
                    }.firstOrNull()
            field?.let {
                it.isAccessible = true
                it.setBoolean(handle, onGround)
                return
            }
            val setOnGroundMethod =
                generateSequence(handle.javaClass) { it.superclass }
                    .mapNotNull { klass ->
                        runCatching {
                            klass.getDeclaredMethod("setOnGround", Boolean::class.javaPrimitiveType)
                        }.getOrNull()
                    }.firstOrNull()
            setOnGroundMethod?.let {
                it.isAccessible = true
                it.invoke(handle, onGround)
            }
        }

        fun prepareWeapon(item: ItemStack) {
            val meta = item.itemMeta ?: return
            val attackSpeedAttribute = XAttribute.ATTACK_SPEED.get() ?: return
            val speedModifier =
                createAttributeModifier(
                    name = "speed",
                    amount = 1000.0,
                    operation = AttributeModifier.Operation.ADD_NUMBER,
                    slot = EquipmentSlot.HAND,
                )
            addAttributeModifierCompat(meta, attackSpeedAttribute, speedModifier)
            item.itemMeta = meta
        }

        fun applyAttackDamageModifiers(
            player: Player,
            item: ItemStack,
        ) {
            if (isLegacy) {
                val attackSpeedAttribute = XAttribute.ATTACK_SPEED.get()
                val speedAttribute = attackSpeedAttribute?.let { player.getAttribute(it) }
                speedAttribute
                    ?.modifiers
                    ?.filter { it.uniqueId == legacySpeedModifierId }
                    ?.forEach { speedAttribute.removeModifier(it) }
                val speedModifier =
                    createAttributeModifier(
                        name = "ocm-legacy-speed",
                        amount = 1000.0,
                        operation = AttributeModifier.Operation.ADD_NUMBER,
                        slot = EquipmentSlot.HAND,
                        uuid = legacySpeedModifierId,
                    )
                speedAttribute?.addModifier(speedModifier)
                return
            }
            val attackDamageAttribute = XAttribute.ATTACK_DAMAGE.get() ?: return
            val attackAttribute = player.getAttribute(attackDamageAttribute) ?: return
            val modifiers = getDefaultAttributeModifiersCompat(item, EquipmentSlot.HAND, attackDamageAttribute)
            val expectedAmounts =
                modifiers
                    .filter { it.operation == AttributeModifier.Operation.ADD_NUMBER }
                    .map { it.amount }
            val knownWeaponAmounts =
                NewWeaponDamage
                    .values()
                    .map { it.damage.toDouble() - 1.0 }
                    .filter { it > 0.0 }
                    .toSet()

            fun matchesAmount(
                first: Double,
                second: Double,
            ): Boolean = abs(first - second) <= 0.0001

            val existingModifiers = attackAttribute.modifiers.toList()
            existingModifiers
                .filter { it.operation == AttributeModifier.Operation.ADD_NUMBER && it.amount > 0.0 }
                .filter { modifier ->
                    knownWeaponAmounts.any { matchesAmount(it, modifier.amount) } &&
                        expectedAmounts.none { expected -> matchesAmount(expected, modifier.amount) }
                }.forEach { attackAttribute.removeModifier(it) }

            modifiers.forEach { modifier ->
                val alreadyApplied =
                    attackAttribute.modifiers.any {
                        it.operation == modifier.operation && matchesAmount(it.amount, modifier.amount)
                    }
                if (!alreadyApplied) {
                    attackAttribute.addModifier(modifier)
                }
            }
        }

        fun equip(
            player: Player,
            item: ItemStack,
        ) {
            if (isLegacy) {
                // Legacy attack speed uses player attributes; weapon damage follows native equipment ticking.
                val meta = item.itemMeta
                if (meta != null) {
                    runCatching {
                        XAttribute.ATTACK_DAMAGE.get()?.let { meta.removeAttributeModifier(it) }
                        XAttribute.ATTACK_SPEED.get()?.let { meta.removeAttributeModifier(it) }
                    }
                    runCatching { meta.removeAttributeModifier(EquipmentSlot.HAND) }
                    runCatching { meta.removeAttributeModifier(EquipmentSlot.OFF_HAND) }
                    item.itemMeta = meta
                }

                // Native equipment ticks apply weapon damage modifiers to the player's default base.
                player.inventory.setItemInMainHand(item)
                applyAttackDamageModifiers(player, item)
                player.updateInventory()
                return
            }

            prepareWeapon(item)
            player.inventory.setItemInMainHand(item)
            applyAttackDamageModifiers(player, item)
            player.updateInventory()
        }

        fun spawnVictim(location: Location): LivingEntity {
            val world = location.world ?: error("World missing for victim spawn")
            return world.spawn(location, org.bukkit.entity.Cow::class.java).apply {
                // The recharge wait must not let the target fall to its death before the native attack.
                setAI(false)
                try {
                    setGravity(false)
                } catch (_: NoSuchMethodError) {
                    // Older Bukkit APIs retain native gravity.
                }
                maximumNoDamageTicks = 0
                noDamageTicks = 0
                isInvulnerable = false
                health = maxHealth
            }
        }

        suspend fun hitAndCaptureDamage(
            weapon: ItemStack,
            critical: Boolean,
            sprinting: Boolean = true,
            nativeMultiplier: Double? = null,
        ): Double {
            val events = mutableListOf<EntityDamageByEntityEvent>()
            val ocmEvents = mutableListOf<OCMEntityDamageByEntityEvent>()
            lateinit var victim: LivingEntity
            var targetSpawned = false
            var preAttackCount = 0

            fun diagnostic(phase: String) {
                if (nativeMultiplier == null) return
                File(testPlugin.dataFolder, "critical-native-diagnostics.txt").appendText(
                    "phase=$phase critical=$critical " +
                        "attackerHealth=${attacker.health} attackerDead=${attacker.isDead} " +
                        "attackerValid=${attacker.isValid} online=${attacker.isOnline} " +
                        "attackerY=${attacker.location.y} victimY=${victim.location.y} " +
                        "victimHealth=${victim.health} victimDead=${victim.isDead} victimValid=${victim.isValid} " +
                        "distance=${attacker.location.distance(victim.location)} " +
                        "chunkLoaded=${victim.world.isChunkLoaded(
                            victim.location.blockX shr 4,
                            victim.location.blockZ shr 4,
                        )} " +
                        "preAttack=$preAttackCount events=${events.size} cancelled=${events.lastOrNull()?.isCancelled} ocmEvents=${ocmEvents.size}\n",
                )
            }

            fun attack() {
                diagnostic("before attack")
                if (nativeMultiplier != null) {
                    withClue("Native critical fixture must retain a living target throughout the recharge wait") {
                        victim.isValid shouldBe true
                        victim.isDead shouldBe false
                        check(victim.health > 0.0)
                        DamageUtils.getAttackCooldown.apply(attacker).toDouble() shouldBe (1.0 plusOrMinus 0.001)
                    }
                    if (!attackApiUnavailable) {
                        try {
                            attacker.attack(victim)
                            diagnostic("after attack")
                            return
                        } catch (_: NoSuchMethodError) {
                            attackApiUnavailable = true
                        }
                    }
                    val handle = attacker.javaClass.getMethod("getHandle").invoke(attacker)
                    val targetHandle = victim.javaClass.getMethod("getHandle").invoke(victim)
                    val method =
                        Reflector.getMethodAssignable(handle.javaClass, "attack", targetHandle.javaClass)
                            ?: error("Native player attack method unavailable")
                    method.invoke(handle, targetHandle)
                } else {
                    attackCompat(attacker, victim)
                }
                diagnostic("after attack")
            }

            val listener =
                object : Listener {
                    @EventHandler(priority = EventPriority.MONITOR)
                    fun onDamage(event: EntityDamageByEntityEvent) {
                        if (event.damager.uniqueId == attacker.uniqueId &&
                            event.entity.uniqueId == victim.uniqueId
                        ) {
                            events.add(event)
                            testPlugin.logger.info(
                                "Critical hit debug: weapon=${attacker.inventory.itemInMainHand.type} " +
                                    "critical=$critical sprinting=${attacker.isSprinting} " +
                                    "fallDistance=${attacker.fallDistance} onGround=${attacker.isOnGround} " +
                                    "damage=${event.damage} finalDamage=${event.finalDamage}",
                            )
                        }
                    }

                    @EventHandler
                    fun onOcm(event: OCMEntityDamageByEntityEvent) {
                        if (event.damager.uniqueId == attacker.uniqueId &&
                            event.damagee.uniqueId == victim.uniqueId
                        ) {
                            ocmEvents.add(event)
                        }
                    }
                }

            try {
                var ageBeforeEquip = 0
                runSync {
                    val world = checkNotNull(Bukkit.getWorld("world"))
                    val victimLocation = Location(world, 1.2, 100.0, 0.0)
                    if (nativeMultiplier == null) {
                        victim = spawnVictim(victimLocation)
                        targetSpawned = true
                        Bukkit.getPluginManager().registerEvents(listener, testPlugin)
                    }
                    if (nativeMultiplier != null) {
                        @Suppress("UNCHECKED_CAST")
                        val preClass =
                            runCatching {
                                Class.forName(
                                    "io.papermc.paper.event.player.PrePlayerAttackEntityEvent",
                                ) as Class<out Event>
                            }.getOrNull()
                        if (preClass != null) {
                            Bukkit
                                .getPluginManager()
                                .registerEvent(preClass, listener, EventPriority.MONITOR, { _, event ->
                                    val source = preClass.getMethod("getPlayer").invoke(event) as Player
                                    if (source.uniqueId == attacker.uniqueId) preAttackCount++
                                }, testPlugin)
                        }
                    }

                    ageBeforeEquip = attacker.ticksLived
                    equip(attacker, weapon)
                }
                awaitAttackRecharge(testPlugin, attacker, ageBeforeEquip)
                val base = Location(attacker.world, 0.0, 100.0, 0.0)
                runSync {
                    if (nativeMultiplier != null) {
                        // Legacy cows retain gravity. Spawn after recharge so native flight cannot kill
                        // or injure the target while the attacker waits.
                        victim = spawnVictim(Location(attacker.world, 1.2, 100.0, 0.0))
                        targetSpawned = true
                        Bukkit.getPluginManager().registerEvents(listener, testPlugin)
                    }
                    attacker.teleport(base)
                    attacker.velocity = Vector(0.0, 0.0, 0.0)
                    attacker.isSprinting = false
                    attacker.fallDistance = 0f
                    attacker.updateInventory()
                }

                if (critical) {
                    // Give the server one tick to recognise the falling state, then re-apply immediately before the swing
                    // so it does not get cleared by ticking (varies by version / fake player internals).
                    runSync {
                        attacker.isSprinting = sprinting
                        attacker.teleport(attacker.location.add(0.0, 1.0, 0.0))
                        attacker.velocity = Vector(0.0, -0.1, 0.0)
                        attacker.fallDistance = 2f
                        setOnGround(attacker, false)
                    }
                    awaitServerTicks(testPlugin)
                    runSync {
                        attacker.isSprinting = sprinting
                        attacker.velocity = Vector(0.0, -0.1, 0.0)
                        attacker.fallDistance = 2f
                        setOnGround(attacker, false)
                        if (!DamageUtils.isCriticalHit1_8(attacker)) {
                            attacker.fallDistance = 3f
                            setOnGround(attacker, false)
                        }
                        val loc = attacker.location
                        val dir =
                            victim.location
                                .toVector()
                                .subtract(loc.toVector())
                                .normalize()
                        loc.direction = dir
                        attacker.teleport(loc)
                        attacker.isSprinting shouldBe sprinting
                        testPlugin.logger.info(
                            "Critical pre-attack: fallDistance=${attacker.fallDistance} " +
                                "onGround=${attacker.isOnGround}",
                        )
                        attacker.updateInventory()
                        attack()
                    }
                } else {
                    runSync {
                        attacker.isSprinting = false
                        attacker.fallDistance = 0f
                        attacker.velocity = Vector(0.0, 0.0, 0.0)
                        val loc = attacker.location
                        val dir =
                            victim.location
                                .toVector()
                                .subtract(loc.toVector())
                                .normalize()
                        loc.direction = dir
                        attacker.teleport(loc)
                        testPlugin.logger.info(
                            "Normal pre-attack: fallDistance=${attacker.fallDistance} " +
                                "onGround=${attacker.isOnGround}",
                        )
                        attacker.updateInventory()
                        attack()
                    }
                }
                events.firstOrNull()?.damage?.let {
                    if (nativeMultiplier != null) {
                        val nativeEvent = ocmEvents.firstOrNull() ?: error("Expected OCM event for native attack")
                        val expected =
                            (NewWeaponDamage.getDamageOrNull(weapon.type) ?: error("Unknown weapon")) *
                                (if (critical && !sprinting) nativeMultiplier else 1.0)
                        withClue("Native attack damage before OCM recalculation") {
                            nativeEvent.rawDamage shouldBe (expected plusOrMinus 0.001)
                        }
                    }
                    return it
                }
                if (critical) {
                    val ocmEvent = ocmEvents.lastOrNull()
                    if (ocmEvent != null && !ocmEvent.was1_8Crit()) {
                        testPlugin.logger.info(
                            "Critical path but was1_8Crit=false; fallDistance=${attacker.fallDistance} " +
                                "onGround=${attacker.isOnGround}",
                        )
                    }
                }

                if (isLegacy && nativeMultiplier == null) {
                    // As a last resort on legacy, drive damage via Bukkit API to ensure EDBE fires.
                    runSync {
                        val base = WeaponDamages.getDamage(weapon.type).takeIf { it > 0 } ?: 1.0
                        victim.damage(base, attacker)
                    }
                    events.firstOrNull()?.damage?.let { return it }
                    val healthDelta = (victim.maxHealth - victim.health).toDouble()
                    if (healthDelta > 0.0) return healthDelta
                }

                error("Expected a damage event for critical=$critical")
            } finally {
                HandlerList.unregisterAll(listener)
                runSync {
                    if (targetSpawned) victim.remove()
                }
            }
        }

        suspend fun TestScope.withConfig(block: suspend TestScope.() -> Unit) {
            val critEnabled = ocm.config.getBoolean("old-critical-hits.enabled")
            val critMultiplier = ocm.config.getDouble("old-critical-hits.multiplier")
            val critAllowSprinting = ocm.config.getBoolean("old-critical-hits.allow-sprinting")
            val damagesSection = ocm.config.getConfigurationSection("old-tool-damage.damages")
            val damagesSnapshot =
                damagesSection?.getKeys(false)?.associateWith { damagesSection.get(it) } ?: emptyMap()

            fun reloadDamageModules() {
                WeaponDamages.initialise(ocm)
                criticalModule.reload()
                toolDamageModule.reload()
                ModuleLoader.toggleModules()
            }

            try {
                block()
            } finally {
                ocm.config.set("old-critical-hits.enabled", critEnabled)
                ocm.config.set("old-critical-hits.multiplier", critMultiplier)
                ocm.config.set("old-critical-hits.allow-sprinting", critAllowSprinting)
                damagesSnapshot.forEach { (key, value) ->
                    ocm.config.set("old-tool-damage.damages.$key", value)
                }
                reloadDamageModules()
            }
        }

        beforeSpec {
            runSync {
                val world = checkNotNull(Bukkit.getWorld("world"))
                val location = Location(world, 0.0, 100.0, 0.0)
                fakeAttacker = FakePlayer(testPlugin)
                fakeAttacker.spawn(location)
                attacker = checkNotNull(Bukkit.getPlayer(fakeAttacker.uuid))
                attacker.gameMode = GameMode.SURVIVAL
                attacker.isInvulnerable = false
                attacker.inventory.clear()
                attacker.activePotionEffects.forEach { attacker.removePotionEffect(it.type) }
                attacker.isOp = true
                val playerData = getPlayerData(attacker.uniqueId)
                playerData.setModesetForWorld(attacker.world.uid, "old")
                setPlayerData(attacker.uniqueId, playerData)
            }
        }

        afterSpec {
            runSync {
                fakeAttacker.removePlayer()
            }
        }

        test("native sprinting critical hits respect the configured setting") {
            withConfig {
                val weapon = checkNotNull(XMaterial.IRON_AXE.parseItem())
                val nativeMultiplier = ServerCriticalMultiplier.get(attacker.world)
                ocm.config.set("old-critical-hits.multiplier", 1.25)
                ocm.config.set("old-tool-damage.damages.IRON_AXE", 4.5)
                WeaponDamages.initialise(ocm)
                toolDamageModule.reload()

                suspend fun fallingHit(sprinting: Boolean) =
                    hitAndCaptureDamage(
                        weapon,
                        critical = true,
                        sprinting = sprinting,
                        nativeMultiplier = nativeMultiplier,
                    )

                ocm.config.set("old-critical-hits.allow-sprinting", false)
                criticalModule.reload()
                fallingHit(sprinting = true) shouldBe (4.5 plusOrMinus 0.001)
                fallingHit(sprinting = false) shouldBe (5.625 plusOrMinus 0.001)

                ocm.config.set("old-critical-hits.allow-sprinting", true)
                criticalModule.reload()
                fallingHit(sprinting = true) shouldBe (5.625 plusOrMinus 0.001)
            }
        }

        test("native critical hits respect server multipliers and configured tool damage") {
            val originalConfig = ocm.config.saveToString()
            val purpurMethod = Reflector.getMethod(Bukkit.spigot().javaClass, "getPurpurConfig", 0)

            fun purpurConfig(): YamlConfiguration? = purpurMethod?.invoke(Bukkit.spigot()) as? YamlConfiguration
            val originalPurpur = purpurConfig()?.saveToString()
            val purpurFile = File("purpur.yml")
            val originalPurpurFile = if (purpurFile.exists()) purpurFile.readText() else null
            val multiplierPath = "gameplay-mechanics.player.critical-damage-multiplier"

            fun setServerMultiplier(worldOverride: Double?) {
                val config = purpurConfig() ?: return
                config.set("world-settings.default.$multiplierPath", 2.0)
                config.set("world-settings.${attacker.world.name}.$multiplierPath", worldOverride)
                config.save(purpurFile)
                check(Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "purpur reload"))
                check(purpurConfig() !== config) { "Purpur reload must replace its configuration object" }
                purpurConfig()!!.getDouble("world-settings.default.$multiplierPath") shouldBe 2.0
            }

            fun configureCriticalModule(enabled: Boolean) {
                val modules = mutableListOf("old-tool-damage", "disable-attack-cooldown")
                if (enabled) modules.add("old-critical-hits")
                ocm.config.set("always_enabled_modules", modules)
                ocm.config.set(
                    "disabled_modules",
                    ModuleLoader.getConfigurableModuleNames().filterNot { it in modules },
                )
                ocm.config.set("modesets", null)
                ocm.config.createSection("modesets", mapOf("old" to emptyList<String>()))
                ocm.config.set("old-critical-hits.multiplier", 1.25)
                ocm.config.set("old-tool-damage.damages.IRON_AXE", 4.5)
                ocm.saveConfig()
                Config.reload()
            }

            try {
                for (worldOverride in listOf(null, 2.123456789, null)) {
                    runSync { setServerMultiplier(worldOverride) }
                    val serverMultiplier =
                        if (purpurMethod ==
                            null
                        ) {
                            1.5
                        } else {
                            (worldOverride ?: 2.0).toFloat().toDouble()
                        }
                    ServerCriticalMultiplier.get(attacker.world) shouldBe serverMultiplier
                    for (enabled in listOf(true, false)) {
                        runSync { configureCriticalModule(enabled) }
                        criticalModule.isEnabled(attacker) shouldBe enabled
                        val weapon = XMaterial.IRON_AXE.parseItem() ?: error("IRON_AXE unavailable")
                        val normal = hitAndCaptureDamage(weapon, false, false, serverMultiplier)
                        val critical = hitAndCaptureDamage(weapon, true, false, serverMultiplier)
                        withClue("worldOverride=$worldOverride OCM critical module=$enabled server=$serverMultiplier") {
                            normal shouldBe (4.5 plusOrMinus 0.001)
                            critical shouldBe ((4.5 * if (enabled) 1.25 else serverMultiplier) plusOrMinus 0.001)
                        }
                    }
                }
                if (purpurMethod != null) {
                    // Constructed OCM events cover values for which native damage may emit no event.
                    runSync {
                        for (invalid in listOf(
                            0.0,
                            -1.0,
                            Double.NaN,
                            Double.POSITIVE_INFINITY,
                            Double.MIN_VALUE,
                            Double.MAX_VALUE,
                        )) {
                            purpurConfig()!!.set("world-settings.${attacker.world.name}.$multiplierPath", invalid)
                            attacker.isSprinting = false
                            attacker.fallDistance = 2f
                            setOnGround(attacker, false)
                            DamageUtils.isCriticalHit1_9(attacker) shouldBe true
                            val event =
                                OCMEntityDamageByEntityEvent(
                                    attacker,
                                    attacker,
                                    EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                                    9.0,
                                )
                            withClue("Unreversible server multiplier $invalid") {
                                event.isCancelled shouldBe true
                                event.rawDamage shouldBe 9.0
                            }
                        }
                    }
                }
            } finally {
                runSync {
                    if (originalPurpur != null) {
                        val config = purpurConfig()!!
                        config.loadFromString(originalPurpur)
                        config.save(purpurFile)
                        check(Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "purpur reload"))
                        if (originalPurpurFile != null) purpurFile.writeText(originalPurpurFile)
                    }
                    ocm.config.loadFromString(originalConfig)
                    ocm.saveConfig()
                    Config.reload()
                }
            }
        }

        test("critical hits ignore retained offline player-shaped attackers") {
            withConfig {
                runSync {
                    ocm.config.set("old-critical-hits.multiplier", 1.25)
                    criticalModule.reload()

                    val world = checkNotNull(Bukkit.getWorld("world"))
                    val offlineFake = FakePlayer(testPlugin)

                    try {
                        offlineFake.spawn(Location(world, -4.5, 100.0, 0.0))
                        val offlineAttacker = checkNotNull(Bukkit.getPlayer(offlineFake.uuid))
                        val playerData = getPlayerData(offlineAttacker.uniqueId)
                        playerData.setModesetForWorld(world.uid, "old")
                        setPlayerData(offlineAttacker.uniqueId, playerData)

                        val event =
                            OCMEntityDamageByEntityEvent(
                                offlineAttacker,
                                attacker,
                                EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                                4.0,
                            )
                        event.setWas1_8Crit(true)
                        event.setWasSprinting(false)

                        offlineFake.removePlayer()
                        offlineAttacker.isOnline shouldBe false

                        val thrown =
                            runCatching {
                                criticalModule.onOCMDamage(event)
                            }.exceptionOrNull()

                        thrown shouldBe null
                        event.criticalMultiplier shouldBe (1.0 plusOrMinus 0.0001)
                    } finally {
                        if (Bukkit.getPlayer(offlineFake.uuid) != null) {
                            offlineFake.removePlayer()
                        }
                    }
                }
            }
        }

        test("critical hits ignore retained offline player-shaped defenders from mob attackers") {
            withConfig {
                runSync {
                    ocm.config.set("old-critical-hits.multiplier", 1.25)
                    criticalModule.reload()

                    val world = checkNotNull(Bukkit.getWorld("world"))
                    val offlineFake = FakePlayer(testPlugin)
                    var zombie: LivingEntity? = null

                    try {
                        offlineFake.spawn(Location(world, 4.5, 100.0, 0.0))
                        val offlineDefender = checkNotNull(Bukkit.getPlayer(offlineFake.uuid))
                        val playerData = getPlayerData(offlineDefender.uniqueId)
                        playerData.setModesetForWorld(world.uid, "old")
                        setPlayerData(offlineDefender.uniqueId, playerData)

                        zombie = world.spawn(Location(world, 0.0, 100.0, 0.0), org.bukkit.entity.Zombie::class.java)
                        val event =
                            OCMEntityDamageByEntityEvent(
                                zombie,
                                offlineDefender,
                                EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                                4.0,
                            )
                        event.setWas1_8Crit(true)
                        event.setWasSprinting(false)

                        offlineFake.removePlayer()
                        offlineDefender.isOnline shouldBe false

                        val thrown =
                            runCatching {
                                criticalModule.onOCMDamage(event)
                            }.exceptionOrNull()

                        thrown shouldBe null
                        event.criticalMultiplier shouldBe (1.0 plusOrMinus 0.0001)
                    } finally {
                        zombie?.remove()
                        if (Bukkit.getPlayer(offlineFake.uuid) != null) {
                            offlineFake.removePlayer()
                        }
                    }
                }
            }
        }

        test("critical hit multiplier applies to customised tool damage") {
            withConfig {
                ocm.config.set("old-critical-hits.enabled", true)
                ocm.config.set("old-critical-hits.multiplier", 1.5)
                ocm.config.set("old-critical-hits.allow-sprinting", true)
                ocm.config.set("old-tool-damage.damages.STONE_SWORD", 10)
                WeaponDamages.initialise(ocm)
                criticalModule.reload()
                toolDamageModule.reload()
                ModuleLoader.toggleModules()

                val stoneSword =
                    XMaterial.STONE_SWORD.parseItem()
                        ?: error("STONE_SWORD material not available")
                val normalDamage = hitAndCaptureDamage(stoneSword, critical = false)
                val criticalDamage = hitAndCaptureDamage(stoneSword, critical = true)
                withClue("normal=$normalDamage critical=$criticalDamage") {
                    (criticalDamage / normalDamage) shouldBe (1.5 plusOrMinus 0.05)
                }
            }
        }

        test("critical hit multiplier applies when tool damage matches vanilla values") {
            withConfig {
                ocm.config.set("old-critical-hits.enabled", true)
                ocm.config.set("old-critical-hits.multiplier", 1.5)
                ocm.config.set("old-critical-hits.allow-sprinting", true)
                ocm.config.set("old-tool-damage.damages.IRON_SWORD", 6)
                WeaponDamages.initialise(ocm)
                criticalModule.reload()
                toolDamageModule.reload()
                ModuleLoader.toggleModules()

                val ironSword =
                    XMaterial.IRON_SWORD.parseItem()
                        ?: error("IRON_SWORD material not available")
                val normalDamage = hitAndCaptureDamage(ironSword, critical = false)
                val criticalDamage = hitAndCaptureDamage(ironSword, critical = true)
                withClue("normal=$normalDamage critical=$criticalDamage") {
                    (criticalDamage / normalDamage) shouldBe (1.5 plusOrMinus 0.05)
                }
            }
        }

        test("critical hit multiplier applies to config damage for iron axe") {
            withConfig {
                ocm.config.set("old-critical-hits.enabled", true)
                ocm.config.set("old-critical-hits.multiplier", 1.5)
                ocm.config.set("old-critical-hits.allow-sprinting", true)
                ocm.config.set("old-tool-damage.damages.IRON_AXE", 6)
                WeaponDamages.initialise(ocm)
                criticalModule.reload()
                toolDamageModule.reload()
                ModuleLoader.toggleModules()

                val ironAxe =
                    XMaterial.IRON_AXE.parseItem()
                        ?: error("IRON_AXE material not available")
                val normalDamage = hitAndCaptureDamage(ironAxe, critical = false)
                val criticalDamage = hitAndCaptureDamage(ironAxe, critical = true)
                testPlugin.logger.info("Crit debug (cfg=6): normal=$normalDamage critical=$criticalDamage")
                withClue("normal=$normalDamage critical=$criticalDamage") {
                    (criticalDamage / normalDamage) shouldBe (1.5 plusOrMinus 0.05)
                }
            }
        }

        test("critical hit multiplies configured iron axe damage") {
            withConfig {
                ocm.config.set("old-critical-hits.enabled", true)
                ocm.config.set("old-critical-hits.multiplier", 1.25)
                ocm.config.set("old-critical-hits.allow-sprinting", true)
                ocm.config.set("old-tool-damage.damages.IRON_AXE", 4.5)
                WeaponDamages.initialise(ocm)
                criticalModule.reload()
                toolDamageModule.reload()
                ModuleLoader.toggleModules()

                val ironAxe =
                    XMaterial.IRON_AXE.parseItem()
                        ?: error("IRON_AXE material not available")
                // Check native incoming damage as well as the configured final damage. This path invokes
                // one native attack and requires its event, so API damage fallback cannot satisfy the test.
                val nativeMultiplier = ServerCriticalMultiplier.get(attacker.world)
                val normalDamage =
                    hitAndCaptureDamage(
                        ironAxe,
                        critical = false,
                        sprinting = false,
                        nativeMultiplier = nativeMultiplier,
                    )
                val criticalDamage =
                    hitAndCaptureDamage(
                        ironAxe,
                        critical = true,
                        sprinting = false,
                        nativeMultiplier = nativeMultiplier,
                    )
                testPlugin.logger.info("Crit debug (cfg=4.5): normal=$normalDamage critical=$criticalDamage")
                withClue("normal=$normalDamage critical=$criticalDamage") {
                    normalDamage shouldBe (4.5 plusOrMinus 0.05)
                    criticalDamage shouldBe (5.625 plusOrMinus 0.05)
                }
            }
        }
    })
