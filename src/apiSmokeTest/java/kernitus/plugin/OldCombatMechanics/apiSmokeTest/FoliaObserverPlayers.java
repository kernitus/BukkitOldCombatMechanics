/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.apiSmokeTest;

import static kernitus.plugin.OldCombatMechanics.apiSmokeTest.FoliaObserver.require;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.AttackRange;
import java.lang.reflect.Field;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;
import kernitus.plugin.OldCombatMechanics.ModuleLoader;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.apiSmokeTest.FoliaObserver.Fight;
import kernitus.plugin.OldCombatMechanics.module.ModuleChorusFruit;
import kernitus.plugin.OldCombatMechanics.module.ModuleGoldenApple;
import kernitus.plugin.OldCombatMechanics.utilities.Config;
import kernitus.plugin.OldCombatMechanics.utilities.damage.AttackCooldownSnapshot;
import kernitus.plugin.OldCombatMechanics.utilities.storage.PlayerStorage;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityKnockbackEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

/** Network clients join normally and remain online for server shutdown. */
final class FoliaObserverPlayers implements Listener {
  private static final float OCM_RANGE = 2.25f;
  private static final double RELOADED_SPEED = 41.0;
  private final FoliaObserver plugin;
  private final CompletableFuture<Player> lowPlayer = new CompletableFuture<>();
  private final CompletableFuture<Player> highPlayer = new CompletableFuture<>();
  private final CountDownLatch firstSnapshotObserved = new CountDownLatch(1);
  private final AtomicBoolean originalChorusCancelled = new AtomicBoolean();
  private final CompletableFuture<Void> remoteArrowHit = new CompletableFuture<>();
  private final CompletableFuture<Void> remoteArrowKnockback = new CompletableFuture<>();
  private volatile UUID remoteArrow;
  private String netherModeset;

  FoliaObserverPlayers(FoliaObserver plugin) {
    this.plugin = plugin;
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onPlayerJoin(PlayerJoinEvent event) {
    final Player player = event.getPlayer();
    if (player.getName().equals("OCMFoliaLow")) lowPlayer.complete(player);
    if (player.getName().equals("OCMFoliaHigh")) highPlayer.complete(player);
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onChorusTeleport(PlayerTeleportEvent event) {
    if (event.getPlayer() == lowPlayer.getNow(null)
        && event.getCause() == PlayerTeleportEvent.TeleportCause.CHORUS_FRUIT) {
      originalChorusCancelled.set(event.isCancelled());
    }
  }

  CompletableFuture<Void> admit(Fight first, Fight second) {
    return CompletableFuture.allOf(
        lowPlayer.thenCompose(player -> placePlayer(player, first)),
        highPlayer.thenCompose(player -> placePlayer(player, second)));
  }

  private CompletableFuture<Void> placePlayer(Player player, Fight fight) {
    final CompletableFuture<Void> ready = new CompletableFuture<>();
    player
        .getScheduler()
        .run(
            plugin,
            task ->
                player
                    .teleportAsync(fight.origin.clone().add(0.9, 0, -0.7))
                    .whenComplete(
                        (teleported, failure) -> {
                          if (failure != null) {
                            ready.completeExceptionally(failure);
                          } else if (!teleported) {
                            ready.completeExceptionally(
                                new AssertionError("Player teleport failed"));
                          } else {
                            fight.player = player;
                            ready.complete(null);
                          }
                        }),
            () -> ready.completeExceptionally(new AssertionError("Player left during setup")));
    return ready;
  }

  void attack(Fight fight) {
    final Player player = fight.player;
    player.getInventory().setItemInMainHand(null);
    attackSpeed(player).setBaseValue(player == lowPlayer.getNow(null) ? 4.0 : 40.0);
    try {
      final Object handle = player.getClass().getMethod("getHandle").invoke(player);
      handle.getClass().getMethod("resetAttackStrengthTicker").invoke(handle);
    } catch (ReflectiveOperationException failure) {
      throw new IllegalStateException("Cannot reset the test player's native recharge", failure);
    }
    fight.expectedStrength = player.getCooledAttackStrength(0.5f);
    player.attack(fight.target);
  }

  void verifySnapshot(Fight fight, boolean first) throws InterruptedException {
    try {
      if (!first) {
        require(
            firstSnapshotObserved.await(5, TimeUnit.SECONDS), "First snapshot was not observed");
      }
      final Float strength = AttackCooldownSnapshot.strength(fight.player);
      require(
          strength != null && Math.abs(strength - fight.expectedStrength) < 0.0001f,
          "Unexpected snapshot " + strength + ", expected " + fight.expectedStrength);
    } finally {
      if (first) firstSnapshotObserved.countDown();
    }
  }

  CompletableFuture<Void> equipSwords(Player first, Player second) {
    return CompletableFuture.allOf(
        once(
            first,
            () -> first.getInventory().setItemInMainHand(new ItemStack(Material.DIAMOND_SWORD))),
        once(
            second,
            () -> second.getInventory().setItemInMainHand(new ItemStack(Material.DIAMOND_SWORD))));
  }

  void configure(OCMMain ocm, Fight first, Fight second) {
    require(first.expectedStrength < second.expectedStrength, "Player strengths did not differ");
    final List<String> enabled = ocm.getConfig().getStringList("always_enabled_modules");
    final List<String> disabled = ocm.getConfig().getStringList("disabled_modules");
    for (String module : new String[] {"chorus-fruit", "attack-range"}) {
      if (disabled.remove(module)) enabled.add(module);
    }
    ocm.getConfig().set("always_enabled_modules", enabled);
    ocm.getConfig().set("disabled_modules", disabled);
    ocm.getConfig().set("attack-range.max-range", OCM_RANGE);
    ocm.getConfig().set("chorus-fruit.max-teleportation-distance", 5000.0);
    ocm.getConfig().set("disable-attack-cooldown.generic-attack-speed", RELOADED_SPEED);
    ocm.getConfig().set("old-golden-apples.cooldown.normal", 30);
    ocm.getConfig().set("old-golden-apples.cooldown.show-item-cooldown", true);
    ocm.getConfig().set("sword-blocking.paper-animation", false);
    ocm.getConfig().set("sword-blocking.use-permission", false);
    final World nether = Objects.requireNonNull(Bukkit.getWorld("world_nether"));
    // Alternate fixture modesets so an existing save cannot satisfy the world-change assertion.
    final String stored =
        PlayerStorage.getModesetForWorld(first.player.getUniqueId(), nether.getUID());
    netherModeset = "new".equals(stored) ? "folia-observer" : "new";
    ocm.getConfig().set("modesets.folia-observer", Collections.emptyList());
    ocm.getConfig().set("worlds." + nether.getName(), Collections.singletonList(netherModeset));
    setCleanupModuleAssignments(ocm, true);
    setOldModesetAttackCooldown(ocm, true);
    ocm.saveConfig();
  }

  private static void setCleanupModuleAssignments(OCMMain ocm, boolean enabled) {
    final List<String> cleanupModules = Arrays.asList("old-golden-apples", "sword-blocking");
    final ConfigurationSection modesets =
        Objects.requireNonNull(ocm.getConfig().getConfigurationSection("modesets"));
    for (String name : modesets.getKeys(false)) {
      final List<String> modules = modesets.getStringList(name);
      if (modules.removeAll(cleanupModules)) modesets.set(name, modules);
    }

    final List<String> always = ocm.getConfig().getStringList("always_enabled_modules");
    final List<String> disabled = ocm.getConfig().getStringList("disabled_modules");
    always.removeAll(cleanupModules);
    disabled.removeAll(cleanupModules);
    (enabled ? always : disabled).addAll(cleanupModules);
    ocm.getConfig().set("always_enabled_modules", always);
    ocm.getConfig().set("disabled_modules", disabled);
  }

  private static void setOldModesetAttackCooldown(OCMMain ocm, boolean enabled) {
    final String module = "disable-attack-cooldown";
    final List<String> old = ocm.getConfig().getStringList("modesets.old");
    final List<String> disabled = ocm.getConfig().getStringList("disabled_modules");
    old.remove(module);
    disabled.remove(module);
    (enabled ? old : disabled).add(module);
    ocm.getConfig().set("modesets.old", old);
    ocm.getConfig().set("disabled_modules", disabled);
  }

  CompletableFuture<Void> testQuitCleanup(OCMMain ocm, Player player) {
    final Runnable restoreClock =
        replaceField(
            ModuleGoldenApple.getInstance(), "clock", Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
    final ItemStack offhand = new ItemStack(Material.TOTEM_OF_UNDYING);
    return once(player, () -> eatGoldenApple(player))
        .thenCompose(ignored -> await(player, p -> p.hasCooldown(Material.GOLDEN_APPLE)))
        .thenCompose(
            ignored ->
                once(
                    player,
                    () -> {
                      player.getInventory().setItemInOffHand(offhand);
                      Bukkit.getPluginManager()
                          .callEvent(
                              new PlayerInteractEvent(
                                  player,
                                  Action.RIGHT_CLICK_AIR,
                                  player.getInventory().getItemInMainHand(),
                                  null,
                                  BlockFace.SELF,
                                  EquipmentSlot.HAND));
                      require(
                          player.getInventory().getItemInOffHand().getType() == Material.SHIELD,
                          "Sword blocking did not install a temporary shield");
                      // Hold the player's tick until reload completes so the regional tasks cannot
                      // run between unregistering the modules and delivering the quit event.
                      reloadCleanupModules(ocm, false);
                      try {
                        require(
                            player.hasCooldown(Material.GOLDEN_APPLE),
                            "Expected a pending cooldown");
                        require(
                            attackSpeed(player).getBaseValue() == RELOADED_SPEED,
                            "Attack speed changed before the player tick resumed");
                        Bukkit.getPluginManager()
                            .callEvent(new PlayerQuitEvent(player, Component.empty()));
                        require(
                            !player.hasCooldown(Material.GOLDEN_APPLE),
                            "Quit left the disabled module's cooldown active");
                        require(
                            offhand.equals(player.getInventory().getItemInOffHand()),
                            "Quit left a temporary shield in place of the original offhand");
                        require(
                            attackSpeed(player).getBaseValue() == 4.0,
                            "Quit left OCM's attack speed active");
                      } finally {
                        reloadCleanupModules(ocm, true);
                        Bukkit.getPluginManager()
                            .callEvent(new PlayerJoinEvent(player, Component.empty()));
                      }
                      player.clearActiveItem();
                      eatGoldenApple(player);
                    }))
        .thenCompose(
            ignored ->
                await(player, p -> p.hasCooldown(Material.GOLDEN_APPLE) && hasReloadedSettings(p)))
        .thenCompose(ignored -> once(player, () -> player.getInventory().setItemInOffHand(offhand)))
        .whenComplete((ignored, failure) -> restoreClock.run());
  }

  CompletableFuture<Void> testForeignAttackSpeedOnQuit(Player player) {
    return await(player, FoliaObserverPlayers::hasReloadedSettings)
        .thenCompose(
            ignored ->
                once(
                    player,
                    () -> {
                      final AttributeInstance speed = attackSpeed(player);
                      speed.setBaseValue(9.0);
                      try {
                        Bukkit.getPluginManager()
                            .callEvent(new PlayerQuitEvent(player, Component.empty()));
                        require(
                            speed.getBaseValue() == 9.0, "Quit overwrote a foreign attack speed");
                      } finally {
                        speed.setBaseValue(4.0);
                        Bukkit.getPluginManager()
                            .callEvent(new PlayerJoinEvent(player, Component.empty()));
                      }
                    }))
        .thenCompose(ignored -> await(player, FoliaObserverPlayers::hasReloadedSettings));
  }

  private void reloadCleanupModules(OCMMain ocm, boolean enabled) {
    final CompletableFuture<Void> reloaded = new CompletableFuture<>();
    Bukkit.getGlobalRegionScheduler()
        .run(
            plugin,
            task -> {
              try {
                setCleanupModuleAssignments(ocm, enabled);
                setOldModesetAttackCooldown(ocm, enabled);
                ocm.saveConfig();
                Config.reload();
                reloaded.complete(null);
              } catch (Throwable failure) {
                reloaded.completeExceptionally(failure);
              }
            });
    try {
      reloaded.get(10, TimeUnit.SECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new AssertionError("Interrupted while checking quit cleanup", interrupted);
    } catch (ExecutionException | TimeoutException failure) {
      throw new AssertionError("Could not reload the modules with pending cleanup", failure);
    }
  }

  private static void eatGoldenApple(Player player) {
    player.getInventory().setItemInOffHand(new ItemStack(Material.GOLDEN_APPLE));
    player.startUsingItem(EquipmentSlot.OFF_HAND);
    player.completeUsingActiveItem();
  }

  CompletableFuture<Void> verifyReload(Player first, Player second) {
    return CompletableFuture.allOf(
        await(first, FoliaObserverPlayers::hasReloadedSettings),
        await(second, FoliaObserverPlayers::hasReloadedSettings));
  }

  private static boolean hasReloadedSettings(Player player) {
    final AttackRange range =
        player.getInventory().getItemInMainHand().getData(DataComponentTypes.ATTACK_RANGE);
    return attackSpeed(player).getBaseValue() == RELOADED_SPEED
        && range != null
        && range.maxReach() == OCM_RANGE;
  }

  CompletableFuture<Void> testRemoteArrow(Fight first, Fight second) {
    final CompletableFuture<Location> destination = new CompletableFuture<>();
    final Player target = second.player;
    return once(
            target,
            () -> {
              target.setNoDamageTicks(0);
              target.setVelocity(new Vector());
              destination.complete(target.getLocation().add(0, 0.8, -2.0));
            })
        .thenCompose(
            ignored ->
                once(
                    first.player,
                    () -> {
                      final Arrow arrow =
                          first
                              .origin
                              .getWorld()
                              .spawn(first.origin.clone().add(0, 2, 0), Arrow.class);
                      arrow.setGravity(false);
                      arrow.setShooter(first.player);
                      arrow.setHasLeftShooter(true);
                      arrow.setDamage(2.0);
                      remoteArrow = arrow.getUniqueId();
                      arrow
                          .teleportAsync(destination.join())
                          .whenComplete(
                              (teleported, failure) -> {
                                if (failure != null || !teleported) {
                                  remoteArrowHit.completeExceptionally(
                                      new AssertionError(
                                          "Could not move the arrow to the other region", failure));
                                  return;
                                }
                                arrow
                                    .getScheduler()
                                    .run(
                                        plugin,
                                        task -> arrow.setVelocity(new Vector(0, 0, 1.4)),
                                        () ->
                                            remoteArrowHit.completeExceptionally(
                                                new AssertionError(
                                                    "Arrow retired during its region transfer")));
                              });
                    }))
        .thenCompose(ignored -> remoteArrowHit)
        .thenCompose(ignored -> remoteArrowKnockback);
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onRemoteArrowDamage(EntityDamageByEntityEvent event) {
    if (!event.getDamager().getUniqueId().equals(remoteArrow)
        || event.getEntity() != highPlayer.getNow(null)) return;
    try {
      require(
          !Bukkit.isOwnedByCurrentRegion(lowPlayer.getNow(null)), "Shooter owns the victim region");
      final Arrow arrow = (Arrow) event.getDamager();
      require(
          arrow.getOwnerUniqueId().equals(lowPlayer.getNow(null).getUniqueId()),
          "Arrow lost its shooter identity");
      require(event.getFinalDamage() > 0, "Remote arrow did not deal damage");
      remoteArrowHit.complete(null);
    } catch (Throwable failure) {
      remoteArrowHit.completeExceptionally(failure);
    }
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onRemoteArrowKnockback(EntityKnockbackEvent event) {
    if (event.getEntity() != highPlayer.getNow(null) || !remoteArrowHit.isDone()) return;
    if (!(event.getEntity().getLastDamageCause() instanceof EntityDamageByEntityEvent)) return;
    final EntityDamageByEntityEvent damage =
        (EntityDamageByEntityEvent) event.getEntity().getLastDamageCause();
    if (!damage.getDamager().getUniqueId().equals(remoteArrow)) return;
    if (event.getFinalKnockback().lengthSquared() > 0.001) remoteArrowKnockback.complete(null);
  }

  CompletableFuture<Void> testChorusFruit(Fight first, Fight second) {
    final Location candidate = second.origin.clone().add(3, 0, 3);
    return withPendingChorusSearch(
        first.player,
        candidate,
        this::walkOneStep,
        candidate,
        "Walking invalidated the pending chorus search");
  }

  CompletableFuture<Void> testSupersededChorusFruit(Fight first, Fight second) {
    final Player player = first.player;
    final Location candidate = second.origin.clone().add(3, 0, 3);
    final Location start = first.origin.clone().add(1, 0, -1);
    final Location newerDestination = first.origin.clone().add(4, 0, -1);
    return teleport(player, start)
        .thenCompose(
            ignored ->
                withPendingChorusSearch(
                    player,
                    candidate,
                    p -> teleport(p, newerDestination),
                    newerDestination,
                    "A pending chorus search replaced a newer teleport"));
  }

  private CompletableFuture<Void> withPendingChorusSearch(
      Player player,
      Location candidate,
      Function<Player, CompletableFuture<Void>> action,
      Location expectedDestination,
      String failureDetail) {
    final ModuleChorusFruit module = chorusModule();
    final Map<?, ?> searches = pendingChorusSearches(module);
    final CompletableFuture<Runnable> restoreSampler = new CompletableFuture<>();
    final CompletableFuture<Void> sampled = new CompletableFuture<>();
    final CompletableFuture<Void> candidateRegionHeld = new CompletableFuture<>();
    final CountDownLatch release = new CountDownLatch(1);
    Bukkit.getRegionScheduler()
        .execute(
            plugin,
            candidate,
            () -> {
              candidateRegionHeld.complete(null);
              try {
                if (!release.await(10, TimeUnit.SECONDS)) {
                  sampled.completeExceptionally(
                      new AssertionError("Chorus candidate barrier timed out"));
                }
              } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                sampled.completeExceptionally(interrupted);
              }
            });

    return candidateRegionHeld
        .thenCompose(
            ignored ->
                once(
                    player,
                    () -> {
                      require(
                          !Bukkit.isOwnedByCurrentRegion(candidate),
                          "Chorus candidate must be across regions");
                      originalChorusCancelled.set(false);
                      restoreSampler.complete(
                          replaceChorusSampler(
                              module,
                              (origin, distance) -> {
                                sampled.complete(null);
                                return candidate.clone();
                              }));
                      eatChorusFruit(player);
                    }))
        .thenCompose(ignored -> sampled)
        .thenCompose(
            ignored -> {
              require(originalChorusCancelled.get(), "Original chorus event was not cancelled");
              require(
                  searches.containsKey(player.getUniqueId()),
                  "Chorus search did not remain pending");
              return action.apply(player);
            })
        .thenCompose(
            ignored -> {
              release.countDown();
              // Observe retirement of the actual search before deciding where the player ended up.
              return await(
                  player,
                  p -> {
                    if (searches.containsKey(p.getUniqueId())) return false;
                    require(
                        p.getLocation().distanceSquared(expectedDestination) < 0.2, failureDetail);
                    return true;
                  });
            })
        .whenComplete(
            (ignored, failure) -> {
              release.countDown();
              restoreSampler.getNow(() -> {}).run();
            });
  }

  private CompletableFuture<Void> walkOneStep(Player player) {
    return await(
        player,
        p -> {
          try {
            final Object handle = p.getClass().getMethod("getHandle").invoke(p);
            final Object connection = handle.getClass().getField("connection").get(handle);
            final Field outstanding =
                connection.getClass().getDeclaredField("awaitingPositionFromClient");
            outstanding.setAccessible(true);
            // The real client must acknowledge the original chorus cancellation's correction.
            if (outstanding.get(connection) != null) return false;
            final Location step = p.getLocation().add(0.1, 0, 0);
            final Class<?> move =
                Class.forName("net.minecraft.network.protocol.game.ServerboundMovePlayerPacket");
            final Object packet =
                Class.forName(move.getName() + "$Pos")
                    .getConstructor(
                        double.class, double.class, double.class, boolean.class, boolean.class)
                    .newInstance(step.getX(), step.getY(), step.getZ(), true, false);
            connection.getClass().getMethod("handleMovePlayer", move).invoke(connection, packet);
            require(
                p.getLocation().distanceSquared(step) < 0.0001,
                "The native walking packet did not move the player");
            return true;
          } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot drive a native player movement step", failure);
          }
        });
  }

  private static void eatChorusFruit(Player player) {
    player.getInventory().setItemInOffHand(new ItemStack(Material.CHORUS_FRUIT));
    player.startUsingItem(EquipmentSlot.OFF_HAND);
    player.completeUsingActiveItem();
  }

  private static ModuleChorusFruit chorusModule() {
    return ModuleLoader.getModules().stream()
        .filter(ModuleChorusFruit.class::isInstance)
        .map(ModuleChorusFruit.class::cast)
        .findFirst()
        .orElseThrow(() -> new AssertionError("Chorus fruit module missing"));
  }

  private static Map<?, ?> pendingChorusSearches(ModuleChorusFruit module) {
    try {
      final Field field = ModuleChorusFruit.class.getDeclaredField("searches");
      field.setAccessible(true);
      return (Map<?, ?>) field.get(module);
    } catch (ReflectiveOperationException failure) {
      throw new IllegalStateException("Cannot observe completion of the chorus search", failure);
    }
  }

  private static Runnable replaceChorusSampler(
      ModuleChorusFruit module, BiFunction<Location, Double, Location> sampler) {
    return replaceField(module, "foliaCandidate", sampler);
  }

  private static Runnable replaceField(Object target, String name, Object replacement) {
    try {
      final Field field = target.getClass().getDeclaredField(name);
      field.setAccessible(true);
      final Object original = field.get(target);
      field.set(target, replacement);
      return () -> {
        try {
          field.set(target, original);
        } catch (IllegalAccessException failure) {
          throw new IllegalStateException("Cannot restore the test fixture field " + name, failure);
        }
      };
    } catch (ReflectiveOperationException failure) {
      throw new IllegalStateException("Cannot replace the test fixture field " + name, failure);
    }
  }

  CompletableFuture<Void> testWorldChange(Player player, Location origin) {
    final World nether = Objects.requireNonNull(Bukkit.getWorld("world_nether"));
    final Location destination = new Location(nether, 0.5, 135, 0.5);
    return teleport(player, destination)
        .thenCompose(
            ignored ->
                await(
                    player,
                    p ->
                        netherModeset.equals(
                                PlayerStorage.getModesetForWorld(p.getUniqueId(), nether.getUID()))
                            && attackSpeed(p).getBaseValue() == 4.0))
        .thenCompose(ignored -> teleport(player, origin.clone().add(2, 0, -2)))
        .thenCompose(
            ignored ->
                await(
                    player,
                    p ->
                        "old"
                                .equals(
                                    PlayerStorage.getModesetForWorld(
                                        p.getUniqueId(), origin.getWorld().getUID()))
                            && hasReloadedSettings(p)));
  }

  private CompletableFuture<Void> teleport(Player player, Location destination) {
    final CompletableFuture<Void> arrived = new CompletableFuture<>();
    return once(
            player,
            () ->
                player
                    .teleportAsync(destination)
                    .whenComplete(
                        (success, failure) -> {
                          if (failure != null || !success) {
                            arrived.completeExceptionally(
                                new AssertionError("Could not change worlds", failure));
                          } else {
                            arrived.complete(null);
                          }
                        }))
        .thenCompose(ignored -> arrived);
  }

  private CompletableFuture<Void> once(Player player, Runnable action) {
    return await(
        player,
        ignored -> {
          action.run();
          return true;
        });
  }

  private CompletableFuture<Void> await(Player player, Predicate<Player> condition) {
    final CompletableFuture<Void> observed = new CompletableFuture<>();
    player
        .getScheduler()
        .runAtFixedRate(
            plugin,
            task -> {
              try {
                if (!condition.test(player)) return;
                observed.complete(null);
              } catch (Throwable failure) {
                observed.completeExceptionally(failure);
              }
              task.cancel();
            },
            () -> observed.completeExceptionally(new AssertionError("Player left during testing")),
            1,
            1);
    return observed;
  }

  private static AttributeInstance attackSpeed(Player player) {
    return Objects.requireNonNull(player.getAttribute(Attribute.ATTACK_SPEED));
  }
}
