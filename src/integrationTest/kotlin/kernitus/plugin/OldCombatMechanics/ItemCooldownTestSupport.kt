/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics

import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player

internal fun Player.itemCooldownTicks(material: Material): Int =
    try {
        getCooldown(material)
    } catch (_: NoSuchMethodError) {
        LegacyItemCooldown(this, material).remainingTicks()
    }

internal fun Player.writeItemCooldownForTest(
    material: Material,
    ticks: Int,
) {
    try {
        setCooldown(material, ticks)
    } catch (_: NoSuchMethodError) {
        LegacyItemCooldown(this, material).write(ticks)
    }
}

/** Paper 1.9 exposes the cooldown tracker entries before Bukkit exposes their durations. */
private class LegacyItemCooldown(
    player: Player,
    material: Material,
) {
    private val handle = player.javaClass.getMethod("getHandle").invoke(player)
    private val getter =
        handle.javaClass.methods.single { it.parameterCount == 0 && it.returnType.simpleName == "ItemCooldown" }
    private val trackerType = getter.returnType
    private val tracker = getter.invoke(handle)
    private val craftPackage =
        Bukkit
            .getServer()
            .javaClass.`package`.name
    private val itemGetter =
        Class.forName("$craftPackage.util.CraftMagicNumbers").getMethod("getItem", Material::class.java)
    private val item = checkNotNull(itemGetter.invoke(null, material))

    fun remainingTicks(): Int {
        val entries = trackerType.getDeclaredField("a").apply { isAccessible = true }.get(tracker) as Map<*, *>
        val entry = entries[item] ?: return 0
        val endTick =
            entry.javaClass
                .getDeclaredField("b")
                .apply { isAccessible = true }
                .getInt(entry)
        val currentTick = trackerType.getDeclaredField("b").apply { isAccessible = true }.getInt(tracker)
        return (endTick - currentTick).coerceAtLeast(0)
    }

    fun write(ticks: Int) {
        trackerType.getMethod("a", itemGetter.returnType, Int::class.javaPrimitiveType).invoke(tracker, item, ticks)
    }
}
