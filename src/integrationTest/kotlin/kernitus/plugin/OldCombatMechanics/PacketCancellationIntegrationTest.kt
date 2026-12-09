/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package kernitus.plugin.OldCombatMechanics

import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.event.PacketSendEvent
import com.github.retrooper.packetevents.manager.server.ServerVersion
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper
import com.github.retrooper.packetevents.protocol.ConnectionState
import com.github.retrooper.packetevents.protocol.PacketSide
import com.github.retrooper.packetevents.protocol.packettype.PacketType
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon
import com.github.retrooper.packetevents.protocol.particle.Particle
import com.github.retrooper.packetevents.protocol.particle.type.ParticleTypes
import com.github.retrooper.packetevents.protocol.player.User
import com.github.retrooper.packetevents.protocol.player.UserProfile
import com.github.retrooper.packetevents.protocol.sound.SoundCategory
import com.github.retrooper.packetevents.protocol.sound.Sounds
import com.github.retrooper.packetevents.util.Vector3d
import com.github.retrooper.packetevents.util.Vector3f
import com.github.retrooper.packetevents.util.Vector3i
import com.github.retrooper.packetevents.wrapper.PacketWrapper
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerParticle
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSoundEffect
import io.kotest.common.ExperimentalKotest
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kernitus.plugin.OldCombatMechanics.api.OldCombatMechanicsAPI
import kernitus.plugin.OldCombatMechanics.utilities.Config
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.entity.Player
import org.bukkit.plugin.java.JavaPlugin
import java.util.concurrent.Callable

@OptIn(ExperimentalKotest::class)
class PacketCancellationIntegrationTest :
    FunSpec({
        val testPlugin = JavaPlugin.getPlugin(OCMTestMain::class.java)
        val ocm = Bukkit.getPluginManager().getPlugin("OldCombatMechanics") as OCMMain

        fun <T> runSync(action: () -> T): T =
            if (Bukkit.isPrimaryThread()) {
                action()
            } else {
                Bukkit.getScheduler().callSyncMethod(testPlugin, Callable { action() }).get()
            }

        extensions(MainThreadDispatcherExtension(testPlugin))

        beforeSpec {
            require(PacketEvents.getAPI().isInitialized) { "PacketEvents not initialised for integration tests." }
        }

        suspend fun withModuleState(
            moduleName: String,
            enabled: Boolean,
            block: suspend () -> Unit,
        ) {
            val disabledOriginal = ocm.config.getStringList("disabled_modules")
            val alwaysOriginal = ocm.config.getStringList("always_enabled_modules")
            val modesetsSection =
                ocm.config.getConfigurationSection("modesets")
                    ?: error("Missing modesets section in config")
            val modesetsOriginal =
                modesetsSection.getKeys(false).associateWith {
                    ocm.config.getStringList("modesets.$it")
                }

            fun List<String>.withoutModule(): MutableList<String> =
                filterNot { it.equals(moduleName, true) }.toMutableList()

            val disabledUpdated = disabledOriginal.withoutModule()
            val alwaysUpdated = alwaysOriginal.withoutModule()
            if (enabled) {
                alwaysUpdated.add(moduleName)
            } else {
                disabledUpdated.add(moduleName)
            }

            ocm.config.set("disabled_modules", disabledUpdated)
            ocm.config.set("always_enabled_modules", alwaysUpdated)
            modesetsOriginal.keys.forEach { key ->
                val filtered = modesetsOriginal.getValue(key).withoutModule()
                ocm.config.set("modesets.$key", filtered)
            }
            ocm.saveConfig()
            Config.reload()

            try {
                block()
            } finally {
                ocm.config.set("disabled_modules", disabledOriginal)
                ocm.config.set("always_enabled_modules", alwaysOriginal)
                modesetsOriginal.forEach { (key, value) ->
                    ocm.config.set("modesets.$key", value)
                }
                ocm.saveConfig()
                Config.reload()
            }
        }

        val moduleApi = checkNotNull(Bukkit.getServicesManager().load(OldCombatMechanicsAPI::class.java))

        fun spawnFakePlayer(): Pair<FakePlayer, Player> {
            val world = Bukkit.getWorld("world") ?: error("world not loaded")
            val location = Location(world, 0.0, 120.0, 0.0, 0f, 0f)
            val fake = FakePlayer(testPlugin)
            fake.spawn(location)
            val player = Bukkit.getPlayer(fake.uuid) ?: error("Player not found after spawn")
            return fake to player
        }

        fun createPacketSendEvent(
            packetId: Int,
            packetType: PacketTypeCommon,
            serverVersion: ServerVersion,
            channel: Any,
            user: User,
            player: Player,
            buffer: Any,
        ): PacketSendEvent {
            val constructor =
                PacketSendEvent::class.java.getDeclaredConstructor(
                    Int::class.javaPrimitiveType,
                    PacketTypeCommon::class.java,
                    ServerVersion::class.java,
                    Any::class.java,
                    User::class.java,
                    Any::class.java,
                    Any::class.java,
                )
            constructor.isAccessible = true
            return constructor.newInstance(
                packetId,
                packetType,
                serverVersion,
                channel,
                user,
                player,
                buffer,
            ) as PacketSendEvent
        }

        fun runPacketThroughPacketEvents(
            player: Player,
            wrapper: PacketWrapper<*>,
        ): Boolean {
            val api = PacketEvents.getAPI()
            val channel = api.playerManager.getChannel(player) ?: error("Missing channel for ${player.name}")
            val serverVersion = api.serverManager.version
            val user =
                User(
                    channel,
                    ConnectionState.PLAY,
                    serverVersion.toClientVersion(),
                    UserProfile(player.uniqueId, player.name),
                )
            user.setEncoderState(ConnectionState.PLAY)
            user.setDecoderState(ConnectionState.PLAY)
            user.setEntityId(player.entityId)

            val buffers = api.protocolManager.transformWrappers(wrapper, channel, true)
            try {
                val buffer = buffers.firstOrNull() ?: error("No buffer produced for ${wrapper.javaClass.simpleName}")
                val packetId = ByteBufHelper.readVarInt(buffer)
                val packetType =
                    PacketType.getById(PacketSide.SERVER, ConnectionState.PLAY, user.clientVersion, packetId)
                        ?: error("No packet type for id $packetId in ${user.clientVersion}")
                val event = createPacketSendEvent(packetId, packetType, serverVersion, channel, user, player, buffer)
                api.eventManager.callEvent(event)
                return event.isCancelled
            } finally {
                buffers.forEach { ByteBufHelper.release(it) }
            }
        }

        fun sendLegacyNamedSound(
            player: Player,
            sound: String,
        ): Boolean {
            val api = PacketEvents.getAPI()
            val channel = checkNotNull(api.playerManager.getChannel(player))
            val version = ServerVersion.V_1_19_2
            val user =
                User(
                    channel,
                    ConnectionState.PLAY,
                    version.toClientVersion(),
                    UserProfile(player.uniqueId, player.name),
                )
            val type = PacketType.Play.Server.NAMED_SOUND_EFFECT
            val buffer = api.nettyManager.byteBufAllocationOperator.buffer()
            try {
                // A 1.19.2 custom sound has an identifier, category, fixed-point position, volume, pitch and seed.
                PacketWrapper.createUniversalPacketWrapper(buffer, version).apply {
                    writeString(sound)
                    writeVarInt(0)
                    repeat(3) { writeInt(0) }
                    writeFloat(1f)
                    writeFloat(1f)
                    writeLong(0)
                }
                val event =
                    createPacketSendEvent(type.getId(user.clientVersion), type, version, channel, user, player, buffer)
                api.eventManager.callEvent(event)
                return event.isCancelled
            } finally {
                ByteBufHelper.release(buffer)
            }
        }

        test("reload toggles cancellation for sweep particles while ordinary particles pass") {
            val (fake, player) = runSync { spawnFakePlayer() }
            try {
                val position = Vector3d(player.location.x, player.location.y, player.location.z)
                val offset = Vector3f(0f, 0f, 0f)

                fun sweepPacket() =
                    WrapperPlayServerParticle(Particle(ParticleTypes.SWEEP_ATTACK), false, position, offset, 0f, 1)
                withModuleState("disable-sword-sweep-particles", enabled = true) {
                    runPacketThroughPacketEvents(player, sweepPacket()) shouldBe true
                    val flamePacket =
                        WrapperPlayServerParticle(Particle(ParticleTypes.FLAME), false, position, offset, 0f, 1)
                    runPacketThroughPacketEvents(player, flamePacket) shouldBe false
                }
                withModuleState("disable-sword-sweep-particles", enabled = false) {
                    runPacketThroughPacketEvents(player, sweepPacket()) shouldBe false
                    moduleApi.forceEnableModuleForPlayer(player, "disable-sword-sweep-particles")
                    try {
                        runPacketThroughPacketEvents(player, sweepPacket()) shouldBe true
                    } finally {
                        moduleApi.clearAllModuleOverridesForPlayer(player)
                    }
                    runPacketThroughPacketEvents(player, sweepPacket()) shouldBe false
                }
            } finally {
                runSync { fake.removePlayer() }
            }
        }

        test("reload toggles cancellation for configured sounds while other sounds pass") {
            val (fake, player) = runSync { spawnFakePlayer() }
            try {
                val position = Vector3i(player.location.blockX, player.location.blockY, player.location.blockZ)

                fun attackPacket() =
                    WrapperPlayServerSoundEffect(
                        Sounds.ENTITY_PLAYER_ATTACK_STRONG,
                        SoundCategory.PLAYER,
                        position,
                        0.37f,
                        0.71f,
                    )
                withModuleState("disable-attack-sounds", enabled = true) {
                    sendLegacyNamedSound(player, "example:bell") shouldBe false
                    sendLegacyNamedSound(player, "minecraft:entity.player.attack.strong") shouldBe true
                    runPacketThroughPacketEvents(player, attackPacket()) shouldBe true
                    val levelUpPacket =
                        WrapperPlayServerSoundEffect(
                            Sounds.ENTITY_PLAYER_LEVELUP,
                            SoundCategory.PLAYER,
                            position,
                            0.43f,
                            0.21f,
                        )
                    runPacketThroughPacketEvents(player, levelUpPacket) shouldBe false
                }
                withModuleState("disable-attack-sounds", enabled = false) {
                    runPacketThroughPacketEvents(player, attackPacket()) shouldBe false
                }
            } finally {
                runSync { fake.removePlayer() }
            }
        }
    })
