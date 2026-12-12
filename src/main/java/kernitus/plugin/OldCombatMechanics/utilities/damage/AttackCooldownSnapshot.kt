/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.utilities.damage

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent
import kernitus.plugin.OldCombatMechanics.utilities.RegionTasks
import org.bukkit.Bukkit
import org.bukkit.entity.HumanEntity
import org.bukkit.event.Event
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.plugin.Plugin
import org.bukkit.plugin.RegisteredListener
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Retains public preattack strength across native recharge resets before damage dispatch.
 * As with other MONITOR observations, later listeners must not mutate recharge or attack attributes.
 */
object AttackCooldownSnapshot {
    fun interface Scope : AutoCloseable {
        override fun close()
    }

    private data class Attempt(
        val player: UUID,
        val target: UUID,
        val strength: Float,
        val depth: Int,
        val frameFromBottom: Int,
        val frameClass: String,
        val frameMethod: String,
    )

    // Replace the map after deactivation so a concurrent Folia callback cannot republish
    // an observation from before the change.
    @Volatile
    private var attempts: ConcurrentHashMap<UUID, List<Attempt>>? = null

    // The preattack and damage callbacks share a native call stack, including nested dispatches.
    private val active = ThreadLocal<Attempt>()

    @Volatile
    private var strengthAvailable = true
    private val listenerClass = RegisteredListener::class.java.name

    private fun dispatchDepth(stack: Array<StackTraceElement>): Int =
        stack.count { it.className == listenerClass && it.methodName == "callEvent" }

    @JvmStatic
    fun setEnabled(enabled: Boolean) {
        val previous = attempts
        if (enabled) {
            if (previous == null) attempts = ConcurrentHashMap()
        } else {
            attempts = null
            previous?.clear()
        }
    }

    @JvmStatic
    fun register(plugin: Plugin) {
        setEnabled(false)
        active.remove()
        strengthAvailable = true
        val eventClass =
            try {
                Class
                    .forName(
                        "io.papermc.paper.event.player.PrePlayerAttackEntityEvent",
                        false,
                        plugin.javaClass.classLoader,
                    ).asSubclass(Event::class.java)
            } catch (_: ClassNotFoundException) {
                return
            }
        val listener = object : Listener {}
        Bukkit.getPluginManager().registerEvent(eventClass, listener, EventPriority.MONITOR, { _, event ->
            capture(plugin, event as PrePlayerAttackEntityEvent)
        }, plugin)
        // A suppressed attack has no final damage callback. Bound pending observations with one
        // shared task, including when no subsequent attack arrives to replace that player's entry.
        if (!RegionTasks.isFolia()) {
            Bukkit.getScheduler().runTaskTimer(plugin, Runnable { attempts?.clear() }, 1L, 1L)
        }
    }

    private fun capture(
        plugin: Plugin,
        event: PrePlayerAttackEntityEvent,
    ) {
        val pending = attempts ?: return
        if (!strengthAvailable) return
        val stack = Thread.currentThread().stackTrace
        // Capture the native caller rather than depending on mapped attack method names.
        // The public event supplies strength; this boundary only excludes nested foreign damage.
        val eventIndex = stack.indexOfFirst { it.className == Event::class.java.name && it.methodName == "callEvent" }
        val nativeIndex = eventIndex + 1
        // Fabricated public events inside a real attack still have a native frame farther down.
        // Only the immediate caller of the public dispatch may establish this observation.
        if (eventIndex < 0 || nativeIndex >= stack.size ||
            !stack[nativeIndex].className.startsWith("net.minecraft.")
        ) {
            return
        }
        val frameFromBottom = stack.size - nativeIndex
        val playerId = event.player.uniqueId
        pending.computeIfPresent(playerId) { _, observations ->
            observations.filter { it.frameFromBottom < frameFromBottom }.takeIf { it.isNotEmpty() }
        }
        if (event.isCancelled || !event.willAttack()) return
        val strength =
            try {
                event.player.getCooledAttackStrength(0.5f)
            } catch (_: NoSuchMethodError) {
                strengthAvailable = false
                pending.clear()
                return
            }
        val frame = stack[nativeIndex]
        val attempt =
            Attempt(
                playerId,
                event.attacked.uniqueId,
                strength,
                dispatchDepth(stack),
                frameFromBottom,
                frame.className,
                frame.methodName,
            )
        pending.compute(playerId) { _, observations -> observations.orEmpty() + attempt }
        if (RegionTasks.isFolia() && attempts === pending) {
            val discard =
                Runnable {
                    pending.computeIfPresent(playerId) { _, observations ->
                        observations.filter { it !== attempt }.takeIf { it.isNotEmpty() }
                    }
                }
            RegionTasks.later(plugin, event.player, discard, discard, 1L)
        }
    }

    /** The returned scope also masks an outer snapshot while processing foreign nested damage. */
    @JvmStatic
    fun enter(event: EntityDamageEvent): Scope {
        val previous = active.get()
        active.remove()
        if (event is EntityDamageByEntityEvent &&
            event.cause == EntityDamageEvent.DamageCause.ENTITY_ATTACK
        ) {
            attempts?.computeIfPresent(event.damager.uniqueId) { _, observations ->
                val stack = Thread.currentThread().stackTrace
                val depth = dispatchDepth(stack)
                val match =
                    observations.lastOrNull {
                        val index = stack.size - it.frameFromBottom
                        it.target == event.entity.uniqueId && it.depth == depth &&
                            index >= 0 && stack[index].className == it.frameClass &&
                            stack[index].methodName == it.frameMethod
                    }
                if (match == null) {
                    observations
                } else {
                    active.set(match)
                    observations.filter { it !== match }.takeIf { it.isNotEmpty() }
                }
            }
        }
        return Scope { if (previous == null) active.remove() else active.set(previous) }
    }

    @JvmStatic
    fun strength(entity: HumanEntity): Float? = active.get()?.takeIf { it.player == entity.uniqueId }?.strength
}
