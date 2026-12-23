/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics

import kernitus.plugin.OldCombatMechanics.utilities.damage.DamageUtils
import kernitus.plugin.OldCombatMechanics.utilities.reflection.Reflector
import kernitus.plugin.OldCombatMechanics.utilities.reflection.VersionCompatUtils
import kotlinx.coroutines.withTimeout
import org.bukkit.entity.Player
import org.bukkit.plugin.java.JavaPlugin

private val hasPublicCooldown = Reflector.getMethod(Player::class.java, "getAttackCooldown", 0) != null

internal suspend fun awaitAttackRecharge(
    plugin: JavaPlugin,
    attacker: Player,
    ageBeforeEquip: Int = attacker.ticksLived,
) {
    fun nativeStrength() =
        if (hasPublicCooldown) attacker.attackCooldown else VersionCompatUtils.getAttackCooldown(attacker)

    withTimeout(10_000) {
        // The native player must process the held item. On older Paper, OCM also needs a fresh sample.
        while (attacker.ticksLived == ageBeforeEquip ||
            nativeStrength() < 1f ||
            DamageUtils.getAttackCooldown.apply(attacker) < 1f
        ) {
            awaitServerTicks(plugin)
        }
    }
}
