/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.apiSmokeTest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import kernitus.plugin.OldCombatMechanics.ModuleLoader;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.utilities.Config;
import kernitus.plugin.OldCombatMechanics.utilities.damage.EntityDamageByEntityListener;
import kernitus.plugin.OldCombatMechanics.utilities.damage.OCMEntityDamageByEntityEvent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Husk;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/** Exercises native events on two independently ticking Folia regions. */
public final class FoliaObserver extends JavaPlugin implements Listener {
  private static final double LOW_DAMAGE = 2.0;
  private static final double HIGH_DAMAGE = 5.0;
  private final AtomicBoolean finished = new AtomicBoolean();
  private final AtomicInteger overlappingAttacks = new AtomicInteger();
  private final AtomicReference<Throwable> attackFailure = new AtomicReference<>();
  private final FoliaObserverPlayers players =
      Boolean.getBoolean("ocm.folia.testPlayers") ? new FoliaObserverPlayers(this) : null;
  private final CompletableFuture<Void> arrowHit = new CompletableFuture<>();
  private final CountDownLatch inDamageEvent = new CountDownLatch(2);
  private volatile Fight firstFight;
  private volatile Fight secondFight;
  private volatile UUID arrowTarget;
  private volatile UUID launchedArrow;
  private volatile boolean checkOverlap = true;

  @Override
  public void onEnable() {
    Bukkit.getPluginManager().registerEvents(this, this);
    if (players != null) Bukkit.getPluginManager().registerEvents(players, this);
    Bukkit.getAsyncScheduler()
        .runDelayed(
            this,
            task -> complete(new AssertionError("Folia observer did not finish")),
            90,
            TimeUnit.SECONDS);
    Bukkit.getGlobalRegionScheduler().run(this, task -> start());
  }

  private void start() {
    try {
      final OCMMain ocm = JavaPlugin.getPlugin(OCMMain.class);
      require(ocm.isEnabled(), "OldCombatMechanics did not enable");
      require(ocm.getPacketSupport().isReady(), "PacketEvents failed to initialise");
      final Plugin standalonePackets = Bukkit.getPluginManager().getPlugin("packetevents");
      final Plugin provider = ocm.getPacketSupport().getProviderPlugin();
      if (Boolean.getBoolean("ocm.folia.standalonePackets")) {
        require(
            standalonePackets != null
                && standalonePackets.isEnabled()
                && provider == standalonePackets,
            "OCM did not select the requested standalone PacketEvents plugin");
      } else {
        require(provider == null, "OCM did not select bundled PacketEvents");
      }
      if (players != null) getLogger().info("Waiting for OCMFoliaLow and OCMFoliaHigh to join");
      final World world = Bukkit.getWorlds().get(0);
      prepareFight(world, -128, LOW_DAMAGE)
          .thenCombine(
              prepareFight(world, 128, HIGH_DAMAGE),
              (first, second) -> {
                firstFight = first;
                secondFight = second;
                return null;
              })
          .thenCompose(
              ignored ->
                  players == null
                      ? CompletableFuture.completedFuture(null)
                      : players.admit(firstFight, secondFight))
          .thenCompose(ignored -> attackInBothRegions())
          .thenCompose(
              ignored ->
                  players == null
                      ? CompletableFuture.completedFuture(null)
                      : players.equipSwords(firstFight.player, secondFight.player))
          .thenCompose(ignored -> reload(ocm))
          .thenCompose(ignored -> shootArrow())
          .thenCompose(
              ignored ->
                  players == null
                      ? CompletableFuture.completedFuture(null)
                      : players.testRemoteArrow(firstFight, secondFight))
          .thenCompose(
              ignored ->
                  players == null
                      ? CompletableFuture.completedFuture(null)
                      : players.testChorusFruit(firstFight, secondFight))
          .thenCompose(
              ignored ->
                  players == null
                      ? CompletableFuture.completedFuture(null)
                      : players.testSupersededChorusFruit(firstFight, secondFight))
          .thenCompose(
              ignored ->
                  players == null
                      ? CompletableFuture.completedFuture(null)
                      : players.testWorldChange(firstFight.player, secondFight.origin))
          .thenCompose(
              ignored ->
                  players == null
                      ? CompletableFuture.completedFuture(null)
                      : players.testQuitCleanup(ocm, firstFight.player))
          .thenCompose(
              ignored ->
                  players == null
                      ? testDamageHandover(ocm, secondFight)
                      : players.testForeignAttackSpeedOnQuit(secondFight.player))
          .thenCompose(
              ignored ->
                  players != null
                      ? CompletableFuture.completedFuture(null)
                      : testRejectedConfigVisits(ocm, firstFight, standalonePackets))
          .thenCompose(
              ignored -> CompletableFuture.allOf(cleanup(firstFight), cleanup(secondFight)))
          .whenComplete((ignored, failure) -> complete(failure));
    } catch (Throwable failure) {
      complete(failure);
    }
  }

  private CompletableFuture<Void> testDamageHandover(OCMMain ocm, Fight fight) {
    final Cow weakerFirst = fight.target;
    final CompletableFuture<Void> done = new CompletableFuture<>();
    return inRegion(
            fight.origin,
            () -> {
              final Cow strongerFirst =
                  fight
                      .origin
                      .getWorld()
                      .spawn(
                          fight.origin.clone().add(3, 0, 2),
                          Cow.class,
                          false,
                          cow -> {
                            cow.setAI(false);
                            cow.setPersistent(false);
                          });
              final List<Cow> victims = Arrays.asList(weakerFirst, strongerFirst);
              for (Cow victim : victims) {
                require(
                    Bukkit.isOwnedByCurrentRegion(victim), "Handover victims must share a region");
                victim.setMaximumNoDamageTicks(60);
                victim.setNoDamageTicks(0);
                victim.setHealth(
                    Objects.requireNonNull(victim.getAttribute(Attribute.MAX_HEALTH)).getValue());
                fight.attacker.attack(victim);
                require(
                    victim.getLastDamage() == fight.damage,
                    "Missing native baseline before handover");
              }
              weakerFirst
                  .getScheduler()
                  .runAtFixedRate(
                      this,
                      task -> {
                        if (weakerFirst.getLastDamage() != 0 || strongerFirst.getLastDamage() != 0)
                          return;
                        task.cancel();
                        run(
                            () -> {
                              try {
                                // Hold the shared owner until reload has queued both restores.
                                awaitGlobal(
                                    () ->
                                        withTestConfig(
                                            ocm,
                                            FoliaObserver::disableDamageModules,
                                            () -> {
                                              Config.reload();
                                              require(
                                                  !EntityDamageByEntityListener.getINSTANCE()
                                                      .isEnabled(),
                                                  "A damage module remained active");
                                            }));
                                for (Cow victim : victims) {
                                  require(
                                      victim.getLastDamage() == 0 && victim.getNoDamageTicks() > 30,
                                      "The native immunity handover was not pending");
                                }
                                checkFirstHandoverHits(fight, weakerFirst, strongerFirst);
                              } finally {
                                strongerFirst.remove();
                              }
                            },
                            done);
                      },
                      () ->
                          done.completeExceptionally(
                              new AssertionError("Victim retired before handover")),
                      1,
                      1);
            })
        .thenCompose(ignored -> done);
  }

  private static void checkFirstHandoverHits(Fight fight, Cow weakerFirst, Cow strongerFirst) {
    final double weakerTargetHealth = weakerFirst.getHealth();
    weakerFirst.damage(fight.damage - 1, fight.attacker);
    require(
        weakerFirst.getHealth() == weakerTargetHealth,
        "A weaker first hit bypassed immunity during handover");
    require(
        weakerFirst.getLastDamage() == fight.damage,
        "The weaker first hit lost the native baseline");

    final double strongerHit = fight.damage + 2;
    final double strongerTargetHealth = strongerFirst.getHealth();
    strongerFirst.damage(strongerHit, fight.attacker);
    require(
        strongerFirst.getHealth() == strongerTargetHealth - 2,
        "A stronger first hit failed to apply only the excess during handover");
    require(
        strongerFirst.getLastDamage() == strongerHit,
        "The stronger first hit did not publish its new native baseline");

    weakerFirst.damage(strongerHit, fight.attacker);
    require(
        weakerFirst.getHealth() == weakerTargetHealth - 2,
        "Native overdamage did not resume after handover");
    strongerFirst.damage(strongerHit - 1, fight.attacker);
    require(
        strongerFirst.getHealth() == strongerTargetHealth - 2,
        "A follow-up hit bypassed the stronger native baseline");
  }

  private static void disableDamageModules(YamlConfiguration config) {
    final List<String> damage =
        Arrays.asList(
            "old-tool-damage",
            "old-potion-effects",
            "old-critical-hits",
            "old-armour-strength",
            "sword-blocking");
    final List<String> groups = new ArrayList<>();
    groups.add("always_enabled_modules");
    for (String mode : config.getConfigurationSection("modesets").getKeys(false))
      groups.add("modesets." + mode);
    for (String group : groups) {
      List<String> entries = config.getStringList(group);
      entries.removeAll(damage);
      config.set(group, entries);
    }
    List<String> disabled = config.getStringList("disabled_modules");
    disabled.removeAll(damage);
    disabled.addAll(damage);
    config.set("disabled_modules", disabled);
  }

  private CompletableFuture<Void> testRejectedConfigVisits(
      OCMMain ocm, Fight fight, Plugin standalone) {
    final int original = 47;
    final CompletableFuture<Void> drained = new CompletableFuture<>();
    return inRegion(
            fight.origin,
            () -> {
              fight.target.setMaximumNoDamageTicks(original);
              awaitGlobal(
                  () -> {
                    // Hold the owner across queuing a real module visit and rejecting the
                    // configuration.
                    ModuleLoader.getConfigurableModule("attack-frequency").reload();
                    withTestConfig(
                        ocm,
                        config -> {
                          List<String> invalid = config.getStringList("always_enabled_modules");
                          invalid.add("entity-damage-listener");
                          config.set("always_enabled_modules", invalid);
                        },
                        () -> {
                          try {
                            Config.reload();
                            throw new AssertionError(
                                "OCM accepted an invalid module configuration");
                          } catch (IllegalStateException expected) {
                            require(
                                expected.getMessage().contains("entity-damage-listener"),
                                "Unexpected config failure: " + expected);
                          }
                          Bukkit.getPluginManager().disablePlugin(ocm);
                        });
                    require(
                        !ocm.isEnabled() && !ocm.getPacketSupport().isReady(),
                        "OCM did not release its backend on disable");
                    if (standalone != null)
                      require(standalone.isEnabled(), "Standalone PacketEvents disabled with OCM");
                    // Enter the same region queue behind the visit, before releasing the owning
                    // tick.
                    Bukkit.getRegionScheduler()
                        .execute(
                            this,
                            fight.origin,
                            () ->
                                run(
                                    () ->
                                        require(
                                            fight.target.getMaximumNoDamageTicks() == original,
                                            "A queued chunk visit altered immunity after disable"),
                                    drained));
                  });
            })
        .thenCompose(ignored -> drained);
  }

  private void awaitGlobal(Runnable action) {
    try {
      globally(action).get(10, TimeUnit.SECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new AssertionError("Interrupted while holding the victim's region", interrupted);
    } catch (java.util.concurrent.ExecutionException
        | java.util.concurrent.TimeoutException failure) {
      throw new AssertionError("Global lifecycle operation failed", failure);
    }
  }

  private static void withTestConfig(
      OCMMain ocm, Consumer<YamlConfiguration> modify, Runnable action) {
    final Path file = ocm.getDataFolder().toPath().resolve("config.yml");
    try {
      final byte[] original = Files.readAllBytes(file);
      final YamlConfiguration config = YamlConfiguration.loadConfiguration(file.toFile());
      modify.accept(config);
      try {
        config.save(file.toFile());
        action.run();
      } finally {
        Files.write(file, original);
      }
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private CompletableFuture<Void> reload(OCMMain ocm) {
    final int newMobDelay = firstFight.initialMobDelay == 7 ? 11 : 7;
    return globally(
            () -> {
              if (attackFailure.get() != null)
                throw new AssertionError("Native damage callback failed", attackFailure.get());
              require(overlappingAttacks.get() == 2, "Two damage events did not overlap");
              checkOverlap = false;
              if (players == null) {
                require(
                    secondFight.initialMobDelay != newMobDelay,
                    "Second cow already has the requested immunity");
                ocm.getConfig().set("attack-frequency.mobDelay", newMobDelay);
                ocm.saveConfig();
              } else {
                players.configure(ocm, firstFight, secondFight);
              }
              require(
                  Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "ocm reload"),
                  "OCM reload command was unavailable");
            })
        .thenCompose(
            ignored -> {
              if (players != null)
                return players.verifyReload(firstFight.player, secondFight.player);
              return CompletableFuture.allOf(
                      awaitMobDelay(firstFight.target, newMobDelay),
                      awaitMobDelay(secondFight.target, newMobDelay))
                  .thenCompose(done -> attackInBothRegions());
            });
  }

  private CompletableFuture<Void> awaitMobDelay(Cow target, int expected) {
    final CompletableFuture<Void> result = new CompletableFuture<>();
    final Runnable retired =
        () -> result.completeExceptionally(new AssertionError("Cow retired before reload"));
    if (target
            .getScheduler()
            .runAtFixedRate(
                this,
                task -> {
                  if (target.getMaximumNoDamageTicks() == expected) {
                    task.cancel();
                    result.complete(null);
                  }
                },
                retired,
                1,
                1)
        == null) retired.run();
    return result;
  }

  private CompletableFuture<Fight> prepareFight(World world, int chunkX, double damage) {
    final CompletableFuture<Fight> result = new CompletableFuture<>();
    world
        .getChunkAtAsync(chunkX, 0)
        .whenComplete(
            (chunk, failure) -> {
              if (failure != null) {
                result.completeExceptionally(failure);
                return;
              }
              Bukkit.getRegionScheduler()
                  .run(
                      this,
                      world,
                      chunkX,
                      0,
                      task -> {
                        try {
                          chunk.addPluginChunkTicket(this);
                          final int x = chunkX * 16 + 8;
                          final int z = 8;
                          final int y = world.getHighestBlockYAt(x, z) + 1;
                          final Location origin = new Location(world, x + 0.5, y, z + 0.5);
                          final Husk attacker =
                              world.spawn(
                                  origin,
                                  Husk.class,
                                  false, // Keep random weapons and spawn modifiers out of the hit.
                                  husk -> {
                                    husk.setAI(false);
                                    husk.setPersistent(false);
                                    Objects.requireNonNull(
                                            husk.getAttribute(Attribute.ATTACK_DAMAGE))
                                        .setBaseValue(damage);
                                  });
                          final Cow target =
                              world.spawn(
                                  origin.clone().add(0, 0, 2),
                                  Cow.class,
                                  false,
                                  cow -> {
                                    cow.setAI(false);
                                    cow.setPersistent(false);
                                  });
                          result.complete(new Fight(origin, attacker, target, damage));
                        } catch (Throwable error) {
                          result.completeExceptionally(error);
                        }
                      });
            });
    return result;
  }

  private CompletableFuture<Void> attackInBothRegions() {
    return CompletableFuture.allOf(
        attack(firstFight, secondFight), attack(secondFight, firstFight));
  }

  private CompletableFuture<Void> attack(Fight fight, Fight other) {
    return inRegion(
        fight.origin,
        () -> {
          require(Bukkit.isOwnedByCurrentRegion(fight.origin), "Fight on the wrong region");
          require(!Bukkit.isOwnedByCurrentRegion(other.origin), "Both fights share a region");
          final double health =
              Objects.requireNonNull(fight.target.getAttribute(Attribute.MAX_HEALTH)).getValue();
          fight.target.setHealth(health);
          fight.target.setNoDamageTicks(0);
          if (players == null) {
            fight.attacker.attack(fight.target);
          } else {
            players.attack(fight);
          }
          final double dealt = health - fight.target.getHealth();
          require(
              players == null ? Math.abs(dealt - fight.damage) < 0.001 : dealt > 0,
              "Unexpected native melee damage " + dealt + " for fixture " + fight.damage);
        });
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onCombat(OCMEntityDamageByEntityEvent event) {
    if (!checkOverlap || firstFight == null || secondFight == null) return;
    if (event.getDamagee() != firstFight.target && event.getDamagee() != secondFight.target) return;
    inDamageEvent.countDown();
    try {
      require(inDamageEvent.await(5, TimeUnit.SECONDS), "Second damage event did not enter");
      if (players != null) {
        final boolean first = event.getDamagee() == firstFight.target;
        players.verifySnapshot(first ? firstFight : secondFight, first);
      }
      overlappingAttacks.incrementAndGet();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      attackFailure.compareAndSet(null, interrupted);
    } catch (Throwable failure) {
      attackFailure.compareAndSet(null, failure);
    }
  }

  private CompletableFuture<Void> shootArrow() {
    final Fight fight = firstFight;
    return inRegion(
            fight.origin,
            () -> {
              fight.target.setNoDamageTicks(0);
              arrowTarget = fight.target.getUniqueId();
              final Arrow arrow =
                  fight
                      .origin
                      .getWorld()
                      .spawnArrow(
                          fight.origin.clone().add(0, 0.75, 0), new Vector(0, 0, 1), 1.1f, 0);
              arrow.setGravity(false);
              arrow.setDamage(2.0);
              arrow.setShooter(fight.attacker);
              launchedArrow = arrow.getUniqueId();
            })
        .thenCompose(ignored -> arrowHit);
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onArrowDamage(EntityDamageByEntityEvent event) {
    if (!event.getDamager().getUniqueId().equals(launchedArrow)) return;
    if (!event.getEntity().getUniqueId().equals(arrowTarget)) return;
    try {
      require(Bukkit.isOwnedByCurrentRegion(event.getEntity()), "Arrow damage on the wrong region");
      require(event.getFinalDamage() > 0, "Arrow did not deal damage");
      arrowHit.complete(null);
    } catch (Throwable failure) {
      arrowHit.completeExceptionally(failure);
    }
  }

  private CompletableFuture<Void> cleanup(Fight fight) {
    return inRegion(
        fight.origin,
        () -> {
          fight.attacker.remove();
          fight.target.remove();
          fight.origin.getChunk().removePluginChunkTicket(this);
        });
  }

  private CompletableFuture<Void> globally(Runnable action) {
    final CompletableFuture<Void> result = new CompletableFuture<>();
    Bukkit.getGlobalRegionScheduler().run(this, task -> run(action, result));
    return result;
  }

  private CompletableFuture<Void> inRegion(Location location, Runnable action) {
    final CompletableFuture<Void> result = new CompletableFuture<>();
    Bukkit.getRegionScheduler().run(this, location, task -> run(action, result));
    return result;
  }

  private static void run(Runnable action, CompletableFuture<Void> result) {
    try {
      action.run();
      result.complete(null);
    } catch (Throwable failure) {
      result.completeExceptionally(failure);
    }
  }

  private void complete(Throwable failure) {
    if (!finished.compareAndSet(false, true)) return;
    try {
      Files.createDirectories(getDataFolder().toPath());
      final String result =
          failure == null
              ? "PASS\nIndependent region damage and native arrow hit\n"
                  + (players == null
                      ? "Reload changed mob immunity in both regions. First weaker and stronger hits preserved native immunity during handover. Queued mob visits had no effect after configuration rejection and plugin disable. Backend released during plugin disable.\n"
                      : "Native player attacks, item reconciliation, remote Punch knockback, chorus vetoes and redirection, teleport effects, walking and superseding teleports, world modesets, temporary shield recovery and quit cleanup.\n")
              : "FAIL\n" + failure + "\n";
      Files.write(
          getDataFolder().toPath().resolve("test-results.txt"),
          result.getBytes(StandardCharsets.UTF_8));
      if (failure != null)
        getLogger().log(java.util.logging.Level.SEVERE, "Folia test failed", failure);
    } catch (IOException writeFailure) {
      getLogger()
          .log(java.util.logging.Level.SEVERE, "Cannot write Folia test result", writeFailure);
    } finally {
      Bukkit.getGlobalRegionScheduler().run(this, task -> Bukkit.shutdown());
    }
  }

  static void require(boolean condition, String detail) {
    if (!condition) throw new AssertionError(detail);
  }

  static final class Fight {
    final Location origin;
    final Husk attacker;
    final Cow target;
    final int initialMobDelay;
    final double damage;
    Player player;
    float expectedStrength;

    Fight(Location origin, Husk attacker, Cow target, double damage) {
      this.origin = origin;
      this.attacker = attacker;
      this.target = target;
      this.initialMobDelay = target.getMaximumNoDamageTicks();
      this.damage = damage;
    }
  }
}
