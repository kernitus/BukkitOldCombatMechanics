/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.utilities

import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import org.bukkit.plugin.java.JavaPlugin
import java.util.function.BiPredicate
import java.util.function.Consumer
import java.util.function.Predicate

class PacketSupport(
    private val plugin: JavaPlugin,
) {
    var providerPlugin: Plugin? = null
        private set
    private lateinit var backend: PacketBackend
    private var fallbackReason: String? = null

    private val lifecycle =
        PacketLifecycle(
            object : PacketLifecycle.Backend<Any> {
                override fun acquire() {
                    val external = plugin.server.pluginManager.getPlugin("packetevents")
                    if (external != null && tryExternal(external) { acquireBackend(external) }) return
                    acquireBackend(null)
                }

                override fun load() = backend.load()

                override fun initialise() {
                    val external = providerPlugin
                    if (external != null) {
                        if (tryExternal(external, backend::initialise)) {
                            plugin.logger.info("Using server PacketEvents ${backend.version()}.")
                            return
                        }
                        // A soft dependency can load successfully and fail during its subsequent onEnable.
                        providerPlugin = null
                        acquireBackend(null)
                        backend.load()
                    }
                    backend.initialise()
                    val reason = fallbackReason
                    val explanation = reason ?: "No standalone plugin found."
                    val message = "Using bundled PacketEvents ${backend.version()}. $explanation"
                    if (reason == null) plugin.logger.info(message) else plugin.logger.warning(message)
                    fallbackReason = null
                }

                override fun register(listener: Any) = backend.register(listener)

                override fun unregister(listener: Any) = backend.unregister(listener)

                override fun terminate() = backend.terminate()
            },
            { message -> plugin.logger.warning(listOfNotNull(message, fallbackReason).joinToString(" ")) },
        )

    // Only resolve the selected namespace. Both adapters are built from the same source.
    private fun acquireBackend(external: Plugin?) {
        val namespace = if (external == null) "bundled" else "adapter"
        val name = "kernitus.plugin.OldCombatMechanics.packet.$namespace.PacketEventsBackend"
        val candidate =
            Class
                .forName(name, true, plugin.javaClass.classLoader)
                .asSubclass(PacketBackend::class.java)
                .getConstructor(JavaPlugin::class.java, Plugin::class.java)
                .newInstance(plugin, external)
        candidate.acquire()
        backend = candidate
        providerPlugin = external
    }

    private inline fun tryExternal(
        external: Plugin,
        action: () -> Unit,
    ): Boolean {
        val failure =
            try {
                action()
                return true
            } catch (e: Exception) {
                e
            } catch (e: LinkageError) {
                e
            }
        val detail = "${failure.javaClass.simpleName}: ${failure.message}"
        fallbackReason = "Server PacketEvents ${external.description.version} could not be used ($detail)."
        return false
    }

    val isReady: Boolean get() = lifecycle.isReady

    fun isActive(listener: Any): Boolean = lifecycle.isActive(listener)

    fun supportsSwordAnimation(player: Player): Boolean =
        try {
            isReady && backend.supportsSwordAnimation(player)
        } catch (_: Exception) {
            false
        } catch (_: LinkageError) {
            false
        }

    fun soundListener(
        enabled: Predicate<Player>,
        blockSound: BiPredicate<Player, String>,
    ): Any? =
        lifecycle.createListener("attack sound suppression") {
            backend.soundListener(::isActive, enabled, blockSound)
        }

    fun sweepListener(
        enabled: Predicate<Player>,
        onBlocked: Consumer<Player>,
    ): Any? =
        lifecycle.createListener("sweep particle suppression") {
            backend.sweepListener(::isActive, enabled, onBlocked)
        }

    fun load() = lifecycle.load()

    fun initialise() = lifecycle.initialise()

    fun update(
        feature: String,
        listener: Any?,
        enabled: Boolean,
    ) {
        if (listener != null) lifecycle.update(feature, listener, enabled)
    }

    fun close() = lifecycle.close()
}
