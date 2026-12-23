/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package kernitus.plugin.OldCombatMechanics

import io.kotest.common.ExperimentalKotest
import io.kotest.core.spec.style.StringSpec
import io.kotest.core.test.Enabled
import io.kotest.core.test.TestScope
import io.kotest.matchers.shouldBe
import kernitus.plugin.OldCombatMechanics.module.ModuleSwordBlocking
import kernitus.plugin.OldCombatMechanics.utilities.Config
import kernitus.plugin.OldCombatMechanics.utilities.reflection.Reflector
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.BlockFace
import org.bukkit.entity.Entity
import org.bukkit.entity.EntityType
import org.bukkit.entity.Item
import org.bukkit.entity.Player
import org.bukkit.event.Cancellable
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.entity.ItemSpawnEvent
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.PlayerDropItemEvent
import org.bukkit.event.player.PlayerInteractAtEntityEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerItemHeldEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.util.Vector
import java.util.concurrent.Callable

@OptIn(ExperimentalKotest::class)
class SwordBlockingIntegrationTest :
    StringSpec({
        val plugin = JavaPlugin.getPlugin(OCMTestMain::class.java)
        val ocm = JavaPlugin.getPlugin(OCMMain::class.java)
        val module =
            ModuleLoader
                .getModules()
                .filterIsInstance<ModuleSwordBlocking>()
                .firstOrNull() ?: error("ModuleSwordBlocking not registered")
        extension(MainThreadDispatcherExtension(plugin))
        lateinit var player: Player
        lateinit var fakePlayer: FakePlayer

        fun <T> runSync(action: () -> T): T =
            if (Bukkit.isPrimaryThread()) {
                action()
            } else {
                Bukkit
                    .getScheduler()
                    .callSyncMethod(
                        plugin,
                        Callable {
                            action()
                        },
                    ).get()
            }

        fun preparePlayer() {
            println("Preparing player")
            val world = Bukkit.getServer().getWorld("world")
            val location = Location(world, 0.0, 100.0, 0.0)

            fakePlayer = FakePlayer(plugin)
            fakePlayer.spawn(location)

            player = checkNotNull(Bukkit.getPlayer(fakePlayer.uuid))
        }

        beforeSpec {
            Bukkit.getScheduler().runTask(
                plugin,
                Runnable {
                    plugin.logger.info("Running before all")
                    preparePlayer()

                    player.gameMode = GameMode.SURVIVAL
                    player.maximumNoDamageTicks = 20
                    player.noDamageTicks = 0 // remove spawn invulnerability
                    player.isInvulnerable = false
                },
            )
        }

        fun rightClickWithMainHand(blocker: Player = player) =
            runSync {
                val event =
                    PlayerInteractEvent(
                        blocker,
                        Action.RIGHT_CLICK_AIR,
                        blocker.inventory.itemInMainHand,
                        null,
                        BlockFace.SELF,
                        EquipmentSlot.HAND,
                    )
                Bukkit.getPluginManager().callEvent(event)
            }

        fun rightClickEntity(
            target: Entity,
            hand: EquipmentSlot,
        ) = runSync {
            Bukkit.getPluginManager().callEvent(PlayerInteractEntityEvent(player, target, hand))
        }

        fun rightClickEntityAt(
            target: Entity,
            hand: EquipmentSlot,
        ) = runSync {
            val event = PlayerInteractAtEntityEvent(player, target, Vector(0.0, 1.0, 0.0), hand)
            Bukkit.getPluginManager().callEvent(event)
        }

        fun spawnEntityTarget(): Entity =
            runSync {
                player.world.spawnEntity(player.location.clone().add(1.0, 0.0, 0.0), EntityType.VILLAGER)
            }

        fun forceRestoreViaHotbarChange(blocker: Player = player) =
            runSync {
                val previous = blocker.inventory.heldItemSlot
                val next = (previous + 1) % 9
                Bukkit.getPluginManager().callEvent(PlayerItemHeldEvent(blocker, previous, next))
                blocker.inventory.heldItemSlot = previous
            }

        fun paperConsumablePathAvailable(): Boolean =
            try {
                Class.forName("io.papermc.paper.datacomponent.DataComponentTypes")
                val supportedField = ModuleSwordBlocking::class.java.getDeclaredField("paperSupported")
                supportedField.isAccessible = true
                val adapterField = ModuleSwordBlocking::class.java.getDeclaredField("paperAdapter")
                adapterField.isAccessible = true
                supportedField.getBoolean(module) && adapterField.get(module) != null
            } catch (_: Throwable) {
                false
            }

        suspend fun TestScope.withPaperAnimationEnabled(
            enabled: Boolean,
            block: suspend TestScope.() -> Unit,
        ) {
            val original = runSync { ocm.config.get("sword-blocking.paper-animation") }
            runSync {
                ocm.config.set("sword-blocking.paper-animation", enabled)
                ocm.saveConfig()
                Config.reload()
            }
            try {
                block()
            } finally {
                runSync {
                    ocm.config.set("sword-blocking.paper-animation", original)
                    ocm.saveConfig()
                    Config.reload()
                }
            }
        }

        suspend fun TestScope.withUsePermission(
            required: Boolean,
            block: suspend TestScope.() -> Unit,
        ) {
            val original = runSync { ocm.config.getBoolean("sword-blocking.use-permission") }
            runSync {
                ocm.config.set("sword-blocking.use-permission", required)
                module.reload()
                ModuleLoader.toggleModules()
            }
            try {
                block()
            } finally {
                runSync {
                    ocm.config.set("sword-blocking.use-permission", original)
                    module.reload()
                    ModuleLoader.toggleModules()
                }
            }
        }

        beforeTest {
            runSync {
                // An item use left active by the previous case would otherwise look like new blocking.
                SwordNativeUseChecks.stop(player)
                player.inventory.clear()
                player.noDamageTicks = 0
                player.maximumNoDamageTicks = 20
                player.isInvulnerable = false
            }
        }

        afterTest {
            forceRestoreViaHotbarChange()
            runSync { player.inventory.clear() }
        }

        afterSpec {
            plugin.logger.info("Running after all")
            Bukkit.getScheduler().runTask(
                plugin,
                Runnable {
                    fakePlayer.removePlayer()
                },
            )
        }

        "public activation runs once and ordinary failures never resolve the native route" {
            val publicMethod =
                runCatching {
                    Player::class.java.getMethod(
                        "startUsingItem",
                        EquipmentSlot::class.java,
                    )
                }.getOrNull()
            if (publicMethod == null) {
                println("Skipping: public item activation API unavailable")
            } else {
                val method =
                    ModuleSwordBlocking::class.java.getDeclaredMethod(
                        "startUsingItemIfSupported",
                        Player::class.java,
                        EquipmentSlot::class.java,
                    )
                method.isAccessible = true
                val cacheField = ModuleSwordBlocking::class.java.getDeclaredField("nmsStartUsingItemCache")
                cacheField.isAccessible = true
                val cacheBefore = (cacheField.get(module) as Map<*, *>).toMap()
                var calls = 0
                var fail = false
                val proxy =
                    java.lang.reflect.Proxy.newProxyInstance(
                        Player::class.java.classLoader,
                        arrayOf(Player::class.java),
                    ) { _, called, _ ->
                        check(called.name == "startUsingItem") { "Unexpected player call: ${called.name}" }
                        calls++
                        if (fail) throw IllegalStateException("injected ordinary activation failure")
                        null
                    } as Player
                runSync {
                    method.invoke(module, proxy, EquipmentSlot.HAND)
                    calls shouldBe 1
                    fail = true
                    method.invoke(module, proxy, EquipmentSlot.HAND)
                    calls shouldBe 2
                    (cacheField.get(module) as Map<*, *>) shouldBe cacheBefore
                }
            }
        }

        "legacy shield activation retains the held native stack and releases after native ticks" {
            withPaperAnimationEnabled(enabled = false) {
                val ground =
                    runSync {
                        player.location
                            .clone()
                            .subtract(0.0, 1.0, 0.0)
                            .block
                    }
                val originalGround = runSync { ground.state }
                try {
                    runSync {
                        ground.type = Material.STONE
                        SwordNativeUseChecks.stop(player)
                        player.inventory.setItemInMainHand(ItemStack(Material.DIAMOND_SWORD))
                        player.inventory.setItemInOffHand(ItemStack(Material.APPLE))
                    }
                    // The interaction event is synthetic; activation and subsequent entity ticks are native.
                    rightClickWithMainHand()
                    awaitServerTicks(plugin, 8)
                    runSync {
                        player.inventory.itemInOffHand.type shouldBe Material.SHIELD
                        (
                            SwordNativeUseChecks.activeStack(player) ===
                                SwordNativeUseChecks.heldStack(player.inventory.itemInOffHand)
                        ) shouldBe
                            true
                        player.isBlocking shouldBe true
                        SwordNativeUseChecks.stop(player)
                    }
                    // The module first considers restoring the offhand ten ticks after activation.
                    awaitServerTicks(plugin)
                    runSync {
                        player.inventory.itemInOffHand.type shouldBe Material.SHIELD
                        player.isBlocking shouldBe false
                        (
                            SwordNativeUseChecks.activeStack(player) ===
                                SwordNativeUseChecks.heldStack(player.inventory.itemInOffHand)
                        ) shouldBe
                            false
                    }
                    forceRestoreViaHotbarChange()
                    runSync { player.inventory.itemInOffHand.type shouldBe Material.APPLE }
                } finally {
                    runSync { originalGround.update(true, false) }
                }
            }
        }

        "initialises the Paper consumable component path when the data component API is present" {
            val paperDataComponentApiPresent =
                try {
                    Class.forName("io.papermc.paper.datacomponent.DataComponentTypes")
                    true
                } catch (_: Throwable) {
                    false
                }

            if (!paperDataComponentApiPresent) {
                println("Skipping: Paper data component API unavailable")
            } else {
                paperConsumablePathAvailable() shouldBe true
            }
        }

        "adds blocking when right-clicking with a sword (shield on legacy, consumable on Paper)" {
            runSync {
                player.inventory.setItemInMainHand(ItemStack(Material.DIAMOND_SWORD))
                player.inventory.setItemInOffHand(ItemStack(Material.AIR))
            }

            rightClickWithMainHand()
            awaitServerTicks(plugin)

            runSync {
                // Legacy path: module injects a shield (actual "blocking" state is client-driven).
                // Paper path: offhand remains intact and a consumable-based use animation can surface as "hand raised".
                val blockingStateVisible =
                    player.inventory.itemInOffHand.type == Material.SHIELD || player.isBlocking || player.isHandRaised
                blockingStateVisible shouldBe true
                // Legacy path injects shield; paper path keeps offhand intact
                setOf(Material.SHIELD, Material.AIR).contains(player.inventory.itemInOffHand.type) shouldBe true
            }
        }

        "paper-animation config false forces legacy shield fallback on Paper" {
            if (!paperConsumablePathAvailable()) {
                println("Skipping: Paper consumable component path unavailable")
            } else {
                withPaperAnimationEnabled(enabled = false) {
                    runSync {
                        player.inventory.setItemInMainHand(ItemStack(Material.DIAMOND_SWORD))
                        player.inventory.setItemInOffHand(ItemStack(Material.AIR))
                    }

                    rightClickWithMainHand()

                    runSync {
                        player.inventory.itemInOffHand.type shouldBe Material.SHIELD
                    }
                }
            }
        }

        "does not start blocking without a sword in the main hand" {
            runSync {
                player.inventory.setItemInMainHand(ItemStack(Material.STICK))
                player.inventory.setItemInOffHand(ItemStack(Material.AIR))
            }

            rightClickWithMainHand()

            runSync {
                player.isBlocking shouldBe false
                player.inventory.itemInOffHand.type shouldBe Material.AIR
            }
        }

        "starts blocking on main-hand entity right-click (shield on legacy, consumable on Paper)" {
            val target = spawnEntityTarget()
            try {
                runSync {
                    player.inventory.setItemInMainHand(ItemStack(Material.DIAMOND_SWORD))
                    player.inventory.setItemInOffHand(ItemStack(Material.AIR))
                }

                rightClickEntity(target, EquipmentSlot.HAND)
                awaitServerTicks(plugin)

                runSync {
                    val offhandType = player.inventory.itemInOffHand.type
                    val blockingStateVisible =
                        offhandType == Material.SHIELD || player.isBlocking || player.isHandRaised
                    blockingStateVisible shouldBe true
                    setOf(Material.SHIELD, Material.AIR).contains(player.inventory.itemInOffHand.type) shouldBe true
                }
            } finally {
                runSync { target.remove() }
            }
        }

        "does not start blocking on offhand entity right-click" {
            val target = spawnEntityTarget()
            try {
                runSync {
                    player.inventory.setItemInMainHand(ItemStack(Material.DIAMOND_SWORD))
                    player.inventory.setItemInOffHand(ItemStack(Material.AIR))
                }

                rightClickEntity(target, EquipmentSlot.OFF_HAND)

                runSync {
                    module.isPaperSwordBlocking(player) shouldBe false
                    player.isBlocking shouldBe false
                    player.inventory.itemInOffHand.type shouldBe Material.AIR
                }
            } finally {
                runSync { target.remove() }
            }
        }

        "entity interact plus interact-at should not duplicate side effects" {
            val originalOffhand = ItemStack(Material.APPLE)
            val target = spawnEntityTarget()
            try {
                runSync {
                    player.inventory.setItemInMainHand(ItemStack(Material.IRON_SWORD))
                    player.inventory.setItemInOffHand(originalOffhand.clone())
                }

                rightClickEntity(target, EquipmentSlot.HAND)
                rightClickEntityAt(target, EquipmentSlot.HAND)
                awaitServerTicks(plugin)

                runSync {
                    val offhandType = player.inventory.itemInOffHand.type
                    val blockingStateVisible =
                        offhandType == Material.SHIELD || player.isBlocking || player.isHandRaised
                    blockingStateVisible shouldBe true
                    if (player.inventory.itemInOffHand.type == Material.SHIELD) {
                        forceRestoreViaHotbarChange()
                    }
                    player.inventory.itemInOffHand.type shouldBe originalOffhand.type
                }
            } finally {
                runSync { target.remove() }
            }
        }

        "restores the previous offhand item after a hotbar change (or leaves untouched on Paper path)" {
            val originalOffhand = ItemStack(Material.APPLE)
            runSync {
                player.inventory.setItemInMainHand(ItemStack(Material.IRON_SWORD))
                player.inventory.setItemInOffHand(originalOffhand.clone())
            }

            rightClickWithMainHand()

            runSync {
                if (player.inventory.itemInOffHand.type == Material.SHIELD) {
                    forceRestoreViaHotbarChange()
                    player.isBlocking shouldBe false
                    player.inventory.itemInOffHand.type shouldBe originalOffhand.type
                } else {
                    // Paper path: offhand never changed
                    player.inventory.itemInOffHand.type shouldBe originalOffhand.type
                }
            }
        }

        "native shield damage cannot remove the temporary shield or the stored offhand" {
            withPaperAnimationEnabled(enabled = false) {
                val original = ItemStack(Material.APPLE, 3)
                val breakingDamage = Material.SHIELD.maxDurability.toInt() + 1

                fun applyDurabilityDamage() {
                    try {
                        player.damageItemStack(EquipmentSlot.OFF_HAND, breakingDamage)
                    } catch (_: NoSuchMethodError) {
                        val stack = SwordNativeUseChecks.heldStack(player.inventory.itemInOffHand)
                        val nativePlayer = player.javaClass.getMethod("getHandle").invoke(player)
                        val damage = Reflector.getMethod(stack.javaClass, "damage", "int", "EntityLiving")
                        checkNotNull(damage) { "Missing legacy shield durability method" }
                            .invoke(stack, breakingDamage, nativePlayer)
                    }
                }

                runSync {
                    SwordNativeUseChecks.stop(player)
                    player.inventory.setItemInMainHand(ItemStack(Material.DIAMOND_SWORD))
                    player.inventory.setItemInOffHand(original)
                    rightClickWithMainHand()
                    player.inventory.itemInOffHand.type shouldBe Material.SHIELD
                    val temporaryShield = player.inventory.itemInOffHand.clone()
                    applyDurabilityDamage()
                    player.inventory.itemInOffHand shouldBe temporaryShield
                    forceRestoreViaHotbarChange()
                    player.inventory.itemInOffHand shouldBe original

                    player.inventory.setItemInOffHand(ItemStack(Material.SHIELD))
                    applyDurabilityDamage()
                    player.inventory.itemInOffHand.amount shouldBe 0
                }
            }
        }

        val cancellableDeath = Cancellable::class.java.isAssignableFrom(PlayerDeathEvent::class.java)
        for (decision in DeathDecision.entries) {
            "temporary sword shield handles ${decision.description}"
                .config(enabledOrReasonIf = {
                    Enabled(
                        decision != DeathDecision.CANCEL || cancellableDeath,
                        "Player deaths cannot be cancelled on this server",
                    )
                }) {
                    withPaperAnimationEnabled(enabled = false) {
                        runSync {
                            val fixture = FakePlayer(plugin)
                            val location = player.location.clone().add(2.0, 0.0, 2.0)
                            val world = player.world
                            val keepInventoryRule =
                                world.gameRules.first {
                                    it == "keepInventory" || it.substringAfter(':') == "keep_inventory"
                                }
                            val keepInventory = checkNotNull(world.getGameRuleValue(keepInventoryRule))
                            val original = ItemStack(Material.APPLE, 3)
                            val ordinaryShield = ItemStack(Material.SHIELD)
                            val spawned = mutableListOf<Item>()
                            var death: PlayerDeathEvent? = null
                            val listener =
                                object : Listener {
                                    @EventHandler(priority = EventPriority.HIGHEST)
                                    fun decide(event: PlayerDeathEvent) {
                                        if (event.entity.uniqueId != fixture.uuid) return
                                        death = event
                                        event.droppedExp = 0
                                        when (decision) {
                                            DeathDecision.CANCEL -> {
                                                Cancellable::class.java.cast(event).isCancelled = true
                                            }

                                            DeathDecision.KEEP -> {
                                                event.keepInventory = true
                                                // Remove ordinary items that the listener has chosen to retain.
                                                event.drops.removeAll {
                                                    it == ordinaryShield || it.type == Material.DIAMOND_SWORD
                                                }
                                            }

                                            DeathDecision.DROP -> {
                                                Unit
                                            }
                                        }
                                    }

                                    @EventHandler
                                    fun observeDrop(event: ItemSpawnEvent) {
                                        if (death != null &&
                                            event.location.world == world &&
                                            event.location.distanceSquared(location) <= 4.0
                                        ) {
                                            spawned += event.entity
                                        }
                                    }
                                }
                            try {
                                world.setGameRuleValue(keepInventoryRule, "false") shouldBe true
                                fixture.spawn(location)
                                val blocker = checkNotNull(Bukkit.getPlayer(fixture.uuid))
                                blocker.gameMode = GameMode.SURVIVAL
                                blocker.inventory.setItemInMainHand(ItemStack(Material.DIAMOND_SWORD))
                                blocker.inventory.setItemInOffHand(original.clone())
                                blocker.inventory.setItem(9, ordinaryShield.clone())
                                rightClickWithMainHand(blocker)
                                blocker.inventory.itemInOffHand.type shouldBe Material.SHIELD

                                Bukkit.getPluginManager().registerEvents(listener, plugin)
                                blocker.health = 0.0
                                val event = checkNotNull(death) { "Expected a native death event" }
                                when (decision) {
                                    DeathDecision.CANCEL -> {
                                        blocker.isDead shouldBe false
                                        forceRestoreViaHotbarChange(blocker)
                                        blocker.inventory.itemInOffHand shouldBe original
                                        blocker.inventory.getItem(9) shouldBe ordinaryShield
                                        spawned shouldBe emptyList()
                                    }

                                    DeathDecision.KEEP -> {
                                        event.keepInventory shouldBe true
                                        blocker.inventory.itemInOffHand shouldBe original
                                        blocker.inventory.getItem(9) shouldBe ordinaryShield
                                        event.drops shouldBe emptyList()
                                        spawned shouldBe emptyList()
                                    }

                                    DeathDecision.DROP -> {
                                        event.keepInventory shouldBe false
                                        val drops = spawned.map(Item::getItemStack)
                                        drops.filter { it.type == Material.SHIELD } shouldBe listOf(ordinaryShield)
                                        drops.filter { it.type == Material.APPLE } shouldBe listOf(original)
                                    }
                                }
                            } finally {
                                HandlerList.unregisterAll(listener)
                                spawned.forEach(Item::remove)
                                if (Bukkit.getPlayer(fixture.uuid) != null) fixture.removePlayer()
                                world.setGameRuleValue(keepInventoryRule, keepInventory)
                            }
                        }
                    }
                }
        }

        "cancels dropping the temporary shield and restores the stored item (legacy path only)" {
            runSync {
                player.inventory.setItemInMainHand(ItemStack(Material.DIAMOND_SWORD))
                player.inventory.setItemInOffHand(ItemStack(Material.AIR))
            }

            rightClickWithMainHand()

            val dropped: Item = runSync { player.world.dropItem(player.location, ItemStack(Material.SHIELD)) }

            runSync {
                Bukkit.getPluginManager().callEvent(PlayerDropItemEvent(player, dropped))
            }

            runSync {
                if (player.inventory.itemInOffHand.type == Material.SHIELD) {
                    player.inventory.itemInOffHand.type shouldBe Material.AIR
                    player.isBlocking shouldBe false
                } else {
                    // Paper path: no injected shield; ensure we did not cancel normal state
                    player.inventory.itemInOffHand.type shouldBe Material.AIR
                }
            }
            runSync { dropped.remove() }
        }

        "respects permission requirement when enabled" {
            withUsePermission(required = true) {
                runSync {
                    player.isOp = false
                    player.inventory.setItemInMainHand(ItemStack(Material.DIAMOND_SWORD))
                    player.inventory.setItemInOffHand(ItemStack(Material.AIR))
                }

                rightClickWithMainHand()

                runSync {
                    module.isPaperSwordBlocking(player) shouldBe false
                    player.isBlocking shouldBe false
                    player.inventory.itemInOffHand.type shouldBe Material.AIR
                }

                runSync { player.addAttachment(plugin, "oldcombatmechanics.swordblock", true) }
                rightClickWithMainHand()
                awaitServerTicks(plugin)

                runSync {
                    // Legacy path injects a shield and sets isBlocking; Paper path keeps offhand intact and uses a
                    // consumable-based use animation which can surface as "hand raised".
                    val offhandType = player.inventory.itemInOffHand.type
                    val blockingStateVisible =
                        offhandType == Material.SHIELD || player.isBlocking || player.isHandRaised
                    blockingStateVisible shouldBe true
                    setOf(Material.SHIELD, Material.AIR).contains(player.inventory.itemInOffHand.type) shouldBe true
                }
            }
        }

        "does not replace an existing real shield in offhand" {
            val namedShield =
                ItemStack(Material.SHIELD).apply {
                    val meta = itemMeta
                    meta?.setDisplayName("Real Shield")
                    itemMeta = meta
                }

            runSync {
                player.inventory.setItemInMainHand(ItemStack(Material.IRON_SWORD))
                player.inventory.setItemInOffHand(namedShield)
            }

            rightClickWithMainHand()

            runSync {
                val meta = player.inventory.itemInOffHand.itemMeta
                meta?.displayName shouldBe "Real Shield"
                player.inventory.itemInOffHand.type shouldBe Material.SHIELD
            }
        }
    }) {
    private enum class DeathDecision(
        val description: String,
    ) {
        CANCEL("a late death cancellation"),
        KEEP("a late keep-inventory decision"),
        DROP("native death drops"),
    }
}
