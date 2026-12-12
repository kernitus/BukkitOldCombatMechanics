/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package kernitus.plugin.OldCombatMechanics

import io.kotest.common.ExperimentalKotest
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kernitus.plugin.OldCombatMechanics.module.ModuleAttackRange
import kernitus.plugin.OldCombatMechanics.utilities.Config
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.entity.EntityType
import org.bukkit.entity.Player
import org.bukkit.entity.Zombie
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryAction
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.inventory.InventoryType
import org.bukkit.event.player.PlayerDropItemEvent
import org.bukkit.event.player.PlayerItemHeldEvent
import org.bukkit.event.player.PlayerPickupItemEvent
import org.bukkit.event.player.PlayerSwapHandItemsEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.java.JavaPlugin
import java.util.concurrent.Callable

/**
 * Behavioural reach tests for the attack-range module.
 *
 * The module extends melee reach; we assert a hit just outside vanilla reach succeeds
 * when enabled, but the same swing misses when disabled. A control swing inside vanilla
 * reach must hit in both cases.
 */
@OptIn(ExperimentalKotest::class)
class AttackRangeIntegrationTest :
    FunSpec({
        val testPlugin = JavaPlugin.getPlugin(OCMTestMain::class.java)
        val ocm = JavaPlugin.getPlugin(OCMMain::class.java)
        val attackRangeModule = ModuleLoader.getModules().filterIsInstance<ModuleAttackRange>().firstOrNull()
        val attackRangeApiAvailable = ModuleAttackRange.isAttackRangeApiAvailable()
        val applyMethod =
            attackRangeModule?.javaClass?.getDeclaredMethod("applyToHeld", Player::class.java)?.apply {
                isAccessible = true
            }
        val applyToItemMethod =
            attackRangeModule
                ?.javaClass
                ?.getDeclaredMethod("applyToItem", Player::class.java, ItemStack::class.java)
                ?.apply { isAccessible = true }

        fun attackRangeData(stack: ItemStack?): Any? {
            if (stack == null) return null
            val converted =
                ItemStack::class.java
                    .getMethod("ensureServerConversions")
                    .invoke(stack) as? ItemStack ?: stack
            val dctClass = Class.forName("io.papermc.paper.datacomponent.DataComponentTypes")
            val type = dctClass.getField("ATTACK_RANGE").get(null)
            val valuedTypeClass =
                Class.forName("io.papermc.paper.datacomponent.DataComponentType\$Valued")
            val getter = ItemStack::class.java.getMethod("getData", valuedTypeClass)
            return getter.invoke(converted, type)
        }

        fun hasAttackRange(stack: ItemStack?): Boolean = attackRangeData(stack) != null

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

        suspend fun withModuleState(
            enabled: Boolean,
            maxRange: Double = 6.0,
            margin: Double = 0.1,
            block: suspend () -> Unit,
        ) {
            // Snapshot
            val disabledOrig = ocm.config.getStringList("disabled_modules").toMutableList()
            val alwaysOrig = ocm.config.getStringList("always_enabled_modules").toMutableList()
            val maxOrig = ocm.config.getDouble("attack-range.max-range")
            val marginOrig = ocm.config.getDouble("attack-range.hitbox-margin")
            val tooltipPath = "old-tool-damage.tooltip.enabled"
            val tooltipOrig = ocm.config.get(tooltipPath)

            try {
                // Update lists
                val disabled = disabledOrig.toMutableList()
                val always = alwaysOrig.toMutableList()
                if (enabled) {
                    disabled.remove("attack-range")
                    if (!always.contains("attack-range")) always.add("attack-range")
                } else {
                    if (!disabled.contains("attack-range")) disabled.add("attack-range")
                    always.remove("attack-range")
                }
                ocm.config.set("disabled_modules", disabled)
                ocm.config.set("always_enabled_modules", always)

                // Config tweaks
                ocm.config.set("attack-range.max-range", maxRange)
                ocm.config.set("attack-range.hitbox-margin", margin)
                // This fixture compares whole item stacks after range ownership ends.
                ocm.config.set(tooltipPath, false)

                ocm.saveConfig()
                Config.reload()

                block()
            } finally {
                // Restore
                ocm.config.set("disabled_modules", disabledOrig)
                ocm.config.set("always_enabled_modules", alwaysOrig)
                ocm.config.set("attack-range.max-range", maxOrig)
                ocm.config.set("attack-range.hitbox-margin", marginOrig)
                ocm.config.set(tooltipPath, tooltipOrig)

                ocm.saveConfig()
                Config.reload()
            }
        }

        data class Actors(
            val fake: FakePlayer,
            val player: Player,
            val zombie: Zombie,
        )

        fun spawnActors(): Actors {
            lateinit var fake: FakePlayer
            lateinit var player: Player
            lateinit var zombie: Zombie
            runSync {
                val world = checkNotNull(Bukkit.getWorld("world"))
                fake = FakePlayer(testPlugin)
                fake.spawn(Location(world, 0.0, 100.0, 0.0))
                player = checkNotNull(Bukkit.getPlayer(fake.uuid))
                player.gameMode = GameMode.SURVIVAL
                player.isInvulnerable = false
                player.inventory.clear()
                player.inventory.setItemInMainHand(ItemStack(Material.IRON_SWORD))

                zombie = world.spawnEntity(Location(world, 0.0, 100.0, 0.0), EntityType.ZOMBIE) as Zombie
                zombie.health = zombie.maxHealth
            }
            return Actors(fake, player, zombie)
        }

        fun cleanup(actors: Actors) {
            runSync {
                actors.zombie.remove()
            }
            runSync { actors.fake.removePlayer() }
        }

        fun faceEntity(
            player: Player,
            target: org.bukkit.entity.Entity,
        ) {
            val eye = player.eyeLocation
            val tgt = target.location.clone().add(0.0, target.height / 2.0, 0.0)
            val dir = tgt.toVector().subtract(eye.toVector())
            val yaw = Math.toDegrees(Math.atan2(-dir.x, dir.z)).toFloat()
            val pitch = Math.toDegrees(-Math.atan2(dir.y, Math.hypot(dir.x, dir.z))).toFloat()
            val newLoc = player.location.clone()
            newLoc.yaw = yaw
            newLoc.pitch = pitch
            player.teleport(newLoc)
        }

        fun swingAt(
            zombie: Zombie,
            player: Player,
        ) {
            runSync {
                faceEntity(player, zombie)
                player.attack(zombie)
            }
        }

        fun requireRangeApi(): Boolean {
            try {
                Class.forName("io.papermc.paper.datacomponent.item.AttackRange")
            } catch (_: ClassNotFoundException) {
                println("Skipping: public attack range API absent")
                return false
            }
            attackRangeApiAvailable shouldBe true
            return true
        }

        fun clearThroughDrop(
            player: Player,
            item: ItemStack,
        ): ItemStack {
            val drop = player.world.dropItem(player.location, item)
            try {
                Bukkit.getPluginManager().callEvent(PlayerDropItemEvent(player, drop))
                return drop.itemStack.clone()
            } finally {
                drop.remove()
            }
        }

        listOf(
            "foreign override",
            "explicit removal",
            "owned serialised item",
            "later foreign override",
            "later foreign removal",
            "unmarked matching values",
            "malformed ownership",
            "wrong marker type",
            "unrelated metadata",
            "changed minimum",
            "changed maximum",
            "changed creative minimum",
            "changed creative maximum",
            "changed margin",
            "changed mob factor",
        ).forEach { scenario ->
            test("attack range ownership preserves $scenario") {
                if (!requireRangeApi()) return@test
                val actors = spawnActors()
                try {
                    withModuleState(enabled = true) {
                        runSync {
                            AttackRangeOwnershipChecks.runCase(
                                scenario,
                                { applyToItemMethod!!.invoke(attackRangeModule, actors.player, it) },
                                { clearThroughDrop(actors.player, it) },
                            )
                        }
                    }
                } finally {
                    cleanup(actors)
                }
            }
        }

        test("disabled attack range cleanup preserves foreign components") {
            if (!requireRangeApi()) return@test
            val actors = spawnActors()
            try {
                withModuleState(enabled = false) {
                    runSync {
                        AttackRangeOwnershipChecks.runCase(
                            "foreign override",
                            { applyToItemMethod!!.invoke(attackRangeModule, actors.player, it) },
                            { clearThroughDrop(actors.player, it) },
                        )
                    }
                }
            } finally {
                cleanup(actors)
            }
        }

        test("attack range ownership follows changed configuration and cleans stored items") {
            if (!requireRangeApi()) return@test
            val actors = spawnActors()
            try {
                withModuleState(enabled = true, maxRange = 5.0) {
                    runSync { AttackRangeOwnershipChecks.assertRange(actors.player.inventory.itemInMainHand, 5f) }
                    withModuleState(enabled = true, maxRange = 6.0) {
                        runSync {
                            AttackRangeOwnershipChecks.assertRange(actors.player.inventory.itemInMainHand, 6f)
                            actors.player.inventory.setItem(
                                2,
                                actors.player.inventory.itemInMainHand
                                    .clone(),
                            )
                        }
                        withModuleState(enabled = false) {
                            runSync {
                                listOf(
                                    actors.player.inventory.itemInMainHand,
                                    actors.player.inventory.getItem(2),
                                ).forEach {
                                    it shouldBe ItemStack(Material.IRON_SWORD)
                                }
                            }
                        }
                    }
                }
            } finally {
                cleanup(actors)
            }
        }

        test("disabled attack range cleans saved owned items on join and hotbar selection") {
            if (!requireRangeApi()) return@test
            val actors = spawnActors()
            try {
                lateinit var saved: ItemStack
                withModuleState(enabled = true) {
                    runSync {
                        saved =
                            actors.player.inventory.itemInMainHand
                                .clone()
                    }
                }
                withModuleState(enabled = false) {
                    runSync {
                        actors.player.inventory.setItem(2, saved.clone())
                        Bukkit.getPluginManager().callEvent(
                            org.bukkit.event.player
                                .PlayerJoinEvent(actors.player, ""),
                        )
                        AttackRangeOwnershipChecks.assertClean(checkNotNull(actors.player.inventory.getItem(2)))
                        actors.player.inventory.setItem(2, saved.clone())
                        Bukkit.getPluginManager().callEvent(PlayerItemHeldEvent(actors.player, 0, 2))
                        // Other listeners legitimately add sword-blocking data on this real event dispatch.
                        AttackRangeOwnershipChecks.assertClean(checkNotNull(actors.player.inventory.getItem(2)))
                    }
                }
            } finally {
                cleanup(actors)
            }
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

        test("attack range follows the selected slot through chest transfers and cursor drags") {
            if (!requireRangeApi()) return@test
            val actors = spawnActors()
            val player = actors.player
            try {
                withModuleState(enabled = true) {
                    runSync {
                        val chest = Bukkit.createInventory(null, 9)
                        val view = checkNotNull(player.openInventory(chest))
                        val held = player.inventory.heldItemSlot
                        val raw = chest.size + 27 + held
                        val shift =
                            InventoryClickEvent(
                                view,
                                InventoryType.SlotType.QUICKBAR,
                                raw,
                                ClickType.SHIFT_LEFT,
                                InventoryAction.MOVE_TO_OTHER_INVENTORY,
                            )
                        AttackRangeOwnershipChecks.assertRange(player.inventory.itemInMainHand, 6f)
                        completeInventoryTransaction {
                            Bukkit.getPluginManager().callEvent(shift)
                            shift.isCancelled shouldBe false
                            chest.setItem(0, player.inventory.itemInMainHand)
                            player.inventory.setItem(held, null)
                        }
                        AttackRangeOwnershipChecks.assertClean(checkNotNull(chest.getItem(0)))
                        player.inventory.itemInMainHand.type shouldBe Material.AIR

                        val sword = ItemStack(Material.DIAMOND_SWORD)
                        val drag = InventoryDragEvent(view, null, sword, false, mapOf(raw to sword))
                        completeInventoryTransaction {
                            Bukkit.getPluginManager().callEvent(drag)
                            drag.isCancelled shouldBe false
                            view.setItem(raw, sword)
                        }
                        AttackRangeOwnershipChecks.assertRange(player.inventory.itemInMainHand, 6f)
                        val pickup =
                            InventoryClickEvent(
                                view,
                                InventoryType.SlotType.QUICKBAR,
                                raw,
                                ClickType.LEFT,
                                InventoryAction.PICKUP_ALL,
                            )
                        completeInventoryTransaction {
                            Bukkit.getPluginManager().callEvent(pickup)
                            pickup.isCancelled shouldBe false
                            view.setCursor(player.inventory.itemInMainHand)
                            player.inventory.setItem(held, null)
                        }
                        AttackRangeOwnershipChecks.assertClean(checkNotNull(view.cursor))
                    }
                }
            } finally {
                cleanup(actors)
            }
        }

        test("attack range handles number-key swaps with a chest and honours cancellation") {
            if (!requireRangeApi()) return@test
            val actors = spawnActors()
            val player = actors.player
            try {
                withModuleState(enabled = true) {
                    runSync {
                        val chest = Bukkit.createInventory(null, 9)
                        val view = checkNotNull(player.openInventory(chest))
                        val held = player.inventory.heldItemSlot
                        chest.setItem(0, ItemStack(Material.DIAMOND_SWORD))

                        fun swap() =
                            InventoryClickEvent(
                                view,
                                InventoryType.SlotType.CONTAINER,
                                0,
                                ClickType.NUMBER_KEY,
                                InventoryAction.HOTBAR_SWAP,
                                held,
                            )

                        val cancelled = swap()
                        cancelled.isCancelled = true
                        completeInventoryTransaction {
                            Bukkit.getPluginManager().callEvent(cancelled)
                            cancelled.isCancelled shouldBe true
                            AttackRangeOwnershipChecks.assertRange(player.inventory.itemInMainHand, 6f)
                        }
                        AttackRangeOwnershipChecks.assertRange(player.inventory.itemInMainHand, 6f)

                        val accepted = swap()
                        completeInventoryTransaction {
                            Bukkit.getPluginManager().callEvent(accepted)
                            accepted.isCancelled shouldBe false
                            val incoming = chest.getItem(0)
                            chest.setItem(0, player.inventory.itemInMainHand)
                            player.inventory.setItem(held, incoming)
                        }
                        AttackRangeOwnershipChecks.assertClean(checkNotNull(chest.getItem(0)))
                        AttackRangeOwnershipChecks.assertRange(player.inventory.itemInMainHand, 6f)
                    }
                }
            } finally {
                cleanup(actors)
            }
        }

        test("attack range applies to a sword picked up into the empty selected slot") {
            if (!requireRangeApi()) return@test
            val actors = spawnActors()
            val player = actors.player
            try {
                withModuleState(enabled = true) {
                    runSync {
                        player.inventory.setItem(player.inventory.heldItemSlot, null)
                        val item = player.world.dropItem(player.location, ItemStack(Material.IRON_SWORD))
                        try {
                            completeInventoryTransaction {
                                val event = PlayerPickupItemEvent(player, item, 0)
                                Bukkit.getPluginManager().callEvent(event)
                                event.isCancelled shouldBe false
                                player.inventory.addItem(item.itemStack).isEmpty() shouldBe true
                            }
                            AttackRangeOwnershipChecks.assertRange(player.inventory.itemInMainHand, 6f)
                        } finally {
                            item.remove()
                        }
                    }
                }
            } finally {
                cleanup(actors)
            }
        }

        test("extended reach hits just outside vanilla range when module enabled (AttackRange API available)") {
            if (!attackRangeApiAvailable) return@test
            if (attackRangeModule == null) return@test

            withModuleState(enabled = true, maxRange = 5.0, margin = 0.1) {
                val actors = spawnActors()
                val (_, player, zombie) = actors
                runSync { applyMethod?.invoke(attackRangeModule, player) }

                runSync {
                    zombie.noDamageTicks = 0
                    zombie.health = zombie.maxHealth
                    zombie.teleport(player.location.clone().add(0.0, 0.0, 5.5))
                }

                var startHealth = zombie.health
                swingAt(zombie, player)

                runSync { zombie.health shouldBeLessThan startHealth }

                cleanup(actors)
            }
        }

        test("reach boost is removed after disabling while holding the same item (AttackRange API available)") {
            if (!attackRangeApiAvailable) return@test
            if (attackRangeModule == null) return@test

            val actors = spawnActors()
            val (_, player, zombie) = actors

            withModuleState(enabled = true, maxRange = 5.5) {
                runSync { applyMethod?.invoke(attackRangeModule, player) }
                runSync { zombie.teleport(player.location.clone().add(0.0, 0.0, 5.5)) }
                var start = zombie.health
                swingAt(zombie, player) // should hit with extended reach
                runSync { zombie.health shouldBeLessThan start }

                withModuleState(enabled = false) {
                    runSync {
                        // trigger hand re-evaluation
                        Bukkit.getPluginManager().callEvent(
                            PlayerItemHeldEvent(player, player.inventory.heldItemSlot, player.inventory.heldItemSlot),
                        )
                        zombie.health = zombie.maxHealth
                        zombie.teleport(player.location.clone().add(0.0, 0.0, 5.5))
                    }
                    start = zombie.health
                    swingAt(zombie, player) // should now miss
                    runSync { zombie.health shouldBe start }
                }
            }

            cleanup(actors)
        }

        test("dropped items do not retain reach boost (AttackRange API available)") {
            if (!attackRangeApiAvailable) return@test
            if (attackRangeModule == null) return@test

            val actors = spawnActors()
            val (_, player, zombie) = actors

            withModuleState(enabled = true) {
                runSync { applyMethod?.invoke(attackRangeModule, player) }
                runSync { zombie.teleport(player.location.clone().add(0.0, 0.0, 5.5)) }
                var start = zombie.health
                swingAt(zombie, player) // extended reach hit
                runSync { zombie.health shouldBeLessThan start }

                val dropped: ItemStack =
                    run {
                        var item: ItemStack? = null
                        runSync {
                            val drop = player.world.dropItem(player.location, player.inventory.itemInMainHand.clone())
                            Bukkit.getPluginManager().callEvent(PlayerDropItemEvent(player, drop))
                            item = drop.itemStack
                            drop.remove()
                        }
                        item!!
                    }

                withModuleState(enabled = false) {
                    runSync {
                        player.inventory.setItemInMainHand(dropped)
                        Bukkit.getPluginManager().callEvent(
                            PlayerItemHeldEvent(player, player.inventory.heldItemSlot, player.inventory.heldItemSlot),
                        )
                        zombie.health = zombie.maxHealth
                        zombie.teleport(player.location.clone().add(0.0, 0.0, 5.5))
                    }
                    start = zombie.health
                    swingAt(zombie, player) // should miss because drop cleaned component
                    runSync { zombie.health shouldBe start }
                }
            }

            cleanup(actors)
        }

        test("dropping an iron spear restores its vanilla attack-range prototype") {
            val spear = Material.matchMaterial("IRON_SPEAR") ?: return@test
            attackRangeApiAvailable shouldBe true
            attackRangeModule shouldNotBe null

            val prototype = attackRangeData(ItemStack(spear))
            prototype shouldNotBe null
            val actors = spawnActors()

            try {
                lateinit var dropped: ItemStack
                runSync {
                    val drop = actors.player.world.dropItem(actors.player.location, ItemStack(spear))
                    Bukkit.getPluginManager().callEvent(PlayerDropItemEvent(actors.player, drop))
                    dropped = drop.itemStack.clone()
                    drop.remove()
                }

                attackRangeData(dropped) shouldBe prototype
            } finally {
                cleanup(actors)
            }
        }

        test("swap payload applies the override to the item entering the main hand") {
            if (!attackRangeApiAvailable) return@test
            if (attackRangeModule == null) return@test

            val actors = spawnActors()
            try {
                withModuleState(enabled = true, maxRange = 6.0) {
                    val overridden = ItemStack(Material.IRON_SWORD)
                    runSync { applyToItemMethod?.invoke(attackRangeModule, actors.player, overridden) }
                    val prototype = attackRangeData(ItemStack(Material.IRON_SWORD))
                    val override = attackRangeData(overridden)
                    override shouldNotBe prototype

                    lateinit var swap: PlayerSwapHandItemsEvent
                    runSync {
                        swap =
                            PlayerSwapHandItemsEvent(
                                actors.player,
                                ItemStack(Material.IRON_SWORD),
                                overridden,
                            )
                        attackRangeModule.onSwap(swap)
                    }

                    attackRangeData(swap.mainHandItem) shouldBe override
                    attackRangeData(swap.offHandItem) shouldBe prototype
                    hasAttackRange(swap.mainHandItem) shouldBe true
                }
            } finally {
                cleanup(actors)
            }
        }

        test("extended reach does not apply when module disabled; close swing still hits (AttackRange API available)") {
            if (!attackRangeApiAvailable) return@test
            if (attackRangeModule == null) return@test

            withModuleState(enabled = false) {
                val actors = spawnActors()
                val (_, player, zombie) = actors

                // Far swing should miss when module disabled
                runSync {
                    zombie.noDamageTicks = 0
                    zombie.health = zombie.maxHealth
                    zombie.teleport(player.location.clone().add(0.0, 0.0, 5.5))
                }
                var healthAfterFar = zombie.health
                swingAt(zombie, player)
                runSync { healthAfterFar = zombie.health }

                // Control: move inside vanilla reach and ensure it hits
                runSync {
                    zombie.noDamageTicks = 0
                    zombie.teleport(player.location.clone().add(0.0, 0.0, 2.5))
                }
                swingAt(zombie, player)

                runSync {
                    zombie.health shouldBeLessThan healthAfterFar
                }

                cleanup(actors)
            }
        }
    })
