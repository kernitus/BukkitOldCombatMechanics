/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package kernitus.plugin.OldCombatMechanics

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.common.ExperimentalKotest
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kernitus.plugin.OldCombatMechanics.api.OldCombatMechanicsAPI
import kernitus.plugin.OldCombatMechanics.api.PlayerModesetChangeEvent
import kernitus.plugin.OldCombatMechanics.api.PlayerModuleOverride
import kernitus.plugin.OldCombatMechanics.api.PlayerModuleOverrideChangeEvent
import kernitus.plugin.OldCombatMechanics.module.ModuleDisableOffHand
import kernitus.plugin.OldCombatMechanics.module.OCMModule
import kernitus.plugin.OldCombatMechanics.utilities.Config
import kernitus.plugin.OldCombatMechanics.utilities.storage.PlayerStorage.getPlayerData
import kernitus.plugin.OldCombatMechanics.utilities.storage.PlayerStorage.setPlayerData
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.entity.Cow
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityTeleportEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerSwapHandItemsEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.java.JavaPlugin

@OptIn(ExperimentalKotest::class)
class PlayerModuleOverrideApiIntegrationTest :
    FunSpec({
        val testPlugin = JavaPlugin.getPlugin(OCMTestMain::class.java)
        val ocm = JavaPlugin.getPlugin(OCMMain::class.java)
        val api =
            Bukkit.getServicesManager().getRegistration(OldCombatMechanicsAPI::class.java)?.provider
                ?: error("OldCombatMechanicsApi service not registered")
        val module =
            ModuleLoader
                .getModules()
                .filterIsInstance<ModuleDisableOffHand>()
                .firstOrNull() ?: error("ModuleDisableOffHand not registered")
        val alwaysEnabledModule = moduleByName("attack-frequency")
        val modesetModule = moduleByName("old-tool-damage")

        lateinit var player: Player
        lateinit var fakePlayer: FakePlayer

        fun runSync(action: () -> Unit) {
            if (Bukkit.isPrimaryThread()) {
                action()
            } else {
                Bukkit
                    .getScheduler()
                    .callSyncMethod(testPlugin) {
                        action()
                        null
                    }.get()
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

        beforeTest {
            runSync {
                api.clearAllModuleOverridesForPlayer(player)
                setModeset(player, "old")
            }
        }

        afterTest {
            runSync {
                api.clearAllModuleOverridesForPlayer(player)
                setModeset(player, "old")
            }
        }

        afterSpec {
            runSync {
                api.clearAllModuleOverridesForPlayer(player)
                fakePlayer.removePlayer()
            }
        }

        test("API can force module enable and disable per player") {
            runSync {
                val moduleName = module.configName
                val disabledModeset =
                    Config
                        .getModesets()
                        .entries
                        .firstOrNull { (_, modules) ->
                            !modules.contains(moduleName)
                        }?.key
                if (disabledModeset != null) {
                    setModeset(player, disabledModeset)
                }

                val baseline = module.isEnabled(player)

                api.forceEnableModuleForPlayer(player, moduleName)
                module.isEnabled(player) shouldBe true

                api.forceDisableModuleForPlayer(player, moduleName)
                module.isEnabled(player) shouldBe false

                api.clearModuleOverrideForPlayer(player, moduleName)
                module.isEnabled(player) shouldBe baseline
            }
        }

        test("force-enabling offhand restrictions intercepts swaps until the last override is removed") {
            fun swapBlocked(target: Player): Boolean {
                val swap = PlayerSwapHandItemsEvent(target, ItemStack(Material.AIR), ItemStack(Material.STONE))
                Bukkit.getPluginManager().callEvent(swap)
                return swap.isCancelled
            }

            val listeners = PlayerSwapHandItemsEvent.getHandlerList()
            val second = FakePlayer(testPlugin)
            second.spawn(player.location)
            val other = checkNotNull(Bukkit.getPlayer(second.uuid))
            try {
                module.isEnabled shouldBe false
                swapBlocked(player) shouldBe false
                api.forceEnableModuleForPlayer(player, module.configName)
                swapBlocked(player) shouldBe true
                swapBlocked(other) shouldBe false
                api.forceEnableModuleForPlayer(other, module.configName)
                api.clearModuleOverrideForPlayer(player, module.configName)
                swapBlocked(player) shouldBe false
                swapBlocked(other) shouldBe true
            } finally {
                second.removePlayer()
            }
            listeners.registeredListeners.none { it.listener === module } shouldBe true
        }

        test("unknown and internal module names are rejected") {
            runSync {
                shouldThrow<IllegalArgumentException> {
                    api.forceEnableModuleForPlayer(player, "not-a-real-module")
                }
                shouldThrow<IllegalArgumentException> {
                    api.forceDisableModuleForPlayer(player, "modeset-listener")
                }
                shouldThrow<IllegalArgumentException> {
                    api.getModuleOverrideForPlayer(player, "attack-cooldown-tracker")
                }

                api.hasAnyOverrideForPlayer(player) shouldBe false
            }
        }

        test("bulk override setter rejects invalid keys before mutating overrides") {
            runSync {
                val moduleName = module.configName
                val alwaysEnabledModuleName = alwaysEnabledModule.configName
                val events = mutableListOf<PlayerModuleOverrideChangeEvent>()
                val listener =
                    object : Listener {
                        @EventHandler
                        fun onOverrideChange(event: PlayerModuleOverrideChangeEvent) {
                            if (event.player.uniqueId == player.uniqueId) {
                                events += event
                            }
                        }
                    }
                Bukkit.getPluginManager().registerEvents(listener, testPlugin)
                api.forceEnableModuleForPlayer(player, moduleName)
                events.clear()

                try {
                    val exception =
                        shouldThrow<IllegalArgumentException> {
                            api.setModuleOverridesForPlayer(
                                player,
                                mapOf(
                                    moduleName to PlayerModuleOverride.FORCE_DISABLED,
                                    alwaysEnabledModuleName to PlayerModuleOverride.FORCE_DISABLED,
                                    "missing-module" to PlayerModuleOverride.FORCE_ENABLED,
                                ),
                            )
                        }
                    exception.message shouldBe "Unknown or non-configurable module: missing-module"
                } finally {
                    HandlerList.unregisterAll(listener)
                }

                api.getModuleOverridesForPlayer(player) shouldBe
                    mapOf(moduleName to PlayerModuleOverride.FORCE_ENABLED)
                api.getModuleOverrideForPlayer(player, alwaysEnabledModuleName) shouldBe
                    PlayerModuleOverride.DEFAULT
                events shouldBe emptyList()
            }
        }

        test("bulk override setter rejects duplicate normalised keys before mutating overrides") {
            runSync {
                val moduleName = module.configName
                val alwaysEnabledModuleName = alwaysEnabledModule.configName
                val events = mutableListOf<PlayerModuleOverrideChangeEvent>()
                val listener =
                    object : Listener {
                        @EventHandler
                        fun onOverrideChange(event: PlayerModuleOverrideChangeEvent) {
                            if (event.player.uniqueId == player.uniqueId) {
                                events += event
                            }
                        }
                    }
                Bukkit.getPluginManager().registerEvents(listener, testPlugin)
                api.forceEnableModuleForPlayer(player, moduleName)
                events.clear()

                try {
                    shouldThrow<IllegalArgumentException> {
                        api.setModuleOverridesForPlayer(
                            player,
                            mapOf(
                                moduleName to PlayerModuleOverride.FORCE_DISABLED,
                                " ${moduleName.replaceFirstChar { it.uppercase() }} " to
                                    PlayerModuleOverride.DEFAULT,
                                alwaysEnabledModuleName to PlayerModuleOverride.FORCE_DISABLED,
                            ),
                        )
                    }
                } finally {
                    HandlerList.unregisterAll(listener)
                }

                api.getModuleOverridesForPlayer(player) shouldBe
                    mapOf(moduleName to PlayerModuleOverride.FORCE_ENABLED)
                api.getModuleOverrideForPlayer(player, alwaysEnabledModuleName) shouldBe
                    PlayerModuleOverride.DEFAULT
                events shouldBe emptyList()
            }
        }

        test("module override API emits only changed override events in sorted bulk order") {
            runSync {
                val configDisabledModuleName = module.configName
                val alwaysEnabledModuleName = alwaysEnabledModule.configName
                val events = mutableListOf<PlayerModuleOverrideChangeEvent>()
                val listener =
                    object : Listener {
                        @EventHandler
                        fun onOverrideChange(event: PlayerModuleOverrideChangeEvent) {
                            if (event.player.uniqueId == player.uniqueId) {
                                events += event
                            }
                        }
                    }
                Bukkit.getPluginManager().registerEvents(listener, testPlugin)

                try {
                    api.forceEnableModuleForPlayer(player, configDisabledModuleName)
                    api.forceEnableModuleForPlayer(player, configDisabledModuleName)
                    events.map { it.moduleName } shouldBe listOf(configDisabledModuleName)
                    events.single().previousOverride shouldBe PlayerModuleOverride.DEFAULT
                    events.single().newOverride shouldBe PlayerModuleOverride.FORCE_ENABLED

                    events.clear()
                    api.setModuleOverridesForPlayer(
                        player,
                        mapOf(
                            configDisabledModuleName to PlayerModuleOverride.FORCE_DISABLED,
                            alwaysEnabledModuleName to PlayerModuleOverride.FORCE_DISABLED,
                        ),
                    )
                    events.map { it.moduleName } shouldBe
                        listOf(alwaysEnabledModuleName, configDisabledModuleName).sorted()
                    events.map { it.newOverride } shouldBe
                        listOf(
                            PlayerModuleOverride.FORCE_DISABLED,
                            PlayerModuleOverride.FORCE_DISABLED,
                        )

                    events.clear()
                    api.setModuleOverridesForPlayer(
                        player,
                        mapOf(
                            configDisabledModuleName to PlayerModuleOverride.FORCE_DISABLED,
                            alwaysEnabledModuleName to PlayerModuleOverride.FORCE_DISABLED,
                        ),
                    )
                    events shouldBe emptyList()

                    events.clear()
                    api.clearAllModuleOverridesForPlayer(player)
                    events.map { it.moduleName } shouldBe
                        listOf(alwaysEnabledModuleName, configDisabledModuleName).sorted()
                    events.map { it.newOverride } shouldBe
                        listOf(
                            PlayerModuleOverride.DEFAULT,
                            PlayerModuleOverride.DEFAULT,
                        )

                    events.clear()
                    api.clearAllModuleOverridesForPlayer(player)
                    events shouldBe emptyList()
                } finally {
                    HandlerList.unregisterAll(listener)
                }
            }
        }

        test("modeset API emits events only for stored changes") {
            runSync {
                setModeset(player, "old")
                val events = mutableListOf<PlayerModesetChangeEvent>()
                val listener =
                    object : Listener {
                        @EventHandler
                        fun onModesetChange(event: PlayerModesetChangeEvent) {
                            if (event.player.uniqueId == player.uniqueId) {
                                events += event
                            }
                        }
                    }
                Bukkit.getPluginManager().registerEvents(listener, testPlugin)

                try {
                    api.setModesetForPlayer(player, "new")
                    events.size shouldBe 1
                    events.single().previousModeset shouldBe "old"
                    events.single().newModeset shouldBe "new"
                    events.single().reason shouldBe PlayerModesetChangeEvent.Reason.API

                    api.setModesetForPlayer(player, "new")
                    events.size shouldBe 1
                } finally {
                    HandlerList.unregisterAll(listener)
                }
            }
        }

        test("modeset command emits command reason event") {
            runSync {
                setModeset(player, "old")
                val events = mutableListOf<PlayerModesetChangeEvent>()
                val listener =
                    object : Listener {
                        @EventHandler
                        fun onModesetChange(event: PlayerModesetChangeEvent) {
                            if (event.player.uniqueId == player.uniqueId) {
                                events += event
                            }
                        }
                    }
                Bukkit.getPluginManager().registerEvents(listener, testPlugin)

                try {
                    Bukkit.dispatchCommand(
                        Bukkit.getConsoleSender(),
                        "ocm mode new ${player.name}",
                    ) shouldBe true
                    events.size shouldBe 1
                    events.single().previousModeset shouldBe "old"
                    events.single().newModeset shouldBe "new"
                    events.single().reason shouldBe PlayerModesetChangeEvent.Reason.COMMAND
                } finally {
                    HandlerList.unregisterAll(listener)
                }
            }
        }

        test("Java null bulk override value is rejected before mutating overrides") {
            runSync {
                val moduleName = module.configName
                api.forceEnableModuleForPlayer(player, moduleName)
                api.getModuleOverrideForPlayer(player, moduleName) shouldBe PlayerModuleOverride.FORCE_ENABLED

                shouldThrow<IllegalArgumentException> {
                    callJavaNullBulkOverrideValue(api, player, moduleName)
                }

                api.getModuleOverrideForPlayer(player, moduleName) shouldBe PlayerModuleOverride.FORCE_ENABLED
                api.clearModuleOverrideForPlayer(player, moduleName)
            }
        }

        test("force enable overrides config-disabled and modeset-disabled modules") {
            runSync {
                val configDisabledModuleName = module.configName
                module.isEnabled(player) shouldBe false
                api.isModuleEnabledForPlayer(player, configDisabledModuleName) shouldBe false

                api.forceEnableModuleForPlayer(player, configDisabledModuleName)

                module.isEnabled(player) shouldBe true
                api.isModuleEnabledForPlayer(player, configDisabledModuleName) shouldBe true

                val modesetModuleName = modesetModule.configName
                setModeset(player, "new")
                modesetModule.isEnabled(player) shouldBe false
                api.isModuleEnabledForPlayer(player, modesetModuleName) shouldBe false

                api.forceEnableModuleForPlayer(player, modesetModuleName)

                modesetModule.isEnabled(player) shouldBe true
                api.isModuleEnabledForPlayer(player, modesetModuleName) shouldBe true
            }
        }

        test("force disable overrides config-enabled modules") {
            runSync {
                val moduleName = alwaysEnabledModule.configName
                alwaysEnabledModule.isEnabled(player) shouldBe true
                api.isModuleEnabledForPlayer(player, moduleName) shouldBe true

                api.forceDisableModuleForPlayer(player, moduleName)

                alwaysEnabledModule.isEnabled(player) shouldBe false
                api.isModuleEnabledForPlayer(player, moduleName) shouldBe false
            }
        }

        test("attack frequency applies and restores the player delay when overrides change") {
            runSync {
                val moduleName = alwaysEnabledModule.configName
                val configuredDelay = ocm.config.getInt("attack-frequency.playerDelay")
                val foreignDelay = configuredDelay + 10
                api.forceDisableModuleForPlayer(player, moduleName)
                val originalDelay = player.maximumNoDamageTicks

                try {
                    player.maximumNoDamageTicks = foreignDelay
                    api.clearModuleOverrideForPlayer(player, moduleName)
                    player.maximumNoDamageTicks shouldBe configuredDelay

                    api.forceDisableModuleForPlayer(player, moduleName)
                    player.maximumNoDamageTicks shouldBe foreignDelay
                } finally {
                    api.forceDisableModuleForPlayer(player, moduleName)
                    player.maximumNoDamageTicks = originalDelay
                }
            }
        }

        test("unrelated override changes preserve a later foreign player delay") {
            runSync {
                val moduleName = alwaysEnabledModule.configName
                val configuredDelay = ocm.config.getInt("attack-frequency.playerDelay")
                api.forceDisableModuleForPlayer(player, moduleName)
                val originalDelay = player.maximumNoDamageTicks
                api.clearModuleOverrideForPlayer(player, moduleName)
                val foreignDelay = configuredDelay + 10

                try {
                    player.maximumNoDamageTicks = foreignDelay
                    api.forceDisableModuleForPlayer(player, modesetModule.configName)
                    player.maximumNoDamageTicks shouldBe foreignDelay

                    api.forceDisableModuleForPlayer(player, moduleName)
                    player.maximumNoDamageTicks shouldBe foreignDelay
                } finally {
                    api.forceDisableModuleForPlayer(player, moduleName)
                    player.maximumNoDamageTicks = originalDelay
                }
            }
        }

        test("attack frequency restores owned mob delays and preserves foreign immunity") {
            runSync {
                val moduleName = alwaysEnabledModule.configName
                val always = ocm.config.getStringList("always_enabled_modules")
                val disabled = ocm.config.getStringList("disabled_modules")
                val oldDelay = ocm.config.getInt("attack-frequency.mobDelay")
                val world = checkNotNull(Bukkit.getWorld("world"))
                val nether = checkNotNull(Bukkit.getWorld("world_nether"))
                val mobs = mutableListOf<Cow>()

                fun toggle(enabled: Boolean) {
                    ocm.config.set("always_enabled_modules", if (enabled) always else always - moduleName)
                    ocm.config.set("disabled_modules", if (enabled) disabled else disabled + moduleName)
                    ocm.saveConfig()
                    Config.reload()
                }

                fun spawn(delay: Int): Cow =
                    world.spawn(Location(world, 0.0, 100.0, 0.0), Cow::class.java).also {
                        mobs += it
                        it.maximumNoDamageTicks = delay
                    }

                try {
                    ocm.config.set("attack-frequency.mobDelay", 8)
                    toggle(false)
                    val displaced = spawn(33)
                    val laterForeign = spawn(33)
                    toggle(true)
                    displaced.maximumNoDamageTicks shouldBe 8
                    laterForeign.maximumNoDamageTicks shouldBe 8

                    laterForeign.maximumNoDamageTicks = 37
                    val cancelled =
                        EntityTeleportEvent(laterForeign, laterForeign.location, Location(nether, 0.0, 100.0, 0.0))
                    cancelled.isCancelled = true
                    Bukkit.getPluginManager().callEvent(cancelled)
                    laterForeign.maximumNoDamageTicks shouldBe 37

                    toggle(false)
                    displaced.maximumNoDamageTicks shouldBe 33
                    laterForeign.maximumNoDamageTicks shouldBe 37
                    val neverOwned = spawn(41)
                    toggle(false)
                    neverOwned.maximumNoDamageTicks shouldBe 41
                } finally {
                    mobs.forEach { it.remove() }
                    ocm.config.set("attack-frequency.mobDelay", oldDelay)
                    toggle(true)
                }
            }
        }

        test("attack frequency applies when a teleported mob starts tracking in the destination") {
            val world = checkNotNull(Bukkit.getWorld("world"))
            val nether = checkNotNull(Bukkit.getWorld("world_nether"))
            val configured = ocm.config.getInt("attack-frequency.mobDelay")
            val arrived = CompletableDeferred<Unit>()
            var cow: Cow? = null
            var addedTicket = false
            val listener =
                object : Listener {
                    @EventHandler(priority = EventPriority.MONITOR)
                    fun onArrival(event: EntityAddToWorldEvent) {
                        if (event.entity.uniqueId == cow?.uniqueId && event.entity.world.uid == nether.uid) {
                            // Signal after the event dispatch, independent of listener ordering.
                            Bukkit.getScheduler().runTask(testPlugin, Runnable { arrived.complete(Unit) })
                        }
                    }
                }

            try {
                runSync {
                    addedTicket =
                        try {
                            nether.addPluginChunkTicket(0, 0, testPlugin)
                        } catch (_: NoSuchMethodError) {
                            // Legacy Paper inserts the mob during the teleport.
                            false
                        }
                    val target = world.spawn(Location(world, 0.0, 100.0, 0.0), Cow::class.java)
                    cow = target
                    target.maximumNoDamageTicks = configured + 13
                    Bukkit.getPluginManager().registerEvents(listener, testPlugin)
                    target.teleport(Location(nether, 0.0, 100.0, 0.0)) shouldBe true
                }
                withTimeout(10_000) { arrived.await() }
                runSync {
                    val target = checkNotNull(cow)
                    target.world.uid shouldBe nether.uid
                    target.maximumNoDamageTicks shouldBe configured
                }
            } finally {
                runSync {
                    HandlerList.unregisterAll(listener)
                    cow?.remove()
                    if (addedTicket) nether.removePluginChunkTicket(0, 0, testPlugin)
                }
            }
        }

        test("clearing overrides returns to configured and modeset behaviour") {
            runSync {
                val configDisabledModuleName = module.configName
                api.forceEnableModuleForPlayer(player, configDisabledModuleName)
                api.clearModuleOverrideForPlayer(player, configDisabledModuleName)
                api.getModuleOverrideForPlayer(player, configDisabledModuleName) shouldBe
                    PlayerModuleOverride.DEFAULT
                module.isEnabled(player) shouldBe false

                val alwaysEnabledModuleName = alwaysEnabledModule.configName
                api.forceDisableModuleForPlayer(player, alwaysEnabledModuleName)
                api.clearModuleOverrideForPlayer(player, alwaysEnabledModuleName)
                api.getModuleOverrideForPlayer(player, alwaysEnabledModuleName) shouldBe
                    PlayerModuleOverride.DEFAULT
                alwaysEnabledModule.isEnabled(player) shouldBe true

                val modesetModuleName = modesetModule.configName
                setModeset(player, "new")
                api.forceEnableModuleForPlayer(player, modesetModuleName)
                api.clearModuleOverrideForPlayer(player, modesetModuleName)
                modesetModule.isEnabled(player) shouldBe false

                setModeset(player, "old")
                modesetModule.isEnabled(player) shouldBe true
            }
        }

        test("override query methods expose only active configurable overrides") {
            runSync {
                val configDisabledModuleName = module.configName
                val alwaysEnabledModuleName = alwaysEnabledModule.configName
                val moduleNames = api.getModuleNames()

                moduleNames shouldContain configDisabledModuleName
                moduleNames shouldContain alwaysEnabledModuleName
                moduleNames shouldContain modesetModule.configName
                moduleNames shouldNotContain "modeset-listener"
                moduleNames shouldNotContain "attack-cooldown-tracker"
                moduleNames shouldNotContain "entity-damage-listener"

                api.hasAnyOverrideForPlayer(player) shouldBe false
                api.setModuleOverridesForPlayer(
                    player,
                    mapOf(
                        configDisabledModuleName to PlayerModuleOverride.FORCE_ENABLED,
                        alwaysEnabledModuleName to PlayerModuleOverride.FORCE_DISABLED,
                    ),
                )

                api.hasAnyOverrideForPlayer(player) shouldBe true
                api.getModuleOverridesForPlayer(player) shouldBe
                    mapOf(
                        configDisabledModuleName to PlayerModuleOverride.FORCE_ENABLED,
                        alwaysEnabledModuleName to PlayerModuleOverride.FORCE_DISABLED,
                    )

                api.setModuleOverridesForPlayer(
                    player,
                    mapOf(configDisabledModuleName to PlayerModuleOverride.DEFAULT),
                )

                api.getModuleOverridesForPlayer(player) shouldBe
                    mapOf(
                        alwaysEnabledModuleName to PlayerModuleOverride.FORCE_DISABLED,
                    )
                api.clearAllModuleOverridesForPlayer(player)
                api.hasAnyOverrideForPlayer(player) shouldBe false
            }
        }

        test("player quit lifecycle clears override state") {
            runSync {
                val moduleName = module.configName
                api.forceEnableModuleForPlayer(player, moduleName)
                api.hasAnyOverrideForPlayer(player) shouldBe true

                Bukkit.getPluginManager().callEvent(PlayerQuitEvent(player, ""))

                api.hasAnyOverrideForPlayer(player) shouldBe false
                api.getModuleOverrideForPlayer(player, moduleName) shouldBe PlayerModuleOverride.DEFAULT
            }
        }
    })

private fun moduleByName(moduleName: String): OCMModule =
    ModuleLoader
        .getModules()
        .firstOrNull { it.configName == moduleName }
        ?: error("$moduleName module not registered")

private fun callJavaNullBulkOverrideValue(
    api: OldCombatMechanicsAPI,
    player: Player,
    moduleName: String,
) {
    val helper = Class.forName("kernitus.plugin.OldCombatMechanics.PlayerModuleOverrideJavaInterop")
    val method =
        helper.getDeclaredMethod(
            "setOverridesWithNullValue",
            OldCombatMechanicsAPI::class.java,
            Player::class.java,
            String::class.java,
        )
    method.isAccessible = true
    try {
        method.invoke(null, api, player, moduleName)
    } catch (exception: java.lang.reflect.InvocationTargetException) {
        throw exception.cause ?: exception
    }
}
