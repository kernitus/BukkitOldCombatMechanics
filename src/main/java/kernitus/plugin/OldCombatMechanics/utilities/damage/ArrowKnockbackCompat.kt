/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.utilities.damage

import kernitus.plugin.OldCombatMechanics.OCMMain
import kernitus.plugin.OldCombatMechanics.module.ModulePlayerKnockback
import kernitus.plugin.OldCombatMechanics.utilities.PaperPlatform
import kernitus.plugin.OldCombatMechanics.utilities.RegionTasks
import org.bukkit.Bukkit
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.entity.Projectile
import org.bukkit.event.Cancellable
import org.bukkit.event.Event
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityEvent
import org.bukkit.util.Vector
import java.lang.reflect.Method
import java.util.Collections
import java.util.UUID
import java.util.WeakHashMap

/** Optional event types stay behind a cached bridge so legacy servers can load the module. */
class ArrowKnockbackCompat(
    plugin: OCMMain,
    private val module: ModulePlayerKnockback,
) {
    companion object {
        /** Keep native resistance when an attributed Folia shooter is outside the victim's region. */
        @JvmStatic
        fun keepNativeArrowResistance(source: Entity): Boolean {
            if (!RegionTasks.isFolia() || source !is Projectile || !isArrow(source)) return false
            if (!RegionTasks.owns(source)) return true
            return try {
                val owner = source.ownerUniqueId ?: return false
                localShooter(source, owner) == null
            } catch (_: NoSuchMethodError) {
                true
            }
        }

        private fun isArrow(projectile: Projectile): Boolean =
            // AbstractArrow is absent from legacy APIs; these native entity types are stable.
            projectile.type.name == "ARROW" || projectile.type.name == "SPECTRAL_ARROW"

        private fun localShooter(
            arrow: Projectile,
            owner: UUID,
        ): Entity? = arrow.world.getEntity(owner)?.takeIf(RegionTasks::owns)

        /**
         * Native player attacks expose their pre-hit vector in PlayerVelocityEvent. The attack fires
         * that event from the player class and the entity tracker fires it from its own, so the
         * native frame nearest the dispatch tells them apart. Method names vary between obfuscated
         * releases; these class names do not.
         */
        @JvmStatic
        fun immediateMeleeVelocity(): Boolean {
            val origin =
                Thread.currentThread().stackTrace.firstOrNull { it.className.startsWith("net.minecraft.") }
                    ?: return false
            return origin.className.endsWith(".EntityHuman") || origin.className.endsWith(".Player")
        }

        /**
         * One horizontal axis of LivingEntity.knockback's result, from the velocity before the hit
         * and the event's knockback. Vanilla halves the current velocity and adds the push.
         */
        internal fun nativeHorizontal(
            before: Double,
            knockback: Double,
            vector: KnockbackVector,
        ): Double = if (vector == KnockbackVector.CHANGE) before + knockback else before / 2.0 + knockback

        /**
         * The vertical axis of LivingEntity.knockback's result. Vanilla lifts a grounded victim to
         * min(0.4, y / 2 + force), where force is the power after knockback resistance, and leaves
         * an airborne victim's vertical velocity unchanged.
         */
        internal fun nativeVertical(
            before: Double,
            knockback: Double,
            force: Double,
            grounded: Boolean,
            vector: KnockbackVector,
        ): Double =
            when {
                vector == KnockbackVector.CHANGE -> before + knockback
                grounded -> kotlin.math.min(0.4, before / 2.0 + force)
                else -> before
            }

        private fun nativeResult(
            before: Vector,
            knockback: Vector,
            force: Double,
            grounded: Boolean,
            vector: KnockbackVector,
        ): Vector =
            Vector(
                nativeHorizontal(before.x, knockback.x, vector),
                nativeVertical(before.y, knockback.y, force, grounded, vector),
                nativeHorizontal(before.z, knockback.z, vector),
            )
    }

    /** What the knockback event's vector means on this server. */
    internal enum class KnockbackVector {
        /** Paper's events: the native result minus the current velocity. */
        CHANGE,

        /** Spigot's Bukkit event: the horizontal push alone, unaffected by current velocity or ground contact. */
        KICK,
    }

    private val corrected = Collections.newSetFromMap(Collections.synchronizedMap(WeakHashMap<Projectile, Boolean>()))

    private class Hook(
        val type: Class<out Event>,
        val paper: Boolean,
        val vector: KnockbackVector,
    ) {
        val source: Method = type.getMethod(if (paper) "getHitBy" else "getSourceEntity")
        val velocity: Method = type.getMethod(if (paper) "getAcceleration" else "getFinalKnockback")
        val raw: Method = type.getMethod(if (paper) "getAcceleration" else "getKnockback")
        val strength: Method = type.getMethod(if (paper) "getKnockbackStrength" else "getForce")
        val setter: Method? = if (paper) null else type.getMethod("setFinalKnockback", Vector::class.java)

        fun outgoing(
            event: Event,
            before: Vector,
        ): Vector = (velocity.invoke(event) as Vector).clone().also { if (paper) it.add(before) }

        fun setOutgoing(
            event: Event,
            value: Vector,
            before: Vector,
        ) {
            if (paper) {
                (velocity.invoke(event) as Vector).copy(value.clone().subtract(before))
            } else {
                setter!!.invoke(event, value)
            }
        }
    }

    init {
        // Paper fills the Bukkit event's knockback with the change to the victim's velocity;
        // Spigot fills it with the horizontal push alone.
        val bukkitVector =
            if (PaperPlatform.isAvailable(plugin.server.javaClass.classLoader)) {
                KnockbackVector.CHANGE
            } else {
                KnockbackVector.KICK
            }
        val bukkit = detect("org.bukkit.event.entity.EntityKnockbackByEntityEvent", false, bukkitVector)
        val paper =
            detect("com.destroystokyo.paper.event.entity.EntityKnockbackByEntityEvent", true, KnockbackVector.CHANGE)
        val correction = bukkit ?: paper
        if (correction != null) {
            val listener = object : Listener {}
            Bukkit.getPluginManager().registerEvent(
                correction.type,
                listener,
                EventPriority.LOWEST,
                { _, event -> if (correction.type.isInstance(event)) correct(correction, event) },
                plugin,
                true,
            )
            // Paper follows Bukkit on newer servers. Observe the final family, including
            // cancellation and foreign edits, without applying the correction a second time.
            val finalHook = paper ?: correction
            Bukkit.getPluginManager().registerEvent(
                finalHook.type,
                listener,
                EventPriority.MONITOR,
                { _, event -> if (finalHook.type.isInstance(event)) observe(finalHook, event) },
                plugin,
            )
        } else {
            plugin.logger.info("Arrow base knockback hook unavailable; arrows retain native knockback and Punch.")
        }
    }

    private fun detect(
        name: String,
        paper: Boolean,
        vector: KnockbackVector,
    ): Hook? =
        try {
            Hook(Class.forName(name).asSubclass(Event::class.java), paper, vector)
        } catch (_: ClassNotFoundException) {
            null
        } catch (_: NoSuchMethodException) {
            null
        }

    private fun arrow(
        event: Event,
        source: Entity,
    ): Projectile? {
        val victim = (event as EntityEvent).entity
        val damage = victim.lastDamageCause as? EntityDamageByEntityEvent ?: return null
        val arrow = damage.damager as? Projectile ?: return null
        if (!RegionTasks.owns(arrow)) return null
        if (!isArrow(arrow)) return null
        if (damage.isCancelled || damage.cause != org.bukkit.event.entity.EntityDamageEvent.DamageCause.PROJECTILE ||
            (source != arrow && source != shooter(arrow))
        ) {
            return null
        }
        // CraftEventFactory publishes lastDamageCause after damage listeners return.
        // Require the native arrow collision and exclude nested plugin knockback calls.
        val stack = Thread.currentThread().stackTrace
        if (stack.count { it.className == "org.bukkit.plugin.RegisteredListener" && it.methodName == "callEvent" } !=
            1
        ) {
            return null
        }
        if (stack.none {
                it.className.startsWith("net.minecraft.") &&
                    (it.className.endsWith(".EntityArrow") || it.className.endsWith(".AbstractArrow")) &&
                    (it.methodName == "a" || it.methodName == "onHitEntity")
            }
        ) {
            return null
        }
        return arrow
    }

    private fun shooter(arrow: Projectile): Entity? {
        if (!RegionTasks.isFolia()) return arrow.shooter as? Entity
        // Folia may expose a cached remote shooter via getShooter. Look up only the owner
        // identity, then require ownership before reading any state from its entity.
        return try {
            val id = arrow.ownerUniqueId ?: return null
            localShooter(arrow, id)
        } catch (_: NoSuchMethodError) {
            null
        }
    }

    private fun correct(
        hook: Hook,
        event: Event,
    ) {
        val victim = (event as EntityEvent).entity as? Player ?: return
        val source = hook.source.invoke(event) as Entity
        if (!RegionTasks.owns(source)) return
        val arrow = arrow(event, source) ?: return
        val shooter = shooter(arrow) ?: return
        val before = victim.velocity
        val input = module.arrowInput(victim, before)
        if (!module.isEnabled(shooter, victim) && input == before) return

        fun strength() = (hook.strength.invoke(event) as Number).toDouble()
        val original =
            if (hook.paper) {
                // Paper 1.19.2 uses the shooter's current position for this base stage.
                val direction =
                    shooter.location
                        .toVector()
                        .subtract(victim.location.toVector())
                        .setY(0.0)
                if (direction.lengthSquared() < 1.0E-4) return
                val strength = strength()
                nativeResult(
                    before,
                    direction.normalize().multiply(-strength),
                    strength,
                    victim.isOnGround,
                    KnockbackVector.KICK,
                )
            } else {
                val force = if (hook.vector == KnockbackVector.KICK) strength() else 0.0
                nativeResult(before, hook.raw.invoke(event) as Vector, force, victim.isOnGround, hook.vector)
            }
        val wanted =
            if (module.isEnabled(shooter, victim)) {
                module.arrowBase(victim, shooter, input) ?: return
            } else {
                // A modeset-disabled arrow still acts on the preceding corrected melee.
                // Reconstruct only this supported native boundary, leaving its direction intact.
                val strength = strength()
                original.clone().add(input.clone().subtract(before).multiply(Vector(0.5, 0.0, 0.5))).also {
                    it.y = if (victim.isOnGround) kotlin.math.min(0.4, input.y / 2.0 + strength) else input.y
                }
            }
        corrected.add(arrow)
        // Retain changes from earlier listeners, including Bukkit listeners before
        // Paper's final event. Punch executes later in EntityArrow/AbstractArrow.
        hook.setOutgoing(event, hook.outgoing(event, before).add(wanted.subtract(original)), before)
    }

    private fun observe(
        hook: Hook,
        event: Event,
    ) {
        val victim = (event as EntityEvent).entity as? Player ?: return
        val source = hook.source.invoke(event) as Entity
        if (!RegionTasks.owns(source)) return
        val before = victim.velocity
        val cancelled = (event as Cancellable).isCancelled
        val arrow = arrow(event, source)
        if (arrow != null) {
            val applied = corrected.remove(arrow)
            if (cancelled || !applied) return
        }
        if (!fromNativeKnockback()) return
        module.observeNativeKnockback(
            victim,
            source,
            if (cancelled) before else hook.outgoing(event, before),
            arrow != null,
        )
    }

    private fun fromNativeKnockback(): Boolean {
        val stack = Thread.currentThread().stackTrace
        var insideListener = false
        for ((index, frame) in stack.withIndex()) {
            if (frame.className == "org.bukkit.plugin.RegisteredListener" && frame.methodName == "callEvent") {
                if (insideListener) return false
                insideListener = true
            }
            if (!frame.className.startsWith("net.minecraft.")) continue
            if (!frame.className.endsWith(".EntityLiving") && !frame.className.endsWith(".LivingEntity")) return false
            if (frame.methodName == "knockback") return true
            // Legacy EntityLiving.a(Entity, float, double, double) dispatches the Paper event directly.
            val dispatch = stack[index - 1]
            return frame.methodName == "a" && dispatch.className == Event::class.java.name &&
                dispatch.methodName == "callEvent"
        }
        return false
    }
}
