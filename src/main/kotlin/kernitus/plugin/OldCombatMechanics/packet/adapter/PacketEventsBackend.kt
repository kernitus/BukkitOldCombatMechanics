/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.packet.adapter

import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.PacketEventsAPI
import com.github.retrooper.packetevents.event.EventManager
import com.github.retrooper.packetevents.event.PacketListenerAbstract
import com.github.retrooper.packetevents.event.PacketListenerCommon
import com.github.retrooper.packetevents.event.PacketSendEvent
import com.github.retrooper.packetevents.manager.player.PlayerManager
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper
import com.github.retrooper.packetevents.protocol.packettype.PacketType
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon
import com.github.retrooper.packetevents.protocol.particle.Particle
import com.github.retrooper.packetevents.protocol.particle.type.ParticleType
import com.github.retrooper.packetevents.protocol.particle.type.ParticleTypes
import com.github.retrooper.packetevents.protocol.player.ClientVersion
import com.github.retrooper.packetevents.protocol.player.User
import com.github.retrooper.packetevents.protocol.sound.Sound
import com.github.retrooper.packetevents.resources.ResourceLocation
import com.github.retrooper.packetevents.wrapper.PacketWrapper
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerParticle
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSoundEffect
import io.github.retrooper.packetevents.factory.spigot.SpigotPacketEventsBuilder
import kernitus.plugin.OldCombatMechanics.utilities.PacketBackend
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import org.bukkit.plugin.java.JavaPlugin
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BiPredicate
import java.util.function.Consumer
import java.util.function.Predicate
import java.util.logging.Level

class PacketEventsBackend(
    private val plugin: JavaPlugin,
    private val standalone: Plugin?,
) : PacketBackend {
    private lateinit var api: PacketEventsAPI<*>

    override fun acquire() {
        if (standalone == null) {
            api = BundledBuilder.build(plugin)
            return
        }

        api = checkNotNull(PacketEvents.getAPI()) { "the standalone plugin did not load an API" }
        check(api.plugin === standalone) { "the PacketEvents API belongs to another plugin" }
        check(api.isLoaded && !api.isTerminated) { "the standalone API is unavailable after onLoad" }
        verifyPacketApi()
    }

    override fun load() {
        if (standalone == null) {
            PacketEvents.setAPI(api)
            api.load()
        }
    }

    override fun initialise() {
        if (standalone == null) {
            api.init()
        } else {
            check(standalone.isEnabled && PacketEvents.getAPI() === api) { "the standalone plugin failed to enable" }
        }
        check(api.isInitialized && !api.isTerminated) { "the PacketEvents API failed to initialise" }
    }

    override fun version(): String = api.version.toString()

    override fun register(listener: Any) {
        api.eventManager.registerListener(listener as PacketListenerAbstract)
    }

    override fun unregister(listener: Any) {
        api.eventManager.unregisterListener(listener as PacketListenerAbstract)
    }

    override fun terminate() {
        if (standalone == null) api.terminate()
    }

    @Suppress("DEPRECATION")
    override fun supportsSwordAnimation(player: Player): Boolean {
        val manager = api.playerManager ?: return false
        val clientVersion: ClientVersion? = manager.getClientVersion(player)
        val version = clientVersion ?: manager.getUser(player)?.clientVersion ?: return true
        // PacketEvents may not have a User during early login.
        if (version == ClientVersion.UNKNOWN || version == ClientVersion.HIGHER_THAN_SUPPORTED_VERSIONS) {
            return manager.getUser(player) == null
        }
        return !version.isOlderThan(ClientVersion.V_1_20_5)
    }

    override fun soundListener(
        active: Predicate<Any>,
        enabled: Predicate<Player>,
        blockSound: BiPredicate<Player, String>,
    ): Any =
        listener(
            "attack sound suppression",
            active,
            enabled,
            { it == PacketType.Play.Server.NAMED_SOUND_EFFECT || it == PacketType.Play.Server.SOUND_EFFECT },
        ) { player, packet ->
            val name =
                if (packet.packetType == PacketType.Play.Server.NAMED_SOUND_EFFECT) {
                    // The legacy named packet starts with an identifier. Leave its reader index for other listeners.
                    PacketWrapper.createUniversalPacketWrapper(ByteBufHelper.duplicate(packet.byteBuf)).readIdentifier()
                } else {
                    WrapperPlayServerSoundEffect(packet).sound?.soundId ?: return@listener
                }
            if (blockSound.test(player, name.toString())) packet.isCancelled = true
        }

    override fun sweepListener(
        active: Predicate<Any>,
        enabled: Predicate<Player>,
        onBlocked: Consumer<Player>,
    ): Any =
        listener(
            "sweep particle suppression",
            active,
            enabled,
            { it == PacketType.Play.Server.PARTICLE },
        ) { player, packet ->
            if (WrapperPlayServerParticle(packet).particle?.type === ParticleTypes.SWEEP_ATTACK) {
                packet.isCancelled = true
                onBlocked.accept(player)
            }
        }

    private fun listener(
        feature: String,
        active: Predicate<Any>,
        enabled: Predicate<Player>,
        accepts: (PacketTypeCommon?) -> Boolean,
        handle: (Player, PacketSendEvent) -> Unit,
    ): PacketListenerAbstract =
        object : PacketListenerAbstract() {
            private val failed = AtomicBoolean()

            override fun onPacketSend(packet: PacketSendEvent) {
                if (failed.get()) return
                try {
                    if (packet.isCancelled || !accepts(packet.packetType) || !active.test(this)) return
                    val player = packet.getPlayer<Any>() as? Player ?: return
                    if (enabled.test(player)) handle(player, packet)
                } catch (failure: Exception) {
                    disable(failure)
                } catch (failure: LinkageError) {
                    disable(failure)
                }
            }

            private fun disable(failure: Throwable) {
                if (failed.compareAndSet(false, true)) {
                    plugin.logger.log(
                        Level.WARNING,
                        "PacketEvents disabled $feature after a packet handling failure.",
                        failure,
                    )
                }
            }
        }

    // Resolve the exact signatures used by the typed adapter. Lookups run only at startup,
    // so the packet path still uses direct method calls and the probe never sends packets.
    private fun verifyPacketApi() {
        val lookup = MethodHandles.publicLookup()
        val bool = Boolean::class.javaPrimitiveType!!
        val void = Void.TYPE
        val apiType = PacketEventsAPI::class.java
        val listenerType = PacketListenerCommon::class.java
        val send = PacketSendEvent::class.java
        val versionType = ClientVersion::class.java
        val serverPacketType = PacketType.Play.Server::class.java

        fun method(
            type: Class<*>,
            name: String,
            returns: Class<*>,
            vararg parameters: Class<*>,
        ) {
            lookup.findVirtual(type, name, MethodType.methodType(returns, parameters.toList()))
        }

        method(apiType, "isInitialized", bool)
        method(apiType, "getEventManager", EventManager::class.java)
        method(apiType, "getPlayerManager", PlayerManager::class.java)
        val listener = PacketListenerAbstract::class.java
        listener.getConstructor()
        method(listener, "onPacketSend", void, send)
        method(EventManager::class.java, "registerListener", listenerType, listenerType)
        method(EventManager::class.java, "unregisterListener", void, listenerType)
        method(send, "isCancelled", bool)
        method(send, "getPacketType", PacketTypeCommon::class.java)
        method(send, "getPlayer", Any::class.java)
        method(send, "setCancelled", void, bool)
        lookup.findStaticGetter(serverPacketType, "NAMED_SOUND_EFFECT", serverPacketType)
        lookup.findStaticGetter(serverPacketType, "SOUND_EFFECT", serverPacketType)
        lookup.findStaticGetter(serverPacketType, "PARTICLE", serverPacketType)

        method(send, "getByteBuf", Any::class.java)
        val wrapper = PacketWrapper::class.java
        lookup.findStatic(
            ByteBufHelper::class.java,
            "duplicate",
            MethodType.methodType(Any::class.java, Any::class.java),
        )
        lookup.findStatic(wrapper, "createUniversalPacketWrapper", MethodType.methodType(wrapper, Any::class.java))
        method(wrapper, "readIdentifier", ResourceLocation::class.java)
        val sound = WrapperPlayServerSoundEffect::class.java
        sound.getConstructor(send)
        method(sound, "getSound", Sound::class.java)
        method(Sound::class.java, "getSoundId", ResourceLocation::class.java)
        val particle = WrapperPlayServerParticle::class.java
        particle.getConstructor(send)
        method(particle, "getParticle", Particle::class.java)
        method(Particle::class.java, "getType", ParticleType::class.java)
        lookup.findStaticGetter(ParticleTypes::class.java, "SWEEP_ATTACK", ParticleType::class.java)

        method(PlayerManager::class.java, "getClientVersion", versionType, Any::class.java)
        method(PlayerManager::class.java, "getUser", User::class.java, Any::class.java)
        method(User::class.java, "getClientVersion", versionType)
        method(versionType, "isOlderThan", bool, versionType)
        lookup.findStaticGetter(versionType, "V_1_20_5", versionType)
        lookup.findStaticGetter(versionType, "UNKNOWN", versionType)
        lookup.findStaticGetter(versionType, "HIGHER_THAN_SUPPORTED_VERSIONS", versionType)
        version()
    }

    // Keep platform implementation classes out of standalone API linkage.
    private object BundledBuilder {
        fun build(plugin: JavaPlugin): PacketEventsAPI<*> = SpigotPacketEventsBuilder.build(plugin)
    }
}
