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
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Cow;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Independent observer: remains enabled when OCM rejects the server. */
public final class PlatformStartupObserver extends JavaPlugin {
  private static final String BUNDLED_PACKET_API =
      "kernitus.plugin.OldCombatMechanics.lib.packetevents.api.";
  private final List<String> errors = new CopyOnWriteArrayList<>();
  private int requirementMessages;
  private int checks;
  private final Handler handler =
      new Handler() {
        @Override
        public void publish(LogRecord record) {
          if (record.getThrown() != null)
            errors.add(record.getMessage() + ": " + record.getThrown());
          if (String.valueOf(record.getMessage()).contains("OldCombatMechanics requires Paper"))
            requirementMessages++;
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
              final boolean expected =
                  Boolean.parseBoolean(System.getProperty("ocm.platform.expected", "true"));
              final boolean standalonePackets =
                  Boolean.getBoolean("ocm.platform.standalonePackets");
              try {
                final Plugin ocm = Bukkit.getPluginManager().getPlugin("OldCombatMechanics");
                require(ocm != null, "OCM was not loaded");
                require(ocm.isEnabled() == expected, "Unexpected enabled state");
                require(flag(ocm, "supportedPlatform") == expected, "Unexpected marker result");
                final Object packetSupport =
                    ocm.getClass().getMethod("getPacketSupport").invoke(ocm);
                require(
                    (packetSupport != null) == expected, "Unexpected packet support acquisition");
                require(
                    flag(ocm, "storageInitialised") == expected,
                    "Unexpected storage initialisation");
                if (expected) {
                  require(packetReady(packetSupport), "Packet backend was not ready after startup");
                  require(
                      new File(ocm.getDataFolder(), "config.yml").isFile(),
                      "Missing configuration");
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
                    observeExternalPackets(ocm, packetSupport, provider);
                    return;
                  }
                  require(selected == null, "Unexpected standalone PacketEvents selection");
                  final Object bundledApi = bundledPacketApi(ocm);
                  require(bundledApi != null, "Bundled PacketEvents API was not acquired");
                  observeBundledPackets(ocm, packetSupport, bundledApi);
                  return;
                } else {
                  require(bundledPacketApi(ocm) == null, "Rejected startup acquired a packet API");
                  require(
                      HandlerList.getRegisteredListeners(ocm).isEmpty(),
                      "Rejected startup registered listeners");
                  require(
                      Bukkit.getScheduler().getPendingTasks().stream()
                          .noneMatch(task -> task.getOwner() == ocm),
                      "Rejected startup scheduled work");
                  require(!ocm.getDataFolder().exists(), "Rejected startup created plugin data");
                  require(
                      Bukkit.getServicesManager().getRegistrations(ocm).isEmpty(),
                      "Rejected startup registered services");
                  require(
                      ocm.getClass().getMethod("getInstance").invoke(null) == null,
                      "Rejected startup set the singleton");
                  require(
                      requirementMessages == 1,
                      "Expected exactly one Paper requirement message, got " + requirementMessages);
                }
                pass(false, "none");
              } catch (Throwable failure) {
                write("FAIL", failure.toString());
              }
              Bukkit.shutdown();
            });
  }

  private void observeBundledPackets(Plugin ocm, Object packetSupport, Object api) {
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
                disableOcmOnServerThread(ocm, packetSupport);
                pass(true, "bundled");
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

  private void observeExternalPackets(Plugin ocm, Object packetSupport, Plugin provider) {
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
                disableOcmOnServerThread(ocm, packetSupport);
                require(observer.isReady(), "Disabling OCM stopped standalone PacketEvents");
                require(
                    !observer.dispatchesTo(pluginLoader),
                    "OCM left its packet listener registered after shutdown");
                require(
                    observer.seesStatusResponse(port),
                    "Standalone listener missed the status response after disabling OCM");
                pass(true, "standalone " + version);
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

  private void disableOcmOnServerThread(Plugin ocm, Object packetSupport) throws Exception {
    Bukkit.getScheduler()
        .callSyncMethod(
            this,
            () -> {
              final World world = Bukkit.getWorlds().get(0);
              final Location location = world.getSpawnLocation().add(0, 3, 0);
              final Cow owned = world.spawn(location, Cow.class);
              final Cow foreign = world.spawn(location, Cow.class);
              try {
                final int vanillaDelay = 20;
                final int configuredDelay =
                    ((JavaPlugin) ocm).getConfig().getInt("attack-frequency.mobDelay");
                require(
                    configuredDelay != vanillaDelay,
                    "Probe requires a change to native mob immunity");
                require(
                    owned.getMaximumNoDamageTicks() == configuredDelay,
                    "OCM did not set the mob delay");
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
                    owned.getMaximumNoDamageTicks() == vanillaDelay,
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
