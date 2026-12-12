/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package kernitus.plugin.OldCombatMechanics

import io.kotest.common.ExperimentalKotest
import io.kotest.core.spec.style.FunSpec
import io.kotest.core.test.Enabled
import io.kotest.matchers.shouldBe
import kernitus.plugin.OldCombatMechanics.module.ModuleDisableEnderpearlCooldown
import kernitus.plugin.OldCombatMechanics.utilities.reflection.Reflector
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Statistic
import org.bukkit.block.Block
import org.bukkit.entity.EnderPearl
import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.entity.ProjectileLaunchEvent
import org.bukkit.event.inventory.InventoryType
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerStatisticIncrementEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.util.Vector
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.Callable

@OptIn(ExperimentalKotest::class)
class EnderpearlCooldownIntegrationTest :
    FunSpec({
        val testPlugin = JavaPlugin.getPlugin(OCMTestMain::class.java)
        val ocm = JavaPlugin.getPlugin(OCMMain::class.java)
        val module =
            ModuleLoader.getModules().filterIsInstance<ModuleDisableEnderpearlCooldown>().firstOrNull()
                ?: error("ModuleDisableEnderpearlCooldown not registered")

        lateinit var player: Player
        lateinit var fakePlayer: FakePlayer
        val initialClock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)
        val clockField =
            ModuleDisableEnderpearlCooldown::class.java.getDeclaredField("clock").apply { isAccessible = true }
        val serverClock = clockField.get(module) as Clock
        val nativeCooldownEvent =
            runCatching { Class.forName("io.papermc.paper.event.player.PlayerItemCooldownEvent") }.isSuccess
        val earlyCooldown =
            Player::class.java.methods.none {
                it.name == "getCooldown" && it.parameterTypes.contentEquals(arrayOf(Material::class.java))
            }
        var packetTimestamp = 1000L

        fun <T> runSync(action: () -> T): T =
            if (Bukkit.isPrimaryThread()) {
                action()
            } else {
                Bukkit
                    .getScheduler()
                    .callSyncMethod(
                        testPlugin,
                        Callable {
                            action()
                        },
                    ).get()
            }

        fun setModeset(
            player: Player,
            modeset: String,
        ) {
            val playerData =
                kernitus.plugin.OldCombatMechanics.utilities.storage.PlayerStorage.getPlayerData(
                    player.uniqueId,
                )
            playerData.setModesetForWorld(player.world.uid, modeset)
            kernitus.plugin.OldCombatMechanics.utilities.storage.PlayerStorage
                .setPlayerData(player.uniqueId, playerData)
            ModuleLoader.toggleModules()
        }

        suspend fun withConfig(
            cooldownSeconds: Int,
            showMessage: Boolean,
            block: suspend () -> Unit,
        ) {
            val oldCooldown = ocm.config.getInt("disable-enderpearl-cooldown.cooldown")
            val oldShow = ocm.config.getBoolean("disable-enderpearl-cooldown.showMessage")
            try {
                runSync {
                    ocm.config.set("disable-enderpearl-cooldown.cooldown", cooldownSeconds)
                    ocm.config.set("disable-enderpearl-cooldown.showMessage", showMessage)
                    module.reload()
                    ModuleLoader.toggleModules()
                }
                block()
            } finally {
                runSync {
                    ocm.config.set("disable-enderpearl-cooldown.cooldown", oldCooldown)
                    ocm.config.set("disable-enderpearl-cooldown.showMessage", oldShow)
                    module.reload()
                    ModuleLoader.toggleModules()
                }
            }
        }

        fun sendLegacyUseItem(
            offHand: Boolean,
            block: Block? = null,
        ) {
            val handle = player.javaClass.getMethod("getHandle").invoke(player)
            val connection = fakePlayer.getConnection(handle)
            val nms = handle.javaClass.`package`.name
            val hand = Class.forName("$nms.EnumHand")
            val selectedHand = hand.enumConstants[if (offHand) 1 else 0]

            fun receive(packet: Any) {
                connection.javaClass.methods
                    .single { it.parameterTypes.contentEquals(arrayOf(packet.javaClass)) }
                    .invoke(connection, packet)
            }
            val packet =
                if (block == null) {
                    val type = Class.forName("$nms.PacketPlayInBlockPlace")
                    type.getConstructor(hand).newInstance(selectedHand).also {
                        // Advance the packet limiter's input clock without waiting for wall time.
                        packetTimestamp += 40
                        type.getField("timestamp").setLong(it, packetTimestamp)
                    }
                } else {
                    // The native connection ignores block-use packets until the client acknowledges its teleport.
                    val pendingPosition = checkNotNull(Reflector.getField(connection.javaClass, "teleportPos"))
                    if (pendingPosition.get(connection) != null) {
                        val awaiting = checkNotNull(Reflector.getField(connection.javaClass, "teleportAwait"))
                        val acknowledgement =
                            Class.forName("$nms.PacketPlayInTeleportAccept").getConstructor().newInstance()
                        checkNotNull(Reflector.getField(acknowledgement.javaClass, "a"))
                            .setInt(acknowledgement, awaiting.getInt(connection))
                        receive(acknowledgement)
                        pendingPosition.get(connection) shouldBe null
                    }
                    val type = Class.forName("$nms.PacketPlayInUseItem")
                    val position = Class.forName("$nms.BlockPosition")
                    val coords = Array(3) { Int::class.javaPrimitiveType }
                    val target = position.getConstructor(*coords).newInstance(block.x, block.y, block.z)
                    val face =
                        Class.forName("$nms.EnumDirection").enumConstants.single { (it as Enum<*>).name == "NORTH" }
                    type.getConstructor().newInstance().also { payload ->
                        val fields = mapOf("a" to target, "b" to face, "c" to selectedHand, "d" to 0.5f, "e" to 0.5f)
                        for ((field, value) in fields) {
                            type.getDeclaredField(field).apply { isAccessible = true }.set(payload, value)
                        }
                    }
                }
            captureNativeTestProjectiles(player) { receive(packet) }
        }

        fun throwPearl(
            amount: Int,
            offHand: Boolean = false,
            expectedNativeCooldown: Int = 0,
        ): List<EnderPearl> {
            if (earlyCooldown) {
                val item = ItemStack(Material.ENDER_PEARL, amount)
                if (offHand) player.inventory.setItemInOffHand(item) else player.inventory.setItemInMainHand(item)
                sendLegacyUseItem(offHand)
            } else {
                useProjectileItem(player, Material.ENDER_PEARL, offHand) { it.amount = amount }
            }
            player.itemCooldownTicks(Material.ENDER_PEARL) shouldBe expectedNativeCooldown
            return nativeTestProjectiles(player).filterIsInstance<EnderPearl>().onEach { it.remove() }
        }

        extensions(MainThreadDispatcherExtension(testPlugin))

        beforeSpec {
            runSync {
                val world = Bukkit.getWorld("world") ?: error("world not loaded")
                val location = Location(world, 0.0, 120.0, 0.0, 0f, 0f)
                fakePlayer = FakePlayer(testPlugin)
                fakePlayer.spawn(location)
                player = Bukkit.getPlayer(fakePlayer.uuid) ?: error("Player not found")
                player.isOp = true
                setModeset(player, "old")
            }
        }

        afterSpec {
            runSync {
                clockField.set(module, serverClock)
                fakePlayer.removePlayer()
            }
        }

        beforeTest {
            runSync {
                setModeset(player, "old")
                player.gameMode = GameMode.SURVIVAL
                player.inventory.clear()
                clockField.set(module, initialClock)
            }
        }

        test("cooldown 0 allows repeated throws and consumes an enderpearl in survival") {
            withConfig(cooldownSeconds = 0, showMessage = false) {
                throwPearl(16).size shouldBe 1
                player.inventory.itemInMainHand.amount shouldBe 15
                throwPearl(15).size shouldBe 1
                player.inventory.itemInMainHand.amount shouldBe 14
            }
        }

        test("cooldown blocks a second throw within the window and exposes remaining cooldown") {
            withConfig(cooldownSeconds = 5, showMessage = false) {
                throwPearl(16).size shouldBe 1
                module.getEnderpearlCooldown(player.uniqueId) shouldBe 5
                throwPearl(15).size shouldBe 0
                player.inventory.itemInMainHand.amount shouldBe 15
            }
        }

        test("creative mode does not consume enderpearls") {
            withConfig(cooldownSeconds = 0, showMessage = false) {
                player.gameMode = GameMode.CREATIVE
                throwPearl(16).size shouldBe 1
                player.inventory.itemInMainHand.amount shouldBe 16
            }
        }

        test("a legacy replacement keeps the native pearl's launch velocity")
            .config(
                enabledOrReasonIf = {
                    Enabled(!nativeCooldownEvent && !earlyCooldown, "Server preserves the original pearl")
                },
            ) {
                withConfig(cooldownSeconds = 0, showMessage = false) {
                    val listener = object : Listener {}
                    var nativeVelocity: Vector? = null
                    Bukkit.getPluginManager().registerEvent(
                        ProjectileLaunchEvent::class.java,
                        listener,
                        EventPriority.LOWEST,
                        { _, raw ->
                            val pearl = (raw as ProjectileLaunchEvent).entity
                            if (nativeVelocity == null && pearl is EnderPearl && pearl.shooter == player) {
                                nativeVelocity = pearl.velocity
                            }
                        },
                        testPlugin,
                    )
                    try {
                        throwPearl(4).single().velocity shouldBe checkNotNull(nativeVelocity)
                    } finally {
                        HandlerList.unregisterAll(listener)
                    }
                }
            }

        test("cancelling a legacy replacement leaves the pearl and cooldown untouched")
            .config(
                enabledOrReasonIf = {
                    Enabled(!nativeCooldownEvent && !earlyCooldown, "Server preserves the original pearl")
                },
            ) {
                withConfig(cooldownSeconds = 5, showMessage = false) {
                    fun useCount() = player.getStatistic(Statistic.USE_ITEM, Material.ENDER_PEARL)
                    val initialUseCount = useCount()
                    val criteria =
                        if (Reflector.getMethod(Material::class.java, "getKey", 0) == null) {
                            "stat.useItem.minecraft.ender_pearl"
                        } else {
                            "minecraft.used:minecraft.ender_pearl"
                        }
                    val objective =
                        checkNotNull(Bukkit.getScoreboardManager())
                            .mainScoreboard
                            .registerNewObjective("ocm_pearl_tests", criteria)
                    val listener = object : Listener {}
                    var launches = 0
                    Bukkit.getPluginManager().registerEvent(
                        ProjectileLaunchEvent::class.java,
                        listener,
                        EventPriority.NORMAL,
                        { _, raw ->
                            val launch = raw as ProjectileLaunchEvent
                            if (launch.entity is EnderPearl && launch.entity.shooter == player && ++launches == 2) {
                                launch.isCancelled = true
                            }
                        },
                        testPlugin,
                    )
                    try {
                        try {
                            throwPearl(4).size shouldBe 0
                            launches shouldBe 2
                            player.inventory.itemInMainHand.amount shouldBe 4
                            module.getEnderpearlCooldown(player.uniqueId) shouldBe 0
                            useCount() shouldBe initialUseCount
                            objective.getScore(player.name).score shouldBe 0
                        } finally {
                            HandlerList.unregisterAll(listener)
                        }
                        throwPearl(4).size shouldBe 1
                        player.inventory.itemInMainHand.amount shouldBe 3
                        module.getEnderpearlCooldown(player.uniqueId) shouldBe 5
                        useCount() shouldBe initialUseCount + 1
                        objective.getScore(player.name).score shouldBe 1
                    } finally {
                        objective.unregister()
                    }
                }
            }

        test("a legacy replacement honours a listener veto of the pearl use statistic")
            .config(
                enabledOrReasonIf = {
                    Enabled(!nativeCooldownEvent && !earlyCooldown, "Server preserves the original pearl")
                },
            ) {
                withConfig(cooldownSeconds = 0, showMessage = false) {
                    val initialUseCount = player.getStatistic(Statistic.USE_ITEM, Material.ENDER_PEARL)
                    val listener = object : Listener {}
                    var notifications = 0
                    Bukkit.getPluginManager().registerEvent(
                        PlayerStatisticIncrementEvent::class.java,
                        listener,
                        EventPriority.NORMAL,
                        { _, raw ->
                            val increase = raw as PlayerStatisticIncrementEvent
                            if (increase.player == player &&
                                increase.statistic == Statistic.USE_ITEM &&
                                increase.material == Material.ENDER_PEARL
                            ) {
                                notifications++
                                increase.isCancelled = true
                            }
                        },
                        testPlugin,
                    )
                    try {
                        throwPearl(4).size shouldBe 1
                        notifications shouldBe 1
                        player.getStatistic(Statistic.USE_ITEM, Material.ENDER_PEARL) shouldBe initialUseCount
                    } finally {
                        HandlerList.unregisterAll(listener)
                    }
                }
            }

        test("an old native pearl off-hand use respects an earlier veto and charges only that hand")
            .config(enabledOrReasonIf = { Enabled(earlyCooldown, "Server has the newer cooldown API") }) {
                withConfig(cooldownSeconds = 5, showMessage = false) {
                    player.inventory.setItemInMainHand(ItemStack(Material.ENDER_PEARL, 9))
                    val veto = object : Listener {}
                    var observed = false
                    Bukkit.getPluginManager().registerEvent(
                        PlayerInteractEvent::class.java,
                        veto,
                        EventPriority.LOW,
                        { _, raw ->
                            val interact = raw as PlayerInteractEvent
                            if (interact.player == player && interact.hand == EquipmentSlot.OFF_HAND) {
                                observed = true
                                interact.setUseItemInHand(Event.Result.DENY)
                            }
                        },
                        testPlugin,
                    )
                    try {
                        throwPearl(4, offHand = true).size shouldBe 0
                        observed shouldBe true
                        player.inventory.itemInOffHand.amount shouldBe 4
                        module.getEnderpearlCooldown(player.uniqueId) shouldBe 0
                    } finally {
                        HandlerList.unregisterAll(veto)
                    }
                    throwPearl(4, offHand = true).size shouldBe 1
                    player.inventory.itemInOffHand.amount shouldBe 3
                    player.inventory.itemInMainHand.amount shouldBe 9
                    throwPearl(3, offHand = true).size shouldBe 0
                    player.inventory.itemInOffHand.amount shouldBe 3
                }
            }

        test("an old native pearl cooldown can block item use while a chest still opens")
            .config(enabledOrReasonIf = { Enabled(earlyCooldown, "Server has the newer cooldown API") }) {
                withConfig(cooldownSeconds = 5, showMessage = false) {
                    throwPearl(16).size shouldBe 1
                    val block = player.eyeLocation.add(0.0, 0.0, 2.0).block
                    val original = block.state
                    try {
                        block.type = Material.CHEST
                        sendLegacyUseItem(offHand = false, block = block)
                        val view = player.openInventory
                        val inventory = view.javaClass.getMethod("getTopInventory").invoke(view) as Inventory
                        inventory.type shouldBe InventoryType.CHEST
                        player.inventory.itemInMainHand.amount shouldBe 15
                        nativeTestProjectiles(player).filterIsInstance<EnderPearl>().size shouldBe 0
                    } finally {
                        player.closeInventory()
                        original.update(true, false)
                    }
                }
            }

        test("an old native pearl launch keeps a different cooldown applied by a listener")
            .config(enabledOrReasonIf = { Enabled(earlyCooldown, "Server has the newer cooldown API") }) {
                withConfig(cooldownSeconds = 0, showMessage = false) {
                    val listener = object : Listener {}
                    Bukkit.getPluginManager().registerEvent(
                        ProjectileLaunchEvent::class.java,
                        listener,
                        EventPriority.HIGHEST,
                        { _, raw ->
                            val launch = raw as ProjectileLaunchEvent
                            if (launch.entity is EnderPearl && launch.entity.shooter == player) {
                                player.writeItemCooldownForTest(Material.ENDER_PEARL, 70)
                            }
                        },
                        testPlugin,
                    )
                    try {
                        throwPearl(4, expectedNativeCooldown = 70).size shouldBe 1
                        player.inventory.itemInMainHand.amount shouldBe 3
                    } finally {
                        HandlerList.unregisterAll(listener)
                        player.writeItemCooldownForTest(Material.ENDER_PEARL, 0)
                    }
                }
            }

        test("foreign pearl cooldowns set by material and item remain effective") {
            withConfig(cooldownSeconds = 0, showMessage = false) {
                try {
                    player.writeItemCooldownForTest(Material.ENDER_PEARL, 70)
                    player.itemCooldownTicks(Material.ENDER_PEARL) shouldBe 70

                    val stackSetter =
                        player.javaClass.methods.firstOrNull {
                            it.name == "setCooldown" && it.parameterTypes.firstOrNull() == ItemStack::class.java
                        }
                    stackSetter?.invoke(player, ItemStack(Material.ENDER_PEARL), 90)
                    player.itemCooldownTicks(Material.ENDER_PEARL) shouldBe if (stackSetter == null) 70 else 90
                } finally {
                    player.writeItemCooldownForTest(Material.ENDER_PEARL, 0)
                    player.itemCooldownTicks(Material.ENDER_PEARL) shouldBe 0
                }
            }
        }

        test("a pearl spawned by a plugin with no held item cannot spawn a replacement") {
            withConfig(cooldownSeconds = 0, showMessage = false) {
                val pearl = player.world.spawn(player.eyeLocation, EnderPearl::class.java)
                try {
                    pearl.shooter = player
                    val event = ProjectileLaunchEvent(pearl)
                    Bukkit.getPluginManager().callEvent(event)
                    event.isCancelled shouldBe (!nativeCooldownEvent && !earlyCooldown)
                    player.inventory.itemInMainHand.type shouldBe Material.AIR
                    player.world
                        .getNearbyEntities(player.eyeLocation, 2.0, 2.0, 2.0)
                        .filterIsInstance<EnderPearl>()
                        .filter { it.shooter == player } shouldBe listOf(pearl)
                } finally {
                    pearl.remove()
                }
            }
        }

        test("cooldown waits for a full second across a clock second boundary") {
            withConfig(cooldownSeconds = 1, showMessage = false) {
                clockField.set(module, Clock.offset(initialClock, Duration.ofMillis(950)))
                throwPearl(16).size shouldBe 1
                throwPearl(15).size shouldBe 0
                clockField.set(module, Clock.offset(initialClock, Duration.ofMillis(1000)))
                module.getEnderpearlCooldown(player.uniqueId) shouldBe 1
                throwPearl(15).size shouldBe 0
                player.inventory.itemInMainHand.amount shouldBe 15
                clockField.set(module, Clock.offset(initialClock, Duration.ofMillis(1949)))
                module.getEnderpearlCooldown(player.uniqueId) shouldBe 1
                clockField.set(module, Clock.offset(initialClock, Duration.ofMillis(1950)))
                module.getEnderpearlCooldown(player.uniqueId) shouldBe 0
                throwPearl(15).size shouldBe 1
                player.inventory.itemInMainHand.amount shouldBe 14
            }
        }
    })
