/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.apiSmokeTest;

import static kernitus.plugin.OldCombatMechanics.apiSmokeTest.FoliaObserver.require;

import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.AttackRange;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import kernitus.plugin.OldCombatMechanics.ModuleLoader;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.api.OldCombatMechanicsAPI;
import kernitus.plugin.OldCombatMechanics.api.PlayerModuleOverride;
import kernitus.plugin.OldCombatMechanics.apiSmokeTest.FoliaObserver.Fight;
import kernitus.plugin.OldCombatMechanics.module.ModuleChorusFruit;
import kernitus.plugin.OldCombatMechanics.module.ModuleGoldenApple;
import kernitus.plugin.OldCombatMechanics.module.ModuleSwordBlocking;
import kernitus.plugin.OldCombatMechanics.utilities.Config;
import kernitus.plugin.OldCombatMechanics.utilities.PacketSupport;
import kernitus.plugin.OldCombatMechanics.utilities.damage.AttackCooldownSnapshot;
import kernitus.plugin.OldCombatMechanics.utilities.storage.PlayerStorage;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameEvent;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityKnockbackEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.GenericGameEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/** Network clients join normally and remain online for server shutdown. */
final class FoliaObserverPlayers implements Listener {
  private static final float OCM_RANGE = 2.25f;
  private static final double RELOADED_SPEED = 41.0;
  private static final String OLD_KNOCKBACK = "old-player-knockback";
  private final FoliaObserver plugin;
  private final CompletableFuture<Player> lowPlayer = new CompletableFuture<>();
  private final CompletableFuture<Player> highPlayer = new CompletableFuture<>();
  private final CountDownLatch firstSnapshotObserved = new CountDownLatch(1);
  private volatile RemoteArrow remoteArrow;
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
    ocm.getConfig().set(OLD_KNOCKBACK + ".knockback-horizontal", 1.4);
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
                      equipTemporaryShield(player, offhand);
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
        .thenCompose(ignored -> once(player, () -> testLegacyShieldReload(ocm, player, offhand)))
        .whenComplete((ignored, failure) -> restoreClock.run());
  }

  private void testLegacyShieldReload(OCMMain ocm, Player player, ItemStack offhand) {
    withPendingShieldRestore(
        ocm,
        player,
        offhand,
        temporaryShield -> {
          final PlayerSwapHandItemsEvent swap =
              new PlayerSwapHandItemsEvent(
                  player, temporaryShield, player.getInventory().getItemInMainHand());
          Bukkit.getPluginManager().callEvent(swap);
          require(swap.isCancelled(), "Swap moved a temporary shield after reload");
          require(
              offhand.equals(player.getInventory().getItemInOffHand()),
              "Swap left a temporary shield in place of the original offhand");
        });
    withPendingShieldRestore(
        ocm,
        player,
        offhand,
        temporaryShield -> {
          final InventoryClickEvent click =
              new InventoryClickEvent(
                  player.getOpenInventory(),
                  InventoryType.SlotType.QUICKBAR,
                  36,
                  ClickType.SWAP_OFFHAND,
                  InventoryAction.HOTBAR_SWAP);
          Bukkit.getPluginManager().callEvent(click);
          require(click.isCancelled(), "Inventory swap moved a temporary shield after reload");
          require(
              offhand.equals(player.getInventory().getItemInOffHand()),
              "Inventory swap failed to restore the original offhand");
        });
    withPendingShieldRestore(
        ocm,
        player,
        offhand,
        temporaryShield -> {
          final ItemStack foreignShield = new ItemStack(Material.SHIELD);
          final Item drop = player.getWorld().dropItem(player.getLocation(), foreignShield);
          try {
            final PlayerDropItemEvent event = new PlayerDropItemEvent(player, drop);
            Bukkit.getPluginManager().callEvent(event);
            require(!event.isCancelled(), "The disabled module cancelled a foreign shield drop");
            require(foreignShield.equals(drop.getItemStack()), "The foreign shield drop changed");
            require(
                offhand.equals(player.getInventory().getItemInOffHand()),
                "The shield drop failed to restore the original offhand");
          } finally {
            drop.remove();
          }
        });
    withPendingShieldRestore(
        ocm,
        player,
        offhand,
        temporaryShield -> {
          final ItemStack foreignShield = new ItemStack(Material.SHIELD);
          final List<ItemStack> drops =
              new ArrayList<>(Arrays.asList(foreignShield, temporaryShield));
          final PlayerDeathEvent death =
              new PlayerDeathEvent(
                  player,
                  DamageSource.builder(DamageType.GENERIC).build(),
                  drops,
                  0,
                  0,
                  0,
                  0,
                  Component.empty(),
                  false);
          death.setKeepInventory(false);
          Bukkit.getPluginManager().callEvent(death);
          require(
              death.getDrops().equals(Arrays.asList(foreignShield, offhand)),
              "Death drops did not replace only the temporary shield with the original offhand");
        });
    withPendingShieldRestore(
        ocm,
        player,
        offhand,
        temporaryShield -> {
          final ItemStack replacement = new ItemStack(Material.GOLD_INGOT);
          player.clearActiveItem();
          player.getInventory().setItemInOffHand(replacement);
          runDueShieldTimer(player);
          require(
              replacement.equals(player.getInventory().getItemInOffHand()),
              "A pending restore timer overwrote a foreign offhand item");
        });
  }

  private void withPendingShieldRestore(
      OCMMain ocm, Player player, ItemStack offhand, Consumer<ItemStack> verify) {
    final ItemStack temporaryShield = equipTemporaryShield(player, offhand);
    reloadCleanupModules(ocm, false);
    try {
      require(
          temporaryShield.equals(player.getInventory().getItemInOffHand()),
          "The regional cleanup ran before the held tick resumed");
      verify.accept(temporaryShield);
    } finally {
      player.clearActiveItem();
      player.getInventory().setItemInOffHand(offhand);
      reloadCleanupModules(ocm, true);
    }
  }

  private static ItemStack equipTemporaryShield(Player player, ItemStack offhand) {
    player.clearActiveItem();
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
    final ItemStack shield = player.getInventory().getItemInOffHand();
    require(
        shield.getType() == Material.SHIELD, "Sword blocking did not install a temporary shield");
    return shield;
  }

  private static void runDueShieldTimer(Player player) {
    final ModuleSwordBlocking module = ModuleSwordBlocking.getInstance();
    try {
      final Field states = ModuleSwordBlocking.class.getDeclaredField("legacyStates");
      states.setAccessible(true);
      final Map<?, ?> active = (Map<?, ?>) states.get(module);
      final Object state = Objects.requireNonNull(active.get(player.getUniqueId()));
      final Method tick =
          ModuleSwordBlocking.class.getDeclaredMethod(
              "tickLegacyRestore", Player.class, state.getClass(), long.class);
      tick.setAccessible(true);
      // Run the due timer before the queued reload callback, with no scheduler ordering assumption.
      tick.invoke(module, player, state, Long.MAX_VALUE);
      require(
          !active.containsKey(player.getUniqueId()), "The foreign offhand left a restore queued");
    } catch (ReflectiveOperationException failure) {
      throw new AssertionError("Could not run the pending shield restore", failure);
    }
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
    final OldCombatMechanicsAPI api =
        Objects.requireNonNull(Bukkit.getServicesManager().load(OldCombatMechanicsAPI.class));
    final Player shooter = first.player;
    final Player target = second.player;
    final Location hitPoint = second.origin.clone().add(0.9, 1, -0.7);
    return once(target, () -> target.setGravity(false))
        .thenCompose(ignored -> shot(first, target, hitPoint, api, false, 0))
        .thenCompose(
            plain ->
                shot(first, target, hitPoint, api, false, 2)
                    .thenCompose(
                        control -> {
                          final Vector punch = control.motion.clone().subtract(plain.motion);
                          requireVector(punch, new Vector(0, 0.1, 1.2), "Native Punch II impulse");
                          return shot(first, target, hitPoint, api, true, 2)
                              .thenAccept(candidate -> compareRemoteArrows(control, candidate));
                        }))
        .thenCompose(
            ignored ->
                CompletableFuture.allOf(
                    once(shooter, () -> api.clearModuleOverrideForPlayer(shooter, OLD_KNOCKBACK)),
                    once(
                        target,
                        () -> {
                          target.setGravity(true);
                          target.setVelocity(new Vector());
                          api.clearModuleOverrideForPlayer(target, OLD_KNOCKBACK);
                        })));
  }

  private CompletableFuture<RemoteArrow> shot(
      Fight first,
      Player target,
      Location hitPoint,
      OldCombatMechanicsAPI api,
      boolean correctionEnabled,
      int punch) {
    final Player shooter = first.player;
    final PlayerModuleOverride override =
        correctionEnabled
            ? PlayerModuleOverride.FORCE_ENABLED
            : PlayerModuleOverride.FORCE_DISABLED;
    final Map<String, PlayerModuleOverride> settings =
        Collections.singletonMap(OLD_KNOCKBACK, override);
    final CompletableFuture<RemoteArrow> result = new CompletableFuture<>();
    final Location launchPoint = hitPoint.clone().add(0, 0.8, -2.0);
    return teleport(target, hitPoint)
        .thenCompose(
            ignored ->
                once(
                    target,
                    () -> {
                      api.setModuleOverridesForPlayer(target, settings);
                      require(
                          api.isModuleEnabledForPlayer(target, OLD_KNOCKBACK) == correctionEnabled,
                          "Unexpected knockback setting for arrow target");
                      target.setHealth(
                          Objects.requireNonNull(target.getAttribute(Attribute.MAX_HEALTH))
                              .getValue());
                      target.setNoDamageTicks(0);
                      target.setVelocity(new Vector());
                    }))
        .thenCompose(
            ignored ->
                once(
                    shooter,
                    () -> {
                      api.setModuleOverridesForPlayer(shooter, settings);
                      require(
                          api.isModuleEnabledForPlayer(shooter, OLD_KNOCKBACK) == correctionEnabled,
                          "Unexpected knockback setting for remote shooter");
                      final Arrow arrow =
                          first
                              .origin
                              .getWorld()
                              .spawn(first.origin.clone().add(0, 2, 0), Arrow.class);
                      arrow.setGravity(false);
                      arrow.setShooter(shooter);
                      arrow.setHasLeftShooter(true);
                      arrow.setDamage(2.0);
                      final ItemStack bow = new ItemStack(Material.BOW);
                      if (punch > 0) bow.addEnchantment(Enchantment.PUNCH, punch);
                      arrow.setWeapon(bow);
                      remoteArrow = new RemoteArrow(arrow.getUniqueId(), target, result);
                      arrow
                          .teleportAsync(launchPoint)
                          .whenComplete(
                              (teleported, failure) -> {
                                if (failure != null || !teleported) {
                                  result.completeExceptionally(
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
                                            result.completeExceptionally(
                                                new AssertionError(
                                                    "Arrow retired during its region transfer")));
                              });
                    }))
        .thenCompose(ignored -> result);
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void onRemoteArrowDamage(EntityDamageByEntityEvent event) {
    final RemoteArrow shot = remoteArrow;
    if (shot == null
        || !shot.id.equals(event.getDamager().getUniqueId())
        || event.getEntity() != shot.target) return;
    try {
      require(
          !Bukkit.isOwnedByCurrentRegion(lowPlayer.getNow(null)), "Shooter owns the victim region");
      final Arrow arrow = (Arrow) event.getDamager();
      require(
          arrow.getOwnerUniqueId().equals(lowPlayer.getNow(null).getUniqueId()),
          "Arrow lost its shooter identity");
      require(event.getFinalDamage() > 0, "Remote arrow did not deal damage");
      requireVector(shot.target.getVelocity(), new Vector(), "Motion before the arrow hit");
      // Teleport acknowledgement can retain the previous on-ground flag. Supply the same
      // airborne input to each native knockback calculation on this damage callback.
      final Object handle = shot.target.getClass().getMethod("getHandle").invoke(shot.target);
      handle.getClass().getMethod("setOnGround", boolean.class).invoke(handle, false);
      shot.hit = true;
    } catch (Throwable failure) {
      shot.result.completeExceptionally(failure);
    }
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onRemoteArrowKnockback(EntityKnockbackEvent event) {
    final RemoteArrow shot = remoteArrow;
    if (shot == null || event.getEntity() != shot.target || !shot.hit) return;
    if (!(event.getEntity().getLastDamageCause() instanceof EntityDamageByEntityEvent)) return;
    final EntityDamageByEntityEvent damage =
        (EntityDamageByEntityEvent) event.getEntity().getLastDamageCause();
    if (!shot.id.equals(damage.getDamager().getUniqueId())) return;
    shot.knockback.add(event.getFinalKnockback().clone());
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onRemoteArrowRemoved(EntityRemoveFromWorldEvent event) {
    final RemoteArrow shot = remoteArrow;
    if (shot == null || !shot.hit || !shot.id.equals(event.getEntity().getUniqueId())) return;
    // The cross-region transfer also removes the old arrow. Only the removal after damage
    // can observe the native collision's complete motion, including the later Punch push.
    try {
      require(
          Bukkit.isOwnedByCurrentRegion(shot.target), "Arrow retired outside the target region");
      require(!shot.knockback.isEmpty(), "Arrow did not dispatch knockback");
      shot.motion = shot.target.getVelocity();
      shot.result.complete(shot);
    } catch (Throwable failure) {
      shot.result.completeExceptionally(failure);
    }
  }

  private void compareRemoteArrows(RemoteArrow control, RemoteArrow candidate) {
    require(
        control.knockback.size() == candidate.knockback.size(), "Arrow knockback stages changed");
    for (int i = 0; i < control.knockback.size(); i++) {
      requireVector(
          candidate.knockback.get(i), control.knockback.get(i), "Arrow knockback stage " + i);
    }
    requireVector(candidate.motion, control.motion, "Final arrow motion with Punch II");
    plugin
        .getLogger()
        .info(
            "Remote Punch II matched native knockback "
                + control.knockback
                + " and motion "
                + control.motion);
  }

  private static void requireVector(Vector actual, Vector expected, String description) {
    require(
        actual.distanceSquared(expected) < 1.0e-8,
        description + " was " + actual + ", expected " + expected);
  }

  private static final class RemoteArrow {
    final UUID id;
    final Player target;
    final CompletableFuture<RemoteArrow> result;
    final List<Vector> knockback = new ArrayList<>();
    volatile boolean hit;
    Vector motion;

    RemoteArrow(UUID id, Player target, CompletableFuture<RemoteArrow> result) {
      this.id = id;
      this.target = target;
      this.result = result;
    }
  }

  CompletableFuture<Void> testChorusFruit(Fight first, Fight second) {
    final Player player = first.player;
    final Location start = first.origin.clone().add(1, 0, -1);
    final Location candidate = second.origin.clone().add(3, 0, 3);
    return withPendingChorusSearch(
            player,
            candidate,
            this::walkOneStep,
            redirectedChorusDestination(candidate),
            ChorusDecision.ALLOW)
        .thenCompose(ignored -> teleport(player, start))
        .thenCompose(ignored -> testOriginalChorusVeto(player, start, candidate))
        .thenCompose(
            ignored ->
                withPendingChorusSearch(
                    player,
                    candidate,
                    p -> CompletableFuture.completedFuture(null),
                    start,
                    ChorusDecision.VETO_DESTINATION));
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
                    ChorusDecision.SUPERSEDE));
  }

  private CompletableFuture<Void> testOriginalChorusVeto(
      Player player, Location source, Location candidate) {
    final ChorusProbe probe = new ChorusProbe(player, candidate, ChorusDecision.VETO_ORIGINAL);
    final Map<?, ?> searches = pendingChorusSearches(chorusModule());
    return once(
            player,
            () -> {
              eatChorusFruit(player);
              probe.requireOriginalCancelled();
              require(
                  !searches.containsKey(player.getUniqueId()),
                  "A HIGHEST veto of the native chorus destination still began a search");
              require(
                  player.getLocation().distanceSquared(source) < 0.0001,
                  "The native chorus veto moved the player");
              probe.verify();
            })
        .whenComplete((ignored, failure) -> probe.close());
  }

  private CompletableFuture<Void> withPendingChorusSearch(
      Player player,
      Location candidate,
      Function<Player, CompletableFuture<Void>> action,
      Location expectedDestination,
      ChorusDecision decision) {
    final ModuleChorusFruit module = chorusModule();
    final Map<?, ?> searches = pendingChorusSearches(module);
    final ChorusProbe probe = new ChorusProbe(player, candidate, decision);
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
                      restoreSampler.complete(
                          replaceChorusSampler(
                              module,
                              (origin, distance) -> {
                                sampled.complete(null);
                                return candidate.clone();
                              }));
                      eatChorusFruit(player);
                      probe.requireOriginalCancelled();
                    }))
        .thenCompose(ignored -> sampled)
        .thenCompose(
            ignored -> {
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
                        p.getLocation().distanceSquared(expectedDestination) < 0.0001,
                        "Unexpected final location after chorus decision " + decision);
                    return true;
                  });
            })
        .thenCompose(ignored -> probe.effects())
        .thenRun(probe::verify)
        .whenComplete(
            (ignored, failure) -> {
              release.countDown();
              restoreSampler.getNow(() -> {}).run();
              probe.close();
            });
  }

  private enum ChorusDecision {
    ALLOW,
    VETO_ORIGINAL,
    VETO_DESTINATION,
    SUPERSEDE
  }

  private static Location redirectedChorusDestination(Location candidate) {
    return candidate.clone().add(0.5, 0, 0.5);
  }

  private final class ChorusProbe implements Listener {
    private final Player player;
    private final Location candidate;
    private final ChorusDecision decision;
    private final PacketSupport packets = JavaPlugin.getPlugin(OCMMain.class).getPacketSupport();
    private final Object soundListener;
    private final AtomicInteger destinationDecisions = new AtomicInteger();
    private final AtomicInteger sourceEvents = new AtomicInteger();
    private final AtomicInteger destinationSounds = new AtomicInteger();
    private final CompletableFuture<Void> sourceEvent = new CompletableFuture<>();
    private final CompletableFuture<Void> destinationSound = new CompletableFuture<>();
    private volatile PlayerTeleportEvent originalEvent;

    ChorusProbe(Player player, Location candidate, ChorusDecision decision) {
      this.player = player;
      this.candidate = candidate;
      this.decision = decision;
      soundListener =
          Objects.requireNonNull(
              packets.soundListener(
                  audience -> audience == highPlayer.getNow(null),
                  (audience, sound) -> {
                    if ("minecraft:item.chorus_fruit.teleport".equals(sound)) {
                      destinationSounds.incrementAndGet();
                      destinationSound.complete(null);
                    }
                    return false;
                  }));
      packets.update("chorus sound observation", soundListener, true);
      Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onChorusTeleport(PlayerTeleportEvent event) {
      if (event.getPlayer() != player
          || event.getCause() != PlayerTeleportEvent.TeleportCause.CHORUS_FRUIT) return;
      if (candidate.equals(event.getTo())) {
        destinationDecisions.incrementAndGet();
        if (decision == ChorusDecision.VETO_DESTINATION) event.setCancelled(true);
        else if (decision == ChorusDecision.ALLOW)
          event.setTo(redirectedChorusDestination(candidate));
      } else {
        originalEvent = event;
        if (decision == ChorusDecision.VETO_ORIGINAL) event.setCancelled(true);
      }
    }

    @EventHandler
    public void onGameEvent(GenericGameEvent event) {
      final PlayerTeleportEvent original = originalEvent;
      if (original == null || event.getEvent() != GameEvent.TELEPORT) return;
      final Location source = event.getLocation();
      if (source.getWorld() == original.getFrom().getWorld()
          && source.distanceSquared(original.getFrom()) < 1.0) {
        sourceEvents.incrementAndGet();
        sourceEvent.complete(null);
      }
    }

    void requireOriginalCancelled() {
      require(originalEvent != null && originalEvent.isCancelled(), "Native chorus move proceeded");
    }

    CompletableFuture<Void> effects() {
      return decision == ChorusDecision.ALLOW
          ? CompletableFuture.allOf(sourceEvent, destinationSound)
          : CompletableFuture.completedFuture(null);
    }

    void verify() {
      final boolean allowed = decision == ChorusDecision.ALLOW;
      final int expectedDecisions = allowed || decision == ChorusDecision.VETO_DESTINATION ? 1 : 0;
      require(
          destinationDecisions.get() == expectedDecisions,
          "Unexpected number of cancellable destination decisions for " + decision);
      require(
          sourceEvents.get() == (allowed ? 1 : 0), "Unexpected chorus vibration for " + decision);
      require(
          destinationSounds.get() == (allowed ? 1 : 0), "Unexpected chorus sound for " + decision);
    }

    void close() {
      HandlerList.unregisterAll(this);
      packets.update("chorus sound observation", soundListener, false);
    }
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
