/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package kernitus.plugin.OldCombatMechanics

import com.cryptomorin.xseries.XEnchantment
import io.kotest.common.ExperimentalKotest
import io.kotest.core.spec.style.FunSpec
import io.kotest.core.test.Enabled
import io.kotest.core.test.TestScope
import io.kotest.matchers.shouldBe
import kernitus.plugin.OldCombatMechanics.module.ModuleOldArmourDurability
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.player.PlayerItemDamageEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.java.JavaPlugin
import java.util.concurrent.Callable
import java.util.function.IntUnaryOperator

@OptIn(ExperimentalKotest::class)
class OldArmourDurabilityIntegrationTest :
    FunSpec({
        val testPlugin = JavaPlugin.getPlugin(OCMTestMain::class.java)
        val ocm = JavaPlugin.getPlugin(OCMMain::class.java)
        val module =
            ModuleLoader
                .getModules()
                .filterIsInstance<ModuleOldArmourDurability>()
                .firstOrNull() ?: error("ModuleOldArmourDurability not registered")

        lateinit var player: Player
        lateinit var fakePlayer: FakePlayer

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

        suspend fun TestScope.withConfig(block: suspend TestScope.() -> Unit) {
            val reduction = ocm.config.getInt("old-armour-durability.reduction")
            try {
                block()
            } finally {
                ocm.config.set("old-armour-durability.reduction", reduction)
                module.reload()
                ModuleLoader.toggleModules()
            }
        }

        fun setModeset(modeset: String) {
            val playerData =
                kernitus.plugin.OldCombatMechanics.utilities.storage.PlayerStorage.getPlayerData(
                    player.uniqueId,
                )
            playerData.setModesetForWorld(player.world.uid, modeset)
            kernitus.plugin.OldCombatMechanics.utilities.storage.PlayerStorage
                .setPlayerData(player.uniqueId, playerData)
        }

        fun createItemDamageEvent(
            item: ItemStack,
            damage: Int,
            originalDamage: Int = damage,
        ): PlayerItemDamageEvent {
            val ctor =
                PlayerItemDamageEvent::class.java.constructors.firstOrNull { constructor ->
                    val params = constructor.parameterTypes
                    params.size == 4 &&
                        Player::class.java.isAssignableFrom(params[0]) &&
                        ItemStack::class.java.isAssignableFrom(params[1]) &&
                        params[2] == Int::class.javaPrimitiveType &&
                        params[3] == Int::class.javaPrimitiveType
                }
            return if (ctor != null) {
                ctor.newInstance(player, item, damage, originalDamage) as PlayerItemDamageEvent
            } else {
                PlayerItemDamageEvent(player, item, damage)
            }
        }

        extensions(MainThreadDispatcherExtension(testPlugin))

        fun nativeArmourWear(seed: Long): Int {
            val world = player.world
            val level = world.javaClass.getMethod("getHandle").invoke(world)
            val random = level.javaClass.getMethod("getRandom").invoke(level)
            // Replace the draw state within one server operation and restore it before the next tick.
            val state = random.javaClass.getDeclaredField("value").apply { isAccessible = true }
            val original = state.getLong(random)
            val seeded = random.javaClass.getConstructor(Long::class.javaPrimitiveType).newInstance(seed)
            val helmet =
                ItemStack(Material.DIAMOND_HELMET).apply {
                    addEnchantment(XEnchantment.UNBREAKING.getEnchant()!!, 3)
                }
            player.inventory.setHelmet(helmet)
            try {
                state.setLong(random, state.getLong(seeded))
                player.damageItemStack(EquipmentSlot.HEAD, 2)
                return checkNotNull(player.inventory.helmet).durability.toInt()
            } finally {
                state.setLong(random, original)
            }
        }

        beforeSpec {
            runSync {
                val world = Bukkit.getServer().getWorld("world")
                val location = Location(world, 0.0, 100.0, 0.0)
                fakePlayer = FakePlayer(testPlugin)
                fakePlayer.spawn(location)
                player = checkNotNull(Bukkit.getPlayer(fakePlayer.uuid))
                player.isOp = true
                setModeset("old")
            }
        }

        afterSpec {
            runSync {
                fakePlayer.removePlayer()
            }
        }

        beforeTest {
            runSync {
                player.inventory.clear()
                player.activePotionEffects.forEach { player.removePotionEffect(it.type) }
                setModeset("old")
                module.reload()
            }
        }

        context("Armour durability reduction") {
            test("keeps adjusted wear when the configured amount matches raw wear").config(
                enabledOrReasonIf = {
                    Enabled(
                        PlayerItemDamageEvent::class.java.methods.any { it.name == "getOriginalDamage" },
                        "Requires Paper's original wear accessor",
                    )
                },
            ) {
                withConfig {
                    ocm.config.set("old-armour-durability.reduction", 2)
                    module.reload()

                    val helmet = ItemStack(Material.DIAMOND_HELMET)
                    player.inventory.setHelmet(helmet)
                    val event = createItemDamageEvent(helmet, damage = 1, originalDamage = 2)
                    Bukkit.getPluginManager().callEvent(event)

                    event.damage shouldBe 1
                }
            }

            test("keeps native Unbreaking wear when the configured amount matches raw wear").config(
                enabledOrReasonIf = {
                    Enabled(
                        LivingEntity::class.java.methods.any { it.name == "damageItemStack" } &&
                            Enchantment::class.java.methods.any { it.name == "getSupportedItems" },
                        "Requires Paper's equipment damage API and data-driven enchantments",
                    )
                },
            ) {
                withConfig {
                    ocm.config.set("old-armour-durability.reduction", 2)
                    module.reload()
                    module.isEnabled(player) shouldBe true

                    // This seed prevents exactly one of the two raw points of wear.
                    nativeArmourWear(seed = 1L) shouldBe 1
                }
            }

            test("increasing raw wear reuses the native Unbreaking result").config(
                enabledOrReasonIf = {
                    Enabled(
                        LivingEntity::class.java.methods.any { it.name == "damageItemStack" } &&
                            Enchantment::class.java.methods.any { it.name == "getSupportedItems" },
                        "Requires Paper's equipment damage API and data-driven enchantments",
                    )
                },
            ) {
                withConfig {
                    ocm.config.set("old-armour-durability.reduction", 4)
                    module.reload()
                    module.isEnabled(player) shouldBe true

                    // This seed lets one of two original points survive, so doubling wear applies two points.
                    nativeArmourWear(seed = 1L) shouldBe 2
                }
            }

            test("increasing raw wear scales partial, full and prevented results").config(
                enabledOrReasonIf = {
                    Enabled(
                        PlayerItemDamageEvent::class.java.methods.any { it.name == "getOriginalDamage" },
                        "Requires Paper's original wear accessor",
                    )
                },
            ) {
                withConfig {
                    ocm.config.set("old-armour-durability.reduction", 4)
                    module.reload()

                    val helmet = ItemStack(Material.DIAMOND_HELMET)
                    player.inventory.setHelmet(helmet)
                    val cases = listOf(Triple(2, 1, 2), Triple(2, 2, 4), Triple(2, 0, 0), Triple(0, 0, 0))
                    for ((raw, wear, expected) in cases) {
                        val event = createItemDamageEvent(helmet, damage = wear, originalDamage = raw)
                        Bukkit.getPluginManager().callEvent(event)
                        event.damage shouldBe expected
                    }
                }
            }

            test("reducing raw wear keeps fully prevented and fully applied wear consistent").config(
                enabledOrReasonIf = {
                    Enabled(
                        PlayerItemDamageEvent::class.java.methods.any { it.name == "getOriginalDamage" },
                        "Requires Paper's original wear accessor",
                    )
                },
            ) {
                withConfig {
                    ocm.config.set("old-armour-durability.reduction", 1)
                    module.reload()

                    val helmet = ItemStack(Material.DIAMOND_HELMET)
                    player.inventory.setHelmet(helmet)
                    for ((wear, expected) in listOf(0 to 0, 2 to 1)) {
                        val event = createItemDamageEvent(helmet, damage = wear, originalDamage = 2)
                        Bukkit.getPluginManager().callEvent(event)
                        event.damage shouldBe expected
                    }
                }
            }

            test("wear adjustments sample native outcomes without replacement") {
                val sampler =
                    ModuleOldArmourDurability::class.java
                        .getDeclaredMethod(
                            "sampleWear",
                            Int::class.javaPrimitiveType,
                            Int::class.javaPrimitiveType,
                            Int::class.javaPrimitiveType,
                            IntUnaryOperator::class.java,
                        ).apply { isAccessible = true }

                fun sample(
                    raw: Int,
                    wear: Int,
                    configured: Int,
                    pick: IntUnaryOperator,
                ): Int = sampler.invoke(null, raw, wear, configured, pick) as Int

                // Two of the four original points survived. Count all twelve ordered draws.
                val outcomes = IntArray(3)
                for (first in 0 until 4) {
                    for (second in 0 until 3) {
                        val draws = listOf(first, second).iterator()
                        outcomes[sample(4, 2, 2) { draws.next() }]++
                    }
                }
                outcomes.toList() shouldBe listOf(2, 8, 2)

                // With one point discarded, the sample keeps all surviving wear or loses one.
                sample(4, 2, 3) { 0 } shouldBe 1
                sample(4, 2, 3) { 3 } shouldBe 2
                sample(2, 1, 1) { 0 } shouldBe 1
                sample(2, 1, 1) { 1 } shouldBe 0
                sample(Int.MAX_VALUE, Int.MAX_VALUE - 1, Int.MAX_VALUE - 1) { 0 } shouldBe Int.MAX_VALUE - 2

                // Five points use one complete four-point result and a single draw for the remainder.
                sample(4, 2, 5) { 0 } shouldBe 3
                sample(4, 2, 5) { 3 } shouldBe 2
            }

            test("worn armour takes reduced durability") {
                withConfig {
                    ocm.config.set("old-armour-durability.reduction", 2)
                    module.reload()

                    val helmet = ItemStack(Material.DIAMOND_HELMET)
                    player.inventory.setHelmet(helmet)

                    val event = createItemDamageEvent(helmet, 5)
                    Bukkit.getPluginManager().callEvent(event)

                    event.damage shouldBe 2
                }
            }

            test("non-armour items are ignored") {
                withConfig {
                    ocm.config.set("old-armour-durability.reduction", 2)
                    module.reload()

                    val sword = ItemStack(Material.DIAMOND_SWORD)
                    player.inventory.setItemInMainHand(sword)

                    val event = createItemDamageEvent(sword, 5)
                    Bukkit.getPluginManager().callEvent(event)

                    event.damage shouldBe 5
                }
            }

            test("elytra is ignored") {
                withConfig {
                    ocm.config.set("old-armour-durability.reduction", 2)
                    module.reload()

                    val elytra = ItemStack(Material.ELYTRA)
                    player.inventory.setChestplate(elytra)

                    val event = createItemDamageEvent(elytra, 5)
                    Bukkit.getPluginManager().callEvent(event)

                    event.damage shouldBe 5
                }
            }
        }

        context("Explosion handling") {
            test("explosion damage bypasses durability reduction") {
                withConfig {
                    ocm.config.set("old-armour-durability.reduction", 2)
                    module.reload()

                    val helmet = ItemStack(Material.DIAMOND_HELMET)
                    player.inventory.setHelmet(helmet)

                    val explosion = EntityDamageEvent(player, EntityDamageEvent.DamageCause.BLOCK_EXPLOSION, 6.0)
                    Bukkit.getPluginManager().callEvent(explosion)

                    val event = createItemDamageEvent(helmet, 5)
                    Bukkit.getPluginManager().callEvent(event)

                    event.damage shouldBe 5
                }
            }
        }
    })
