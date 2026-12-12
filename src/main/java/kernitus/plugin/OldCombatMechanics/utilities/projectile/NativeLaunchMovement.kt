/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.utilities.projectile

import kernitus.plugin.OldCombatMechanics.OCMMain
import kernitus.plugin.OldCombatMechanics.utilities.reflection.Reflector
import org.bukkit.entity.Player
import org.bukkit.util.Vector
import java.lang.reflect.Field
import java.lang.reflect.Method

/** Reads the same movement and world switch used by native shootFromRotation, without writing either. */
internal class NativeLaunchMovement(
    private val plugin: OCMMain,
) {
    private data class Access(
        val handle: Method,
        val movement: Method?,
        val axes: List<Field>,
        val worldHandle: Method,
        val config: Method,
        val misc: Field,
        val disabled: Field,
    )

    @Volatile
    private var access: Access? = null

    @Volatile
    private var unavailable = false

    fun inherited(player: Player): Vector? {
        if (unavailable) return null
        return try {
            val a = access ?: inspect(player).also { access = it }
            val nativeWorld = a.worldHandle.invoke(player.world)
            if (a.disabled.getBoolean(a.misc.get(a.config.invoke(nativeWorld)))) return Vector()
            // Before getKnownMovement, shootFromRotation used the same delta as Bukkit.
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

    private fun fail(failure: Exception): Vector? {
        unavailable = true
        plugin.logger.warning(
            "Native projectile movement is unavailable; preserving native launch velocity: ${failure.message}",
        )
        return null
    }

    private fun inspect(player: Player): Access {
        val handle = checkNotNull(Reflector.getMethod(player.javaClass, "getHandle", 0))
        val type = handle.invoke(player).javaClass
        val movement = Reflector.getMethod(type, "getKnownMovement", 0)
        val axes =
            movement
                ?.returnType
                ?.let { vector ->
                    listOf("x", "y", "z").map { vector.getField(it) }
                }.orEmpty()
        val worldHandle = checkNotNull(Reflector.getMethod(player.world.javaClass, "getHandle", 0))
        val config = checkNotNull(Reflector.getMethod(worldHandle.invoke(player.world).javaClass, "paperConfig", 0))
        val misc = config.returnType.getField("misc")
        val disabled = misc.type.getField("disableRelativeProjectileVelocity")
        return Access(handle, movement, axes, worldHandle, config, misc, disabled)
    }
}
