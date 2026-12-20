/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.utilities.projectile

import kernitus.plugin.OldCombatMechanics.OCMMain
import kernitus.plugin.OldCombatMechanics.module.ModuleOldPotionThrowing
import kernitus.plugin.OldCombatMechanics.module.ModuleOldProjectileTrajectory
import kernitus.plugin.OldCombatMechanics.module.ModuleProjectileShootOffset
import kernitus.plugin.OldCombatMechanics.module.ModuleRelativeProjectileVelocity
import kernitus.plugin.OldCombatMechanics.utilities.RegionTasks
import kernitus.plugin.OldCombatMechanics.utilities.reflection.Reflector
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.entity.AbstractArrow
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.entity.Projectile
import org.bukkit.event.Cancellable
import org.bukkit.event.Event
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityShootBowEvent
import org.bukkit.event.player.PlayerEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.util.Vector
import java.util.Collections
import java.util.Random
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

private const val BOW_BOOST_FLIGHT_TICKS = 4

// A vanilla bow's use duration, from which Bukkit counts its remaining use ticks down.
private const val BOW_USE_DURATION = 72000

/** Coordinates independent corrections at the native post-shoot, pre-insertion boundary. */
class ProjectileLaunchCoordinator(
    private val plugin: OCMMain,
    private val trajectory: ModuleOldProjectileTrajectory,
    private val offset: ModuleProjectileShootOffset,
    private val relative: ModuleRelativeProjectileVelocity,
    private val potions: ModuleOldPotionThrowing,
) {
    private val listener = object : Listener {}
    private val identity = NativeLaunchIdentity()
    private val movement = NativeLaunchMovement(plugin)
    private val insertion = ProjectileInsertion(plugin) { _, player -> offset.isEnabled(player) }
    private val corrected = Collections.newSetFromMap(Collections.synchronizedMap(WeakHashMap<Projectile, Boolean>()))
    private val arrowTypes = setOf("ARROW", "SPECTRAL_ARROW", "TIPPED_ARROW")

    private data class Launch(
        val projectile: Projectile,
        val player: Player,
        val material: Material,
        // Null when the bow's draw cannot be established, which leaves its launch speed native.
        val force: Double?,
        val inherited: Vector?,
        val origin: Location,
    )

    private val launches = Collections.synchronizedMap(WeakHashMap<Event, Launch>())
    private val random = Random()
    private var throwableAttribution = true
    private var reportedAbsence = false
    private val bowBoostUnavailable = AtomicBoolean()
    private val bowDrawUnavailable = AtomicBoolean()

    private enum class UseClock { RAISED, REMAINING, NONE }

    // Paper counts the ticks an item has been in use; Bukkit counts the ticks it has left.
    private val useClock by lazy {
        when {
            Reflector.getMethod(LivingEntity::class.java, "getHandRaisedTime", 0) != null -> UseClock.RAISED
            Reflector.getMethod(LivingEntity::class.java, "getItemInUseTicks", 0) != null -> UseClock.REMAINING
            else -> UseClock.NONE
        }
    }

    @Volatile
    private var bowBoost = false

    @Volatile
    private var customBows = emptySet<Material>()

    init {
        reloadLaunchSettings()
        offset.reloadLaunchState = {
            reloadLaunchSettings()
            insertion.clear()
            corrected.clear()
            launches.clear()
            if (!throwableAttribution && !reportedAbsence &&
                (trajectory.isEnabled || offset.isEnabled || relative.isEnabled)
            ) {
                reportedAbsence = true
                plugin.logger.info(
                    "Projectile launch modules leave thrown projectiles native: this server has no safe native item attribution hook.",
                )
            }
        }
        registerThrowables()
        plugin.server.pluginManager.registerEvent(
            EntityShootBowEvent::class.java,
            listener,
            EventPriority.LOWEST,
            { _, raw ->
                val event = raw as EntityShootBowEvent
                val player = event.entity as? Player
                val projectile = event.projectile as? Projectile
                val bow = event.bow
                if (player != null && projectile != null && bow != null &&
                    (bow.type == Material.BOW || bow.type in customBows) &&
                    canCorrect(player) &&
                    !projectile.isValid && projectile.shooter == player &&
                    projectile.type.name in arrowTypes &&
                    identity.nativeDispatch(true) && identity.mainHand(player, bow)
                ) {
                    launches[event] = snapshot(projectile, player, Material.BOW, event.force.toDouble())
                }
            },
            plugin,
        )
        plugin.server.pluginManager.registerEvent(
            EntityShootBowEvent::class.java,
            listener,
            EventPriority.HIGHEST,
            { _, raw ->
                val event = raw as EntityShootBowEvent
                val launch = launches[event] ?: return@registerEvent
                // A nested redispatch of this same object must not consume the outer native context.
                if (identity.nativeDispatch(true)) {
                    launches.remove(event)
                    if (!event.isCancelled && event.projectile === launch.projectile) {
                        correct(launch)
                    }
                }
            },
            plugin,
        )
        plugin.addDisableListener {
            HandlerList.unregisterAll(listener)
            corrected.clear()
            launches.clear()
        }
    }

    private fun reloadLaunchSettings() {
        val config = plugin.config
        bowBoost = config.getBoolean("projectile-launch.bow-boost")
        customBows =
            config
                .getStringList("projectile-launch.custom-bows")
                .mapNotNull { name ->
                    Material.matchMaterial(name.trim().removePrefix("minecraft:")).also {
                        if (it == null) plugin.logger.warning("Unknown projectile-launch.custom-bows material: $name")
                    }
                }.toSet()
    }

    private fun registerThrowables() {
        val type =
            try {
                Class
                    .forName(
                        "com.destroystokyo.paper.event.player.PlayerLaunchProjectileEvent",
                    ).asSubclass(Event::class.java)
            } catch (_: ClassNotFoundException) {
                throwableAttribution = false
                return
            }
        val projectileGetter = checkNotNull(Reflector.getMethod(type, "getProjectile", 0))
        val itemGetter = checkNotNull(Reflector.getMethod(type, "getItemStack", 0))
        plugin.server.pluginManager.registerEvent(
            type,
            listener,
            EventPriority.LOWEST,
            { _, event ->
                val player = (event as PlayerEvent).player
                if (!canCorrect(player)) return@registerEvent
                val projectile = projectileGetter.invoke(event) as? Projectile
                val item = itemGetter.invoke(event) as? ItemStack
                if (projectile != null && item != null && projectile.shooter == player &&
                    !projectile.isValid && matches(item.type, projectile.type.name) &&
                    !potionOwnsLaunch(player, item.type) &&
                    identity.nativeDispatch(false) && identity.mainHand(player, item)
                ) {
                    launches[event] = snapshot(projectile, player, item.type, 1.0)
                }
            },
            plugin,
        )
        plugin.server.pluginManager.registerEvent(
            type,
            listener,
            EventPriority.HIGHEST,
            { _, event ->
                val launch = launches[event] ?: return@registerEvent
                if (identity.nativeDispatch(false)) {
                    launches.remove(event)
                    if (!(event as Cancellable).isCancelled &&
                        projectileGetter.invoke(event) === launch.projectile
                    ) {
                        correct(launch)
                    }
                }
            },
            plugin,
        )
    }

    private fun canCorrect(player: Player): Boolean =
        RegionTasks.owns(player) &&
            (trajectory.isEnabled(player) || offset.isEnabled(player) || relative.isEnabled(player))

    private fun potionOwnsLaunch(
        player: Player,
        material: Material,
    ): Boolean = material == Material.SPLASH_POTION && potions.isEnabled(player)

    private fun snapshot(
        projectile: Projectile,
        player: Player,
        material: Material,
        force: Double,
    ): Launch {
        // Native shootFromRotation has already run. Preserve its movement, ground state and Paper switch
        // at the first attributed callback, before later listeners can change the shooter or world.
        val changeTrajectory = trajectory.isEnabled(player)
        val inherited =
            if (changeTrajectory || relative.isEnabled(player)) {
                movement.inherited(player)?.clone()
            } else {
                null
            }
        val origin = player.location
        val yaw = Math.toRadians(origin.yaw.toDouble())
        origin.add(-cos(yaw) * 0.16, (if (player.isSneaking) 1.54 else 1.62) - 0.1, -sin(yaw) * 0.16)
        val draw =
            if (material == Material.BOW && changeTrajectory &&
                inherited != null
            ) {
                bowDraw(player, force)
            } else {
                force
            }
        return Launch(projectile, player, material, draw, inherited, origin)
    }

    // Some builds report speed (three times the vanilla draw) as event force.
    // Identify that exact value from use ticks, independently of other plugins' velocity edits.
    @Suppress("DEPRECATION") // Paper deprecates Bukkit's remaining-ticks accessor, the only one Spigot has.
    private fun bowDraw(
        player: Player,
        force: Double,
    ): Double? {
        val drawnTicks =
            when (useClock) {
                UseClock.RAISED -> {
                    player.handRaisedTime
                }

                UseClock.REMAINING -> {
                    BOW_USE_DURATION - player.itemInUseTicks
                }

                UseClock.NONE -> {
                    // The force units are told apart by how long the bow was drawn.
                    if (bowDrawUnavailable.compareAndSet(false, true)) {
                        plugin.logger.warning(
                            "old-projectile-trajectory leaves bow launches native because this server does not report how long a bow was drawn.",
                        )
                    }
                    return null
                }
            }
        val charge = drawnTicks / 20.0
        val speed = (charge * charge + 2 * charge).coerceAtMost(3.0)
        return if (abs(force - speed) < 1e-6) force / 3.0 else force
    }

    private fun matches(
        material: Material,
        entity: String,
    ): Boolean =
        when (material.name) {
            "EGG" -> entity == "EGG"
            "SNOWBALL" -> entity == "SNOWBALL"
            "ENDER_PEARL" -> entity == "ENDER_PEARL"
            "SPLASH_POTION" -> entity == "SPLASH_POTION" || entity == "POTION"
            "EXPERIENCE_BOTTLE", "EXP_BOTTLE" -> entity == "EXPERIENCE_BOTTLE" || entity == "THROWN_EXP_BOTTLE"
            else -> false
        }

    private fun correct(launch: Launch) {
        val (projectile, player, material, force, inherited) = launch
        if (!RegionTasks.owns(player)) return
        // The existing potion module owns its complete launch, including configured gravity and inheritance.
        if (potionOwnsLaunch(player, material)) return
        val changeTrajectory = trajectory.isEnabled(player)
        val changeOffset = offset.isEnabled(player)
        val removeMovement = relative.isEnabled(player)
        if ((!changeTrajectory && !changeOffset && !removeMovement) || !corrected.add(projectile)) return
        if (inherited != null) {
            if (changeTrajectory && force != null) {
                projectile.velocity =
                    legacyVelocity(launch.origin, material, force).add(if (removeMovement) Vector() else inherited)
            } else if (removeMovement) {
                projectile.velocity = projectile.velocity.subtract(inherited)
            }
        }
        if (changeOffset) {
            insertion.position(projectile, launch.origin.clone())
        }
        if (bowBoost && removeMovement && inherited != null && material == Material.BOW && !bowBoostUnavailable.get() &&
            !player.isInsideVehicle && player.passengers.isEmpty()
        ) {
            val eligibleAge = projectile.ticksLived + BOW_BOOST_FLIGHT_TICKS
            RegionTasks.later(
                plugin,
                projectile,
                { allowBowBoost(projectile, player, eligibleAge, true) },
                BOW_BOOST_FLIGHT_TICKS.toLong(),
            )
        }
    }

    private fun allowBowBoost(
        projectile: Projectile,
        player: Player,
        eligibleAge: Int,
        deferOnce: Boolean,
    ) {
        if (!bowBoost || bowBoostUnavailable.get() || !plugin.isEnabled || !corrected.contains(projectile) ||
            !projectile.isValid || projectile.isOnGround || !RegionTasks.owns(player) || !player.isValid ||
            player.world != projectile.world || projectile.shooter != player || !relative.isEnabled(player) ||
            player.isInsideVehicle || player.passengers.isNotEmpty()
        ) {
            return
        }

        val age = projectile.ticksLived
        if (age < eligibleAge) {
            if (deferOnce && age == eligibleAge - 1) {
                RegionTasks.later(plugin, projectile, { allowBowBoost(projectile, player, eligibleAge, false) }, 1)
            }
            return
        }
        // Legacy arrows could hit their shooter on the fifth flight tick.
        try {
            if (!projectile.hasLeftShooter() && projectile is AbstractArrow && !projectile.isInBlock) {
                projectile.setHasLeftShooter(true)
            }
        } catch (failure: LinkageError) {
            if (failure !is NoSuchMethodError && failure !is AbstractMethodError &&
                !(failure is NoClassDefFoundError && failure.message == "org/bukkit/entity/AbstractArrow")
            ) {
                throw failure
            }
            if (bowBoostUnavailable.compareAndSet(false, true)) {
                plugin.logger.warning(
                    "Bow boosting requires Paper's arrow collision APIs. Keeping native shooter collision.",
                )
            }
        }
    }

    private fun legacyVelocity(
        eye: Location,
        material: Material,
        force: Double,
    ): Vector {
        val yaw = Math.toRadians(eye.yaw.toDouble())
        val pitch = Math.toRadians(eye.pitch.toDouble())
        val bottle = material.name == "EXPERIENCE_BOTTLE" || material.name == "EXP_BOTTLE"
        val splash = material == Material.SPLASH_POTION
        // Minecraft 1.8.9 EntityThrowable constructor and setThrowableHeading, EntityArrow constructor
        // and setThrowableHeading, EntityPotion.getInaccuracy, EntityExpBottle.getInaccuracy.
        // Pinned MavenMCP-1.8.9 source: 6bc307e9f937728886d3859987c0d3b441d14557.
        val yPitch = Math.toRadians(eye.pitch + if (splash || bottle) -20.0 else 0.0)
        val velocity = Vector(-sin(yaw) * cos(pitch), -sin(yPitch), cos(yaw) * cos(pitch))
        if (velocity.lengthSquared() > 1e-24) velocity.normalize() else velocity.zero()
        velocity.add(
            Vector(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()).multiply(0.007499999832361937),
        )
        val speed =
            when {
                material == Material.BOW -> 3.0 * force
                splash -> 0.5
                bottle -> 0.7
                else -> 1.5
            }
        return velocity.multiply(speed)
    }
}
