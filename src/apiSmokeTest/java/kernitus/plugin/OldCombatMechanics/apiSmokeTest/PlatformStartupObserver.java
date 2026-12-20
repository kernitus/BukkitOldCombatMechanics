/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.apiSmokeTest;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

/** Independent observer of OCM startup, packet acquisition and shutdown. */
public final class PlatformStartupObserver extends JavaPlugin {
  private static final String BUNDLED_PACKET_API =
      "kernitus.plugin.OldCombatMechanics.lib.packetevents.api.";
  private static final int VANILLA_MOB_DELAY = 20;
  // Far beyond the spawn chunks every supported version keeps loaded.
  private static final int PROBE_CHUNK_OFFSET = 32;
  private final List<String> errors = new CopyOnWriteArrayList<>();
  private volatile int paperNotices;
  private int checks;
  private final Handler handler =
      new Handler() {
        @Override
        public void publish(LogRecord record) {
          final String message = String.valueOf(record.getMessage());
          if (record.getThrown() != null) errors.add(message + ": " + record.getThrown());
          // Bukkit logs a missing event class without a throwable and drops the whole listener.
          if (message.contains("failed to register events")
              && message.contains("OldCombatMechanics")) errors.add(message);
          if (message.contains("Paper was not detected")) paperNotices++;
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
      };

  @Override
  public void onLoad() {
    Logger.getLogger("").addHandler(handler);
  }

  @Override
  public void onEnable() {
    Bukkit.getScheduler()
        .runTask(
            this,
            () -> {
              final boolean expectedPaper =
                  Boolean.parseBoolean(System.getProperty("ocm.platform.expected", "true"));
              final boolean standalonePackets =
                  Boolean.getBoolean("ocm.platform.standalonePackets");
              try {
                final Plugin ocm = Bukkit.getPluginManager().getPlugin("OldCombatMechanics");
                require(ocm != null, "OCM was not loaded");
                require(ocm.isEnabled(), "OCM was not enabled");
                require(
                    paperNotices == (expectedPaper ? 0 : 1),
                    "Expected "
                        + (expectedPaper ? "no" : "one")
                        + " Paper notice, got "
                        + paperNotices);
                final Object packetSupport =
                    ocm.getClass().getMethod("getPacketSupport").invoke(ocm);
                require(packetSupport != null, "Packet support was not acquired");
                require(flag(ocm, "storageInitialised"), "Storage was not initialised");
                require(packetReady(packetSupport), "Packet backend was not ready after startup");
                require(
                    new File(ocm.getDataFolder(), "config.yml").isFile(), "Missing configuration");
                require(
                    Bukkit.getServicesManager().getRegistrations(ocm).size() > 0,
                    "Missing public service");
                final Object selected =
                    packetSupport.getClass().getMethod("getProviderPlugin").invoke(packetSupport);
                if (standalonePackets) {
                  final Plugin provider = Bukkit.getPluginManager().getPlugin("packetevents");
                  require(
                      provider != null && selected == provider,
                      "OCM did not select the installed PacketEvents plugin");
                  require(
                      bundledPacketApi(ocm) == null,
                      "OCM also acquired the bundled PacketEvents API");
                  observeExternalPackets(ocm, packetSupport, provider, expectedPaper);
                  return;
                }
                require(selected == null, "Unexpected standalone PacketEvents selection");
                final Object bundledApi = bundledPacketApi(ocm);
                require(bundledApi != null, "Bundled PacketEvents API was not acquired");
                observeBundledPackets(ocm, packetSupport, bundledApi, expectedPaper);
                return;
              } catch (Throwable failure) {
                write("FAIL", failure.toString());
              }
              Bukkit.shutdown();
            });
  }

  private void observeBundledPackets(
      Plugin ocm, Object packetSupport, Object api, boolean expectedPaper) {
    final int port = Bukkit.getPort();
    Bukkit.getScheduler()
        .runTaskAsynchronously(
            this,
            () -> {
              try (StatusClient client = new StatusClient()) {
                client.connect(port);
                require(client.requestStatus(port), "Server did not answer the status request");
                require(
                    bundledApiSawStatus(api, client.getLocalPort()),
                    "Bundled PacketEvents missed the status connection");
                checkChunkLoadedMob(ocm);
                disableOcmOnServerThread(ocm, packetSupport, expectedPaper);
                pass(expectedPaper, "bundled");
              } catch (Throwable failure) {
                write("FAIL", failure.toString());
              } finally {
                Bukkit.getScheduler().runTask(this, Bukkit::shutdown);
              }
            });
  }

  private static boolean bundledApiSawStatus(Object api, int clientPort) throws Exception {
    final ClassLoader loader = api.getClass().getClassLoader();
    final Class<?> apiClass = Class.forName(BUNDLED_PACKET_API + "PacketEventsAPI", false, loader);
    final Method protocolManager = apiClass.getMethod("getProtocolManager");
    final Collection<?> users =
        (Collection<?>)
            protocolManager
                .getReturnType()
                .getMethod("getUsers")
                .invoke(protocolManager.invoke(api));
    for (Object user : users) {
      final Class<?> userType = user.getClass();
      final InetSocketAddress address =
          (InetSocketAddress) userType.getMethod("getAddress").invoke(user);
      if (address != null && address.getPort() == clientPort) {
        return "STATUS".equals(userType.getMethod("getDecoderState").invoke(user).toString())
            && "STATUS".equals(userType.getMethod("getEncoderState").invoke(user).toString());
      }
    }
    return false;
  }

  private void observeExternalPackets(
      Plugin ocm, Object packetSupport, Plugin provider, boolean expectedPaper) {
    final int port = Bukkit.getPort();
    final String version = provider.getDescription().getVersion();
    final ClassLoader pluginLoader = ocm.getClass().getClassLoader();
    Bukkit.getScheduler()
        .runTaskAsynchronously(
            this,
            () -> {
              try (ExternalPacketObserver observer = new ExternalPacketObserver()) {
                require(observer.isReady(), "Standalone PacketEvents was not ready");
                require(
                    !observer.dispatchesTo(pluginLoader),
                    "OCM registered a packet listener before enabling suppression");
                enableSweepSuppressionOnServerThread((JavaPlugin) ocm);
                require(
                    observer.dispatchesTo(pluginLoader),
                    "OCM did not register a packet listener after reload");
                require(
                    observer.seesStatusResponse(port),
                    "Standalone listener missed the status response before disabling OCM");
                checkChunkLoadedMob(ocm);
                disableOcmOnServerThread(ocm, packetSupport, expectedPaper);
                require(observer.isReady(), "Disabling OCM stopped standalone PacketEvents");
                require(
                    !observer.dispatchesTo(pluginLoader),
                    "OCM left its packet listener registered after shutdown");
                require(
                    observer.seesStatusResponse(port),
                    "Standalone listener missed the status response after disabling OCM");
                pass(expectedPaper, "standalone " + version);
              } catch (Throwable failure) {
                write("FAIL", failure.toString());
              } finally {
                Bukkit.getScheduler().runTask(this, Bukkit::shutdown);
              }
            });
  }

  private void enableSweepSuppressionOnServerThread(JavaPlugin ocm) throws Exception {
    Bukkit.getScheduler()
        .callSyncMethod(
            this,
            () -> {
              final String module = "disable-sword-sweep-particles";
              final FileConfiguration config = ocm.getConfig();
              final List<String> disabled = config.getStringList("disabled_modules");
              final List<String> alwaysEnabled = config.getStringList("always_enabled_modules");
              disabled.remove(module);
              alwaysEnabled.add(module);
              config.set("disabled_modules", disabled);
              config.set("always_enabled_modules", alwaysEnabled);
              ocm.saveConfig();
              require(
                  Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "ocm reload"),
                  "OCM reload command was unavailable");
              return null;
            })
        .get(10, TimeUnit.SECONDS);
  }

  private void pass(boolean expected, String packetBackend) {
    require(errors.isEmpty(), "Startup or shutdown errors: " + errors);
    write(
        "PASS",
        "server="
            + Bukkit.getVersion()
            + "\nexpectedPaper="
            + expected
            + "\npackets="
            + packetBackend
            + "\nchecks="
            + checks
            + "\n");
  }

  private void disableOcmOnServerThread(Plugin ocm, Object packetSupport, boolean expectedPaper)
      throws Exception {
    holdProbeChunk();
    Bukkit.getScheduler()
        .callSyncMethod(
            this,
            () -> {
              final World world = Bukkit.getWorlds().get(0);
              final Location location = world.getSpawnLocation().add(0, 3, 0);
              final Cow owned = world.spawn(location, Cow.class);
              final Cow foreign = world.spawn(location, Cow.class);
              try {
                require(
                    owned.isValid() && foreign.isValid(),
                    "Probe mobs were not added to a tracked chunk");
                final int configuredDelay = configuredMobDelay(ocm);
                // No reload runs between enabling OCM and these spawns.
                require(
                    owned.getMaximumNoDamageTicks() == configuredDelay,
                    "OCM did not set the delay of a mob spawned after startup");
                require(
                    foreign.getMaximumNoDamageTicks() == configuredDelay,
                    "OCM did not set the control mob delay");
                final int foreignDelay = 33;
                foreign.setMaximumNoDamageTicks(foreignDelay);

                Bukkit.getPluginManager().disablePlugin(ocm);
                require(!ocm.isEnabled(), "Plugin remained enabled after shutdown");
                require(
                    !packetReady(packetSupport), "Packet backend remained ready after shutdown");
                require(!flag(ocm, "storageInitialised"), "Storage shutdown did not finish");
                require(
                    owned.getMaximumNoDamageTicks() == VANILLA_MOB_DELAY,
                    "OCM left its hit delay on a loaded mob after shutdown");
                require(
                    foreign.getMaximumNoDamageTicks() == foreignDelay,
                    "Shutdown overwrote a hit delay set by another plugin");
              } finally {
                owned.remove();
                foreign.remove();
              }
              return null;
            })
        .get(10, TimeUnit.SECONDS);
  }

  private static int configuredMobDelay(Plugin ocm) {
    final int configured = ((JavaPlugin) ocm).getConfig().getInt("attack-frequency.mobDelay");
    if (configured == VANILLA_MOB_DELAY) {
      throw new IllegalStateException("Probe requires a change to native mob immunity");
    }
    return configured;
  }

  /**
   * Saves a mob with its chunk and loads it back. The native hit delay is not saved, so the
   * restored mob starts with the vanilla value until OCM applies its own.
   */
  private void checkChunkLoadedMob(Plugin ocm) throws Exception {
    final int configuredDelay = configuredMobDelay(ocm);
    final World world = Bukkit.getWorlds().get(0);
    final boolean separateEntities = entitiesLoadSeparately();
    final ChunkProbe probe =
        onServerThread(
            () -> {
              final Location spawn = world.getSpawnLocation();
              final int x = (spawn.getBlockX() >> 4) + PROBE_CHUNK_OFFSET;
              final int z = spawn.getBlockZ() >> 4;
              final ChunkProbe created =
                  separateEntities
                      ? new EntityChunkProbe(this, world, x, z)
                      : new BlockChunkProbe(world, x, z);
              Bukkit.getPluginManager().registerEvents(created, this);
              return created;
            });
    try {
      final CompletableFuture<List<Entity>> firstLoad = probe.expectLoad();
      final CompletableFuture<List<Entity>> unload = probe.expectUnload();
      // Separate entity loading must finish before a spawned mob is saved. Older servers can
      // queue an idle chunk for unloading on the next tick, so they load, spawn and unload in one
      // task. Unloading may complete in a later tick, which the unload event reports.
      if (separateEntities) {
        onServerThread(probe::load);
        await(firstLoad);
      }
      final UUID mob =
          onServerThread(
              () -> {
                if (!separateEntities) probe.load();
                final UUID id = world.spawn(probe.centre(), Cow.class).getUniqueId();
                probe.unload();
                return id;
              });
      require(containsEntity(await(unload), mob), "Probe mob was not saved with its chunk");

      final CompletableFuture<List<Entity>> reload = probe.expectLoad();
      onServerThread(probe::load);
      final List<Entity> loaded = await(reload);
      onServerThread(
          () -> {
            LivingEntity restored = null;
            for (Entity entity : loaded) {
              if (entity.getUniqueId().equals(mob)) restored = (LivingEntity) entity;
            }
            require(restored != null, "Probe mob was not loaded back with its chunk");
            final int delay = restored.getMaximumNoDamageTicks();
            restored.remove();
            probe.unload();
            require(
                delay == configuredDelay,
                "OCM did not set the delay of a mob loaded with its chunk, got " + delay);
            return null;
          });
    } finally {
      HandlerList.unregisterAll(probe);
    }
  }

  private static boolean entitiesLoadSeparately() {
    try {
      Class.forName("org.bukkit.event.world.EntitiesLoadEvent");
      return true;
    } catch (ClassNotFoundException chunkLoadAddsEntities) {
      return false;
    }
  }

  private static boolean containsEntity(List<Entity> entities, UUID id) {
    for (Entity entity : entities) {
      if (entity.getUniqueId().equals(id)) return true;
    }
    return false;
  }

  private <T> T onServerThread(Callable<T> action) throws Exception {
    // Only guards against a hang; the task may generate the probe chunk.
    return Bukkit.getScheduler().callSyncMethod(this, action).get(60, TimeUnit.SECONDS);
  }

  private static <T> T await(CompletableFuture<T> event) throws Exception {
    // Only guards against a hang; completion comes from the server's chunk event.
    return event.get(60, TimeUnit.SECONDS);
  }

  /** Completes on the server thread when the probe chunk's entities load or unload. */
  private abstract static class ChunkProbe implements Listener {
    final World world;
    final int x;
    final int z;
    private volatile CompletableFuture<List<Entity>> loadFuture = new CompletableFuture<>();
    private volatile CompletableFuture<List<Entity>> unloadFuture = new CompletableFuture<>();

    ChunkProbe(World world, int x, int z) {
      this.world = world;
      this.x = x;
      this.z = z;
    }

    Void load() {
      if (!world.loadChunk(x, z, true)) throw new IllegalStateException("Probe chunk did not load");
      return null;
    }

    /** Saves and unloads the chunk so that the server reports the unload. */
    void unload() {
      world.unloadChunk(x, z, true);
    }

    Location centre() {
      final int blockX = (x << 4) + 8;
      final int blockZ = (z << 4) + 8;
      return new Location(
          world, blockX + 0.5, world.getHighestBlockYAt(blockX, blockZ) + 1, blockZ + 0.5);
    }

    CompletableFuture<List<Entity>> expectLoad() {
      return loadFuture = new CompletableFuture<>();
    }

    CompletableFuture<List<Entity>> expectUnload() {
      return unloadFuture = new CompletableFuture<>();
    }

    final void loaded(Chunk chunk, List<Entity> entities) {
      if (matches(chunk)) loadFuture.complete(new ArrayList<>(entities));
    }

    final void unloaded(Chunk chunk, List<Entity> entities) {
      if (matches(chunk)) unloadFuture.complete(new ArrayList<>(entities));
    }

    private boolean matches(Chunk chunk) {
      return chunk.getWorld().equals(world) && chunk.getX() == x && chunk.getZ() == z;
    }
  }

  /** Registered after OCM, so its listeners at the same priority have already run. */
  private static final class EntityChunkProbe extends ChunkProbe {
    private final Plugin owner;

    EntityChunkProbe(Plugin owner, World world, int x, int z) {
      super(world, x, z);
      this.owner = owner;
    }

    /**
     * Entities load after the chunk. A chunk that nothing holds can unload first and drop the
     * pending entity load, so hold it until the probe unloads it.
     */
    @Override
    Void load() {
      world.addPluginChunkTicket(x, z, owner);
      return super.load();
    }

    @Override
    void unload() {
      world.removePluginChunkTicket(x, z, owner);
      super.unload();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
      loaded(event.getChunk(), event.getEntities());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesUnload(EntitiesUnloadEvent event) {
      unloaded(event.getChunk(), event.getEntities());
    }
  }

  /** Servers without separate entity loading add a chunk's entities before ChunkLoadEvent. */
  private static final class BlockChunkProbe extends ChunkProbe {
    BlockChunkProbe(World world, int x, int z) {
      super(world, x, z);
    }

    /**
     * Before 1.12, World.unloadChunk removes the chunk without ChunkUnloadEvent. A queued unload
     * fires the event and saves the chunk on a later tick on every server without entity events.
     */
    @Override
    void unload() {
      world.unloadChunkRequest(x, z);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
      loaded(event.getChunk(), Arrays.asList(event.getChunk().getEntities()));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnload(ChunkUnloadEvent event) {
      unloaded(event.getChunk(), Arrays.asList(event.getChunk().getEntities()));
    }
  }

  /**
   * Servers leave a new mob outside the world's entity list while its chunk is not loaded far
   * enough: without players or spawn chunks, or while the spawn chunk's stored entities are still
   * loading after startup. Hold the probe chunk and wait until it ticks entities or, where the API
   * has no chunk load level, until its entities have loaded. Plugin tickets end when the observer
   * stops. Servers without separate entity loading add a chunk's entities with the chunk and keep
   * their spawn chunks loaded, so they need no hold.
   */
  private void holdProbeChunk() throws Exception {
    final boolean loadLevel = hasMethod(Chunk.class, "getLoadLevel");
    if (!loadLevel && !entitiesLoadSeparately()) return;
    final CompletableFuture<Void> ready = new CompletableFuture<>();
    Bukkit.getScheduler()
        .runTask(
            this,
            () -> {
              final Chunk chunk = Bukkit.getWorlds().get(0).getSpawnLocation().getChunk();
              chunk.addPluginChunkTicket(this);
              new BukkitRunnable() {
                @Override
                public void run() {
                  if (loadLevel
                      ? chunk.getLoadLevel() != Chunk.LoadLevel.ENTITY_TICKING
                      : !chunk.isEntitiesLoaded()) return;
                  cancel();
                  ready.complete(null);
                }
              }.runTaskTimer(this, 0L, 1L);
            });
    // Only guards against a hang; readiness comes from the chunk's load state.
    ready.get(60, TimeUnit.SECONDS);
  }

  private static boolean hasMethod(Class<?> type, String name) {
    try {
      type.getMethod(name);
      return true;
    } catch (NoSuchMethodException absent) {
      return false;
    }
  }

  private static Object bundledPacketApi(Plugin ocm) throws Exception {
    final Class<?> packets =
        Class.forName(BUNDLED_PACKET_API + "PacketEvents", false, ocm.getClass().getClassLoader());
    return packets.getMethod("getAPI").invoke(null);
  }

  private static boolean packetReady(Object packetSupport) throws Exception {
    return (Boolean) packetSupport.getClass().getMethod("isReady").invoke(packetSupport);
  }

  private static boolean flag(Plugin plugin, String name) throws Exception {
    final Field field = plugin.getClass().getDeclaredField(name);
    field.setAccessible(true);
    return field.getBoolean(plugin);
  }

  private void require(boolean condition, String message) {
    checks++;
    // Bukkit's callSyncMethod forwards exceptions to Future.get(), but can swallow errors.
    if (!condition) throw new IllegalStateException(message);
  }

  private void write(String result, String details) {
    try {
      Files.createDirectories(getDataFolder().toPath());
      Files.write(
          new File(getDataFolder(), "test-results.txt").toPath(),
          result.getBytes(StandardCharsets.UTF_8));
      Files.write(
          new File(getDataFolder(), "startup-details.txt").toPath(),
          details.getBytes(StandardCharsets.UTF_8));
      getLogger().info(result + ": " + details);
    } catch (Exception failure) {
      throw new IllegalStateException(failure);
    }
  }

  @Override
  public void onDisable() {
    Logger.getLogger("").removeHandler(handler);
  }

  static final class StatusClient extends Socket {
    private static final String ADDRESS = "127.0.0.1";

    void connect(int serverPort) throws IOException {
      connect(new InetSocketAddress(ADDRESS, serverPort), 10_000);
      setSoTimeout(10_000);
    }

    boolean requestStatus(int serverPort) throws IOException {
      final ByteArrayOutputStream handshake = new ByteArrayOutputStream();
      final DataOutputStream fields = new DataOutputStream(handshake);
      final byte[] hostname = ADDRESS.getBytes(StandardCharsets.UTF_8);
      writeVarInt(fields, 0);
      writeVarInt(fields, -1); // The status handshake accepts an unknown protocol.
      writeVarInt(fields, hostname.length);
      fields.write(hostname);
      fields.writeShort(serverPort);
      writeVarInt(fields, 1); // Select the status connection state.

      final DataOutputStream requests = new DataOutputStream(getOutputStream());
      writeVarInt(requests, handshake.size());
      handshake.writeTo(requests);
      writeVarInt(requests, 1);
      writeVarInt(requests, 0); // Status request.
      requests.flush();
      return getInputStream().read() != -1;
    }

    private static void writeVarInt(DataOutputStream output, int value) throws IOException {
      while ((value & ~0x7f) != 0) {
        output.writeByte(value & 0x7f | 0x80);
        value >>>= 7;
      }
      output.writeByte(value);
    }
  }
}
