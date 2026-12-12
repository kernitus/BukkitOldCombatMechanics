/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package kernitus.plugin.OldCombatMechanics

import com.cryptomorin.xseries.XAttribute
import io.kotest.assertions.withClue
import io.kotest.common.ExperimentalKotest
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kernitus.plugin.OldCombatMechanics.api.OldCombatMechanicsAPI
import kernitus.plugin.OldCombatMechanics.module.ModuleAttackCooldown
import kernitus.plugin.OldCombatMechanics.utilities.Config
import kernitus.plugin.OldCombatMechanics.utilities.storage.PlayerStorage
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.attribute.AttributeInstance
import org.bukkit.entity.EntityType
import org.bukkit.entity.Player
import org.bukkit.entity.Projectile
import org.bukkit.entity.Zombie
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.entity.ProjectileLaunchEvent
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryAction
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.inventory.InventoryType
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerDropItemEvent
import org.bukkit.event.player.PlayerItemDamageEvent
import org.bukkit.event.player.PlayerItemHeldEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.bukkit.event.player.PlayerSwapHandItemsEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.java.JavaPlugin
import java.util.concurrent.Callable
import kotlin.math.ceil

@OptIn(ExperimentalKotest::class)
class AttackCooldownHeldItemIntegrationTest :
    FunSpec({
        val testPlugin = JavaPlugin.getPlugin(OCMTestMain::class.java)
        val ocm = JavaPlugin.getPlugin(OCMMain::class.java)
        val module = ModuleLoader.getModules().filterIsInstance<ModuleAttackCooldown>().firstOrNull()

        extensions(MainThreadDispatcherExtension(testPlugin))

        fun <T> runSync(action: () -> T): T =
            if (Bukkit.isPrimaryThread()) {
                action()
            } else {
                Bukkit.getScheduler().callSyncMethod(testPlugin, Callable { action() }).get()
            }

        fun attackSpeedAttribute(player: Player): AttributeInstance {
            val attackSpeedAttribute =
                checkNotNull(XAttribute.ATTACK_SPEED.get()) { "Missing attack speed attribute type" }
            return player.getAttribute(attackSpeedAttribute) ?: error("Missing attack speed attribute")
        }

        fun currentAttackSpeed(player: Player): Double = attackSpeedAttribute(player).baseValue

        fun effectiveAttackSpeed(player: Player): Double = attackSpeedAttribute(player).value

        fun setModeset(
            player: Player,
            world: World,
            modeset: String,
        ) {
            val data = PlayerStorage.getPlayerData(player.uniqueId)
            data.setModesetForWorld(world.uid, modeset)
            PlayerStorage.setPlayerData(player.uniqueId, data)
        }

        fun fireJoin(player: Player) {
            Bukkit.getPluginManager().callEvent(PlayerJoinEvent(player, "test"))
        }

        fun switchHotbar(
            player: Player,
            from: Int,
            to: Int,
        ) {
            player.inventory.heldItemSlot = to
            Bukkit.getPluginManager().callEvent(PlayerItemHeldEvent(player, from, to))
        }

        data class SpawnedPlayer(
            val fake: FakePlayer,
            val player: Player,
        )

        fun spawnFake(world: World): SpawnedPlayer {
            lateinit var fake: FakePlayer
            lateinit var player: Player
            runSync {
                fake = FakePlayer(testPlugin)
                fake.spawn(Location(world, 0.0, 100.0, 0.0, 0f, 0f))
                player = checkNotNull(Bukkit.getPlayer(fake.uuid))
                player.inventory.clear()
                player.inventory.heldItemSlot = 0
                player.activePotionEffects.forEach { player.removePotionEffect(it.type) }
                setModeset(player, world, "old")
            }
            return SpawnedPlayer(fake, player)
        }

        fun cleanup(spawnedPlayer: SpawnedPlayer) {
            runSync { spawnedPlayer.fake.removePlayer() }
        }

        fun completeInventoryTransaction(transaction: () -> Unit) {
            val scheduler = Bukkit.getScheduler()
            val before = scheduler.pendingTasks.map { it.taskId }.toSet()
            transaction()
            scheduler.pendingTasks
                .filter { it.owner == ocm && it.isSync && it.taskId !in before }
                .forEach { task ->
                    try {
                        (task as Runnable).run()
                    } finally {
                        task.cancel()
                    }
                }
        }

        suspend fun withAttackCooldownConfig(
            genericAttackSpeed: Double,
            heldItemAttackSpeeds: Map<String, Double>,
            block: suspend () -> Unit,
        ) {
            val disabledModules = ocm.config.getStringList("disabled_modules")
            val alwaysEnabledModules = ocm.config.getStringList("always_enabled_modules")
            val modesetsSection = ocm.config.getConfigurationSection("modesets") ?: error("Missing 'modesets' section")
            val modesetSnapshot =
                modesetsSection.getKeys(false).associateWith { key ->
                    ocm.config.getStringList("modesets.$key")
                }
            val genericSnapshot = ocm.config.get("disable-attack-cooldown.generic-attack-speed")
            val heldItemSnapshot =
                ocm.config.getConfigurationSection("disable-attack-cooldown.held-item-attack-speeds")?.getValues(false)
                    ?: emptyMap<String, Any?>()

            fun reloadAll() {
                ocm.saveConfig()
                Config.reload()
                ModuleLoader.toggleModules()
                module?.reload()
            }

            try {
                ocm.config.set("disable-attack-cooldown.generic-attack-speed", genericAttackSpeed)
                ocm.config.set("disable-attack-cooldown.held-item-attack-speeds", null)
                heldItemAttackSpeeds.forEach { (key, value) ->
                    ocm.config.set("disable-attack-cooldown.held-item-attack-speeds.$key", value)
                }

                ocm.config.set("disabled_modules", disabledModules.filterNot { it == "disable-attack-cooldown" })
                ocm.config.set(
                    "always_enabled_modules",
                    alwaysEnabledModules.filterNot {
                        it ==
                            "disable-attack-cooldown"
                    },
                )

                val oldModeset =
                    ocm.config.getStringList("modesets.old").toMutableList().apply {
                        if (!contains("disable-attack-cooldown")) add("disable-attack-cooldown")
                    }
                val newModeset =
                    ocm.config.getStringList("modesets.new").toMutableList().apply {
                        remove("disable-attack-cooldown")
                    }
                ocm.config.set("modesets.old", oldModeset)
                ocm.config.set("modesets.new", newModeset)

                reloadAll()
                block()
            } finally {
                ocm.config.set("disabled_modules", disabledModules)
                ocm.config.set("always_enabled_modules", alwaysEnabledModules)
                modesetSnapshot.forEach { (key, list) -> ocm.config.set("modesets.$key", list) }
                ocm.config.set("disable-attack-cooldown.generic-attack-speed", genericSnapshot)
                ocm.config.set("disable-attack-cooldown.held-item-attack-speeds", null)
                heldItemSnapshot.forEach { (key, value) ->
                    ocm.config.set("disable-attack-cooldown.held-item-attack-speeds.$key", value)
                }
                reloadAll()
            }
        }

        test("applies configured held-item attack speeds and falls back to the generic value on hotbar switch") {
            withAttackCooldownConfig(
                genericAttackSpeed = 12.0,
                heldItemAttackSpeeds = mapOf("IRON_SWORD" to 19.0),
            ) {
                val world = checkNotNull(Bukkit.getWorld("world"))
                val spawned = spawnFake(world)

                try {
                    runSync {
                        spawned.player.inventory.setItem(0, ItemStack(Material.IRON_SWORD))
                        spawned.player.inventory.setItem(1, ItemStack(Material.STICK))
                        spawned.player.inventory.heldItemSlot = 0
                        fireJoin(spawned.player)
                    }
                    runSync { currentAttackSpeed(spawned.player) } shouldBe (19.0 plusOrMinus 0.01)

                    runSync { switchHotbar(spawned.player, from = 0, to = 1) }
                    runSync { currentAttackSpeed(spawned.player) } shouldBe (12.0 plusOrMinus 0.01)
                } finally {
                    cleanup(spawned)
                }
            }
        }

        test("materials without an explicit held-item entry use disable-attack-cooldown.generic-attack-speed") {
            withAttackCooldownConfig(
                genericAttackSpeed = 13.0,
                heldItemAttackSpeeds = mapOf("IRON_SWORD" to 19.0),
            ) {
                val world = checkNotNull(Bukkit.getWorld("world"))
                val spawned = spawnFake(world)

                try {
                    runSync {
                        spawned.player.inventory.setItemInMainHand(ItemStack(Material.STICK))
                        fireJoin(spawned.player)
                    }
                    runSync { currentAttackSpeed(spawned.player) } shouldBe (13.0 plusOrMinus 0.01)
                } finally {
                    cleanup(spawned)
                }
            }
        }

        test(
            "world and modeset transitions restore vanilla 4.0 when disabled " +
                "and reapply the held-item target when re-enabled",
        ) {
            withAttackCooldownConfig(
                genericAttackSpeed = 12.0,
                heldItemAttackSpeeds = mapOf("IRON_SWORD" to 19.0),
            ) {
                val world = checkNotNull(Bukkit.getWorld("world"))
                val otherWorld = checkNotNull(Bukkit.getWorld("world_nether"))
                val spawned = spawnFake(world)

                try {
                    runSync {
                        spawned.player.inventory.setItemInMainHand(ItemStack(Material.IRON_SWORD))
                        setModeset(spawned.player, world, "old")
                        setModeset(spawned.player, otherWorld, "new")
                        fireJoin(spawned.player)
                    }
                    runSync { currentAttackSpeed(spawned.player) } shouldBe (19.0 plusOrMinus 0.01)

                    runSync {
                        setModeset(spawned.player, world, "new")
                        module?.onModesetChange(spawned.player)
                    }
                    runSync { currentAttackSpeed(spawned.player) } shouldBe (4.0 plusOrMinus 0.01)

                    runSync {
                        setModeset(spawned.player, world, "old")
                        module?.onModesetChange(spawned.player)
                    }
                    runSync { currentAttackSpeed(spawned.player) } shouldBe (19.0 plusOrMinus 0.01)

                    var currentPlayer = spawned.player
                    runSync {
                        spawned.fake.teleport(Location(otherWorld, 0.0, 100.0, 0.0, 0f, 0f)) shouldBe true
                        currentPlayer = spawned.fake.requireBukkitPlayer()
                        Bukkit.getPluginManager().callEvent(PlayerChangedWorldEvent(currentPlayer, world))
                    }
                    runSync { currentAttackSpeed(currentPlayer) } shouldBe (4.0 plusOrMinus 0.01)

                    runSync {
                        spawned.fake.teleport(Location(world, 0.0, 100.0, 0.0, 0f, 0f)) shouldBe true
                        currentPlayer = spawned.fake.requireBukkitPlayer()
                        Bukkit.getPluginManager().callEvent(PlayerChangedWorldEvent(currentPlayer, otherWorld))
                    }
                    runSync { currentAttackSpeed(currentPlayer) } shouldBe (19.0 plusOrMinus 0.01)
                } finally {
                    cleanup(spawned)
                }
            }
        }

        test("disabling the module restores the base attack speed displaced before held-item changes") {
            withAttackCooldownConfig(
                genericAttackSpeed = 12.0,
                heldItemAttackSpeeds = mapOf("IRON_SWORD" to 19.0),
            ) {
                val world = checkNotNull(Bukkit.getWorld("world"))
                val spawned = spawnFake(world)

                try {
                    runSync {
                        val player = spawned.player
                        attackSpeedAttribute(player).baseValue = 7.0
                        player.inventory.setItem(0, ItemStack(Material.STICK))
                        player.inventory.setItem(1, ItemStack(Material.IRON_SWORD))
                        fireJoin(player)
                        currentAttackSpeed(player) shouldBe 12.0
                        switchHotbar(player, from = 0, to = 1)
                        currentAttackSpeed(player) shouldBe 19.0

                        setModeset(player, world, "new")
                        ModuleLoader.notifyPlayerStateChanged(player)
                        currentAttackSpeed(player) shouldBe 7.0
                    }
                } finally {
                    cleanup(spawned)
                }
            }
        }

        test("disabling, reloading and quitting preserve a later foreign base attack speed") {
            withAttackCooldownConfig(
                genericAttackSpeed = 12.0,
                heldItemAttackSpeeds = emptyMap(),
            ) {
                val world = checkNotNull(Bukkit.getWorld("world"))
                val spawned = spawnFake(world)

                try {
                    runSync {
                        val player = spawned.player
                        fireJoin(player)
                        currentAttackSpeed(player) shouldBe 12.0
                        attackSpeedAttribute(player).baseValue = 7.0

                        setModeset(player, world, "new")
                        ModuleLoader.notifyPlayerStateChanged(player)
                        currentAttackSpeed(player) shouldBe 7.0
                        Config.reload()
                        currentAttackSpeed(player) shouldBe 7.0
                        Bukkit.getPluginManager().callEvent(PlayerQuitEvent(player, ""))
                        currentAttackSpeed(player) shouldBe 7.0
                    }
                } finally {
                    cleanup(spawned)
                }
            }
        }

        test("inventory transfers, drags and drops update the selected item attack speed") {
            withAttackCooldownConfig(
                genericAttackSpeed = 12.0,
                heldItemAttackSpeeds = mapOf("IRON_SWORD" to 19.0),
            ) {
                val spawned = spawnFake(checkNotNull(Bukkit.getWorld("world")))
                try {
                    runSync {
                        val player = spawned.player
                        val inventory = player.inventory
                        inventory.setItemInMainHand(ItemStack(Material.IRON_SWORD))
                        fireJoin(player)
                        currentAttackSpeed(player) shouldBe 19.0
                        val chest = Bukkit.createInventory(null, 9)
                        val view = checkNotNull(player.openInventory(chest))
                        val held = inventory.heldItemSlot
                        val slot = chest.size + 27 + held
                        completeInventoryTransaction {
                            val shift =
                                InventoryClickEvent(
                                    view,
                                    InventoryType.SlotType.QUICKBAR,
                                    slot,
                                    ClickType.SHIFT_LEFT,
                                    InventoryAction.MOVE_TO_OTHER_INVENTORY,
                                )
                            Bukkit.getPluginManager().callEvent(shift)
                            shift.isCancelled shouldBe false
                            chest.setItem(0, inventory.itemInMainHand)
                            inventory.setItem(held, null)
                        }
                        currentAttackSpeed(player) shouldBe 12.0

                        completeInventoryTransaction {
                            val sword = checkNotNull(chest.getItem(0))
                            val drag = InventoryDragEvent(view, null, sword, false, mapOf(slot to sword))
                            Bukkit.getPluginManager().callEvent(drag)
                            drag.isCancelled shouldBe false
                            inventory.setItem(held, sword)
                            chest.setItem(0, null)
                        }
                        currentAttackSpeed(player) shouldBe 19.0

                        val drop = player.world.dropItem(player.location, inventory.itemInMainHand)
                        try {
                            completeInventoryTransaction {
                                inventory.setItem(held, null)
                                val event = PlayerDropItemEvent(player, drop)
                                Bukkit.getPluginManager().callEvent(event)
                                event.isCancelled shouldBe false
                            }
                            currentAttackSpeed(player) shouldBe 12.0
                        } finally {
                            drop.remove()
                        }
                    }
                } finally {
                    cleanup(spawned)
                }
            }
        }

        test("an unrelated module override preserves a later foreign attack speed") {
            withAttackCooldownConfig(
                genericAttackSpeed = 12.0,
                heldItemAttackSpeeds = emptyMap(),
            ) {
                val spawned = spawnFake(checkNotNull(Bukkit.getWorld("world")))
                try {
                    runSync {
                        val player = spawned.player
                        val api = checkNotNull(Bukkit.getServicesManager().load(OldCombatMechanicsAPI::class.java))
                        fireJoin(player)
                        currentAttackSpeed(player) shouldBe 12.0
                        attackSpeedAttribute(player).baseValue = 7.0
                        api.forceDisableModuleForPlayer(player, "attack-frequency")
                        currentAttackSpeed(player) shouldBe 7.0
                    }
                } finally {
                    cleanup(spawned)
                }
            }
        }

        test("throwing the selected trident updates attack speed after the successful launch").config(
            enabledOrReasonIf = {
                io.kotest.core.test.Enabled(
                    Material.matchMaterial("TRIDENT") != null,
                    "Tridents are absent from this server",
                )
            },
        ) {
            val tridentMaterial = checkNotNull(Material.matchMaterial("TRIDENT"))
            val tridentType = EntityType.values().single { it.name == "TRIDENT" }
            withAttackCooldownConfig(
                genericAttackSpeed = 12.0,
                heldItemAttackSpeeds = mapOf("TRIDENT" to 19.0),
            ) {
                val spawned = spawnFake(checkNotNull(Bukkit.getWorld("world")))
                try {
                    runSync {
                        val player = spawned.player
                        val inventory = player.inventory
                        inventory.setItemInMainHand(ItemStack(tridentMaterial))
                        fireJoin(player)
                        currentAttackSpeed(player) shouldBe 19.0
                        val projectile = player.world.spawnEntity(player.location, tridentType) as Projectile
                        projectile.shooter = player
                        try {
                            completeInventoryTransaction {
                                val cancelled = ProjectileLaunchEvent(projectile)
                                cancelled.isCancelled = true
                                Bukkit.getPluginManager().callEvent(cancelled)
                                cancelled.isCancelled shouldBe true
                            }
                            currentAttackSpeed(player) shouldBe 19.0

                            completeInventoryTransaction {
                                val accepted = ProjectileLaunchEvent(projectile)
                                Bukkit.getPluginManager().callEvent(accepted)
                                accepted.isCancelled shouldBe false
                                inventory.setItem(inventory.heldItemSlot, null)
                            }
                            currentAttackSpeed(player) shouldBe 12.0
                        } finally {
                            projectile.remove()
                        }
                    }
                } finally {
                    cleanup(spawned)
                }
            }
        }

        test("breaking the selected sword restores the generic attack speed") {
            withAttackCooldownConfig(
                genericAttackSpeed = 12.0,
                heldItemAttackSpeeds = mapOf("IRON_SWORD" to 19.0),
            ) {
                val spawned = spawnFake(checkNotNull(Bukkit.getWorld("world")))
                try {
                    runSync {
                        val player = spawned.player
                        player.gameMode = GameMode.SURVIVAL
                        val sword = ItemStack(Material.IRON_SWORD)
                        @Suppress("DEPRECATION")
                        sword.durability = (sword.type.maxDurability - 1).toShort()
                        player.inventory.setItemInMainHand(sword)
                        fireJoin(player)
                        currentAttackSpeed(player) shouldBe 19.0
                        val target = player.world.spawn(player.location.clone().add(2.0, 0.0, 0.0), Zombie::class.java)
                        val listener =
                            object : Listener {
                                @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
                                fun onDamage(event: PlayerItemDamageEvent) {
                                    if (event.player == player && event.item.type == sword.type) {
                                        // Legacy damage must exceed the maximum for the sword to break.
                                        event.damage = 2
                                    }
                                }
                            }
                        try {
                            Bukkit.getPluginManager().registerEvents(listener, testPlugin)
                            completeInventoryTransaction {
                                spawned.fake.attack(target)
                                player.inventory.itemInMainHand.type shouldBe Material.AIR
                            }
                            currentAttackSpeed(player) shouldBe 12.0
                        } finally {
                            HandlerList.unregisterAll(listener)
                            target.remove()
                        }
                    }
                } finally {
                    cleanup(spawned)
                }
            }
        }

        test("respawn reconciles attack speed with the final selected item") {
            withAttackCooldownConfig(
                genericAttackSpeed = 12.0,
                heldItemAttackSpeeds = mapOf("IRON_SWORD" to 19.0),
            ) {
                val spawned = spawnFake(checkNotNull(Bukkit.getWorld("world")))
                try {
                    runSync {
                        val player = spawned.player
                        val inventory = player.inventory
                        val sword = ItemStack(Material.IRON_SWORD)
                        inventory.setItemInMainHand(sword)
                        fireJoin(player)
                        currentAttackSpeed(player) shouldBe 19.0

                        fun respawn(finaliseInventory: () -> Unit) {
                            completeInventoryTransaction {
                                Bukkit.getPluginManager().callEvent(PlayerRespawnEvent(player, player.location, false))
                                finaliseInventory()
                            }
                        }

                        respawn { inventory.setItemInMainHand(sword.clone()) }
                        currentAttackSpeed(player) shouldBe 19.0

                        respawn { attackSpeedAttribute(player).baseValue = 7.0 }
                        currentAttackSpeed(player) shouldBe 7.0

                        fireJoin(player)
                        currentAttackSpeed(player) shouldBe 19.0
                        respawn { inventory.setItem(inventory.heldItemSlot, null) }
                        currentAttackSpeed(player) shouldBe 12.0
                    }
                } finally {
                    cleanup(spawned)
                }
            }
        }

        test("user-added material keys are accepted when the running server recognises the material") {
            val material = Material.matchMaterial("MACE") ?: return@test

            withAttackCooldownConfig(
                genericAttackSpeed = 12.0,
                heldItemAttackSpeeds = mapOf(material.name to 7.0),
            ) {
                val world = checkNotNull(Bukkit.getWorld("world"))
                val spawned = spawnFake(world)

                try {
                    runSync {
                        spawned.player.inventory.setItemInMainHand(ItemStack(material))
                        fireJoin(spawned.player)
                    }
                    runSync { currentAttackSpeed(spawned.player) } shouldBe (7.0 plusOrMinus 0.01)
                } finally {
                    cleanup(spawned)
                }
            }
        }

        test("wooden spear held-item attack cooldown restarts after attacking in old mode") {
            val spear = Material.matchMaterial("WOODEN_SPEAR") ?: return@test
            val targetAttackSpeed = 1.54

            withAttackCooldownConfig(
                genericAttackSpeed = 40.0,
                heldItemAttackSpeeds = mapOf(spear.name to targetAttackSpeed),
            ) {
                val world = checkNotNull(Bukkit.getWorld("world"))
                val spawned = spawnFake(world)
                var zombie: Zombie? = null

                try {
                    runSync {
                        val player = spawned.player
                        player.inventory.setItemInMainHand(ItemStack(spear))
                        fireJoin(player)

                        // Drive the fake connection's native player ticks within one server task.
                        // Paper can leave a fake player unticked even in a loaded chunk.
                        val handle = player.javaClass.getMethod("getHandle").invoke(player)
                        val tickPlayer = handle.javaClass.getMethod("doTick")
                        tickPlayer.invoke(handle)
                        effectiveAttackSpeed(player) shouldBe (targetAttackSpeed plusOrMinus 0.01)
                        repeat(ceil(20.0 / targetAttackSpeed).toInt()) { tickPlayer.invoke(handle) }
                        player.attackCooldown shouldBe 1.0f

                        val spawnedZombie =
                            world.spawnEntity(
                                player.location.add(0.0, 0.0, 2.0),
                                EntityType.ZOMBIE,
                            ) as Zombie
                        zombie = spawnedZombie
                        spawnedZombie.apply {
                            isSilent = true
                            maximumNoDamageTicks = 0
                            noDamageTicks = 0
                        }
                        val before = spawnedZombie.health
                        player.attack(spawnedZombie)
                        withClue("The native spear attack must damage its target") {
                            (spawnedZombie.health < before) shouldBe true
                        }
                        val reset = player.attackCooldown
                        withClue("Cooldown immediately after the attack was $reset") {
                            (reset >= 0.0f && reset < 1.0f) shouldBe true
                        }
                        tickPlayer.invoke(handle)
                        val recharged = player.attackCooldown
                        withClue("Expected partial recharge after one native tick, got $recharged from $reset") {
                            (recharged > reset && recharged < 1.0f) shouldBe true
                        }
                    }
                } finally {
                    runSync { zombie?.remove() }
                    cleanup(spawned)
                }
            }
        }

        test("main-hand attack speed follows hand swaps and uses the newly held item") {
            withAttackCooldownConfig(
                genericAttackSpeed = 12.0,
                heldItemAttackSpeeds = mapOf("IRON_SWORD" to 19.0),
            ) {
                val world = checkNotNull(Bukkit.getWorld("world"))
                val spawned = spawnFake(world)

                try {
                    runSync {
                        spawned.player.inventory.setItemInMainHand(ItemStack(Material.STICK))
                        spawned.player.inventory.setItemInOffHand(ItemStack(Material.IRON_SWORD))
                        fireJoin(spawned.player)
                    }
                    runSync { currentAttackSpeed(spawned.player) } shouldBe (12.0 plusOrMinus 0.01)

                    runSync {
                        val oldMainHand = spawned.player.inventory.itemInMainHand
                        val oldOffHand = spawned.player.inventory.itemInOffHand
                        val swap =
                            PlayerSwapHandItemsEvent(
                                spawned.player,
                                oldOffHand,
                                oldMainHand,
                            )
                        Bukkit.getPluginManager().callEvent(swap)
                        spawned.player.inventory.setItemInMainHand(swap.mainHandItem)
                        spawned.player.inventory.setItemInOffHand(swap.offHandItem)
                    }
                    runSync { currentAttackSpeed(spawned.player) } shouldBe (19.0 plusOrMinus 0.01)
                } finally {
                    cleanup(spawned)
                }
            }
        }

        test("cancelled hotbar changes keep attack speed tied to the actually held item") {
            withAttackCooldownConfig(
                genericAttackSpeed = 12.0,
                heldItemAttackSpeeds = mapOf("IRON_SWORD" to 19.0),
            ) {
                val world = checkNotNull(Bukkit.getWorld("world"))
                val spawned = spawnFake(world)
                val canceller =
                    object : Listener {
                        @EventHandler(priority = EventPriority.HIGHEST)
                        fun onHeld(event: PlayerItemHeldEvent) {
                            if (event.player.uniqueId == spawned.player.uniqueId) {
                                event.isCancelled = true
                            }
                        }
                    }

                try {
                    runSync {
                        Bukkit.getPluginManager().registerEvents(canceller, testPlugin)
                        spawned.player.inventory.setItem(0, ItemStack(Material.IRON_SWORD))
                        spawned.player.inventory.setItem(1, ItemStack(Material.STICK))
                        spawned.player.inventory.heldItemSlot = 0
                        fireJoin(spawned.player)
                    }
                    runSync { currentAttackSpeed(spawned.player) } shouldBe (19.0 plusOrMinus 0.01)

                    runSync {
                        val event = PlayerItemHeldEvent(spawned.player, 0, 1)
                        Bukkit.getPluginManager().callEvent(event)
                        event.isCancelled shouldBe true
                    }

                    runSync { spawned.player.inventory.heldItemSlot } shouldBe 0
                    runSync { currentAttackSpeed(spawned.player) } shouldBe (19.0 plusOrMinus 0.01)
                } finally {
                    runSync { HandlerList.unregisterAll(canceller) }
                    cleanup(spawned)
                }
            }
        }

        test("the offhand module veto leaves attack speed tied to the actual main-hand item") {
            withAttackCooldownConfig(
                genericAttackSpeed = 12.0,
                heldItemAttackSpeeds = mapOf("IRON_SWORD" to 19.0),
            ) {
                val world = checkNotNull(Bukkit.getWorld("world"))
                val spawned = spawnFake(world)
                try {
                    runSync {
                        val player = spawned.player
                        val api = checkNotNull(Bukkit.getServicesManager().load(OldCombatMechanicsAPI::class.java))
                        val offhand = checkNotNull(ModuleLoader.getConfigurableModule("disable-offhand"))
                        val settings = offhand.module()
                        val original = listOf("whitelist", "items", "denied-message").associateWith(settings::get)
                        try {
                            settings.set("whitelist", false)
                            settings.set("items", listOf("IRON_SWORD"))
                            settings.set("denied-message", "")
                            offhand.reload()
                            api.forceEnableModuleForPlayer(player, offhand.configName)
                            player.inventory.setItemInMainHand(ItemStack(Material.IRON_SWORD))
                            player.inventory.setItemInOffHand(ItemStack(Material.STICK))
                            fireJoin(player)
                            currentAttackSpeed(player) shouldBe 19.0

                            val event =
                                PlayerSwapHandItemsEvent(
                                    player,
                                    player.inventory.itemInOffHand,
                                    player.inventory.itemInMainHand,
                                )
                            Bukkit.getPluginManager().callEvent(event)
                            event.isCancelled shouldBe true
                            currentAttackSpeed(player) shouldBe 19.0
                        } finally {
                            api.clearModuleOverrideForPlayer(player, offhand.configName)
                            original.forEach { (key, value) -> settings.set(key, value) }
                            offhand.reload()
                        }
                    }
                } finally {
                    cleanup(spawned)
                }
            }
        }

        test("later inventory changes after a hotbar event do not trigger deferred attack-speed reconciliation") {
            withAttackCooldownConfig(
                genericAttackSpeed = 12.0,
                heldItemAttackSpeeds = mapOf("IRON_SWORD" to 19.0),
            ) {
                val world = checkNotNull(Bukkit.getWorld("world"))
                val spawned = spawnFake(world)

                try {
                    runSync {
                        spawned.player.inventory.setItem(0, ItemStack(Material.IRON_SWORD))
                        spawned.player.inventory.setItem(1, ItemStack(Material.STICK))
                        spawned.player.inventory.heldItemSlot = 0
                        fireJoin(spawned.player)
                    }
                    runSync { currentAttackSpeed(spawned.player) } shouldBe (19.0 plusOrMinus 0.01)

                    runSync {
                        completeInventoryTransaction {
                            val event = PlayerItemHeldEvent(spawned.player, 0, 1)
                            Bukkit.getPluginManager().callEvent(event)
                            event.isCancelled shouldBe false
                            spawned.player.inventory.heldItemSlot = 1
                            currentAttackSpeed(spawned.player) shouldBe 12.0
                            spawned.player.inventory.heldItemSlot = 0
                        }
                    }

                    runSync { spawned.player.inventory.heldItemSlot } shouldBe 0
                    runSync { spawned.player.inventory.itemInMainHand.type } shouldBe Material.IRON_SWORD
                    runSync { currentAttackSpeed(spawned.player) } shouldBe (12.0 plusOrMinus 0.01)
                } finally {
                    cleanup(spawned)
                }
            }
        }

        test("later inventory changes after a swap do not trigger deferred attack-speed reconciliation") {
            withAttackCooldownConfig(
                genericAttackSpeed = 12.0,
                heldItemAttackSpeeds = mapOf("IRON_SWORD" to 19.0),
            ) {
                val world = checkNotNull(Bukkit.getWorld("world"))
                val spawned = spawnFake(world)

                try {
                    runSync {
                        spawned.player.inventory.setItemInMainHand(ItemStack(Material.STICK))
                        spawned.player.inventory.setItemInOffHand(ItemStack(Material.IRON_SWORD))
                        fireJoin(spawned.player)
                    }
                    runSync { currentAttackSpeed(spawned.player) } shouldBe (12.0 plusOrMinus 0.01)

                    runSync {
                        completeInventoryTransaction {
                            val inventory = spawned.player.inventory
                            val event =
                                PlayerSwapHandItemsEvent(
                                    spawned.player,
                                    inventory.itemInOffHand,
                                    inventory.itemInMainHand,
                                )
                            Bukkit.getPluginManager().callEvent(event)
                            event.isCancelled shouldBe false
                            inventory.setItemInMainHand(event.mainHandItem)
                            inventory.setItemInOffHand(event.offHandItem)
                            currentAttackSpeed(spawned.player) shouldBe 19.0
                            inventory.setItemInMainHand(ItemStack(Material.STICK))
                        }
                    }
                    runSync { spawned.player.inventory.itemInMainHand.type } shouldBe Material.STICK
                    runSync { currentAttackSpeed(spawned.player) } shouldBe (19.0 plusOrMinus 0.01)
                } finally {
                    cleanup(spawned)
                }
            }
        }
    })
