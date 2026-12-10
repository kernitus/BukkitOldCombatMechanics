/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.apiSmokeTest;

import static kernitus.plugin.OldCombatMechanics.apiSmokeTest.FoliaObserver.require;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.Consumable;
import io.papermc.paper.datacomponent.item.consumable.ConsumeEffect;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.Fluid;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/** Sets up native chorus, fall damage and collision controls on the live server. */
final class FoliaObserverChorusFixtures {
  private FoliaObserverChorusFixtures() {}

  static void consume(Player player, ItemStack item) {
    player.getInventory().setItemInOffHand(item);
    player.startUsingItem(EquipmentSlot.OFF_HAND);
    player.completeUsingActiveItem();
  }

  static void armFallImpulse(Player player) {
    try {
      final Object handle = nativePlayer(player);
      final Object impact = handle.getClass().getMethod("position").invoke(handle);
      try {
        handle
            .getClass()
            .getMethod("setIgnoreFallDamageFromCurrentImpulse", boolean.class, impact.getClass())
            .invoke(handle, true, impact);
      } catch (NoSuchMethodException earlierImpulse) {
        handle
            .getClass()
            .getMethod("setIgnoreFallDamageFromCurrentImpulse", boolean.class)
            .invoke(handle, true);
        handle.getClass().getField("currentImpulseImpactPos").set(handle, impact);
      }
      // The fixture tests a live impulse. Keep natural grace expiry outside this test.
      handle
          .getClass()
          .getMethod("applyPostImpulseGraceTime", int.class)
          .invoke(handle, Integer.MAX_VALUE);
    } catch (ReflectiveOperationException failure) {
      throw new IllegalStateException("Cannot arm the native fall impulse", failure);
    }
    require(hasFallImpulse(player), "The native fall impulse was not armed");
  }

  static boolean hasFallImpulse(Player player) {
    try {
      final Object handle = nativePlayer(player);
      return (boolean)
          handle.getClass().getMethod("isIgnoringFallDamageFromCurrentImpulse").invoke(handle);
    } catch (ReflectiveOperationException failure) {
      throw new IllegalStateException("Cannot read the native fall impulse", failure);
    }
  }

  static void refreshDimensions(Player player) {
    try {
      final Object handle = nativePlayer(player);
      handle.getClass().getMethod("refreshDimensions").invoke(handle);
    } catch (ReflectiveOperationException failure) {
      throw new IllegalStateException(
          "Cannot apply the test player's new native dimensions", failure);
    }
  }

  static double land(Player player) {
    final double health = player.getHealth();
    final double absorption = player.getAbsorptionAmount();
    final int noDamageTicks = player.getNoDamageTicks();
    try {
      final double fullHealth = player.getMaxHealth();
      player.setHealth(fullHealth);
      player.setAbsorptionAmount(0);
      player.setNoDamageTicks(0);
      final Object handle = nativePlayer(player);
      final Object sources = handle.getClass().getMethod("damageSources").invoke(handle);
      final Object fall = sources.getClass().getMethod("fall").invoke(sources);
      // Use the native landing damage path so the impulse can actually change the health lost.
      handle
          .getClass()
          .getMethod("causeFallDamage", double.class, float.class, fall.getClass())
          .invoke(handle, 8.0, 1.0f, fall);
      return fullHealth - player.getHealth();
    } catch (ReflectiveOperationException failure) {
      throw new IllegalStateException("Cannot drive native fall damage", failure);
    } finally {
      player.setHealth(health);
      player.setAbsorptionAmount(absorption);
      player.setNoDamageTicks(noDamageTicks);
    }
  }

  static double nativeChorusFallDamage(Player player) {
    final Location start = player.getLocation();
    armFallImpulse(player);
    consume(player, new ItemStack(Material.CHORUS_FRUIT));
    require(!player.getLocation().equals(start), "Native control did not teleport");
    require(!hasFallImpulse(player), "The native chorus move retained the fall impulse");
    final double damage = land(player);
    require(damage > 0, "The native control did not take fall damage");
    return damage;
  }

  static void verifyZeroDistance(FoliaObserver plugin, Player player) {
    final Location start = player.getLocation();
    final PlayerTeleportEvent synthetic =
        new PlayerTeleportEvent(
            player,
            start,
            start.clone().add(1, 0, 0),
            PlayerTeleportEvent.TeleportCause.CHORUS_FRUIT);
    Bukkit.getPluginManager().callEvent(synthetic);
    require(!synthetic.isCancelled(), "Zero distance vetoed a synthetic chorus event");
    final TeleportProbe probe = new TeleportProbe(player);
    Bukkit.getPluginManager().registerEvents(probe, plugin);
    try {
      consume(player, new ItemStack(Material.CHORUS_FRUIT));
      require(
          probe.event != null && probe.event.isCancelled(),
          "Zero distance allowed native chorus fruit");
      require(player.getLocation().equals(start), "Zero-distance chorus fruit moved the player");

      final ItemStack apple = new ItemStack(Material.APPLE);
      apple.setData(
          DataComponentTypes.CONSUMABLE,
          Consumable.consumable().addEffect(ConsumeEffect.teleportRandomlyEffect(8f)).build());
      probe.event = null;
      consume(player, apple);
      require(
          probe.event != null && !probe.event.isCancelled(),
          "Zero distance vetoed a non-chorus consumable");
      require(
          !player.getLocation().equals(start), "The native non-chorus consumable did not teleport");
    } finally {
      HandlerList.unregisterAll(probe);
    }
  }

  private static Object nativePlayer(Player player) throws ReflectiveOperationException {
    return player.getClass().getMethod("getHandle").invoke(player);
  }

  private static final class TeleportProbe implements Listener {
    private final Player player;
    private PlayerTeleportEvent event;

    TeleportProbe(Player player) {
      this.player = player;
    }

    @EventHandler
    public void onTeleport(PlayerTeleportEvent event) {
      if (event.getPlayer() == player
          && event.getCause() == PlayerTeleportEvent.TeleportCause.CHORUS_FRUIT) {
        this.event = event;
      }
    }
  }

  static final class GrowthProbe implements Listener {
    private final Player player;
    private final Location fallback;
    private PlayerTeleportEvent original;
    private PlayerTeleportEvent decision;

    GrowthProbe(Player player, Location fallback) {
      this.player = player;
      this.fallback = fallback;
    }

    @EventHandler
    public void onTeleport(PlayerTeleportEvent event) {
      if (event.getPlayer() != player
          || event.getCause() != PlayerTeleportEvent.TeleportCause.CHORUS_FRUIT) return;
      if (original == null) {
        original = event;
        original.setTo(fallback.clone());
      } else {
        decision = event;
      }
    }

    void verify() {
      require(original != null && original.isCancelled(), "The native move was not deferred");
      require(
          decision != null && !decision.isCancelled() && fallback.equals(decision.getTo()),
          "Protection listeners did not get the native fallback after growth");
    }
  }

  static final class Landings {
    final Location wall;
    final Location waterlogged;
    final Location owner;
    private BlockData wallOriginal;
    private BlockData waterOriginal;
    private boolean addedNeighbourTicket;

    Landings(Location owner) {
      this.owner = owner;
      final int nextChunkBlockX = (owner.getBlockX() & ~15) + 16;
      wall = new Location(owner.getWorld(), nextChunkBlockX - 0.1, owner.getY(), owner.getZ() - 3);
      waterlogged = owner.clone().add(0, 0, -6);
    }

    CompletableFuture<Void> prepare(FoliaObserver plugin) {
      final Location obstacle = wall.clone().add(1, 0, 0);
      return obstacle
          .getWorld()
          .getChunkAtAsync(obstacle)
          .thenCompose(
              chunk ->
                  at(
                      plugin,
                      owner,
                      () -> {
                        require(
                            Bukkit.isOwnedByCurrentRegion(obstacle),
                            "The wall chunk has a different owner");
                        addedNeighbourTicket = chunk.addPluginChunkTicket(plugin);
                        final Block wallBlock = obstacle.getBlock();
                        final Block fluidBlock = waterlogged.getBlock();
                        wallOriginal = wallBlock.getBlockData();
                        waterOriginal = fluidBlock.getBlockData();
                        wallBlock.setType(Material.STONE, false);
                        final Waterlogged light = (Waterlogged) Material.LIGHT.createBlockData();
                        light.setWaterlogged(true);
                        fluidBlock.setBlockData(light, false);
                        require(
                            wall.getBlock().isPassable(),
                            "The wall overlaps the candidate's centre");
                        require(
                            fluidBlock.getCollisionShape().getBoundingBoxes().isEmpty(),
                            "The fluid fixture has a solid collision shape");
                        require(
                            waterlogged.getWorld().getFluidData(waterlogged).getFluidType()
                                != Fluid.EMPTY,
                            "The waterlogged landing has no fluid");
                      }));
    }

    CompletableFuture<Void> restore(FoliaObserver plugin) {
      if (wallOriginal == null) return CompletableFuture.completedFuture(null);
      final Location obstacle = wall.clone().add(1, 0, 0);
      return at(
          plugin,
          owner,
          () -> {
            obstacle.getBlock().setBlockData(wallOriginal, false);
            waterlogged.getBlock().setBlockData(waterOriginal, false);
            if (addedNeighbourTicket) obstacle.getChunk().removePluginChunkTicket(plugin);
          });
    }

    private static CompletableFuture<Void> at(
        FoliaObserver plugin, Location owner, Runnable action) {
      final CompletableFuture<Void> result = new CompletableFuture<>();
      Bukkit.getRegionScheduler()
          .execute(
              plugin,
              owner,
              () -> {
                try {
                  action.run();
                  result.complete(null);
                } catch (Throwable failure) {
                  result.completeExceptionally(failure);
                }
              });
      return result;
    }
  }
}
