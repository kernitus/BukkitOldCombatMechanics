/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package kernitus.plugin.OldCombatMechanics

import com.cryptomorin.xseries.XAttribute
import com.cryptomorin.xseries.XMaterial
import com.cryptomorin.xseries.XPotion
import io.kotest.common.ExperimentalKotest
import io.kotest.core.spec.style.FunSpec
import io.kotest.core.test.Enabled
import io.kotest.core.test.TestScope
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.ints.shouldBeExactly
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kernitus.plugin.OldCombatMechanics.module.ModuleOldPotionEffects
import kernitus.plugin.OldCombatMechanics.utilities.Config
import kernitus.plugin.OldCombatMechanics.utilities.damage.OCMEntityDamageByEntityEvent
import kernitus.plugin.OldCombatMechanics.utilities.storage.PlayerStorage.getPlayerData
import kernitus.plugin.OldCombatMechanics.utilities.storage.PlayerStorage.setPlayerData
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.attribute.AttributeModifier
import org.bukkit.block.BlockFace
import org.bukkit.configuration.ConfigurationSection
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.entity.SplashPotion
import org.bukkit.entity.ThrownPotion
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockDispenseEvent
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerItemConsumeEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.PotionMeta
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.potion.PotionData
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import org.bukkit.potion.PotionType
import org.bukkit.util.Vector
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.util.concurrent.Callable

@OptIn(ExperimentalKotest::class)
class OldPotionEffectsIntegrationTest :
    FunSpec({
        val testPlugin = JavaPlugin.getPlugin(OCMTestMain::class.java)
        val ocm = JavaPlugin.getPlugin(OCMMain::class.java)
        val module =
            ModuleLoader
                .getModules()
                .filterIsInstance<ModuleOldPotionEffects>()
                .firstOrNull() ?: error("ModuleOldPotionEffects not registered")
        lateinit var player: Player
        lateinit var fakePlayer: FakePlayer

        val excludedPotionTypes =
            setOf(
                "AWKWARD",
                "MUNDANE",
                "THICK",
                "WATER",
                "HARMING",
                "STRONG_HARMING",
                "HEALING",
                "STRONG_HEALING",
                "INSTANT_DAMAGE",
                "INSTANT_HEAL",
                "INSTANT_HEALTH",
                "UNCRAFTABLE",
            )

        data class PotionCase(
            val key: String,
            val baseName: String,
            val isStrong: Boolean,
            val isExtended: Boolean,
            val potion: XPotion,
            val drinkableTicks: Int,
            val splashTicks: Int,
        )

        data class PotionBaseSnapshot(
            val baseType: PotionType?,
            val isUpgraded: Boolean,
            val isExtended: Boolean,
        )

        data class ParsedPotionKey(
            val baseName: String,
            val isStrong: Boolean,
            val isExtended: Boolean,
            val debugName: String,
        )

        fun debugName(
            baseName: String,
            isStrong: Boolean,
            isExtended: Boolean,
        ): String =
            when {
                isStrong -> "STRONG_$baseName"
                isExtended -> "LONG_$baseName"
                else -> baseName
            }

        fun resolveBasePotionType(
            baseName: String,
            potion: XPotion,
        ): PotionType? =
            runCatching { PotionType.valueOf(baseName) }.getOrNull()
                ?: potion.potionType

        fun parsePotionKey(key: String): ParsedPotionKey {
            var name = key.uppercase()
            var isStrong = false
            var isExtended = false
            if (name.startsWith("STRONG_")) {
                isStrong = true
                name = name.removePrefix("STRONG_")
            } else if (name.startsWith("LONG_")) {
                isExtended = true
                name = name.removePrefix("LONG_")
            }
            val debugName = debugName(name, isStrong, isExtended)
            return ParsedPotionKey(name, isStrong, isExtended, debugName)
        }

        val hasBasePotionType =
            runCatching {
                PotionMeta::class.java.getMethod("getBasePotionType")
            }.isSuccess

        fun potionSupports(
            baseName: String,
            isStrong: Boolean,
            isExtended: Boolean,
            potion: XPotion,
        ): Boolean {
            val potionType = resolveBasePotionType(baseName, potion) ?: return false
            return if (hasBasePotionType) {
                val resolvedName =
                    when {
                        isStrong -> "STRONG_${potionType.name}"
                        isExtended -> "LONG_${potionType.name}"
                        else -> potionType.name
                    }
                runCatching { PotionType.valueOf(resolvedName) }.isSuccess
            } else {
                runCatching { PotionData(potionType, isExtended, isStrong) }.isSuccess
            }
        }

        fun loadPotionCases(): List<PotionCase> {
            val drinkable =
                ocm.config.getConfigurationSection("old-potion-effects.potion-durations.drinkable")
                    ?: return emptyList()
            val splash =
                ocm.config.getConfigurationSection("old-potion-effects.potion-durations.splash")
                    ?: return emptyList()

            return drinkable.getKeys(false).mapNotNull { key ->
                if (!splash.contains(key)) return@mapNotNull null
                val parsed = parsePotionKey(key)
                val potion = XPotion.of(parsed.baseName).orElse(null) ?: return@mapNotNull null
                if (excludedPotionTypes.contains(parsed.debugName)) return@mapNotNull null
                if (!potionSupports(parsed.baseName, parsed.isStrong, parsed.isExtended, potion)) {
                    return@mapNotNull null
                }
                PotionCase(
                    key = key,
                    baseName = parsed.baseName,
                    isStrong = parsed.isStrong,
                    isExtended = parsed.isExtended,
                    potion = potion,
                    drinkableTicks = Math.round(drinkable.getDouble(key) * 20.0).toInt(),
                    splashTicks = Math.round(splash.getDouble(key) * 20.0).toInt(),
                )
            }
        }

        fun createPotionItem(
            material: Material,
            potionCase: PotionCase,
        ): ItemStack {
            val item = ItemStack(material)
            val meta = item.itemMeta as PotionMeta
            val baseType = resolveBasePotionType(potionCase.baseName, potionCase.potion) ?: return item
            if (hasBasePotionType) {
                val resolvedName =
                    when {
                        potionCase.isStrong -> "STRONG_${baseType.name}"
                        potionCase.isExtended -> "LONG_${baseType.name}"
                        else -> baseType.name
                    }
                val potionType = runCatching { PotionType.valueOf(resolvedName) }.getOrElse { baseType }
                meta.basePotionType = potionType
            } else {
                meta.basePotionData =
                    PotionData(
                        baseType,
                        potionCase.isExtended,
                        potionCase.isStrong,
                    )
            }
            item.itemMeta = meta
            return item
        }

        fun snapshotBase(meta: PotionMeta): PotionBaseSnapshot =
            try {
                PotionBaseSnapshot(meta.basePotionType, false, false)
            } catch (e: NoSuchMethodError) {
                val baseData = meta.basePotionData
                if (baseData == null) {
                    PotionBaseSnapshot(null, false, false)
                } else {
                    PotionBaseSnapshot(baseData.type, baseData.isUpgraded, baseData.isExtended)
                }
            }

        fun expectedEffectTypes(potionType: PotionType): List<PotionEffectType> =
            try {
                potionType.potionEffects.map { it.type }
            } catch (e: NoSuchMethodError) {
                listOfNotNull(potionType.effectType)
            }

        fun expectedAmplifier(
            baseName: String,
            isStrong: Boolean,
        ): Int = if (isStrong) 1 else 0

        fun assertAdjusted(
            item: ItemStack,
            baseName: String,
            isStrong: Boolean,
            potion: XPotion,
            expectedTicks: Int,
        ) {
            val meta = item.itemMeta as PotionMeta
            val potionType =
                resolveBasePotionType(baseName, potion)
                    ?: error("Potion type missing for $baseName")
            val expectedTypes = expectedEffectTypes(potionType)
            val expectedAmp = expectedAmplifier(baseName, isStrong)

            meta.customEffects.shouldHaveSize(expectedTypes.size)
            expectedTypes.forEach { effectType ->
                val effect = meta.customEffects.firstOrNull { it.type == effectType }
                effect.shouldNotBe(null)
                effect!!.duration.shouldBeExactly(expectedTicks)
                if (baseName == "WEAKNESS") {
                    effect.amplifier.shouldBeLessThanOrEqual(0)
                } else {
                    effect.amplifier.shouldBeExactly(expectedAmp)
                }
            }

            val baseSnapshot = snapshotBase(meta)
            baseSnapshot.baseType.shouldBe(PotionType.WATER)
            baseSnapshot.isUpgraded.shouldBeFalse()
            baseSnapshot.isExtended.shouldBeFalse()
        }

        fun assertUnchanged(
            item: ItemStack,
            originalBase: PotionBaseSnapshot,
        ) {
            val meta = item.itemMeta as PotionMeta
            meta.customEffects.shouldHaveSize(0)
            val newBase = snapshotBase(meta)
            newBase.baseType.shouldBe(originalBase.baseType)
            newBase.isUpgraded.shouldBe(originalBase.isUpgraded)
            newBase.isExtended.shouldBe(originalBase.isExtended)
        }

        fun callConsume(
            item: ItemStack,
            consumer: Player = player,
        ): ItemStack {
            val ctor =
                PlayerItemConsumeEvent::class.java.constructors.firstOrNull { constructor ->
                    val params = constructor.parameterTypes
                    params.size == 3 &&
                        Player::class.java.isAssignableFrom(params[0]) &&
                        ItemStack::class.java.isAssignableFrom(params[1]) &&
                        EquipmentSlot::class.java.isAssignableFrom(params[2])
                }
            val event =
                if (ctor != null) {
                    ctor.newInstance(consumer, item, EquipmentSlot.HAND) as PlayerItemConsumeEvent
                } else {
                    PlayerItemConsumeEvent(consumer, item)
                }
            Bukkit.getPluginManager().callEvent(event)
            return event.item
        }

        fun callThrow(
            item: ItemStack,
            offHand: Boolean = false,
        ): ItemStack {
            useProjectileItem(player, item.type, offHand) { it.itemMeta = item.itemMeta }
            val potion = nativeTestProjectiles(player).filterIsInstance<ThrownPotion>().single()
            return try {
                val held = if (offHand) player.inventory.itemInOffHand else player.inventory.itemInMainHand
                held.isSimilar(item).shouldBeTrue()
                potion.item
            } finally {
                potion.remove()
            }
        }

        fun callDispense(item: ItemStack): ItemStack {
            val block =
                player.world.getBlockAt(
                    player.location.blockX,
                    player.location.blockY,
                    player.location.blockZ,
                )
            val event = BlockDispenseEvent(block, item, Vector(0, 0, 0))
            Bukkit.getPluginManager().callEvent(event)
            return event.item
        }

        fun assertAdjustedOrUnchanged(
            adjusted: ItemStack,
            potionCase: PotionCase,
            originalBase: PotionBaseSnapshot,
            splash: Boolean,
        ) {
            val expectedTicks = if (splash) potionCase.splashTicks else potionCase.drinkableTicks
            val adjustedDebugName =
                debugName(
                    potionCase.baseName,
                    potionCase.isStrong,
                    potionCase.isExtended,
                )
            if (excludedPotionTypes.contains(adjustedDebugName)) {
                assertUnchanged(adjusted, originalBase)
            } else {
                assertAdjusted(
                    adjusted,
                    potionCase.baseName,
                    potionCase.isStrong,
                    potionCase.potion,
                    expectedTicks,
                )
            }
        }

        fun findSamplePotionCase(): PotionCase =
            loadPotionCases().firstOrNull()
                ?: error("No configured potions available for this server version.")

        fun snapshotSectionValues(section: ConfigurationSection?): Map<String, Any?> =
            section?.getKeys(false)?.associateWith { key -> section.get(key) }
                ?: emptyMap()

        fun snapshotModesets(section: ConfigurationSection?): Map<String, List<String>> =
            section?.getKeys(false)?.associateWith { key ->
                ocm.config.getStringList("modesets.$key")
            } ?: emptyMap()

        suspend fun TestScope.withConfig(block: suspend TestScope.() -> Unit) {
            val enabled = ocm.config.getBoolean("old-potion-effects.enabled")
            val strengthSection = ocm.config.getConfigurationSection("old-potion-effects.strength")
            val weaknessSection = ocm.config.getConfigurationSection("old-potion-effects.weakness")
            val drinkSection = ocm.config.getConfigurationSection("old-potion-effects.potion-durations.drinkable")
            val splashSection = ocm.config.getConfigurationSection("old-potion-effects.potion-durations.splash")
            val alwaysEnabledModules = ocm.config.getStringList("always_enabled_modules")
            val disabledModules = ocm.config.getStringList("disabled_modules")
            val modesetSection = ocm.config.getConfigurationSection("modesets")

            val strengthSnapshot =
                strengthSection?.getValues(false)
                    ?: emptyMap<String, Any>()
            val weaknessSnapshot =
                weaknessSection?.getValues(false)
                    ?: emptyMap<String, Any>()
            val drinkSnapshot = snapshotSectionValues(drinkSection)
            val splashSnapshot = snapshotSectionValues(splashSection)
            val modesetSnapshot = snapshotModesets(modesetSection)

            try {
                block()
            } finally {
                ocm.config.set("old-potion-effects.enabled", enabled)
                strengthSnapshot.forEach { (key, value) ->
                    ocm.config.set("old-potion-effects.strength.$key", value)
                }
                weaknessSnapshot.forEach { (key, value) ->
                    ocm.config.set("old-potion-effects.weakness.$key", value)
                }
                drinkSnapshot.forEach { (key, value) ->
                    ocm.config.set("old-potion-effects.potion-durations.drinkable.$key", value)
                }
                splashSnapshot.forEach { (key, value) ->
                    ocm.config.set("old-potion-effects.potion-durations.splash.$key", value)
                }
                ocm.config.set("always_enabled_modules", alwaysEnabledModules)
                ocm.config.set("disabled_modules", disabledModules)
                modesetSnapshot.forEach { (key, list) ->
                    ocm.config.set("modesets.$key", list)
                }
                modesetSection
                    ?.getKeys(false)
                    ?.filterNot { modesetSnapshot.containsKey(it) }
                    ?.forEach { key -> ocm.config.set("modesets.$key", null) }
                ocm.saveConfig()
                Config.reload()
            }
        }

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

        fun <T> runSyncResult(action: () -> T): T =
            if (Bukkit.isPrimaryThread()) {
                action()
            } else {
                Bukkit.getScheduler().callSyncMethod(testPlugin, Callable { action() }).get()
            }

        fun entityPotionEffectEventClass(): Class<*>? =
            try {
                Class.forName("org.bukkit.event.entity.EntityPotionEffectEvent")
            } catch (_: ClassNotFoundException) {
                null
            }

        fun createWeaknessPotionEffectEvent(entity: LivingEntity): Event? {
            val eventClass = entityPotionEffectEventClass() ?: return null
            val weakness = XPotion.WEAKNESS.get() ?: error("Weakness potion missing")
            val newEffect = PotionEffect(weakness, 200, 0)
            val constructor =
                eventClass.constructors.firstOrNull { constructor ->
                    constructor.parameterTypes.any { LivingEntity::class.java.isAssignableFrom(it) } &&
                        constructor.parameterTypes.count { it == PotionEffect::class.java } == 2
                } ?: error("Unable to resolve EntityPotionEffectEvent constructor")

            var potionEffectParameter = 0
            val arguments =
                constructor.parameterTypes
                    .map { parameterType ->
                        when {
                            LivingEntity::class.java.isAssignableFrom(parameterType) -> {
                                entity
                            }

                            Entity::class.java.isAssignableFrom(parameterType) -> {
                                entity
                            }

                            parameterType == PotionEffect::class.java -> {
                                potionEffectParameter += 1
                                if (potionEffectParameter == 1) null else newEffect
                            }

                            parameterType == java.lang.Boolean.TYPE -> {
                                true
                            }

                            parameterType.isEnum && parameterType.simpleName == "Cause" -> {
                                parameterType.enumConstants.firstOrNull { (it as Enum<*>).name == "COMMAND" }
                                    ?: parameterType.enumConstants.first()
                            }

                            parameterType.isEnum && parameterType.simpleName == "Action" -> {
                                parameterType.enumConstants.firstOrNull { (it as Enum<*>).name == "ADDED" }
                                    ?: parameterType.enumConstants.first()
                            }

                            else -> {
                                error("Unsupported EntityPotionEffectEvent parameter: ${parameterType.name}")
                            }
                        }
                    }.toTypedArray()

            return constructor.newInstance(*arguments) as Event
        }

        fun invokePotionEffectHandler(event: Event): Throwable? {
            val method =
                ModuleOldPotionEffects::class.java.getDeclaredMethod(
                    "handleEntityPotionEffectEvent",
                    Event::class.java,
                )
            method.isAccessible = true
            return try {
                method.invoke(module, event)
                null
            } catch (exception: InvocationTargetException) {
                exception.targetException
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
                val playerData = getPlayerData(player.uniqueId)
                playerData.setModesetForWorld(player.world.uid, "old")
                setPlayerData(player.uniqueId, playerData)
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
                val playerData = getPlayerData(player.uniqueId)
                playerData.setModesetForWorld(player.world.uid, "old")
                setPlayerData(player.uniqueId, playerData)
            }
        }

        test("fractional seconds retain exact drinkable and splash ticks") {
            val potionCase = loadPotionCases().first { it.key == "strong_regeneration" }
            withConfig {
                ocm.config.set("old-potion-effects.potion-durations.drinkable.strong_regeneration", 22.5)
                ocm.config.set("old-potion-effects.potion-durations.splash.strong_regeneration", 16.9)
                module.reload()
                val drink = callConsume(createPotionItem(Material.POTION, potionCase))
                assertAdjusted(drink, potionCase.baseName, true, potionCase.potion, 450)
                val splash = callThrow(createPotionItem(Material.SPLASH_POTION, potionCase))
                assertAdjusted(splash, potionCase.baseName, true, potionCase.potion, 338)
                // Integer configuration remains compatible and nearest-tick rounding is explicit.
                ocm.config.set("old-potion-effects.potion-durations.drinkable.strong_regeneration", 23)
                ocm.config.set("old-potion-effects.potion-durations.splash.strong_regeneration", 16.925)
                module.reload()
                val integerDrink = callConsume(createPotionItem(Material.POTION, potionCase))
                assertAdjusted(integerDrink, potionCase.baseName, true, potionCase.potion, 460)
                val roundedSplash = callThrow(createPotionItem(Material.SPLASH_POTION, potionCase))
                assertAdjusted(roundedSplash, potionCase.baseName, true, potionCase.potion, 339)
            }
        }

        context("Drinkable potions") {
            test("configured drinkable potions are adjusted when duration is loaded") {
                val cases = loadPotionCases()
                cases.isNotEmpty().shouldBeTrue()
                cases.forEach { potionCase ->
                    val item = createPotionItem(Material.POTION, potionCase)
                    val meta = item.itemMeta as PotionMeta
                    val originalBase = snapshotBase(meta)
                    val adjusted = callConsume(item)
                    assertAdjustedOrUnchanged(adjusted, potionCase, originalBase, splash = false)
                }
            }
        }

        context("Weakness neutralisation") {
            test("weakness potion does not reduce attack damage") {
                val weaknessCase =
                    loadPotionCases().firstOrNull { it.baseName == "WEAKNESS" }
                        ?: return@test
                val item = createPotionItem(Material.POTION, weaknessCase)
                val adjusted = callConsume(item)
                val meta = adjusted.itemMeta as PotionMeta
                val effect =
                    meta.customEffects.firstOrNull { it.type == PotionEffectType.WEAKNESS }
                        ?: error("Weakness effect missing from potion meta")

                val attackAttribute =
                    XAttribute.ATTACK_DAMAGE.get()
                        ?: error("Attack damage attribute not available")
                var baseDamage = 0.0
                runSync {
                    player.inventory.setItemInMainHand(ItemStack(Material.AIR))
                    player.activePotionEffects.forEach { player.removePotionEffect(it.type) }
                    baseDamage = player.getAttribute(attackAttribute)?.value
                        ?: error("Attack damage attribute missing on player")
                    player.addPotionEffect(effect, true)
                }
                val ageAtEffect = player.ticksLived
                awaitCondition(testPlugin, "A native player tick with Weakness") { player.ticksLived > ageAtEffect }
                var afterDamage = 0.0
                runSync {
                    player.hasPotionEffect(PotionEffectType.WEAKNESS).shouldBeTrue()
                    afterDamage = player.getAttribute(attackAttribute)?.value
                        ?: error("Attack damage attribute missing on player")
                }
                afterDamage.shouldBe(baseDamage.plusOrMinus(0.0001))
            }

            test("direct weakness effect does not reduce attack damage") {
                val attackAttribute =
                    XAttribute.ATTACK_DAMAGE.get()
                        ?: error("Attack damage attribute not available")
                var baseDamage = 0.0
                runSync {
                    player.inventory.setItemInMainHand(ItemStack(Material.AIR))
                    player.activePotionEffects.forEach { player.removePotionEffect(it.type) }
                    baseDamage = player.getAttribute(attackAttribute)?.value
                        ?: error("Attack damage attribute missing on player")
                    player.addPotionEffect(PotionEffect(PotionEffectType.WEAKNESS, 200, -1), true)
                }
                val ageAtEffect = player.ticksLived
                awaitCondition(testPlugin, "A native player tick with Weakness") { player.ticksLived > ageAtEffect }
                var afterDamage = 0.0
                runSync {
                    player.hasPotionEffect(PotionEffectType.WEAKNESS).shouldBeTrue()
                    afterDamage = player.getAttribute(attackAttribute)?.value
                        ?: error("Attack damage attribute missing on player")
                }
                afterDamage.shouldBe(baseDamage.plusOrMinus(0.0001))
            }

            test("active weakness follows the stored modeset across a round trip") {
                runSync {
                    val origin = player.location
                    val destination = Location(checkNotNull(Bukkit.getWorld("world_nether")), 0.0, 100.0, 0.0)
                    val destinationWorld = checkNotNull(destination.world)
                    // Paper 1.12 replaces the native player on world transfer. Keep the shared combat
                    // fixture on its original handle so the legacy tick task continues to tick it.
                    val fakeTraveller = FakePlayer(testPlugin)
                    fakeTraveller.spawn(origin)
                    try {
                        var traveller = fakeTraveller.requireBukkitPlayer()
                        val playerData = getPlayerData(traveller.uniqueId)
                        playerData.setModesetForWorld(checkNotNull(origin.world).uid, "old")
                        playerData.setModesetForWorld(destinationWorld.uid, "new")
                        setPlayerData(traveller.uniqueId, playerData)

                        val weakness = checkNotNull(XPotion.WEAKNESS.get())
                        val weaknessCase = loadPotionCases().first { it.baseName == "WEAKNESS" }
                        val adjusted = callConsume(createPotionItem(Material.POTION, weaknessCase), traveller)
                        val effect = (adjusted.itemMeta as PotionMeta).customEffects.single { it.type == weakness }
                        val attackDamage = checkNotNull(XAttribute.ATTACK_DAMAGE.get())
                        val attribute = checkNotNull(traveller.getAttribute(attackDamage))
                        attribute.baseValue = 10.0
                        val baseline = attribute.value
                        traveller.addPotionEffect(effect).shouldBeTrue()
                        attribute.value shouldBe (baseline plusOrMinus 0.0001)

                        fakeTraveller.teleport(destination).shouldBeTrue()
                        traveller = fakeTraveller.requireBukkitPlayer()
                        traveller.world shouldBe destinationWorld
                        module.isEnabled(traveller).shouldBeFalse()
                        traveller.hasPotionEffect(weakness).shouldBeTrue()
                        val nativeDamage = if (effect.amplifier < 0) baseline else baseline - 4.0
                        val destinationDamage = checkNotNull(traveller.getAttribute(attackDamage)).value
                        destinationDamage shouldBe (nativeDamage plusOrMinus 0.0001)

                        fakeTraveller.teleport(origin).shouldBeTrue()
                        traveller = fakeTraveller.requireBukkitPlayer()
                        traveller.world shouldBe origin.world
                        module.isEnabled(traveller).shouldBeTrue()
                        traveller.hasPotionEffect(weakness).shouldBeTrue()
                        val returnedDamage = checkNotNull(traveller.getAttribute(attackDamage)).value
                        returnedDamage shouldBe (baseline plusOrMinus 0.0001)
                    } finally {
                        fakeTraveller.removePlayer()
                    }
                }
            }

            test("offline player weakness potion effect event does not fail compensation") {
                val thrown =
                    runSyncResult {
                        val world = checkNotNull(Bukkit.getServer().getWorld("world"))
                        val offlineFake = FakePlayer(testPlugin)
                        try {
                            offlineFake.spawn(Location(world, 0.0, 100.0, 0.0))
                            val offlinePlayer = checkNotNull(Bukkit.getPlayer(offlineFake.uuid))
                            val playerData = getPlayerData(offlinePlayer.uniqueId)
                            playerData.setModesetForWorld(world.uid, "old")
                            setPlayerData(offlinePlayer.uniqueId, playerData)

                            offlineFake.removePlayer()
                            module.reload()

                            val event = createWeaknessPotionEffectEvent(offlinePlayer)
                            if (event == null) {
                                null
                            } else {
                                invokePotionEffectHandler(event)
                            }
                        } finally {
                            if (Bukkit.getPlayer(offlineFake.uuid) != null) {
                                offlineFake.removePlayer()
                            }
                        }
                    }

                thrown shouldBe null
            }
        }

        context("Weakness damage event diagnostic") {
            test("vanilla damage event for weakness + low damage + no-damage window") {
                lateinit var attacker: Player
                lateinit var victim: LivingEntity
                var attackerFake: FakePlayer? = null
                val events = mutableListOf<EntityDamageByEntityEvent>()

                val listener =
                    object : Listener {
                        @EventHandler
                        fun onDamage(event: EntityDamageByEntityEvent) {
                            if (event.entity.uniqueId == victim.uniqueId &&
                                event.damager.uniqueId == attacker.uniqueId
                            ) {
                                events.add(event)
                            }
                        }
                    }

                try {
                    runSync {
                        val world = checkNotNull(Bukkit.getServer().getWorld("world"))
                        val attackerLocation =
                            Location(world, 0.0, 100.0, 0.0).apply {
                                yaw = 0f
                                pitch = 0f
                            }
                        val victimLocation = Location(world, 1.2, 100.0, 0.0)

                        attackerFake = FakePlayer(testPlugin)
                        attackerFake!!.spawn(attackerLocation)
                        attacker = checkNotNull(Bukkit.getPlayer(attackerFake!!.uuid))
                        attacker.isOp = true
                        attacker.inventory.clear()
                        attacker.activePotionEffects.forEach { attacker.removePotionEffect(it.type) }
                        attacker.gameMode = GameMode.SURVIVAL

                        val attackerData = getPlayerData(attacker.uniqueId)
                        attackerData.setModesetForWorld(attacker.world.uid, "old")
                        setPlayerData(attacker.uniqueId, attackerData)

                        victim = world.spawn(victimLocation, org.bukkit.entity.Cow::class.java)
                        victim.maximumNoDamageTicks = 20
                        victim.noDamageTicks = 0
                        victim.isInvulnerable = false
                        victim.health = victim.maxHealth

                        Bukkit.getPluginManager().registerEvents(listener, testPlugin)
                    }

                    fun attackDamage(): Double {
                        val attribute =
                            XAttribute.ATTACK_DAMAGE.get()
                                ?: error("Attack damage attribute not available")
                        return attacker.getAttribute(attribute)?.value ?: 0.0
                    }

                    fun prepareWeapon(item: ItemStack) {
                        val meta = item.itemMeta ?: return

                        @Suppress("DEPRECATION") // Deprecated constructor kept for older server compatibility in tests.
                        val speedModifier =
                            createAttributeModifier(
                                name = "speed",
                                amount = 1000.0,
                                operation = AttributeModifier.Operation.ADD_NUMBER,
                                slot = EquipmentSlot.HAND,
                            )
                        val attackSpeedAttribute = XAttribute.ATTACK_SPEED.get() ?: return
                        addAttributeModifierCompat(meta, attackSpeedAttribute, speedModifier)
                        item.itemMeta = meta
                    }

                    fun applyAttackDamageModifiers(item: ItemStack) {
                        val attackDamageAttribute = XAttribute.ATTACK_DAMAGE.get() ?: return
                        val attackAttribute = attacker.getAttribute(attackDamageAttribute) ?: return
                        val modifiers =
                            getDefaultAttributeModifiersCompat(
                                item,
                                EquipmentSlot.HAND,
                                attackDamageAttribute,
                            )
                        modifiers.forEach { modifier ->
                            attackAttribute.removeModifier(modifier)
                            attackAttribute.addModifier(modifier)
                        }
                    }

                    fun record(
                        label: String,
                        expectedDamage: Double,
                        action: () -> Unit,
                    ): Boolean {
                        val before = events.size
                        runSync { action() }
                        val fired = events.size > before
                        testPlugin.logger.info(
                            "Weakness diagnostic [$label] fired=$fired " +
                                "noDamageTicks=${victim.noDamageTicks} lastDamage=${victim.lastDamage} " +
                                "eventType=${events.lastOrNull()?.javaClass?.simpleName} " +
                                "cause=${events.lastOrNull()?.cause} " +
                                "eventDamage=${events.lastOrNull()?.damage} " +
                                "finalDamage=${events.lastOrNull()?.finalDamage} " +
                                "damagerType=${events.lastOrNull()?.damager?.javaClass?.simpleName} " +
                                "damagerId=${events.lastOrNull()?.damager?.uniqueId} " +
                                "inputDamage=$expectedDamage",
                        )
                        return fired
                    }

                    runSync {
                        val weapon = ItemStack(Material.DIAMOND_SWORD)
                        prepareWeapon(weapon)
                        attacker.inventory.setItemInMainHand(weapon)
                        applyAttackDamageModifiers(weapon)
                        attacker.updateInventory()
                        attacker.isInvulnerable = false
                        attacker.health = attacker.maxHealth
                        victim.noDamageTicks = 0
                        victim.lastDamage = 0.0
                    }
                    awaitAttackRecharge(testPlugin, attacker)
                    val baselineDamage = attackDamage()
                    record("baseline", baselineDamage) {
                        attackCompat(attacker, victim)
                    }

                    runSync {
                        attacker.activePotionEffects.forEach { attacker.removePotionEffect(it.type) }
                        attacker.addPotionEffect(PotionEffect(XPotion.WEAKNESS.get()!!, 200, 0))
                        val lowItem = ItemStack(Material.STONE_SWORD)
                        prepareWeapon(lowItem)
                        attacker.inventory.setItemInMainHand(lowItem)
                        applyAttackDamageModifiers(lowItem)
                        attacker.updateInventory()
                        attacker.isInvulnerable = false
                        attacker.health = attacker.maxHealth
                        victim.noDamageTicks = 0
                        victim.lastDamage = 0.0
                    }
                    awaitAttackRecharge(testPlugin, attacker)
                    val weakDamage = attackDamage()
                    record("weakness-no-invuln", weakDamage) {
                        attackCompat(attacker, victim)
                    }

                    runSync {
                        victim.noDamageTicks = victim.maximumNoDamageTicks
                        victim.lastDamage = 20.0
                    }
                    awaitAttackRecharge(testPlugin, attacker)
                    record("weakness-invuln", weakDamage) {
                        attackCompat(attacker, victim)
                    }
                } finally {
                    HandlerList.unregisterAll(listener)
                    runSync {
                        attackerFake?.removePlayer()
                        victim.remove()
                    }
                }
            }
        }

        context("Splash potions") {
            test("denied block use leaves the held splash potion unchanged") {
                val item = createPotionItem(Material.SPLASH_POTION, findSamplePotionCase())
                player.inventory.setItemInMainHand(item)
                // Legacy Paper passes a live Craft mirror of the held stack to this event.
                val event =
                    PlayerInteractEvent(
                        player,
                        Action.RIGHT_CLICK_BLOCK,
                        player.inventory.itemInMainHand,
                        player.location.block,
                        BlockFace.UP,
                    )
                event.setUseItemInHand(Event.Result.DENY)
                Bukkit.getPluginManager().callEvent(event)
                player.inventory.itemInMainHand
                    .isSimilar(item)
                    .shouldBeTrue()
            }

            test("player throws splash potions with module durations") {
                val cases = loadPotionCases()
                cases.forEach { potionCase ->
                    val item = createPotionItem(Material.SPLASH_POTION, potionCase)
                    val meta = item.itemMeta as PotionMeta
                    val originalBase = snapshotBase(meta)
                    val adjusted = callThrow(item, offHand = true)
                    assertAdjustedOrUnchanged(adjusted, potionCase, originalBase, splash = true)
                }
            }

            test("plugin launch retains its supplied splash potion").config(
                enabledOrReasonIf = {
                    Enabled(
                        Player::class.java.methods.any { it.name == "launchProjectile" && it.parameterCount == 3 } &&
                            ThrownPotion::class.java.methods.any { it.name == "setItem" },
                        "Requires Bukkit projectile initialisation before insertion",
                    )
                },
            ) {
                val item = createPotionItem(Material.SPLASH_POTION, findSamplePotionCase())
                // The initialiser is org.bukkit.util.Consumer or java.util.function.Consumer, depending on the server.
                val launch =
                    Player::class.java.methods.first { it.name == "launchProjectile" && it.parameterCount == 3 }
                val consumer = launch.parameterTypes[2]
                val initialiser =
                    Proxy.newProxyInstance(consumer.classLoader, arrayOf(consumer)) { _, _, arguments ->
                        (arguments.single() as SplashPotion).item = item
                        null
                    }
                val launched = launch.invoke(player, SplashPotion::class.java, null, initialiser) as SplashPotion
                try {
                    launched.isValid.shouldBeTrue()
                    launched.item.isSimilar(item).shouldBeTrue()
                } finally {
                    launched.remove()
                }
            }

            test("dispenser does not mutate splash potions without setItem") {
                val cases = loadPotionCases()
                cases.forEach { potionCase ->
                    val item = createPotionItem(Material.SPLASH_POTION, potionCase)
                    val meta = item.itemMeta as PotionMeta
                    val originalBase = snapshotBase(meta)
                    val adjusted = callDispense(item)
                    assertUnchanged(adjusted, originalBase)
                }
            }
        }

        context("Lingering potions") {
            test("player throws lingering potions with module splash durations") {
                val cases = loadPotionCases()
                cases.forEach { potionCase ->
                    val item = createPotionItem(Material.LINGERING_POTION, potionCase)
                    val meta = item.itemMeta as PotionMeta
                    val originalBase = snapshotBase(meta)
                    val adjusted = callThrow(item)
                    assertAdjustedOrUnchanged(adjusted, potionCase, originalBase, splash = true)
                }
            }

            test("dispenser does not mutate lingering potions without setItem") {
                val cases = loadPotionCases()
                cases.forEach { potionCase ->
                    val item = createPotionItem(Material.LINGERING_POTION, potionCase)
                    val meta = item.itemMeta as PotionMeta
                    val originalBase = snapshotBase(meta)
                    val adjusted = callDispense(item)
                    assertUnchanged(adjusted, originalBase)
                }
            }
        }

        context("Excluded potions") {
            test("excluded potion types are not modified") {
                excludedPotionTypes.forEach { name ->
                    val potionType = runCatching { PotionType.valueOf(name) }.getOrNull() ?: return@forEach
                    val item = ItemStack(Material.POTION)
                    val meta = item.itemMeta as PotionMeta
                    val originalBase =
                        runCatching {
                            try {
                                meta.basePotionType = potionType
                            } catch (e: NoSuchMethodError) {
                                meta.basePotionData = PotionData(potionType, false, false)
                            }
                            snapshotBase(meta)
                        }.getOrElse { return@forEach }
                    item.itemMeta = meta

                    val adjusted = callConsume(item)
                    assertUnchanged(adjusted, originalBase)
                }
            }
        }

        context("Missing config") {
            test("missing potion entry leaves potion unchanged") {
                withConfig {
                    val potionCase = findSamplePotionCase()
                    ocm.config.set("old-potion-effects.potion-durations.drinkable.${potionCase.key}", null)
                    ocm.config.set("old-potion-effects.potion-durations.splash.${potionCase.key}", null)
                    module.reload()

                    val item = createPotionItem(Material.POTION, potionCase)
                    val originalBase = snapshotBase(item.itemMeta as PotionMeta)
                    val adjusted = callConsume(item)
                    assertUnchanged(adjusted, originalBase)
                }
            }
        }

        context("Module disabled") {
            test("disabled via modeset leaves potions unchanged") {
                val potionCase = findSamplePotionCase()
                val playerData = getPlayerData(player.uniqueId)
                playerData.setModesetForWorld(player.world.uid, "new")
                setPlayerData(player.uniqueId, playerData)
                val item = createPotionItem(Material.POTION, potionCase)
                val originalBase = snapshotBase(item.itemMeta as PotionMeta)
                val adjusted = callConsume(item)
                assertUnchanged(adjusted, originalBase)
            }

            test("disabled via config leaves potions unchanged") {
                withConfig {
                    val potionCase = findSamplePotionCase()
                    val disabled =
                        ocm.config
                            .getStringList("disabled_modules")
                            .filterNot { it.equals("old-potion-effects", true) }
                            .toMutableList()
                    disabled.add("old-potion-effects")
                    ocm.config.set("disabled_modules", disabled)
                    ocm.config.set(
                        "always_enabled_modules",
                        ocm.config
                            .getStringList("always_enabled_modules")
                            .filterNot { it.equals("old-potion-effects", true) },
                    )
                    val modesetsSection =
                        ocm.config.getConfigurationSection("modesets")
                            ?: error("Missing 'modesets' section in config")
                    modesetsSection.getKeys(false).forEach { key ->
                        val modules =
                            ocm.config
                                .getStringList("modesets.$key")
                                .filterNot { it.equals("old-potion-effects", true) }
                        ocm.config.set("modesets.$key", modules)
                    }
                    ocm.saveConfig()
                    Config.reload()

                    val item = createPotionItem(Material.POTION, potionCase)
                    val originalBase = snapshotBase(item.itemMeta as PotionMeta)
                    val adjusted = callConsume(item)
                    assertUnchanged(adjusted, originalBase)
                }
            }
        }

        context("Strength and weakness modifiers") {
            test("damage modifiers ignore retained offline player-shaped attackers") {
                withConfig {
                    runSync {
                        ocm.config.set("old-potion-effects.strength.modifier", 2.4)
                        ocm.config.set("old-potion-effects.weakness.modifier", -0.75)
                        module.reload()

                        val world = checkNotNull(Bukkit.getServer().getWorld("world"))
                        val offlineFake = FakePlayer(testPlugin)

                        try {
                            offlineFake.spawn(Location(world, -4.5, 100.0, 0.0))
                            val offlineAttacker = checkNotNull(Bukkit.getPlayer(offlineFake.uuid))
                            val playerData = getPlayerData(offlineAttacker.uniqueId)
                            playerData.setModesetForWorld(world.uid, "old")
                            setPlayerData(offlineAttacker.uniqueId, playerData)
                            offlineAttacker.addPotionEffect(PotionEffect(XPotion.STRENGTH.get()!!, 200, 0), true)
                            offlineAttacker.addPotionEffect(PotionEffect(XPotion.WEAKNESS.get()!!, 200, 0), true)

                            val event =
                                OCMEntityDamageByEntityEvent(
                                    offlineAttacker,
                                    player,
                                    EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                                    4.0,
                                )
                            val originalStrengthModifier = event.strengthModifier
                            val originalWeaknessModifier = event.weaknessModifier

                            offlineFake.removePlayer()
                            offlineAttacker.isOnline shouldBe false

                            val thrown =
                                runCatching {
                                    module.onDamageByEntity(event)
                                }.exceptionOrNull()

                            thrown shouldBe null
                            event.strengthModifier shouldBe (originalStrengthModifier plusOrMinus 0.0001)
                            event.weaknessModifier shouldBe (originalWeaknessModifier plusOrMinus 0.0001)
                        } finally {
                            if (Bukkit.getPlayer(offlineFake.uuid) != null) {
                                offlineFake.removePlayer()
                            }
                        }
                    }
                }
            }

            test("damage modifiers ignore retained offline player-shaped defenders from mob attackers") {
                withConfig {
                    runSync {
                        ocm.config.set("old-potion-effects.strength.modifier", 2.4)
                        module.reload()

                        val world = checkNotNull(Bukkit.getServer().getWorld("world"))
                        val offlineFake = FakePlayer(testPlugin)
                        var zombie: LivingEntity? = null

                        try {
                            offlineFake.spawn(Location(world, 4.5, 100.0, 0.0))
                            val offlineDefender = checkNotNull(Bukkit.getPlayer(offlineFake.uuid))
                            val playerData = getPlayerData(offlineDefender.uniqueId)
                            playerData.setModesetForWorld(world.uid, "old")
                            setPlayerData(offlineDefender.uniqueId, playerData)

                            zombie = world.spawn(Location(world, 0.0, 100.0, 0.0), org.bukkit.entity.Zombie::class.java)
                            zombie.addPotionEffect(PotionEffect(XPotion.STRENGTH.get()!!, 200, 0), true)

                            val event =
                                OCMEntityDamageByEntityEvent(
                                    zombie,
                                    offlineDefender,
                                    EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                                    4.0,
                                )
                            val originalStrengthModifier = event.strengthModifier

                            offlineFake.removePlayer()
                            offlineDefender.isOnline shouldBe false

                            val thrown =
                                runCatching {
                                    module.onDamageByEntity(event)
                                }.exceptionOrNull()

                            thrown shouldBe null
                            event.strengthModifier shouldBe (originalStrengthModifier plusOrMinus 0.0001)
                        } finally {
                            zombie?.remove()
                            if (Bukkit.getPlayer(offlineFake.uuid) != null) {
                                offlineFake.removePlayer()
                            }
                        }
                    }
                }
            }

            test("vanilla strength addend applies when old-potion-effects is disabled") {
                withConfig {
                    val disabled =
                        ocm.config
                            .getStringList("disabled_modules")
                            .filterNot { it.equals("old-potion-effects", true) }
                            .toMutableList()
                    disabled.add("old-potion-effects")
                    ocm.config.set("disabled_modules", disabled)
                    ocm.config.set(
                        "always_enabled_modules",
                        ocm.config
                            .getStringList("always_enabled_modules")
                            .filterNot { it.equals("old-potion-effects", true) },
                    )
                    val modesetsSection =
                        ocm.config.getConfigurationSection("modesets")
                            ?: error("Missing 'modesets' section in config")
                    modesetsSection.getKeys(false).forEach { key ->
                        val modules =
                            ocm.config
                                .getStringList("modesets.$key")
                                .filterNot { it.equals("old-potion-effects", true) }
                        ocm.config.set("modesets.$key", modules)
                    }
                    ocm.saveConfig()
                    Config.reload()

                    val world = checkNotNull(Bukkit.getServer().getWorld("world"))
                    val weapon = ItemStack(Material.DIAMOND_SWORD)

                    fun prepareWeapon(item: ItemStack) {
                        val meta = item.itemMeta ?: return

                        @Suppress("DEPRECATION")
                        val speedModifier =
                            createAttributeModifier(
                                name = "speed",
                                amount = 1000.0,
                                operation = AttributeModifier.Operation.ADD_NUMBER,
                                slot = EquipmentSlot.HAND,
                            )
                        val attackSpeedAttribute = XAttribute.ATTACK_SPEED.get() ?: return
                        addAttributeModifierCompat(meta, attackSpeedAttribute, speedModifier)
                        item.itemMeta = meta
                    }

                    fun applyAttackDamageModifiers(item: ItemStack) {
                        val attackDamageAttribute = XAttribute.ATTACK_DAMAGE.get() ?: return
                        val attackAttribute = player.getAttribute(attackDamageAttribute) ?: return
                        val modifiers =
                            getDefaultAttributeModifiersCompat(
                                item,
                                EquipmentSlot.HAND,
                                attackDamageAttribute,
                            )
                        modifiers.forEach { modifier ->
                            attackAttribute.removeModifier(modifier)
                            attackAttribute.addModifier(modifier)
                        }
                    }

                    suspend fun captureDamage(victim: LivingEntity): Double {
                        val events = mutableListOf<EntityDamageByEntityEvent>()
                        val listener =
                            object : Listener {
                                @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
                                fun onDamage(event: EntityDamageByEntityEvent) {
                                    if (event.damager.uniqueId == player.uniqueId &&
                                        event.entity.uniqueId == victim.uniqueId
                                    ) {
                                        events.add(event)
                                    }
                                }
                            }
                        runSync {
                            Bukkit.getPluginManager().registerEvents(listener, testPlugin)
                        }
                        try {
                            awaitAttackRecharge(testPlugin, player)
                            runSync {
                                attackCompat(player, victim)
                            }
                        } finally {
                            HandlerList.unregisterAll(listener)
                        }
                        val event =
                            events.lastOrNull()
                                ?: error("Expected a damage event for vanilla strength test")
                        return event.damage
                    }

                    prepareWeapon(weapon)
                    runSync {
                        player.inventory.clear()
                        player.activePotionEffects.forEach { player.removePotionEffect(it.type) }
                        player.inventory.setItemInMainHand(weapon)
                        applyAttackDamageModifiers(weapon)
                        player.updateInventory()
                        player.isSprinting = false
                        player.fallDistance = 0f
                        player.velocity = Vector(0.0, 0.0, 0.0)
                        player.isInvulnerable = false
                        player.health = player.maxHealth
                    }

                    val baselineVictim =
                        runSyncResult {
                            world.spawn(Location(world, 1.2, 100.0, 0.0), org.bukkit.entity.Cow::class.java).apply {
                                maximumNoDamageTicks = 20
                                noDamageTicks = 0
                                isInvulnerable = false
                                health = maxHealth
                            }
                        }
                    val baselineDamage = captureDamage(baselineVictim)
                    runSync { baselineVictim.remove() }

                    val strengthVictim =
                        runSyncResult {
                            world.spawn(Location(world, 1.2, 100.0, 0.0), org.bukkit.entity.Cow::class.java).apply {
                                maximumNoDamageTicks = 20
                                noDamageTicks = 0
                                isInvulnerable = false
                                health = maxHealth
                            }
                        }
                    runSync {
                        player.activePotionEffects.forEach { player.removePotionEffect(it.type) }
                        player.addPotionEffect(PotionEffect(XPotion.STRENGTH.get()!!, 200, 1), true)
                    }
                    val strengthDamage = captureDamage(strengthVictim)
                    runSync { strengthVictim.remove() }

                    val delta = strengthDamage - baselineDamage
                    delta.shouldBe(6.0.plusOrMinus(0.0001))
                }
            }

            test("damage modifiers are applied from config") {
                withConfig {
                    val strengthModifier = 2.4
                    val weaknessModifier = -0.75
                    ocm.config.set("old-potion-effects.strength.modifier", strengthModifier)
                    ocm.config.set("old-potion-effects.strength.multiplier", false)
                    ocm.config.set("old-potion-effects.strength.addend", true)
                    ocm.config.set("old-potion-effects.weakness.modifier", weaknessModifier)
                    ocm.config.set("old-potion-effects.weakness.multiplier", true)
                    module.reload()

                    player.addPotionEffect(PotionEffect(XPotion.STRENGTH.get()!!, 200, 0))
                    player.addPotionEffect(PotionEffect(XPotion.WEAKNESS.get()!!, 200, 0))
                    val defender = player

                    val event =
                        OCMEntityDamageByEntityEvent(
                            player,
                            defender,
                            EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                            4.0,
                        )
                    Bukkit.getPluginManager().callEvent(event)

                    event.strengthModifier.shouldBe(strengthModifier)
                    event.isStrengthModifierMultiplier.shouldBeFalse()
                    event.isStrengthModifierAddend.shouldBeTrue()
                    event.weaknessModifier.shouldBe(weaknessModifier)
                    event.isWeaknessModifierMultiplier.shouldBeTrue()
                    event.weaknessLevel.shouldBe(1)
                }
            }

            test("strength addend scales per level for Strength II") {
                withConfig {
                    val strengthModifier = 2.0
                    ocm.config.set("old-potion-effects.strength.modifier", strengthModifier)
                    ocm.config.set("old-potion-effects.strength.multiplier", false)
                    ocm.config.set("old-potion-effects.strength.addend", true)
                    module.reload()

                    val world = checkNotNull(Bukkit.getServer().getWorld("world"))
                    val weapon = ItemStack(Material.DIAMOND_SWORD)

                    fun prepareWeapon(item: ItemStack) {
                        val meta = item.itemMeta ?: return

                        @Suppress("DEPRECATION")
                        val speedModifier =
                            createAttributeModifier(
                                name = "speed",
                                amount = 1000.0,
                                operation = AttributeModifier.Operation.ADD_NUMBER,
                                slot = EquipmentSlot.HAND,
                            )
                        val attackSpeedAttribute = XAttribute.ATTACK_SPEED.get() ?: return
                        addAttributeModifierCompat(meta, attackSpeedAttribute, speedModifier)
                        item.itemMeta = meta
                    }

                    fun applyAttackDamageModifiers(item: ItemStack) {
                        val attackDamageAttribute = XAttribute.ATTACK_DAMAGE.get() ?: return
                        val attackAttribute = player.getAttribute(attackDamageAttribute) ?: return
                        val modifiers =
                            getDefaultAttributeModifiersCompat(
                                item,
                                EquipmentSlot.HAND,
                                attackDamageAttribute,
                            )
                        modifiers.forEach { modifier ->
                            attackAttribute.removeModifier(modifier)
                            attackAttribute.addModifier(modifier)
                        }
                    }

                    suspend fun captureDamage(victim: LivingEntity): Double {
                        val events = mutableListOf<EntityDamageByEntityEvent>()
                        val listener =
                            object : Listener {
                                @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
                                fun onDamage(event: EntityDamageByEntityEvent) {
                                    if (event.damager.uniqueId == player.uniqueId &&
                                        event.entity.uniqueId == victim.uniqueId
                                    ) {
                                        events.add(event)
                                    }
                                }
                            }
                        runSync {
                            Bukkit.getPluginManager().registerEvents(listener, testPlugin)
                        }
                        try {
                            awaitAttackRecharge(testPlugin, player)
                            runSync {
                                attackCompat(player, victim)
                            }
                        } finally {
                            HandlerList.unregisterAll(listener)
                        }
                        val event =
                            events.lastOrNull()
                                ?: error("Expected a damage event for strength addend test")
                        return event.damage
                    }

                    prepareWeapon(weapon)
                    runSync {
                        player.inventory.clear()
                        player.activePotionEffects.forEach { player.removePotionEffect(it.type) }
                        player.inventory.setItemInMainHand(weapon)
                        applyAttackDamageModifiers(weapon)
                        player.updateInventory()
                        player.isSprinting = false
                        player.fallDistance = 0f
                        player.velocity = Vector(0.0, 0.0, 0.0)
                        player.isInvulnerable = false
                        player.health = player.maxHealth
                    }

                    val baselineVictim =
                        runSyncResult {
                            world.spawn(Location(world, 1.2, 100.0, 0.0), org.bukkit.entity.Cow::class.java).apply {
                                maximumNoDamageTicks = 20
                                noDamageTicks = 0
                                isInvulnerable = false
                                health = maxHealth
                            }
                        }
                    val baselineDamage = captureDamage(baselineVictim)
                    runSync { baselineVictim.remove() }

                    val strengthVictim =
                        runSyncResult {
                            world.spawn(Location(world, 1.2, 100.0, 0.0), org.bukkit.entity.Cow::class.java).apply {
                                maximumNoDamageTicks = 20
                                noDamageTicks = 0
                                isInvulnerable = false
                                health = maxHealth
                            }
                        }
                    runSync {
                        player.activePotionEffects.forEach { player.removePotionEffect(it.type) }
                        player.addPotionEffect(PotionEffect(XPotion.STRENGTH.get()!!, 200, 1), true)
                    }
                    val strengthDamage = captureDamage(strengthVictim)
                    runSync { strengthVictim.remove() }

                    val delta = strengthDamage - baselineDamage
                    delta.shouldBe((strengthModifier * 2).plusOrMinus(0.0001))
                }
            }

            test("strength addend scales per level for Strength III") {
                withConfig {
                    val strengthModifier = 2.0
                    ocm.config.set("old-potion-effects.strength.modifier", strengthModifier)
                    ocm.config.set("old-potion-effects.strength.multiplier", false)
                    ocm.config.set("old-potion-effects.strength.addend", true)
                    module.reload()

                    val world = checkNotNull(Bukkit.getServer().getWorld("world"))
                    val weapon = ItemStack(Material.DIAMOND_SWORD)

                    fun prepareWeapon(item: ItemStack) {
                        val meta = item.itemMeta ?: return

                        @Suppress("DEPRECATION")
                        val speedModifier =
                            createAttributeModifier(
                                name = "speed",
                                amount = 1000.0,
                                operation = AttributeModifier.Operation.ADD_NUMBER,
                                slot = EquipmentSlot.HAND,
                            )
                        val attackSpeedAttribute = XAttribute.ATTACK_SPEED.get() ?: return
                        addAttributeModifierCompat(meta, attackSpeedAttribute, speedModifier)
                        item.itemMeta = meta
                    }

                    fun applyAttackDamageModifiers(item: ItemStack) {
                        val attackDamageAttribute = XAttribute.ATTACK_DAMAGE.get() ?: return
                        val attackAttribute = player.getAttribute(attackDamageAttribute) ?: return
                        val modifiers =
                            getDefaultAttributeModifiersCompat(
                                item,
                                EquipmentSlot.HAND,
                                attackDamageAttribute,
                            )
                        modifiers.forEach { modifier ->
                            attackAttribute.removeModifier(modifier)
                            attackAttribute.addModifier(modifier)
                        }
                    }

                    suspend fun captureDamage(victim: LivingEntity): Double {
                        val events = mutableListOf<EntityDamageByEntityEvent>()
                        val listener =
                            object : Listener {
                                @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
                                fun onDamage(event: EntityDamageByEntityEvent) {
                                    if (event.damager.uniqueId == player.uniqueId &&
                                        event.entity.uniqueId == victim.uniqueId
                                    ) {
                                        events.add(event)
                                    }
                                }
                            }
                        runSync {
                            Bukkit.getPluginManager().registerEvents(listener, testPlugin)
                        }
                        try {
                            awaitAttackRecharge(testPlugin, player)
                            runSync {
                                attackCompat(player, victim)
                            }
                        } finally {
                            HandlerList.unregisterAll(listener)
                        }
                        val event =
                            events.lastOrNull()
                                ?: error("Expected a damage event for strength addend test")
                        return event.damage
                    }

                    prepareWeapon(weapon)
                    runSync {
                        player.inventory.clear()
                        player.activePotionEffects.forEach { player.removePotionEffect(it.type) }
                        player.inventory.setItemInMainHand(weapon)
                        applyAttackDamageModifiers(weapon)
                        player.updateInventory()
                        player.isSprinting = false
                        player.fallDistance = 0f
                        player.velocity = Vector(0.0, 0.0, 0.0)
                        player.isInvulnerable = false
                        player.health = player.maxHealth
                    }

                    val baselineVictim =
                        runSyncResult {
                            world.spawn(Location(world, 1.2, 100.0, 0.0), org.bukkit.entity.Cow::class.java).apply {
                                maximumNoDamageTicks = 20
                                noDamageTicks = 0
                                isInvulnerable = false
                                health = maxHealth
                            }
                        }
                    val baselineDamage = captureDamage(baselineVictim)
                    runSync { baselineVictim.remove() }

                    val strengthVictim =
                        runSyncResult {
                            world.spawn(Location(world, 1.2, 100.0, 0.0), org.bukkit.entity.Cow::class.java).apply {
                                maximumNoDamageTicks = 20
                                noDamageTicks = 0
                                isInvulnerable = false
                                health = maxHealth
                            }
                        }
                    runSync {
                        player.activePotionEffects.forEach { player.removePotionEffect(it.type) }
                        player.addPotionEffect(PotionEffect(XPotion.STRENGTH.get()!!, 200, 2), true)
                    }
                    val strengthDamage = captureDamage(strengthVictim)
                    runSync { strengthVictim.remove() }

                    val delta = strengthDamage - baselineDamage
                    delta.shouldBe((strengthModifier * 3).plusOrMinus(0.0001))
                }
            }

            test("strength addend respects configured modifier value") {
                withConfig {
                    val strengthModifier = 4.5
                    ocm.config.set("old-potion-effects.strength.modifier", strengthModifier)
                    ocm.config.set("old-potion-effects.strength.multiplier", false)
                    ocm.config.set("old-potion-effects.strength.addend", true)
                    module.reload()

                    val world = checkNotNull(Bukkit.getServer().getWorld("world"))
                    val weapon = ItemStack(Material.DIAMOND_SWORD)

                    fun prepareWeapon(item: ItemStack) {
                        val meta = item.itemMeta ?: return

                        @Suppress("DEPRECATION")
                        val speedModifier =
                            createAttributeModifier(
                                name = "speed",
                                amount = 1000.0,
                                operation = AttributeModifier.Operation.ADD_NUMBER,
                                slot = EquipmentSlot.HAND,
                            )
                        val attackSpeedAttribute = XAttribute.ATTACK_SPEED.get() ?: return
                        addAttributeModifierCompat(meta, attackSpeedAttribute, speedModifier)
                        item.itemMeta = meta
                    }

                    fun applyAttackDamageModifiers(item: ItemStack) {
                        val attackDamageAttribute = XAttribute.ATTACK_DAMAGE.get() ?: return
                        val attackAttribute = player.getAttribute(attackDamageAttribute) ?: return
                        val modifiers =
                            getDefaultAttributeModifiersCompat(
                                item,
                                EquipmentSlot.HAND,
                                attackDamageAttribute,
                            )
                        modifiers.forEach { modifier ->
                            attackAttribute.removeModifier(modifier)
                            attackAttribute.addModifier(modifier)
                        }
                    }

                    suspend fun captureDamage(victim: LivingEntity): Double {
                        val events = mutableListOf<EntityDamageByEntityEvent>()
                        val listener =
                            object : Listener {
                                @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
                                fun onDamage(event: EntityDamageByEntityEvent) {
                                    if (event.damager.uniqueId == player.uniqueId &&
                                        event.entity.uniqueId == victim.uniqueId
                                    ) {
                                        events.add(event)
                                    }
                                }
                            }
                        runSync {
                            Bukkit.getPluginManager().registerEvents(listener, testPlugin)
                        }
                        try {
                            awaitAttackRecharge(testPlugin, player)
                            runSync {
                                attackCompat(player, victim)
                            }
                        } finally {
                            HandlerList.unregisterAll(listener)
                        }
                        val event =
                            events.lastOrNull()
                                ?: error("Expected a damage event for strength addend test")
                        return event.damage
                    }

                    prepareWeapon(weapon)
                    runSync {
                        player.inventory.clear()
                        player.activePotionEffects.forEach { player.removePotionEffect(it.type) }
                        player.inventory.setItemInMainHand(weapon)
                        applyAttackDamageModifiers(weapon)
                        player.updateInventory()
                        player.isSprinting = false
                        player.fallDistance = 0f
                        player.velocity = Vector(0.0, 0.0, 0.0)
                        player.isInvulnerable = false
                        player.health = player.maxHealth
                    }

                    val baselineVictim =
                        runSyncResult {
                            world.spawn(Location(world, 1.2, 100.0, 0.0), org.bukkit.entity.Cow::class.java).apply {
                                maximumNoDamageTicks = 20
                                noDamageTicks = 0
                                isInvulnerable = false
                                health = maxHealth
                            }
                        }
                    val baselineDamage = captureDamage(baselineVictim)
                    runSync { baselineVictim.remove() }

                    val strengthVictim =
                        runSyncResult {
                            world.spawn(Location(world, 1.2, 100.0, 0.0), org.bukkit.entity.Cow::class.java).apply {
                                maximumNoDamageTicks = 20
                                noDamageTicks = 0
                                isInvulnerable = false
                                health = maxHealth
                            }
                        }
                    runSync {
                        player.activePotionEffects.forEach { player.removePotionEffect(it.type) }
                        player.addPotionEffect(PotionEffect(XPotion.STRENGTH.get()!!, 200, 0), true)
                    }
                    val strengthDamage = captureDamage(strengthVictim)
                    runSync { strengthVictim.remove() }

                    val delta = strengthDamage - baselineDamage
                    delta.shouldBe(strengthModifier.plusOrMinus(0.0001))
                }
            }

            test("strength multiplier scales base damage") {
                withConfig {
                    val strengthModifier = 1.4
                    ocm.config.set("old-potion-effects.strength.modifier", strengthModifier)
                    ocm.config.set("old-potion-effects.strength.multiplier", true)
                    ocm.config.set("old-potion-effects.strength.addend", false)
                    module.reload()

                    val world = checkNotNull(Bukkit.getServer().getWorld("world"))
                    val weapon = ItemStack(Material.DIAMOND_SWORD)

                    fun prepareWeapon(item: ItemStack) {
                        val meta = item.itemMeta ?: return

                        @Suppress("DEPRECATION")
                        val speedModifier =
                            createAttributeModifier(
                                name = "speed",
                                amount = 1000.0,
                                operation = AttributeModifier.Operation.ADD_NUMBER,
                                slot = EquipmentSlot.HAND,
                            )
                        val attackSpeedAttribute = XAttribute.ATTACK_SPEED.get() ?: return
                        addAttributeModifierCompat(meta, attackSpeedAttribute, speedModifier)
                        item.itemMeta = meta
                    }

                    fun applyAttackDamageModifiers(item: ItemStack) {
                        val attackDamageAttribute = XAttribute.ATTACK_DAMAGE.get() ?: return
                        val attackAttribute = player.getAttribute(attackDamageAttribute) ?: return
                        val modifiers =
                            getDefaultAttributeModifiersCompat(
                                item,
                                EquipmentSlot.HAND,
                                attackDamageAttribute,
                            )
                        modifiers.forEach { modifier ->
                            attackAttribute.removeModifier(modifier)
                            attackAttribute.addModifier(modifier)
                        }
                    }

                    suspend fun captureDamage(victim: LivingEntity): Double {
                        val events = mutableListOf<EntityDamageByEntityEvent>()
                        val listener =
                            object : Listener {
                                @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
                                fun onDamage(event: EntityDamageByEntityEvent) {
                                    if (event.damager.uniqueId == player.uniqueId &&
                                        event.entity.uniqueId == victim.uniqueId
                                    ) {
                                        events.add(event)
                                    }
                                }
                            }
                        runSync {
                            Bukkit.getPluginManager().registerEvents(listener, testPlugin)
                        }
                        try {
                            awaitAttackRecharge(testPlugin, player)
                            runSync {
                                attackCompat(player, victim)
                            }
                        } finally {
                            HandlerList.unregisterAll(listener)
                        }
                        val event =
                            events.lastOrNull()
                                ?: error("Expected a damage event for strength multiplier test")
                        return event.damage
                    }

                    prepareWeapon(weapon)
                    runSync {
                        player.inventory.clear()
                        player.activePotionEffects.forEach { player.removePotionEffect(it.type) }
                        player.inventory.setItemInMainHand(weapon)
                        applyAttackDamageModifiers(weapon)
                        player.updateInventory()
                        player.isSprinting = false
                        player.fallDistance = 0f
                        player.velocity = Vector(0.0, 0.0, 0.0)
                        player.isInvulnerable = false
                        player.health = player.maxHealth
                    }

                    val baselineVictim =
                        runSyncResult {
                            world.spawn(Location(world, 1.2, 100.0, 0.0), org.bukkit.entity.Cow::class.java).apply {
                                maximumNoDamageTicks = 20
                                noDamageTicks = 0
                                isInvulnerable = false
                                health = maxHealth
                            }
                        }
                    val baselineDamage = captureDamage(baselineVictim)
                    runSync { baselineVictim.remove() }

                    val strengthVictim =
                        runSyncResult {
                            world.spawn(Location(world, 1.2, 100.0, 0.0), org.bukkit.entity.Cow::class.java).apply {
                                maximumNoDamageTicks = 20
                                noDamageTicks = 0
                                isInvulnerable = false
                                health = maxHealth
                            }
                        }
                    runSync {
                        player.activePotionEffects.forEach { player.removePotionEffect(it.type) }
                        player.addPotionEffect(PotionEffect(XPotion.STRENGTH.get()!!, 200, 1), true)
                    }
                    val strengthDamage = captureDamage(strengthVictim)
                    runSync { strengthVictim.remove() }

                    val ratio = strengthDamage / baselineDamage
                    ratio.shouldBe((strengthModifier * 2).plusOrMinus(0.0001))
                }
            }

            test("weakness II is capped to level one for old modifier logic") {
                withConfig {
                    val weaknessModifier = -0.5
                    ocm.config.set("old-potion-effects.weakness.modifier", weaknessModifier)
                    ocm.config.set("old-potion-effects.weakness.multiplier", false)
                    module.reload()

                    val weakness = XPotion.WEAKNESS.get() ?: error("Weakness potion missing")
                    runSync {
                        player.addPotionEffect(PotionEffect(weakness, 200, 1), true)
                    }

                    val event =
                        OCMEntityDamageByEntityEvent(
                            player,
                            player,
                            EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                            4.0,
                        )
                    Bukkit.getPluginManager().callEvent(event)

                    event.hasWeakness().shouldBeTrue()
                    event.weaknessModifier.shouldBe(weaknessModifier)
                    event.isWeaknessModifierMultiplier.shouldBeFalse()
                    event.weaknessLevel.shouldBe(1)
                }
            }

            test("high amplifier weakness does not distort base damage reconstruction") {
                withConfig {
                    val weakness = XPotion.WEAKNESS.get() ?: error("Weakness potion missing")
                    var baseLevel0 = 0.0
                    var baseLevel67 = 0.0

                    runSync {
                        player.activePotionEffects.forEach { player.removePotionEffect(it.type) }
                        player.addPotionEffect(PotionEffect(weakness, 200, 0), true)
                    }

                    val eventLevel0 =
                        OCMEntityDamageByEntityEvent(
                            player,
                            player,
                            EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                            4.0,
                        )
                    Bukkit.getPluginManager().callEvent(eventLevel0)
                    baseLevel0 = eventLevel0.baseDamage

                    runSync {
                        player.activePotionEffects.forEach { player.removePotionEffect(it.type) }
                        player.addPotionEffect(PotionEffect(weakness, 200, 67), true)
                    }

                    val eventLevel67 =
                        OCMEntityDamageByEntityEvent(
                            player,
                            player,
                            EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                            4.0,
                        )
                    Bukkit.getPluginManager().callEvent(eventLevel67)
                    baseLevel67 = eventLevel67.baseDamage

                    baseLevel67.shouldBe(baseLevel0.plusOrMinus(0.0001))
                }
            }
        }
    })
