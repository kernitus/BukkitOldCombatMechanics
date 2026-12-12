/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.utilities.projectile

import kernitus.plugin.OldCombatMechanics.utilities.reflection.Reflector
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import java.lang.reflect.Field
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap

/** The Paper event carries a Craft mirror of the native stack actually used, including its hand identity. */
internal class NativeLaunchIdentity {
    private val fields = ConcurrentHashMap<Class<*>, Optional<Field>>()

    fun mainHand(
        player: Player,
        used: ItemStack,
    ): Boolean {
        val actual = nativeStack(used) ?: return false
        val main = nativeStack(player.inventory.itemInMainHand) ?: return false
        val off = nativeStack(player.inventory.itemInOffHand)
        return actual === main && actual !== off
    }

    private fun nativeStack(item: ItemStack): Any? =
        try {
            val field =
                fields
                    .computeIfAbsent(item.javaClass) {
                        Optional.ofNullable(Reflector.getField(it, "handle"))
                    }.orElse(null)
            field?.get(item)
        } catch (_: RuntimeException) {
            null
        } catch (_: ReflectiveOperationException) {
            null
        }

    fun nativeDispatch(bow: Boolean): Boolean {
        val items = if (bow) bowItems else throwableItems
        return nativeDispatch { type ->
            type.startsWith(MODERN_ITEM_PACKAGE) && type.substringAfterLast('.') in items
        }
    }

    companion object {
        private const val MODERN_ITEM_PACKAGE = "net.minecraft.world.item."
        private val bowItems = setOf("BowItem", "ItemBow")
        private val splashItems =
            setOf("SplashPotionItem", "ItemSplashPotion", "ThrowablePotionItem", "ItemPotionThrowable")
        private val potionItems = splashItems + setOf("LingeringPotionItem", "ItemLingeringPotion")
        private val throwableItems =
            splashItems +
                setOf(
                    "SnowballItem",
                    "ItemSnowball",
                    "EggItem",
                    "ItemEgg",
                    "EnderpearlItem",
                    "ItemEnderPearl",
                    "ExperienceBottleItem",
                    "ItemExpBottle",
                    "ProjectileItem",
                )

        /** Bukkit's launch event also fires for projectiles launched by plugins. */
        @JvmStatic
        fun nativePotionDispatch(): Boolean =
            nativeDispatch { type ->
                (type.startsWith(MODERN_ITEM_PACKAGE) || type.startsWith("net.minecraft.server.")) &&
                    type.substringAfterLast('.') in potionItems
            }

        private inline fun nativeDispatch(matchesItem: (String) -> Boolean): Boolean {
            // Nested plugin-created events must not inherit a surrounding item's attribution.
            var listenerDepth = 0
            for (frame in Thread.currentThread().stackTrace) {
                val type = frame.className
                if (matchesItem(type)) return listenerDepth == 1
                if (type == "org.bukkit.plugin.RegisteredListener" && frame.methodName == "callEvent") {
                    if (++listenerDepth > 1) return false
                }
            }
            return false
        }
    }
}
