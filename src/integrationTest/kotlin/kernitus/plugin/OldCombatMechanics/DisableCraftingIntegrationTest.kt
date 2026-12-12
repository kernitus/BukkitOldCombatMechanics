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
import kernitus.plugin.OldCombatMechanics.utilities.CompatibilityCapabilities
import kernitus.plugin.OldCombatMechanics.utilities.Config
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.block.BlockFace
import org.bukkit.block.Chest
import org.bukkit.block.Crafter
import org.bukkit.block.Orientation
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.CrafterCraftEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.ShapedRecipe
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.block.data.type.Crafter as CrafterData

@OptIn(ExperimentalKotest::class)
class DisableCraftingIntegrationTest :
    FunSpec({
        val testPlugin = JavaPlugin.getPlugin(OCMTestMain::class.java)
        extensions(MainThreadDispatcherExtension(testPlugin))

        test("a powered crafter follows item restrictions and the enchanted apple world rules")
            .config(enabledOrReasonIf = {
                Enabled(
                    CompatibilityCapabilities.isBukkitClassAvailable("org.bukkit.event.block.CrafterCraftEvent"),
                    "The crafter event is absent",
                )
            }) {
                val ocm = JavaPlugin.getPlugin(OCMMain::class.java)
                val moduleName = "disable-crafting"
                val appleModuleName = "old-golden-apples"
                val deniedPath = "$moduleName.denied"
                val appleCraftingPath = "$appleModuleName.enchanted-golden-apple-crafting"
                val noConflictPath = "$appleModuleName.no-conflict-mode"
                val originalAlways = ocm.config.getStringList("always_enabled_modules")
                val originalDisabled = ocm.config.getStringList("disabled_modules")

                fun reload() {
                    ocm.saveConfig()
                    Config.reload()
                }

                fun configure(enabled: Boolean) {
                    val always = originalAlways - moduleName
                    val disabled = originalDisabled - moduleName
                    ocm.config.set("always_enabled_modules", if (enabled) always + moduleName else always)
                    ocm.config.set("disabled_modules", if (enabled) disabled else disabled + moduleName)
                    ocm.config.set(deniedPath, listOf("shield"))
                    reload()
                }

                val world = checkNotNull(Bukkit.getWorld("world"))
                val worldModesPath = "worlds.${world.name}"
                val originalSettings =
                    listOf(
                        deniedPath,
                        appleCraftingPath,
                        noConflictPath,
                        "modesets.old",
                        "modesets.new",
                        worldModesPath,
                    ).associateWith(ocm.config::get)
                val foreignKey = NamespacedKey(testPlugin, "crafter-test-apple")
                var foreignRegistered = false
                val block = world.getBlockAt(8, world.maxHeight - 8, 8)
                val chest = block.getRelative(BlockFace.NORTH)
                val power = block.getRelative(BlockFace.EAST)
                val originalBlocks = listOf(power.state, block.state, chest.state)
                val wasForceLoaded = world.isChunkForceLoaded(0, 0)
                if (!wasForceLoaded) world.setChunkForceLoaded(0, 0, true)
                try {
                    chest.type = Material.CHEST
                    block.blockData =
                        (Bukkit.createBlockData(Material.CRAFTER) as CrafterData).apply {
                            orientation = Orientation.NORTH_UP
                        }
                    val ingredients = (block.state as Crafter).inventory
                    val output = (chest.state as Chest).blockInventory
                    val plank = Material.OAK_PLANKS
                    val shield = listOf(plank, Material.IRON_INGOT, plank, plank, plank, plank, null, plank, null)
                    val sticks = listOf(plank, null, null, plank, null, null, null, null, null)

                    suspend fun craft(
                        recipe: List<Material?>,
                        result: ItemStack,
                        cancelled: Boolean,
                    ) {
                        output.clear()
                        ingredients.contents = recipe.map { it?.let(::ItemStack) }.toTypedArray()
                        val finished = CompletableDeferred<CrafterCraftEvent>()
                        val observer =
                            object : Listener {
                                @EventHandler(priority = EventPriority.MONITOR)
                                fun onCraft(event: CrafterCraftEvent) {
                                    if (event.block == block) {
                                        // Read both inventories after the native tick finishes processing the event.
                                        Bukkit.getScheduler().runTask(testPlugin, Runnable { finished.complete(event) })
                                    }
                                }
                            }
                        Bukkit.getPluginManager().registerEvents(observer, testPlugin)
                        try {
                            power.type = Material.REDSTONE_BLOCK
                            val craft = withTimeout(10_000) { finished.await() }
                            craft.result.type shouldBe result.type
                            craft.isCancelled shouldBe cancelled
                            ingredients.contents.map { it?.type } shouldBe if (cancelled) recipe else List(9) { null }
                            output.contents.filterNotNull() shouldBe if (cancelled) emptyList() else listOf(result)
                        } finally {
                            power.type = Material.AIR
                            HandlerList.unregisterAll(observer)
                        }
                    }

                    configure(true)
                    craft(shield, ItemStack(Material.SHIELD), cancelled = true)
                    craft(sticks, ItemStack(Material.STICK, 4), cancelled = false)
                    configure(false)
                    craft(shield, ItemStack(Material.SHIELD), cancelled = false)

                    val enchantedApple = ItemStack(Material.ENCHANTED_GOLDEN_APPLE)
                    val appleRecipe = List(9) { if (it == 4) Material.APPLE else Material.GOLD_BLOCK }
                    ocm.config.set("always_enabled_modules", originalAlways - appleModuleName)
                    ocm.config.set("disabled_modules", originalDisabled - appleModuleName)
                    ocm.config.set(
                        "modesets.old",
                        ocm.config.getStringList("modesets.old") - appleModuleName + appleModuleName,
                    )
                    ocm.config.set("modesets.new", ocm.config.getStringList("modesets.new") - appleModuleName)
                    ocm.config.set(worldModesPath, listOf("old", "new"))
                    ocm.config.set(noConflictPath, false)
                    ocm.config.set(appleCraftingPath, true)
                    reload()
                    craft(appleRecipe, enchantedApple, cancelled = false)

                    ocm.config.set(appleCraftingPath, false)
                    reload()
                    craft(appleRecipe, enchantedApple, cancelled = true)

                    ocm.config.set(noConflictPath, true)
                    reload()
                    craft(appleRecipe, enchantedApple, cancelled = false)

                    ocm.config.set(noConflictPath, false)
                    ocm.config.set(appleCraftingPath, true)
                    ocm.config.set(worldModesPath, listOf("new", "old"))
                    reload()
                    craft(appleRecipe, enchantedApple, cancelled = true)

                    // A recipe from another plugin still works in the same world.
                    val foreignRecipe =
                        ShapedRecipe(foreignKey, enchantedApple)
                            .shape("iii", "iai", "iii")
                            .setIngredient('i', Material.IRON_BLOCK)
                            .setIngredient('a', Material.APPLE)
                    foreignRegistered = Bukkit.addRecipe(foreignRecipe)
                    foreignRegistered shouldBe true
                    craft(
                        List(9) {
                            if (it ==
                                4
                            ) {
                                Material.APPLE
                            } else {
                                Material.IRON_BLOCK
                            }
                        },
                        enchantedApple,
                        cancelled = false,
                    )

                    ocm.config.set("modesets.old", ocm.config.getStringList("modesets.old") - appleModuleName)
                    ocm.config.set("disabled_modules", originalDisabled - appleModuleName + appleModuleName)
                    reload()
                    craft(appleRecipe, enchantedApple, cancelled = true)
                } finally {
                    if (foreignRegistered) Bukkit.removeRecipe(foreignKey)
                    originalBlocks.forEach { it.update(true, false) }
                    if (!wasForceLoaded) world.setChunkForceLoaded(0, 0, false)
                    ocm.config.set("always_enabled_modules", originalAlways)
                    ocm.config.set("disabled_modules", originalDisabled)
                    originalSettings.forEach { (path, value) -> ocm.config.set(path, value) }
                    reload()
                }
            }
    })
