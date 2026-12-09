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
import kernitus.plugin.OldCombatMechanics.utilities.CompatibilityCapabilities
import kernitus.plugin.OldCombatMechanics.utilities.Config
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.BlockFace
import org.bukkit.block.BlockState
import org.bukkit.event.player.PlayerTeleportEvent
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
                ocm.saveConfig()
                Config.reload()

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
