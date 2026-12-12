/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package kernitus.plugin.OldCombatMechanics

import com.cryptomorin.xseries.XAttribute
import io.kotest.common.ExperimentalKotest
import io.kotest.core.spec.style.FunSpec
import io.kotest.core.test.Enabled
import io.kotest.matchers.shouldBe
import kernitus.plugin.OldCombatMechanics.api.OldCombatMechanicsAPI
import kernitus.plugin.OldCombatMechanics.module.ModuleAttackRange
import kernitus.plugin.OldCombatMechanics.module.ModuleDisableOffHand
import kernitus.plugin.OldCombatMechanics.module.ModuleSwordBlocking
import kernitus.plugin.OldCombatMechanics.utilities.Config
import kernitus.plugin.OldCombatMechanics.utilities.reflection.Reflector
import kernitus.plugin.OldCombatMechanics.utilities.storage.PlayerStorage.getPlayerData
import kernitus.plugin.OldCombatMechanics.utilities.storage.PlayerStorage.setPlayerData
import org.bukkit.Bukkit
import org.bukkit.ChatColor
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.BlockFace
import org.bukkit.entity.Item
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.entity.ItemSpawnEvent
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryAction
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.inventory.InventoryType
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerItemHeldEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerSwapHandItemsEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.java.JavaPlugin
import java.util.concurrent.Callable

@OptIn(ExperimentalKotest::class)
class DisableOffhandIntegrationTest :
    FunSpec({
        val testPlugin = JavaPlugin.getPlugin(OCMTestMain::class.java)
        val module =
            ModuleLoader
                .getModules()
                .filterIsInstance<ModuleDisableOffHand>()
                .firstOrNull() ?: error("ModuleDisableOffHand not registered")

        val ocm = JavaPlugin.getPlugin(OCMMain::class.java)
        val configPaths =
            listOf(
                "always_enabled_modules",
                "disabled_modules",
                "disable-offhand.whitelist",
                "disable-offhand.items",
                "disable-offhand.denied-message",
                "disable-attack-cooldown.generic-attack-speed",
                "disable-attack-cooldown.held-item-attack-speeds.DIAMOND_SWORD",
                "attack-range.max-range",
                "old-tool-damage.tooltip.enabled",
                "old-tool-damage.tooltip.native-attribute",
                "old-tool-damage.tooltip.prefix",
                "sword-blocking.paper-animation",
                "sword-blocking.use-permission",
                "sword-blocking.restoreDelay",
            )
        var savedConfig = emptyMap<String, Any?>()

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

        fun setModeset(
            player: Player,
            modeset: String,
        ) {
            val playerData = getPlayerData(player.uniqueId)
            playerData.setModesetForWorld(player.world.uid, modeset)
            setPlayerData(player.uniqueId, playerData)
        }

        extensions(MainThreadDispatcherExtension(testPlugin))

        beforeSpec {
            runSync {
                val world = checkNotNull(Bukkit.getServer().getWorld("world"))
                fakePlayer = FakePlayer(testPlugin)
                fakePlayer.spawn(Location(world, 0.0, 100.0, 0.0))
                player = checkNotNull(Bukkit.getPlayer(fakePlayer.uuid))
            }
        }

        afterSpec {
            runSync {
                fakePlayer.removePlayer()
            }
        }

        beforeTest {
            runSync {
                savedConfig = configPaths.associateWith { ocm.config.get(it) }
                player.closeInventory()
                player.setItemOnCursor(ItemStack(Material.AIR))
                player.gameMode = GameMode.SURVIVAL
                player.inventory.clear()
                player.inventory.setItemInOffHand(ItemStack(Material.SHIELD))
                setModeset(player, "new")
            }
        }

        afterTest {
            runSync {
                player.setItemOnCursor(ItemStack(Material.AIR))
                player.closeInventory()
                savedConfig.forEach { (path, value) -> ocm.config.set(path, value) }
                ocm.saveConfig()
                Config.reload()
            }
        }

        fun configure(
            whitelist: Boolean,
            items: List<String> = listOf("GOLDEN_APPLE"),
        ) {
            ocm.config.set("disabled_modules", ocm.config.getStringList("disabled_modules") - "disable-offhand")
            ocm.config.set(
                "always_enabled_modules",
                (ocm.config.getStringList("always_enabled_modules") + "disable-offhand").distinct(),
            )
            ocm.config.set("disable-offhand.whitelist", whitelist)
            ocm.config.set("disable-offhand.items", items)
            ocm.config.set("disable-offhand.denied-message", "")
            ocm.saveConfig()
            Config.reload()
            module.isEnabled(player) shouldBe true
        }

        val swapOffhand = ClickType.values().firstOrNull { it.name == "SWAP_OFFHAND" }

        fun setViewItem(
            slot: Int,
            item: ItemStack,
        ) {
            // InventoryView changed from a class to an interface; resolve the concrete view method.
            val view = player.openInventory
            val method =
                checkNotNull(
                    kernitus.plugin.OldCombatMechanics.utilities.reflection.Reflector.getMethod(
                        view.javaClass,
                        "setItem",
                        "int",
                        "ItemStack",
                    ),
                )
            kernitus.plugin.OldCombatMechanics.utilities.reflection.Reflector.invokeMethod<Any>(
                method,
                view,
                slot,
                item,
            )
        }

        // Synthetic events isolate the module's decisions; they do not simulate client slot transactions.
        fun click(
            rawSlot: Int,
            type: ClickType,
            action: InventoryAction,
            key: Int = -1,
        ): InventoryClickEvent {
            val event =
                InventoryClickEvent(player.openInventory, InventoryType.SlotType.CONTAINER, rawSlot, type, action, key)
            module.onInventoryClick(event)
            return event
        }

        for (whitelist in listOf(false, true)) {
            for (container in listOf(false, true)) {
                for (material in listOf(Material.GOLDEN_APPLE, Material.STONE, Material.AIR)) {
                    test(
                        "inventory F respects whitelist=$whitelist container=$container item=$material (#986)",
                    ).config(enabledOrReasonIf = {
                        Enabled(swapOffhand != null, "Inventory offhand shortcut is absent from this API")
                    }) {
                        runSync {
                            configure(whitelist)
                            val rawSlot =
                                if (container) {
                                    player.openInventory(Bukkit.createInventory(null, 9))
                                    0
                                } else {
                                    36
                                }
                            setViewItem(rawSlot, ItemStack(material))
                            // The cursor is unrelated to the keyboard swap.
                            player.setItemOnCursor(ItemStack(Material.GOLDEN_APPLE))
                            val expected =
                                material != Material.AIR && ((material == Material.GOLDEN_APPLE) != whitelist)
                            click(rawSlot, checkNotNull(swapOffhand), InventoryAction.HOTBAR_SWAP).isCancelled shouldBe
                                expected
                        }
                    }
                }
            }
            test("ordinary hand swap respects whitelist=$whitelist") {
                runSync {
                    configure(whitelist)
                    for (material in listOf(Material.GOLDEN_APPLE, Material.STONE, Material.AIR)) {
                        val event = PlayerSwapHandItemsEvent(player, ItemStack(Material.STONE), ItemStack(material))
                        module.onSwapHandItems(event)
                        event.isCancelled shouldBe
                            (material != Material.AIR && ((material == Material.GOLDEN_APPLE) != whitelist))
                    }
                }
            }
        }

        test("empty blacklist allows inventory F (#986)").config(enabledOrReasonIf = {
            Enabled(swapOffhand != null, "Inventory offhand shortcut is absent from this API")
        }) {
            runSync {
                configure(false, emptyList())
                setViewItem(36, ItemStack(Material.STONE))
                click(36, checkNotNull(swapOffhand), InventoryAction.HOTBAR_SWAP).isCancelled shouldBe false
            }
        }

        test("disabled module allows inventory F for a listed item (#986)").config(enabledOrReasonIf = {
            Enabled(swapOffhand != null, "Inventory offhand shortcut is absent from this API")
        }) {
            runSync {
                configure(false)
                ocm.config.set(
                    "always_enabled_modules",
                    ocm.config.getStringList("always_enabled_modules") - "disable-offhand",
                )
                ocm.config.set("disabled_modules", ocm.config.getStringList("disabled_modules") + "disable-offhand")
                ocm.saveConfig()
                Config.reload()
                module.isEnabled(player) shouldBe false
                setViewItem(36, ItemStack(Material.GOLDEN_APPLE))
                click(36, checkNotNull(swapOffhand), InventoryAction.HOTBAR_SWAP).isCancelled shouldBe false
            }
        }

        test("offhand drop ignores a blocked cursor item") {
            runSync {
                configure(false)
                player.setItemOnCursor(ItemStack(Material.GOLDEN_APPLE))
                click(45, ClickType.DROP, InventoryAction.DROP_ONE_SLOT).isCancelled shouldBe false
            }
        }

        test("offhand number key checks the hotbar item independently of the cursor") {
            runSync {
                configure(false)
                player.inventory.setItem(1, ItemStack(Material.STONE))
                player.setItemOnCursor(ItemStack(Material.GOLDEN_APPLE))
                click(45, ClickType.NUMBER_KEY, InventoryAction.HOTBAR_SWAP, 1).isCancelled shouldBe false
                player.inventory.setItem(1, ItemStack(Material.GOLDEN_APPLE))
                player.setItemOnCursor(ItemStack(Material.AIR))
                click(45, ClickType.NUMBER_KEY, InventoryAction.HOTBAR_SWAP, 1).isCancelled shouldBe true
            }
        }

        test("offhand cursor placement still rejects blocked items") {
            runSync {
                configure(false)
                player.setItemOnCursor(ItemStack(Material.GOLDEN_APPLE))
                click(45, ClickType.LEFT, InventoryAction.SWAP_WITH_CURSOR).isCancelled shouldBe true
                player.setItemOnCursor(ItemStack(Material.STONE))
                click(45, ClickType.LEFT, InventoryAction.SWAP_WITH_CURSOR).isCancelled shouldBe false
            }
        }

        for (occupied in listOf(false, true)) {
            test("shift-clicking a blocked shield with occupied offhand=$occupied") {
                runSync {
                    configure(false, listOf("SHIELD"))
                    player.inventory.setItemInOffHand(ItemStack(if (occupied) Material.STONE else Material.AIR))
                    setViewItem(36, ItemStack(Material.SHIELD))
                    click(36, ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY).isCancelled shouldBe
                        !occupied
                }
            }
        }

        for (material in listOf(Material.GOLDEN_APPLE, Material.STONE)) {
            test("dragging $material into the offhand respects the blacklist") {
                runSync {
                    configure(false)
                    player.inventory.setItemInOffHand(ItemStack(Material.AIR))
                    val event =
                        InventoryDragEvent(
                            player.openInventory,
                            ItemStack(Material.AIR),
                            ItemStack(material),
                            false,
                            mapOf(45 to ItemStack(material)),
                        )
                    module.onInventoryDrag(event)
                    event.isCancelled shouldBe (material == Material.GOLDEN_APPLE)
                }
            }
        }

        test("modeset-change handler ignores players without disable-offhand enabled") {
            runSync {
                module.isEnabled(player) shouldBe false
                val offhand = player.inventory.itemInOffHand.clone()

                module.onModesetChange(player)

                player.inventory.itemInOffHand.type shouldBe offhand.type
                player.inventory.itemInOffHand.amount shouldBe offhand.amount
            }
        }

        test("reload returns only the portion of a blocked offhand stack that fits") {
            runSync {
                configure(false, emptyList())
                val inventory = player.inventory
                val item = ItemStack(Material.GOLDEN_APPLE, 8)
                inventory.setItemInOffHand(item)
                for (slot in 0..35) inventory.setItem(slot, ItemStack(Material.STONE, 64))
                inventory.setItem(35, ItemStack(Material.GOLDEN_APPLE, 63))
                val spawned = mutableListOf<Item>()
                val observer =
                    object : Listener {
                        @EventHandler
                        fun onItemSpawn(event: ItemSpawnEvent) {
                            if (event.entity.itemStack.type == item.type) spawned.add(event.entity)
                        }
                    }
                Bukkit.getPluginManager().registerEvents(observer, testPlugin)
                try {
                    configure(false)
                    inventory.itemInOffHand.type shouldBe Material.AIR
                    inventory.getItem(35) shouldBe ItemStack(Material.GOLDEN_APPLE, 64)
                    spawned.single().itemStack shouldBe ItemStack(Material.GOLDEN_APPLE, 7)
                } finally {
                    HandlerList.unregisterAll(observer)
                    spawned.forEach { it.remove() }
                }
            }
        }

        test("joining with the same stored modeset returns a blocked offhand shield") {
            runSync {
                configure(false, listOf("SHIELD"))
                setModeset(player, "new")
                val inventory = player.inventory
                inventory.clear()
                inventory.setItemInOffHand(ItemStack(Material.SHIELD))

                Bukkit.getPluginManager().callEvent(PlayerJoinEvent(player, ""))

                getPlayerData(player.uniqueId).getModesetForWorld(player.world.uid) shouldBe "new"
                inventory.itemInOffHand.type shouldBe Material.AIR
                inventory.getItem(0) shouldBe ItemStack(Material.SHIELD)
            }
        }

        for (onJoin in listOf(true, false)) {
            val trigger = if (onJoin) "join" else "reload"
            test("an offhand sword returned to the selected slot gets its configured attack mechanics on $trigger") {
                runSync {
                    val blocked = listOf("DIAMOND_SWORD")
                    ocm.config.set("disable-attack-cooldown.generic-attack-speed", 12.0)
                    ocm.config.set("disable-attack-cooldown.held-item-attack-speeds.DIAMOND_SWORD", 7.0)
                    ocm.config.set("attack-range.max-range", 6.0)
                    ocm.config.set("old-tool-damage.tooltip.enabled", true)
                    ocm.config.set("old-tool-damage.tooltip.native-attribute", false)
                    ocm.config.set("old-tool-damage.tooltip.prefix", "OCM Damage:")
                    configure(false, if (onJoin) blocked else emptyList())
                    setModeset(player, "new")
                    val inventory = player.inventory
                    inventory.clear()
                    inventory.heldItemSlot = 0
                    val api = checkNotNull(Bukkit.getServicesManager().load(OldCombatMechanicsAPI::class.java))
                    val rangeAvailable = ModuleAttackRange.isAttackRangeApiAvailable()
                    val speed = checkNotNull(player.getAttribute(checkNotNull(XAttribute.ATTACK_SPEED.get())))
                    try {
                        api.forceEnableModuleForPlayer(player, "disable-attack-cooldown")
                        if (rangeAvailable) api.forceEnableModuleForPlayer(player, "attack-range")
                        api.forceEnableModuleForPlayer(player, "old-tool-damage")
                        speed.baseValue shouldBe 12.0
                        inventory.setItemInOffHand(ItemStack(Material.DIAMOND_SWORD))

                        if (onJoin) {
                            Bukkit.getPluginManager().callEvent(PlayerJoinEvent(player, ""))
                        } else {
                            configure(false, blocked)
                        }

                        inventory.itemInOffHand.type shouldBe Material.AIR
                        inventory.itemInMainHand.type shouldBe Material.DIAMOND_SWORD
                        speed.baseValue shouldBe 7.0
                        val held = inventory.itemInMainHand
                        if (rangeAvailable) {
                            AttackRangeOwnershipChecks.assertRange(held, 6.0f)
                        }
                        val lore = held.itemMeta?.lore.orEmpty()
                        lore.any { ChatColor.stripColor(it)?.startsWith("OCM Damage: ") == true } shouldBe true
                    } finally {
                        api.clearModuleOverrideForPlayer(player, "disable-attack-cooldown")
                        if (rangeAvailable) api.clearModuleOverrideForPlayer(player, "attack-range")
                        api.clearModuleOverrideForPlayer(player, "old-tool-damage")
                    }
                }
            }
        }

        test("reload keeps a temporary sword shield and returns its blocked displaced item") {
            runSync {
                configure(false, listOf("SHIELD"))
                ocm.config.set("sword-blocking.paper-animation", false)
                ocm.config.set("sword-blocking.use-permission", false)
                ocm.saveConfig()
                Config.reload()
                val api = checkNotNull(Bukkit.getServicesManager().load(OldCombatMechanicsAPI::class.java))
                api.forceEnableModuleForPlayer(player, "sword-blocking")
                val inventory = player.inventory
                inventory.clear()
                val apple = ItemStack(Material.GOLDEN_APPLE)
                val sword = ItemStack(Material.DIAMOND_SWORD)
                inventory.setItemInMainHand(sword)
                inventory.setItemInOffHand(apple)
                try {
                    Bukkit.getPluginManager().callEvent(
                        PlayerInteractEvent(
                            player,
                            Action.RIGHT_CLICK_AIR,
                            sword,
                            null,
                            BlockFace.SELF,
                            EquipmentSlot.HAND,
                        ),
                    )
                    val shield = inventory.itemInOffHand.clone()
                    shield.type shouldBe Material.SHIELD

                    configure(false, listOf("SHIELD", "GOLDEN_APPLE"))

                    inventory.itemInOffHand shouldBe shield
                    inventory.getItem(1) shouldBe apple
                } finally {
                    Bukkit.getPluginManager().callEvent(PlayerItemHeldEvent(player, 0, 1))
                    api.clearModuleOverrideForPlayer(player, "sword-blocking")
                }
                inventory.itemInOffHand.type shouldBe Material.AIR
                inventory.getItem(1) shouldBe apple
            }
        }

        for (timer in listOf(false, true)) {
            val trigger = if (timer) "the restore timer" else "a hotbar change"
            test("a foreign offhand item survives $trigger during legacy sword blocking") {
                runSync {
                    ocm.config.set("sword-blocking.paper-animation", false)
                    ocm.config.set("sword-blocking.use-permission", false)
                    ocm.config.set("sword-blocking.restoreDelay", 1)
                    configure(false, emptyList())
                    val api = checkNotNull(Bukkit.getServicesManager().load(OldCombatMechanicsAPI::class.java))
                    api.forceEnableModuleForPlayer(player, "sword-blocking")
                    val inventory = player.inventory
                    inventory.heldItemSlot = 0
                    val sword = ItemStack(Material.DIAMOND_SWORD)
                    inventory.setItemInMainHand(sword)
                    inventory.setItemInOffHand(ItemStack(Material.GOLDEN_APPLE))
                    try {
                        Bukkit.getPluginManager().callEvent(
                            PlayerInteractEvent(
                                player,
                                Action.RIGHT_CLICK_AIR,
                                sword,
                                null,
                                BlockFace.SELF,
                                EquipmentSlot.HAND,
                            ),
                        )
                        inventory.itemInOffHand.type shouldBe Material.SHIELD
                        val replacement = ItemStack(Material.GOLD_INGOT)
                        inventory.setItemInOffHand(replacement)

                        if (timer) {
                            val blocking = ModuleSwordBlocking.getInstance()
                            val field = Reflector.getField(blocking.javaClass, "legacyTask")
                            // Execute the queued task on the server thread before a scheduler tick can run it.
                            (field.get(blocking) as Runnable).run()
                            field.get(blocking) shouldBe null
                        } else {
                            Bukkit.getPluginManager().callEvent(PlayerItemHeldEvent(player, 0, 1))
                        }

                        inventory.itemInOffHand shouldBe replacement
                    } finally {
                        Bukkit.getPluginManager().callEvent(PlayerItemHeldEvent(player, 0, 1))
                        api.clearModuleOverrideForPlayer(player, "sword-blocking")
                    }
                }
            }
        }
    })
