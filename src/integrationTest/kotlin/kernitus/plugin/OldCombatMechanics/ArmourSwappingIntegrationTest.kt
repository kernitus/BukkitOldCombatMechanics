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
import io.netty.channel.embedded.EmbeddedChannel
import kernitus.plugin.OldCombatMechanics.api.OldCombatMechanicsAPI
import kernitus.plugin.OldCombatMechanics.utilities.CompatibilityCapabilities
import kernitus.plugin.OldCombatMechanics.utilities.reflection.Reflector
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.BlockFace
import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.java.JavaPlugin
import java.util.concurrent.Callable

@OptIn(ExperimentalKotest::class)
class ArmourSwappingIntegrationTest :
    FunSpec({
        val testPlugin = JavaPlugin.getPlugin(OCMTestMain::class.java)
        val api = checkNotNull(Bukkit.getServicesManager().getRegistration(OldCombatMechanicsAPI::class.java)).provider
        val moduleName = "disable-armour-swapping"
        val vanillaSwaps = Reflector.versionIsNewerOrEqualTo(1, 19, 4)
        lateinit var fake: FakePlayer
        lateinit var player: Player
        lateinit var connection: Any
        var legacyChannel: EmbeddedChannel? = null
        var sequence = 0

        extensions(MainThreadDispatcherExtension(testPlugin))

        fun runSync(action: () -> Unit) {
            if (Bukkit.isPrimaryThread()) {
                action()
            } else {
                Bukkit.getScheduler().callSyncMethod(testPlugin, Callable { action() }).get()
            }
        }

        fun ItemStack?.materialOrAir() = this?.type ?: Material.AIR

        fun useHeldItem(offHand: Boolean = false) {
            val receive =
                connection.javaClass.methods.single {
                    it.parameterTypes.singleOrNull()?.simpleName in
                        setOf("ServerboundUseItemPacket", "PacketPlayInBlockPlace")
                }
            val packetType = receive.parameterTypes.single()
            val constructor =
                packetType.constructors
                    .filter { it.parameterTypes.firstOrNull()?.isEnum == true }
                    .maxBy { it.parameterCount }
            val hand = constructor.parameterTypes.first().enumConstants[if (offHand) 1 else 0]
            // Advance the packet limiter's input clock without relying on real time.
            val timestamp = 1000L + ++sequence * 100L
            val location = player.location
            val packet =
                when (constructor.parameterCount) {
                    1 -> constructor.newInstance(hand)
                    2 -> constructor.newInstance(hand, sequence)
                    4 -> constructor.newInstance(hand, sequence, location.yaw, location.pitch)
                    5 -> constructor.newInstance(hand, sequence, location.yaw, location.pitch, timestamp)
                    else -> error("Unsupported use item packet constructor $constructor")
                }
            packetType.fields.firstOrNull { it.name == "timestamp" }?.setLong(packet, timestamp)
            // The packet handler completes the interaction and slot update on the server thread.
            receive.invoke(connection, packet)
        }

        beforeSpec {
            runSync {
                val world = checkNotNull(Bukkit.getWorld("world"))
                fake = FakePlayer(testPlugin)
                fake.spawn(Location(world, 0.5, 120.0, 0.5, 0f, -90f))
                player = fake.requireBukkitPlayer()
                player.gameMode = GameMode.SURVIVAL
                val handle = player.javaClass.getMethod("getHandle").invoke(player)
                connection = fake.getConnection(handle)
                if (Reflector.getField(fake.javaClass, "legacyImpl12").get(fake) != null) {
                    // This fixture normally closes its channel. Native use requires a connected player after login.
                    val network = connection.javaClass.getField("networkManager").get(connection)
                    legacyChannel = EmbeddedChannel()
                    network.javaClass.getField("channel").set(network, legacyChannel)
                }
                connection.javaClass.methods.firstOrNull { it.name == "handleAcceptPlayerLoad" }?.let {
                    it.invoke(
                        connection,
                        it.parameterTypes
                            .single()
                            .getConstructor()
                            .newInstance(),
                    )
                }
            }
        }

        afterSpec {
            runSync {
                try {
                    api.clearModuleOverrideForPlayer(player, moduleName)
                    fake.removePlayer()
                } finally {
                    legacyChannel?.finishAndReleaseAll()
                }
            }
        }

        beforeTest {
            runSync {
                player.inventory.clear()
                player.inventory.setHelmet(null)
                player.inventory.setChestplate(null)
                api.forceEnableModuleForPlayer(player, moduleName)
            }
        }

        for (offHand in listOf(false, true)) {
            val hand = if (offHand) "offhand" else "main hand"
            test("right-clicking a helmet from the $hand only fills an empty slot") {
                fun hold(material: Material) {
                    if (offHand) {
                        player.inventory.setItemInOffHand(ItemStack(material))
                    } else {
                        player.inventory.setItemInMainHand(ItemStack(material))
                    }
                }

                fun heldType() =
                    if (offHand) player.inventory.itemInOffHand.type else player.inventory.itemInMainHand.type

                hold(Material.DIAMOND_HELMET)
                useHeldItem(offHand)
                player.inventory.helmet.materialOrAir() shouldBe Material.DIAMOND_HELMET
                heldType() shouldBe Material.AIR

                hold(Material.LEATHER_HELMET)
                useHeldItem(offHand)
                player.inventory.helmet.materialOrAir() shouldBe Material.DIAMOND_HELMET
                heldType() shouldBe Material.LEATHER_HELMET

                api.forceDisableModuleForPlayer(player, moduleName)
                useHeldItem(offHand)
                val equipped = if (vanillaSwaps) Material.LEATHER_HELMET else Material.DIAMOND_HELMET
                val held = if (vanillaSwaps) Material.DIAMOND_HELMET else Material.LEATHER_HELMET
                player.inventory.helmet.materialOrAir() shouldBe equipped
                heldType() shouldBe held
            }
        }

        test("right-clicking elytra keeps the chestplate equipped while the module is active") {
            player.inventory.setChestplate(ItemStack(Material.DIAMOND_CHESTPLATE))
            player.inventory.setItemInMainHand(ItemStack(Material.ELYTRA))
            useHeldItem()
            player.inventory.chestplate.materialOrAir() shouldBe Material.DIAMOND_CHESTPLATE
            player.inventory.itemInMainHand.type shouldBe Material.ELYTRA

            api.forceDisableModuleForPlayer(player, moduleName)
            useHeldItem()
            val equipped = if (vanillaSwaps) Material.ELYTRA else Material.DIAMOND_CHESTPLATE
            player.inventory.chestplate.materialOrAir() shouldBe equipped
        }

        test("custom head equipment only replaces a helmet when the module is disabled")
            .config(enabledOrReasonIf = {
                Enabled(
                    CompatibilityCapabilities.isBukkitClassAvailable(
                        "org.bukkit.inventory.meta.components.EquippableComponent",
                    ),
                    "The equippable item component API is absent",
                )
            }) {
                val held = ItemStack(Material.STONE)
                val meta = checkNotNull(held.itemMeta)
                val equippable = meta.equippable
                equippable.slot = EquipmentSlot.HEAD
                equippable.isSwappable = true
                meta.setEquippable(equippable)
                held.itemMeta = meta

                player.inventory.setHelmet(ItemStack(Material.DIAMOND_HELMET))
                player.inventory.setItemInMainHand(held)
                val placement =
                    PlayerInteractEvent(
                        player,
                        Action.RIGHT_CLICK_BLOCK,
                        held,
                        player.location.block,
                        BlockFace.UP,
                        EquipmentSlot.HAND,
                    )
                Bukkit.getPluginManager().callEvent(placement)
                placement.useItemInHand() shouldBe Event.Result.DEFAULT
                useHeldItem()
                player.inventory.helmet.materialOrAir() shouldBe Material.DIAMOND_HELMET
                player.inventory.itemInMainHand shouldBe held

                api.forceDisableModuleForPlayer(player, moduleName)
                useHeldItem()
                player.inventory.helmet shouldBe held
                player.inventory.itemInMainHand.type shouldBe Material.DIAMOND_HELMET
            }

        test("an earlier item-use veto still prevents equipping into an empty slot") {
            var observed = false
            val veto =
                object : Listener {
                    @EventHandler(priority = EventPriority.LOW)
                    fun denyItemUse(event: PlayerInteractEvent) {
                        if (event.player == player && event.action == Action.RIGHT_CLICK_AIR) {
                            observed = true
                            event.setUseItemInHand(Event.Result.DENY)
                        }
                    }
                }
            Bukkit.getPluginManager().registerEvents(veto, testPlugin)
            try {
                player.inventory.setItemInMainHand(ItemStack(Material.DIAMOND_HELMET))
                useHeldItem()
                observed shouldBe true
                player.inventory.helmet.materialOrAir() shouldBe Material.AIR
                player.inventory.itemInMainHand.type shouldBe Material.DIAMOND_HELMET
            } finally {
                HandlerList.unregisterAll(veto)
            }
        }

        test("the item-use rule preserves the result of a chest interaction") {
            val held = ItemStack(Material.LEATHER_HELMET)
            player.inventory.setHelmet(ItemStack(Material.DIAMOND_HELMET))
            player.inventory.setItemInMainHand(held)
            val block = player.eyeLocation.add(0.0, 0.0, 2.0).block
            val original = block.state
            try {
                block.type = Material.CHEST
                val event =
                    PlayerInteractEvent(
                        player,
                        Action.RIGHT_CLICK_BLOCK,
                        held,
                        block,
                        BlockFace.NORTH,
                        EquipmentSlot.HAND,
                    )
                event.setUseInteractedBlock(Event.Result.ALLOW)
                Bukkit.getPluginManager().callEvent(event)
                event.useInteractedBlock() shouldBe Event.Result.ALLOW
            } finally {
                original.update(true, false)
            }
        }
    })
