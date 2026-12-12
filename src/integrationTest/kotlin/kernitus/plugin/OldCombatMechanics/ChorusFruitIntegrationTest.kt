/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package kernitus.plugin.OldCombatMechanics

import io.kotest.common.ExperimentalKotest
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.doubles.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import kernitus.plugin.OldCombatMechanics.module.ModuleChorusFruit
import kernitus.plugin.OldCombatMechanics.utilities.CompatibilityCapabilities
import kernitus.plugin.OldCombatMechanics.utilities.Config
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.BlockFace
import org.bukkit.block.BlockState
import org.bukkit.event.player.PlayerItemConsumeEvent
import org.bukkit.event.player.PlayerTeleportEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.java.JavaPlugin
import java.io.File
import kotlin.math.abs

@OptIn(ExperimentalKotest::class)
class ChorusFruitIntegrationTest :
    FunSpec({
        val testPlugin = JavaPlugin.getPlugin(OCMTestMain::class.java)
        val ocm = JavaPlugin.getPlugin(OCMMain::class.java)

        extensions(MainThreadDispatcherExtension(testPlugin))

        fun Location.isSafe(): Boolean {
            val feet = block
            val head = feet.getRelative(BlockFace.UP)
            val below = feet.getRelative(BlockFace.DOWN)
            val feetPassable = CompatibilityCapabilities.isBlockPassable(feet)
            val headPassable = CompatibilityCapabilities.isBlockPassable(head)
            return feetPassable && headPassable && below.type.isSolid
        }

        fun enableChorusFruit() {
            val config = ocm.config
            val module = "chorus-fruit"
            config.set(
                "always_enabled_modules",
                (config.getStringList("always_enabled_modules") + module).distinct(),
            )
            config.set("disabled_modules", config.getStringList("disabled_modules").filterNot { it == module })
            checkNotNull(config.getConfigurationSection("modesets")).let { modesets ->
                modesets.getKeys(false).forEach { name ->
                    modesets.set(name, modesets.getStringList(name).filterNot { it == module })
                }
            }
            config.set("$module.max-teleportation-distance", 1.0)
            config.set("$module.prevent-eating", false)
            config.set("$module.hunger-value", 5)
            config.set("$module.saturation-value", 3.0)
            ocm.saveConfig()
            Config.reload()
        }

        test("only a completed chorus fruit consumption grants nutrition") {
            val configFile = File(ocm.dataFolder, "config.yml")
            val originalConfig = configFile.readText()
            val fake = FakePlayer(testPlugin)
            try {
                enableChorusFruit()
                fake.spawn(checkNotNull(Bukkit.getWorld("world")).spawnLocation)
                val player = fake.requireBukkitPlayer()
                val module = ModuleLoader.getModules().filterIsInstance<ModuleChorusFruit>().single()
                player.foodLevel = 10
                player.saturation = 0f

                fun consume(
                    change: (PlayerItemConsumeEvent) -> Unit,
                ) {
                    val event = PlayerItemConsumeEvent(player, ItemStack(Material.CHORUS_FRUIT))
                    val scheduler = Bukkit.getScheduler()
                    val before = scheduler.pendingTasks.map { it.taskId }.toSet()
                    module.onEat(event)
                    change(event)
                    val task = scheduler.pendingTasks.single { it.owner == ocm && it.isSync && it.taskId !in before }
                    try {
                        (task as Runnable).run()
                    } finally {
                        task.cancel()
                    }
                }

                consume({ it.isCancelled = true })
                player.foodLevel shouldBe 10
                player.saturation shouldBe 0f
                consume({ it.setItem(ItemStack(Material.APPLE)) })
                player.foodLevel shouldBe 10
                player.saturation shouldBe 0f
                consume({})
                player.foodLevel shouldBe 15
                player.saturation shouldBe 3f
            } finally {
                fake.removePlayer()
                configFile.writeText(originalConfig)
                Config.reload()
            }
        }

        test("chorus fruit custom distance teleports to a safe spot") {
            val world = checkNotNull(Bukkit.getWorld("world"))
            val origin = Location(world, 0.5, 101.0, 0.5)
            val configFile = File(ocm.dataFolder, "config.yml")
            val originalConfig = configFile.readText()
            val blocks = mutableListOf<BlockState>()
            try {
                // Every candidate within one block has a solid floor and two clear blocks.
                for (x in -1..1) {
                    for (z in -1..1) {
                        for (y in 100..102) {
                            val block = world.getBlockAt(x, y, z)
                            blocks.add(block.state)
                            block.setType(if (y == 100) Material.STONE else Material.AIR, false)
                        }
                    }
                }

                enableChorusFruit()
                val fake = FakePlayer(testPlugin)
                fake.spawn(origin)
                try {
                    val player = fake.requireBukkitPlayer()
                    val event =
                        PlayerTeleportEvent(
                            player,
                            player.location,
                            origin.clone().add(16.0, 0.0, 0.0),
                            PlayerTeleportEvent.TeleportCause.CHORUS_FRUIT,
                        )
                    Bukkit.getPluginManager().callEvent(event)

                    event.isCancelled.shouldBeFalse()
                    val target = checkNotNull(event.to)
                    abs(target.x - origin.x) shouldBeLessThanOrEqual 1.0
                    abs(target.y - origin.y) shouldBeLessThanOrEqual 1.0
                    abs(target.z - origin.z) shouldBeLessThanOrEqual 1.0
                    target.isSafe().shouldBeTrue()
                } finally {
                    fake.removePlayer()
                }
            } finally {
                blocks.forEach { it.update(true, false) }
                configFile.writeText(originalConfig)
                Config.reload()
            }
        }
    })
