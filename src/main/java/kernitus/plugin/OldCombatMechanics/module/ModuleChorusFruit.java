/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.module;

import java.lang.reflect.Field;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.utilities.CompatibilityCapabilities;
import kernitus.plugin.OldCombatMechanics.utilities.MathsHelper;
import kernitus.plugin.OldCombatMechanics.utilities.RegionTasks;
import kernitus.plugin.OldCombatMechanics.utilities.reflection.Reflector;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

/** A module to control chorus fruits. */
public class ModuleChorusFruit extends OCMModule {

  private final ConcurrentHashMap<UUID, Search> searches = new ConcurrentHashMap<>();
  private final AtomicBoolean warnedTeleportSequence = new AtomicBoolean();

  private BiFunction<Location, Double, Location> foliaCandidate =
      (origin, distance) -> candidate(origin, distance, origin.getWorld().getMaxHeight());

  public ModuleChorusFruit(OCMMain plugin) {
    super(plugin, "chorus-fruit");
    plugin.addDisableListener(searches::clear);
  }

  @Override
  public void reload() {
    searches.clear();
  }

  @EventHandler
  public void onEat(PlayerItemConsumeEvent e) {
    if (e.getItem().getType() != Material.CHORUS_FRUIT) return;
    final Player player = e.getPlayer();

    if (!isEnabled(player)) return;

    if (module().getBoolean("prevent-eating")) {
      e.setCancelled(true);
      return;
    }

    final int hungerValue = module().getInt("hunger-value");
    final double saturationValue = module().getDouble("saturation-value");
    final int previousFoodLevel = player.getFoodLevel();
    final float previousSaturation = player.getSaturation();

    // Run it on the next tick to reset things while not cancelling the chorus fruit eat event
    // This ensures the teleport event is fired and counts towards statistics
    RegionTasks.later(
        plugin,
        player,
        () -> {
          final int newFoodLevel = Math.min(hungerValue + previousFoodLevel, 20);
          final float newSaturation =
              Math.min((float) (saturationValue + previousSaturation), newFoodLevel);

          player.setFoodLevel(newFoodLevel);
          player.setSaturation(newSaturation);

          debug(
              "Food level changed from: " + previousFoodLevel + " to " + player.getFoodLevel(),
              player);
        },
        2L);
  }

  @EventHandler
  public void onTeleport(PlayerTeleportEvent e) {
    if (e.getCause() != PlayerTeleportEvent.TeleportCause.CHORUS_FRUIT) return;

    final Player player = e.getPlayer();
    if (!isEnabled(player)) return;

    final double distance = getMaxTeleportationDistance();

    if (distance == 8) {
      debug("Using vanilla teleport implementation!", player);
      return;
    }

    if (distance <= 0) {
      debug("Chorus teleportation is not allowed", player);
      e.setCancelled(true);
      return;
    }

    if (RegionTasks.isFolia()) return;
    // Not sure when this can occur, but it is marked as @Nullable
    final Location toLocation = e.getTo();

    if (toLocation == null) {
      debug("Teleport target is null", player);
      return;
    }

    final int maxheight = toLocation.getWorld().getMaxHeight();

    final Location origin = player.getLocation();
    Location chosen = null;
    // Mirror vanilla chorus fruit: up to 16 attempts to find a safe spot
    for (int i = 0; i < 16; i++) {
      final Location candidate = candidate(origin, distance, maxheight);
      if (!CompatibilityCapabilities.isInsideWorldBorder(candidate)) continue;
      if (!isSafe(candidate)) continue;

      chosen = candidate;
      break;
    }

    if (chosen == null) {
      debug(
          "No safe chorus teleport found within distance " + distance + ", keeping vanilla target",
          player);
      return;
    }

    e.setTo(chosen);
    debug("Chorus teleport redirected to safe location " + chosen, player);
  }

  private Location candidate(Location origin, double distance, int maxHeight) {
    ThreadLocalRandom rng = ThreadLocalRandom.current();
    double x = origin.getX() + (rng.nextDouble() - 0.5D) * 2 * distance;
    double y =
        MathsHelper.clamp(
            origin.getY() + rng.nextInt(Math.max(1, (int) Math.ceil(distance))), 0, maxHeight - 1);
    double z = origin.getZ() + (rng.nextDouble() - 0.5D) * 2 * distance;
    return new Location(origin.getWorld(), x, y, z);
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void onFoliaTeleport(PlayerTeleportEvent event) {
    if (!RegionTasks.isFolia()
        || event.getCause() != PlayerTeleportEvent.TeleportCause.CHORUS_FRUIT) return;
    Player player = event.getPlayer();
    double distance = getMaxTeleportationDistance();
    if (!(distance > 0) || distance == 8 || event.getTo() == null || !isEnabled(player)) return;
    final Search search;
    try {
      search = new Search(player, distance);
    } catch (ReflectiveOperationException | RuntimeException unavailable) {
      if (warnedTeleportSequence.compareAndSet(false, true))
        plugin
            .getLogger()
            .warning(
                "Cannot track intervening Folia teleports. Keeping the native chorus destination: "
                    + unavailable);
      return;
    }
    searches.put(search.id, search);
    event.setCancelled(true);
    // Wait until other listeners have finished with the original event, including its destination.
    RegionTasks.later(
        plugin,
        player,
        () -> {
          if (!event.isCancelled() || event.getTo() == null) search.discard();
          else if (search.current()) search.tryNext(16, event.getTo().clone());
        },
        search::discard,
        1);
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onOtherTeleport(PlayerTeleportEvent event) {
    if (RegionTasks.isFolia()) searches.remove(event.getPlayer().getUniqueId());
  }

  @EventHandler
  public void onQuit(PlayerQuitEvent event) {
    searches.remove(event.getPlayer().getUniqueId());
  }

  /**
   * Candidate block reads belong to the destination region. Teleport requests belong to the player.
   */
  private final class Search {
    final UUID id;
    final Player player;
    final Location origin;
    final double distance;
    final Object connection;
    final Field teleportSequence;
    final int expectedSequence;

    Search(Player player, double distance) throws ReflectiveOperationException {
      this.player = player;
      this.id = player.getUniqueId();
      this.origin = player.getLocation();
      this.distance = distance;
      // Folia can teleport a player within a region without a Bukkit event. Its connection
      // advances this sequence for teleports, including corrections, but not for walking.
      final Object handle = player.getClass().getMethod("getHandle").invoke(player);
      final Field connectionField = handle.getClass().getField("connection");
      this.connection = connectionField.get(handle);
      this.teleportSequence = Reflector.getField(connectionField.getType(), "awaitingTeleport");
      final int sequence = teleportSequence.getInt(connection);
      // When the native connection dispatches this event, cancellation sends exactly one
      // correction back to the source. It uses the same counter as a successful teleport.
      this.expectedSequence =
          expectsCancellationCorrection(connectionField.getType())
              ? (sequence + 1) % Integer.MAX_VALUE
              : sequence;
    }

    boolean stillAtSource() {
      if (player.getWorld() != origin.getWorld()) return false;
      try {
        return teleportSequence.getInt(connection) == expectedSequence;
      } catch (IllegalAccessException unavailable) {
        return false;
      }
    }

    boolean current() {
      return searches.get(id) == this;
    }

    void discard() {
      searches.remove(id, this);
    }

    void tryNext(int remaining, Location fallback) {
      if (!current()) return;
      if (remaining == 0) {
        finish(fallback);
        return;
      }
      Location target = foliaCandidate.apply(origin, distance);
      if (!CompatibilityCapabilities.isInsideWorldBorder(target)) {
        tryNext(remaining - 1, fallback);
        return;
      }
      RegionTasks.at(
          plugin,
          target,
          () -> {
            if (!current()) return;
            if (isSafe(target)) finish(target);
            else tryNext(remaining - 1, fallback);
          });
    }

    void finish(Location destination) {
      RegionTasks.later(
          plugin,
          player,
          () -> {
            if (searches.remove(id, this)
                && player.isOnline()
                && stillAtSource()
                && isEnabled(player)) {
              // A plugin teleport cannot re-enter the chorus-fruit handler.
              player
                  .teleportAsync(destination, PlayerTeleportEvent.TeleportCause.PLUGIN)
                  .exceptionally(
                      error -> {
                        plugin
                            .getLogger()
                            .warning("Could not complete the chorus-fruit teleport: " + error);
                        return false;
                      });
            }
          },
          this::discard,
          1);
    }
  }

  private static boolean expectsCancellationCorrection(Class<?> connectionType) {
    int listeners = 0;
    for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
      if (frame.getClassName().equals(connectionType.getName())
          && frame.getMethodName().equals("teleport")) return true;
      // A nested synthetic teleport event does not send its own connection correction.
      if (frame.getClassName().equals("org.bukkit.plugin.RegisteredListener")
          && frame.getMethodName().equals("callEvent")
          && ++listeners > 1) return false;
    }
    return false;
  }

  private double getMaxTeleportationDistance() {
    return module().getDouble("max-teleportation-distance");
  }

  private boolean isSafe(Location location) {
    Block feet = location.getBlock();
    Block head = feet.getRelative(BlockFace.UP);
    Block below = feet.getRelative(BlockFace.DOWN);

    boolean feetPassable = CompatibilityCapabilities.isBlockPassable(feet);
    boolean headPassable = CompatibilityCapabilities.isBlockPassable(head);

    if (!feetPassable || !headPassable) return false;
    if (!below.getType().isSolid()) return false;
    return true;
  }
}
