/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.utilities;

import io.papermc.paper.ServerBuildInfo;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.kyori.adventure.key.Key;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitRunnable;

/**
 * Routes work to its owner. Paper keeps the established Bukkit task timing, including on Java 8.
 */
public final class RegionTasks {
  private RegionTasks() {}

  public interface Task {
    void cancel();
  }

  private static final boolean FOLIA = detectFolia();

  private static boolean detectFolia() {
    // Modern Paper also offers region schedulers, so their presence alone cannot select this path.
    try {
      return ServerBuildInfo.buildInfo().isBrandCompatible(Key.key("papermc", "folia"));
    } catch (NoClassDefFoundError | NoSuchMethodError absentBuildInfo) {
      // Early Folia builds predate the public brand API.
    }
    try {
      Class.forName(
          "io.papermc.paper.threadedregions.RegionizedServer",
          false,
          Bukkit.class.getClassLoader());
      return true;
    } catch (ClassNotFoundException absent) {
      return false;
    }
  }

  public static boolean isFolia() {
    return FOLIA;
  }

  public static boolean owns(Entity entity) {
    return !FOLIA || Bukkit.isOwnedByCurrentRegion(entity);
  }

  public static boolean owns(Location location) {
    return !FOLIA || Bukkit.isOwnedByCurrentRegion(location);
  }

  public static void at(Plugin plugin, Location location, Runnable action) {
    if (FOLIA) {
      if (owns(location)) action.run();
      else Folia.at(plugin, location, action);
    } else if (Bukkit.isPrimaryThread()) action.run();
    else Bukkit.getScheduler().runTask(plugin, action);
  }

  public static void onEntity(Plugin plugin, Entity entity, Runnable action) {
    if (FOLIA ? owns(entity) : Bukkit.isPrimaryThread()) action.run();
    else later(plugin, entity, action, 1);
  }

  public static void forEachPlayer(Plugin plugin, Consumer<Player> action) {
    for (Player player : Bukkit.getOnlinePlayers()) {
      onEntity(plugin, player, () -> action.accept(player));
    }
  }

  /** A world-wide reload must visit each loaded chunk on its owner before reading its entities. */
  public static void forEachLivingEntity(Plugin plugin, Consumer<LivingEntity> action) {
    for (World world : Bukkit.getWorlds()) {
      if (FOLIA) Folia.visitLoadedChunks(plugin, world, action);
      else world.getLivingEntities().forEach(action);
    }
  }

  public static Task later(Plugin plugin, Entity entity, Runnable action, long delay) {
    return later(plugin, entity, action, null, delay);
  }

  public static Task later(
      Plugin plugin, Entity entity, Runnable action, Runnable retired, long delay) {
    if (FOLIA) return Folia.later(plugin, entity, action, retired, delay);
    return Bukkit.getScheduler().runTaskLater(plugin, action, delay)::cancel;
  }

  public static Task repeatWhile(
      Plugin plugin, Entity entity, BooleanSupplier action, long delay, long period) {
    if (FOLIA) return Folia.repeatWhile(plugin, entity, action, delay, period);
    return new BukkitRunnable() {
          @Override
          public void run() {
            if (!action.getAsBoolean()) cancel();
          }
        }.runTaskTimer(plugin, delay, period)
        ::cancel;
  }

  public static Task globalLater(Plugin plugin, Runnable action, long delay) {
    if (FOLIA) return Folia.globalLater(plugin, action, delay);
    return Bukkit.getScheduler().runTaskLater(plugin, action, delay)::cancel;
  }

  public static Task asyncLater(Plugin plugin, Runnable action, long delay) {
    if (FOLIA) return Folia.asyncLater(plugin, action, delay);
    return Bukkit.getScheduler().runTaskLaterAsynchronously(plugin, action, delay)::cancel;
  }

  // Isolate signatures containing modern Paper scheduler types from legacy class verification.
  private static final class Folia {
    private static final Task RETIRED = () -> {};

    static void at(Plugin plugin, Location location, Runnable action) {
      Bukkit.getRegionScheduler().execute(plugin, location, action);
    }

    static void visitLoadedChunks(Plugin plugin, World world, Consumer<LivingEntity> action) {
      for (Chunk chunk : world.getLoadedChunks()) {
        Bukkit.getRegionScheduler()
            .execute(
                plugin,
                world,
                chunk.getX(),
                chunk.getZ(),
                () -> {
                  // A chunk can unload between the snapshot and this callback. Do not reload it.
                  if (!plugin.isEnabled() || !chunk.isLoaded() || !chunk.isEntitiesLoaded()) return;
                  for (Entity entity : chunk.getEntities()) {
                    if (entity instanceof LivingEntity) action.accept((LivingEntity) entity);
                  }
                });
      }
    }

    static Task later(Plugin plugin, Entity entity, Runnable action, Runnable retired, long delay) {
      ScheduledTask task =
          entity
              .getScheduler()
              .runDelayed(plugin, ignored -> action.run(), retired, Math.max(1, delay));
      if (task != null) return task::cancel;
      if (retired != null) retired.run();
      return RETIRED;
    }

    static Task repeatWhile(
        Plugin plugin, Entity entity, BooleanSupplier action, long delay, long period) {
      ScheduledTask task =
          entity
              .getScheduler()
              .runAtFixedRate(
                  plugin,
                  current -> {
                    if (!action.getAsBoolean()) current.cancel();
                  },
                  null,
                  Math.max(1, delay),
                  period);
      return task == null ? RETIRED : task::cancel;
    }

    static Task globalLater(Plugin plugin, Runnable action, long delay) {
      return Bukkit.getGlobalRegionScheduler()
              .runDelayed(plugin, ignored -> action.run(), Math.max(1, delay))
          ::cancel;
    }

    static Task asyncLater(Plugin plugin, Runnable action, long delay) {
      if (delay == 0)
        return Bukkit.getAsyncScheduler().runNow(plugin, ignored -> action.run())::cancel;
      return Bukkit.getAsyncScheduler()
              .runDelayed(plugin, ignored -> action.run(), delay * 50, TimeUnit.MILLISECONDS)
          ::cancel;
    }
  }
}
