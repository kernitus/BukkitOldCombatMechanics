/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.utilities.projectile

import kernitus.plugin.OldCombatMechanics.OCMMain
import kernitus.plugin.OldCombatMechanics.utilities.PaperPlatform
import kernitus.plugin.OldCombatMechanics.utilities.reflection.Reflector
import org.bukkit.entity.Player
import org.bukkit.util.Vector
import java.lang.reflect.Field
import java.lang.reflect.Method

/** Reads the same movement and world switch used by native shootFromRotation, without writing either. */
internal class NativeLaunchMovement(
    private val plugin: OCMMain,
) {
    /** Paper's per-world misc.disableRelativeProjectileVelocity setting. */
    private data class WorldSwitch(
        val worldHandle: Method,
        val config: Method,
        val misc: Field,
        val disabled: Field,
    )

    private data class Access(
        val handle: Method,
        val movement: Method?,
        val axes: List<Field>,
        val worldSwitch: WorldSwitch?,
    )

    @Volatile
    private var access: Access? = null

    @Volatile
    private var unavailable = false

    fun inherited(player: Player): Vector? {
        if (unavailable) return null
        return try {
            val a = access ?: inspect(player).also { access = it }
            val switch = a.worldSwitch
            if (switch != null) {
                val config = switch.config.invoke(switch.worldHandle.invoke(player.world))
                if (switch.disabled.getBoolean(switch.misc.get(config))) return Vector()
            }
            // Before Minecraft 1.21, shootFromRotation used the same delta as Bukkit.
            val velocity =
                if (a.movement == null) {
                    player.velocity
                } else {
                    val movement = a.movement.invoke(a.handle.invoke(player))
                    Vector(a.axes[0].getDouble(movement), a.axes[1].getDouble(movement), a.axes[2].getDouble(movement))
                }
            if (velocity.x.isNaN() || velocity.y.isNaN() || velocity.z.isNaN()) return Vector()
            if (player.isOnGround) velocity.y = 0.0
            velocity
        } catch (failure: ReflectiveOperationException) {
            fail(failure)
        } catch (failure: IllegalStateException) {
            fail(failure)
        }
    }

    private class MovementUnreadable : IllegalStateException()

    private fun fail(failure: Exception): Vector? {
        unavailable = true
        plugin.logger.warning(
            if (failure is MovementUnreadable) {
                "Projectile launches keep their native velocity because the shooter's movement cannot be read on this server."
            } else {
                "Native projectile movement is unavailable; preserving native launch velocity: ${failure.message}"
            },
        )
        return null
    }

    private fun inspect(player: Player): Access {
        val handle = checkNotNull(Reflector.getMethod(player.javaClass, "getHandle", 0))
        val movement = Reflector.getMethod(handle.invoke(player).javaClass, "getKnownMovement", 0)
        // From Minecraft 1.21, native launches inherit the client's known movement, which Bukkit velocity omits.
        if (movement == null && Reflector.versionIsNewerOrEqualTo(1, 21, 0)) throw MovementUnreadable()
        val axes =
            movement
                ?.returnType
                ?.let { vector ->
                    listOf("x", "y", "z").map { vector.getField(it) }
                }.orEmpty()
        return Access(handle, movement, axes, worldSwitch(player))
    }

    private fun worldSwitch(player: Player): WorldSwitch? {
        val worldHandle = checkNotNull(Reflector.getMethod(player.world.javaClass, "getHandle", 0))
        val config = Reflector.getMethod(worldHandle.invoke(player.world).javaClass, "paperConfig", 0)
        // The switch exists only on Paper, so without Paper native launches always inherit movement.
        if (config == null && !PaperPlatform.isAvailable(plugin.server.javaClass.classLoader)) return null
        checkNotNull(config) { "this Paper build has no paperConfig() world method" }
        val misc = config.returnType.getField("misc")
        val disabled = misc.type.getField("disableRelativeProjectileVelocity")
        return WorldSwitch(worldHandle, config, misc, disabled)
    }
}
