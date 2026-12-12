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
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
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
import kernitus.plugin.OldCombatMechanics.apiSmokeTest.FoliaObserverChorusFixtures.Landings;
import kernitus.plugin.OldCombatMechanics.module.ModuleChorusFruit;
import kernitus.plugin.OldCombatMechanics.module.ModuleGoldenApple;
import kernitus.plugin.OldCombatMechanics.module.ModuleSwordBlocking;
import kernitus.plugin.OldCombatMechanics.utilities.Config;
import kernitus.plugin.OldCombatMechanics.utilities.PacketSupport;
import kernitus.plugin.OldCombatMechanics.utilities.damage.AttackCooldownSnapshot;
import kernitus.plugin.OldCombatMechanics.utilities.storage.PlayerStorage;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Effect;
import org.bukkit.GameEvent;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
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
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.GenericGameEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/** Network clients join normally and remain online for server shutdown. */
final class FoliaObserverPlayers implements Listener {
  private static final float OCM_RANGE = 2.25f;
  private static final float CHORUS_FALL_DISTANCE = 13.5f;
  private static final double RELOADED_SPEED = 41.0;
  private static final double ORIGINAL_SPEED = 9.0;
  private static final String OLD_KNOCKBACK = "old-player-knockback";
  private final FoliaObserver plugin;
  private final AttributeModifier remoteArrowResistance;
  private final CompletableFuture<Player> lowPlayer = new CompletableFuture<>();
  private final CompletableFuture<Player> highPlayer = new CompletableFuture<>();
  private final CountDownLatch firstSnapshotObserved = new CountDownLatch(1);
  private volatile RemoteArrow remoteArrow;
  private String netherModeset;
  private double nativeChorusFallDamage;

  FoliaObserverPlayers(FoliaObserver plugin) {
    this.plugin = plugin;
    this.remoteArrowResistance =
        new AttributeModifier(
            new NamespacedKey(plugin, "remote_arrow_resistance"),
            0.5,
            AttributeModifier.Operation.ADD_NUMBER);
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
            () -> {
              attackSpeed(first).setBaseValue(ORIGINAL_SPEED);
              first.getInventory().setItemInMainHand(new ItemStack(Material.DIAMOND_SWORD));
            }),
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
    ocm.getConfig().set(OLD_KNOCKBACK + ".enable-knockback-resistance", false);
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
                            attackSpeed(player).getBaseValue() == ORIGINAL_SPEED,
                            "Quit did not restore the attack speed that OCM replaced");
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
        .thenCompose(ignored -> testShieldDeathVetoDuringReload(ocm, player, offhand))
        .whenComplete((ignored, failure) -> restoreClock.run());
  }

  private void testLegacyShieldReload(OCMMain ocm, Player player, ItemStack offhand) {
    testTemporaryShieldDurability(player, offhand);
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
          final PlayerDeathEvent death = shieldDeathEvent(player, foreignShield, temporaryShield);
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
          final ItemStack foreignShield = new ItemStack(Material.SHIELD);
          final PlayerDeathEvent death = shieldDeathEvent(player, foreignShield, temporaryShield);
          death.setKeepInventory(false);
          withLateDeathDecision(
              player,
              event -> event.setKeepInventory(true),
              () -> Bukkit.getPluginManager().callEvent(death));
          require(
              offhand.equals(player.getInventory().getItemInOffHand()),
              "The original offhand was lost when a later listener kept the inventory");
          require(
              death.getDrops().equals(Collections.singletonList(foreignShield)),
              "Keeping the inventory published an additional drop from the temporary shield");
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

  private CompletableFuture<Void> testShieldDeathVetoDuringReload(
      OCMMain ocm, Player player, ItemStack offhand) {
    return once(
            player,
            () -> {
              equipTemporaryShield(player, offhand);
              final double health = player.getHealth();
              withLateDeathDecision(
                  player,
                  event -> {
                    // Finish the global reload while the native death is still on the owner tick.
                    reloadCleanupModules(ocm, false);
                    event.setKeepInventory(false);
                    event.setReviveHealth(health);
                    event.setCancelled(true);
                  },
                  () -> player.setHealth(0));
              require(player.getHealth() == health, "The late veto did not revive the player");
              require(
                  player.getInventory().getItemInOffHand().getType() == Material.SHIELD,
                  "The queued restore ran before the owner tick resumed");
            })
        .thenCompose(
            ignored -> await(player, p -> offhand.equals(p.getInventory().getItemInOffHand())))
        .thenCompose(ignored -> once(player, () -> reloadCleanupModules(ocm, true)));
  }

  private void withLateDeathDecision(
      Player player, Consumer<PlayerDeathEvent> decision, Runnable dispatch) {
    final Listener listener = new Listener() {};
    final AtomicBoolean handled = new AtomicBoolean();
    Bukkit.getPluginManager()
        .registerEvent(
            PlayerDeathEvent.class,
            listener,
            EventPriority.HIGHEST,
            (registered, raw) -> {
              final PlayerDeathEvent event = (PlayerDeathEvent) raw;
              if (event.getEntity() == player) {
                decision.accept(event);
                handled.set(true);
              }
            },
            plugin);
    try {
      dispatch.run();
      require(handled.get(), "The later death listener did not complete");
    } finally {
      HandlerList.unregisterAll(listener);
    }
  }

  private static PlayerDeathEvent shieldDeathEvent(Player player, ItemStack... drops) {
    return new PlayerDeathEvent(
        player,
        DamageSource.builder(DamageType.GENERIC).build(),
        new ArrayList<>(Arrays.asList(drops)),
        0,
        0,
        0,
        0,
        Component.empty(),
        false);
  }

  private static void testTemporaryShieldDurability(Player player, ItemStack offhand) {
    final int breakingDamage = Material.SHIELD.getMaxDurability();
    final ItemStack temporaryShield = equipTemporaryShield(player, offhand).clone();
    player.damageItemStack(EquipmentSlot.OFF_HAND, breakingDamage);
    require(
        temporaryShield.equals(player.getInventory().getItemInOffHand()),
        "Native durability damaged or broke the temporary shield");
    player.clearActiveItem();
    runDueShieldTimer(player);
    require(
        offhand.equals(player.getInventory().getItemInOffHand()),
        "The original offhand was lost after a durability damage attempt");

    player.getInventory().setItemInOffHand(new ItemStack(Material.SHIELD));
    player.damageItemStack(EquipmentSlot.OFF_HAND, breakingDamage);
    require(
        player.getInventory().getItemInOffHand().isEmpty(),
        "The same durability damage did not break an ordinary shield");
    player.getInventory().setItemInOffHand(offhand);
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
      require(!active.containsKey(player.getUniqueId()), "The due timer left a restore queued");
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
    return once(
            target,
            () -> {
              target.setGravity(false);
              knockbackResistance(target).addTransientModifier(remoteArrowResistance);
            })
        .thenCompose(ignored -> shot(first, target, hitPoint, api, false, 0))
        .thenCompose(
            plain ->
                shot(first, target, hitPoint, api, false, 2)
                    .thenCompose(
                        control -> {
                          final Vector punch = control.motion.clone().subtract(plain.motion);
                          requireVector(
                              punch,
                              new Vector(0, 0.1, 0.6),
                              "Native Punch II impulse with resistance");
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
                          knockbackResistance(target).removeModifier(remoteArrowResistance);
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
      final AttributeInstance resistance = knockbackResistance(shot.target);
      require(
          remoteArrowResistance.equals(resistance.getModifier(remoteArrowResistance.getKey()))
              && resistance.getValue() == 0.5,
          "A remote arrow changed the target's knockback resistance modifier");
      shot.motion = shot.target.getVelocity();
      shot.result.complete(shot);
    } catch (Throwable failure) {
      shot.result.completeExceptionally(failure);
    }
  }

  private static AttributeInstance knockbackResistance(Player player) {
    return Objects.requireNonNull(player.getAttribute(Attribute.KNOCKBACK_RESISTANCE));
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
    final Location nativeStart = first.origin.clone().add(0, 9, 0);
    final Location candidate = second.origin.clone().add(3, 0, 3);
    final Landings landings = new Landings(first.origin);
    return setChorusDistance(8)
        .thenCompose(ignored -> teleport(player, nativeStart))
        .thenCompose(
            ignored ->
                once(
                    player,
                    () ->
                        nativeChorusFallDamage =
                            FoliaObserverChorusFixtures.nativeChorusFallDamage(player)))
        .thenCompose(ignored -> setChorusDistance(0))
        .thenCompose(ignored -> teleport(player, nativeStart))
        .thenCompose(
            ignored ->
                once(player, () -> FoliaObserverChorusFixtures.verifyZeroDistance(plugin, player)))
        .thenCompose(ignored -> setChorusDistance(5000))
        .thenCompose(ignored -> teleport(player, start))
        .thenCompose(ignored -> teleport(second.player, start.clone().add(3, 0, -2)))
        .thenCompose(ignored -> landings.prepare(plugin))
        .thenCompose(
            ignored ->
                withPendingChorusSearch(
                    player,
                    candidate,
                    p ->
                        walkAndTurn(p)
                            .thenCompose(
                                moved ->
                                    once(p, () -> FoliaObserverChorusFixtures.armFallImpulse(p))),
                    redirectedChorusDestination(candidate),
                    ChorusDecision.ALLOW,
                    landings))
        .thenCompose(ignored -> landings.restore(plugin))
        .thenCompose(ignored -> teleport(player, start))
        .thenCompose(ignored -> testChorusGrowth(player, start, candidate))
        .thenCompose(ignored -> teleport(player, start))
        .thenCompose(ignored -> testOriginalChorusVeto(player, start, candidate))
        .thenCompose(
            ignored ->
                withPendingChorusSearch(
                    player,
                    candidate,
                    p -> CompletableFuture.completedFuture(null),
                    start,
                    ChorusDecision.VETO_DESTINATION,
                    null));
  }

  private CompletableFuture<Void> setChorusDistance(double distance) {
    final CompletableFuture<Void> configured = new CompletableFuture<>();
    Bukkit.getGlobalRegionScheduler()
        .execute(
            plugin,
            () -> {
              JavaPlugin.getPlugin(OCMMain.class)
                  .getConfig()
                  .set("chorus-fruit.max-teleportation-distance", distance);
              configured.complete(null);
            });
    return configured;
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
                    ChorusDecision.SUPERSEDE,
                    null))
        .thenCompose(ignored -> teleport(second.player, second.origin.clone().add(0.9, 0, -0.7)));
  }

  private CompletableFuture<Void> testOriginalChorusVeto(
      Player player, Location source, Location candidate) {
    final ChorusProbe probe = new ChorusProbe(player, candidate, ChorusDecision.VETO_ORIGINAL);
    final Map<?, ?> searches = pendingChorusSearches(chorusModule());
    return probe
        .attach()
        .thenCompose(
            ignored ->
                once(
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
                      requireChorusFallDistance(player, CHORUS_FALL_DISTANCE);
                    }))
        .thenCompose(ignored -> probe.drainClients())
        .thenRun(probe::verify)
        .whenComplete((ignored, failure) -> probe.close());
  }

  private CompletableFuture<Void> testChorusGrowth(
      Player player, Location source, Location candidate) {
    final ModuleChorusFruit module = chorusModule();
    final Map<?, ?> searches = pendingChorusSearches(module);
    final Location fallback = source.clone().add(2, 0, 2);
    final FoliaObserverChorusFixtures.GrowthProbe probe =
        new FoliaObserverChorusFixtures.GrowthProbe(player, fallback);
    final AtomicInteger samples = new AtomicInteger();
    final CompletableFuture<Void> enlarged = new CompletableFuture<>();
    final CompletableFuture<Runnable> restoreScale = new CompletableFuture<>();
    final CompletableFuture<Runnable> restoreSampler = new CompletableFuture<>();
    return once(
            player,
            () -> {
              Bukkit.getPluginManager().registerEvents(probe, plugin);
              final AttributeInstance scale =
                  Objects.requireNonNull(player.getAttribute(Attribute.SCALE));
              final double initialScale = scale.getBaseValue();
              final double initialWidth = player.getWidth();
              restoreScale.complete(
                  () -> {
                    scale.setBaseValue(initialScale);
                    FoliaObserverChorusFixtures.refreshDimensions(player);
                  });
              restoreSampler.complete(
                  replaceChorusSampler(
                      module,
                      (origin, distance) -> {
                        if (samples.getAndIncrement() == 0) {
                          try {
                            require(
                                Bukkit.isOwnedByCurrentRegion(player),
                                "First sample left its source");
                            scale.setBaseValue(initialScale * 2);
                            FoliaObserverChorusFixtures.refreshDimensions(player);
                            require(player.getWidth() > initialWidth, "Player width did not grow");
                            enlarged.complete(null);
                          } catch (RuntimeException | AssertionError failure) {
                            enlarged.completeExceptionally(failure);
                          }
                        }
                        return candidate.clone();
                      }));
              eatChorusFruit(player);
            })
        .thenCompose(ignored -> enlarged)
        .thenCompose(
            ignored ->
                await(
                    player,
                    p -> {
                      if (searches.containsKey(p.getUniqueId())) return false;
                      require(samples.get() == 1, "The original candidate should have been clear");
                      require(
                          p.getLocation().distanceSquared(fallback) < 0.0001,
                          "Growth failed to select the fallback");
                      probe.verify();
                      return true;
                    }))
        .handle(
            (ignored, failure) ->
                once(
                        player,
                        () -> {
                          restoreScale.getNow(() -> {}).run();
                          restoreSampler.getNow(() -> {}).run();
                          HandlerList.unregisterAll(probe);
                        })
                    .thenApply(
                        cleaned -> {
                          if (failure != null) throw new CompletionException(failure);
                          return (Void) null;
                        }))
        .thenCompose(Function.identity());
  }

  private CompletableFuture<Void> withPendingChorusSearch(
      Player player,
      Location candidate,
      Function<Player, CompletableFuture<Void>> action,
      Location expectedDestination,
      ChorusDecision decision,
      Landings landings) {
    final ModuleChorusFruit module = chorusModule();
    final Map<?, ?> searches = pendingChorusSearches(module);
    final ChorusProbe probe = new ChorusProbe(player, candidate, decision);
    final CompletableFuture<Runnable> restoreSampler = new CompletableFuture<>();
    final CompletableFuture<Void> sampled = new CompletableFuture<>();
    final CompletableFuture<Void> candidateRegionHeld = new CompletableFuture<>();
    final CountDownLatch release = new CountDownLatch(1);
    return probe
        .attach()
        .thenCompose(
            ignored -> {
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
              return candidateRegionHeld;
            })
        .thenCompose(
            ignored ->
                once(
                    player,
                    () -> {
                      require(
                          !Bukkit.isOwnedByCurrentRegion(candidate),
                          "Chorus candidate must be across regions");
                      if (decision == ChorusDecision.ALLOW) {
                        require(
                            !probe.unloadedCandidateIsLoaded(), "Chorus control chunk is loaded");
                        probe.assertSyntheticDoesNotStartOrReplace(searches);
                      }
                      restoreSampler.complete(
                          replaceChorusSampler(
                              module,
                              (origin, distance) -> {
                                if (landings != null) {
                                  switch (probe.samples.getAndIncrement()) {
                                    case 0:
                                      return probe.unloadedCandidate.clone();
                                    case 1:
                                      return landings.wall.clone();
                                    case 2:
                                      return landings.waterlogged.clone();
                                    default:
                                      break;
                                  }
                                }
                                sampled.complete(null);
                                return candidate.clone();
                              }));
                      eatChorusFruit(player);
                      probe.requireOriginalCancelled();
                    }))
        .thenCompose(ignored -> sampled)
        .thenCompose(
            ignored ->
                once(
                    player,
                    () -> {
                      require(
                          searches.containsKey(player.getUniqueId()),
                          "Chorus search did not remain pending");
                      requireChorusFallDistance(player, CHORUS_FALL_DISTANCE);
                      if (decision == ChorusDecision.ALLOW) {
                        probe.assertSyntheticDoesNotStartOrReplace(searches);
                      }
                    }))
        .thenCompose(ignored -> action.apply(player))
        .thenCompose(
            ignored -> {
              release.countDown();
              // Retirement follows both effect producers. The cookie replies then fence the TCP
              // streams, including packets a region produced for either client before retiring.
              return await(
                  player,
                  p -> {
                    if (searches.containsKey(p.getUniqueId())) return false;
                    require(
                        p.getLocation().distanceSquared(expectedDestination) < 0.0001,
                        "Unexpected final location after chorus decision " + decision);
                    if (decision == ChorusDecision.ALLOW) {
                      require(
                          sameFacing(p.getLocation(), expectedDestination),
                          "The final chorus teleport discarded the approved facing direction");
                      requireChorusFallDistance(player, 0.0f);
                      require(
                          !FoliaObserverChorusFixtures.hasFallImpulse(player),
                          "Successful deferred chorus retained the fall impulse");
                      final double deferredDamage = FoliaObserverChorusFixtures.land(player);
                      require(
                          Math.abs(deferredDamage - nativeChorusFallDamage) < 0.001,
                          "Deferred chorus landing damage "
                              + deferredDamage
                              + " differed from native "
                              + nativeChorusFallDamage);
                    } else if (decision == ChorusDecision.VETO_DESTINATION) {
                      requireChorusFallDistance(player, CHORUS_FALL_DISTANCE);
                      require(
                          FoliaObserverChorusFixtures.hasFallImpulse(player),
                          "A vetoed chorus destination cleared the fall impulse");
                      require(
                          FoliaObserverChorusFixtures.land(player) == 0,
                          "A vetoed chorus destination lost the native impulse's fall protection");
                    }
                    return true;
                  });
            })
        .thenCompose(ignored -> probe.drainClients())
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
    final Location redirected = candidate.clone().add(0.5, 0, 0.5);
    redirected.setYaw(-30);
    redirected.setPitch(15);
    return redirected;
  }

  private static boolean sameFacing(Location first, Location second) {
    return first.getYaw() == second.getYaw() && first.getPitch() == second.getPitch();
  }

  private final class ChorusProbe implements Listener {
    private final Player player;
    private final Player sourceAudience = highPlayer.getNow(null);
    private final Location candidate;
    private final Location unloadedCandidate;
    private final ChorusDecision decision;
    private final PacketSupport packets = JavaPlugin.getPlugin(OCMMain.class).getPacketSupport();
    private final Object soundListener;
    private final AtomicInteger destinationDecisions = new AtomicInteger();
    private final AtomicInteger sourceEvents = new AtomicInteger();
    private final AtomicInteger destinationSounds = new AtomicInteger();
    private final AtomicInteger samples = new AtomicInteger();
    private final AtomicInteger unexpectedChunkLoads = new AtomicInteger();
    private final CompletableFuture<FoliaObserverChorusParticles> playerParticles =
        new CompletableFuture<>();
    private final CompletableFuture<FoliaObserverChorusParticles> audienceParticles =
        new CompletableFuture<>();
    private volatile PlayerTeleportEvent originalEvent;
    private volatile Location departureEffect;
    private volatile boolean preservedFacing;
    private PlayerTeleportEvent syntheticEvent;
    private PlayerTeleportEvent probeDuringConsumption;

    ChorusProbe(Player player, Location candidate, ChorusDecision decision) {
      this.player = player;
      this.candidate = candidate;
      this.unloadedCandidate = candidate.clone().add(0, 0, 1024);
      this.decision = decision;
      soundListener =
          Objects.requireNonNull(
              packets.soundListener(
                  audience -> audience == player,
                  (audience, sound) -> {
                    if ("minecraft:item.chorus_fruit.teleport".equals(sound)) {
                      destinationSounds.incrementAndGet();
                    }
                    return false;
                  }));
      packets.update("chorus sound observation", soundListener, true);
      Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    CompletableFuture<Void> attach() {
      return once(
              player,
              () -> {
                final int actorId = player.getEntityId();
                observeParticles(player, actorId, playerParticles);
                once(
                        sourceAudience,
                        () -> observeParticles(sourceAudience, actorId, audienceParticles))
                    .exceptionally(
                        failure -> {
                          audienceParticles.completeExceptionally(failure);
                          return null;
                        });
              })
          .thenCompose(ignored -> CompletableFuture.allOf(playerParticles, audienceParticles));
    }

    private void observeParticles(
        Player recipient,
        int actorId,
        CompletableFuture<FoliaObserverChorusParticles> observation) {
      FoliaObserverChorusParticles.observe(recipient, actorId)
          .whenComplete(
              (probe, failure) -> {
                if (failure == null) observation.complete(probe);
                else observation.completeExceptionally(failure);
              });
    }

    void assertSyntheticDoesNotStartOrReplace(Map<?, ?> searches) {
      final Location from = player.getLocation();
      final Object pending = searches.get(player.getUniqueId());
      for (PlayerTeleportEvent.TeleportCause cause :
          Arrays.asList(
              PlayerTeleportEvent.TeleportCause.CHORUS_FRUIT,
              PlayerTeleportEvent.TeleportCause.PLUGIN)) {
        require(!dispatchProbe(cause).isCancelled(), "OCM cancelled a synthetic teleport probe");
        require(
            searches.get(player.getUniqueId()) == pending,
            "A synthetic teleport changed the pending native search");
        require(player.getLocation().equals(from), "A synthetic teleport probe moved the player");
      }
    }

    private PlayerTeleportEvent dispatchProbe(PlayerTeleportEvent.TeleportCause cause) {
      final Location from = player.getLocation();
      syntheticEvent = new PlayerTeleportEvent(player, from, from.clone().add(1, 0, 0), cause);
      try {
        Bukkit.getPluginManager().callEvent(syntheticEvent);
        return syntheticEvent;
      } finally {
        syntheticEvent = null;
      }
    }

    boolean unloadedCandidateIsLoaded() {
      return unloadedCandidate
          .getWorld()
          .isChunkLoaded(unloadedCandidate.getBlockX() >> 4, unloadedCandidate.getBlockZ() >> 4);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onChorusTeleport(PlayerTeleportEvent event) {
      if (event == syntheticEvent
          || event.getPlayer() != player
          || event.getCause() != PlayerTeleportEvent.TeleportCause.CHORUS_FRUIT) return;
      final Location to = event.getTo();
      if (to != null
          && to.getWorld() == candidate.getWorld()
          && to.distanceSquared(candidate) == 0) {
        destinationDecisions.incrementAndGet();
        if (decision == ChorusDecision.VETO_DESTINATION) event.setCancelled(true);
        else if (decision == ChorusDecision.ALLOW) {
          preservedFacing = sameFacing(event.getFrom(), to);
          event.setTo(redirectedChorusDestination(candidate));
        }
      } else {
        originalEvent = event;
        if (decision == ChorusDecision.VETO_ORIGINAL) event.setCancelled(true);
        if (decision == ChorusDecision.ALLOW) {
          // A protection plugin can probe while the genuine fruit consumption is still on the
          // stack.
          probeDuringConsumption = dispatchProbe(PlayerTeleportEvent.TeleportCause.CHORUS_FRUIT);
        }
      }
    }

    @EventHandler
    public void onGameEvent(GenericGameEvent event) {
      final PlayerTeleportEvent original = originalEvent;
      if (original == null || event.getEvent() != GameEvent.TELEPORT) return;
      final Location source = event.getLocation();
      if (source.getWorld() == original.getFrom().getWorld()
          && source.distanceSquared(original.getFrom()) < 1.0) {
        departureEffect = source;
        sourceEvents.incrementAndGet();
      }
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
      if (event.getWorld() == unloadedCandidate.getWorld()
          && event.getChunk().getX() == unloadedCandidate.getBlockX() >> 4
          && event.getChunk().getZ() == unloadedCandidate.getBlockZ() >> 4) {
        unexpectedChunkLoads.incrementAndGet();
      }
    }

    void requireOriginalCancelled() {
      require(originalEvent != null && originalEvent.isCancelled(), "Native chorus move proceeded");
      if (decision == ChorusDecision.ALLOW) {
        require(
            probeDuringConsumption != null && !probeDuringConsumption.isCancelled(),
            "OCM treated a nested protection probe as the native chorus teleport");
      }
    }

    CompletableFuture<Void> drainClients() {
      final Location departure = originalEvent.getFrom().clone();
      return CompletableFuture.allOf(regionFence(departure), regionFence(candidate))
          .thenCompose(
              ignored ->
                  CompletableFuture.allOf(outboundFence(player), outboundFence(sourceAudience)));
    }

    private CompletableFuture<Void> regionFence(Location location) {
      final CompletableFuture<Void> drained = new CompletableFuture<>();
      Bukkit.getRegionScheduler().execute(plugin, location, () -> drained.complete(null));
      return drained;
    }

    private CompletableFuture<Void> outboundFence(Player recipient) {
      final CompletableFuture<Void> acknowledged = new CompletableFuture<>();
      return once(
              recipient,
              () ->
                  recipient
                      .retrieveCookie(new NamespacedKey(plugin, "chorus_effect_fence"))
                      .whenComplete(
                          (ignored, failure) -> {
                            if (failure == null) acknowledged.complete(null);
                            else acknowledged.completeExceptionally(failure);
                          }))
          .thenCompose(ignored -> acknowledged);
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
      final FoliaObserverChorusParticles dest = playerParticles.join();
      final FoliaObserverChorusParticles source = audienceParticles.join();
      require(
          dest.decodeFailure == null && source.decodeFailure == null,
          "Could not decode the native teleport particle packet");
      require(
          dest.entityEffects.get() == (allowed ? 1 : 0),
          "Unexpected entity teleport particles for " + decision + ": " + dest.entityEffects);
      final boolean directional =
          Arrays.stream(Effect.values())
              .anyMatch(effect -> effect.name().equals("CONSUME_EFFECT_TELEPORT"));
      require(
          source.directionalEffects.get() == (allowed && directional ? 1 : 0),
          "Unexpected directional teleport particles for "
              + decision
              + ": "
              + source.directionalEffects);
      if (allowed && directional) {
        final FoliaObserverChorusParticles.Directional effect = source.lastDirectional;
        final Location departure = departureEffect;
        final Location approved = redirectedChorusDestination(candidate);
        require(
            effect.x == departure.getBlockX()
                && effect.y == departure.getBlockY()
                && effect.z == departure.getBlockZ(),
            "Directional chorus particles did not originate at the departure block");
        final int packed =
            (biasedChorusDelta(approved.getBlockX(), effect.x) << 16)
                | (biasedChorusDelta(approved.getBlockY(), effect.y) << 8)
                | biasedChorusDelta(approved.getBlockZ(), effect.z);
        require(
            effect.data == packed,
            "Directional chorus particles did not point to the approved redirect");
      }
      require(
          !unloadedCandidateIsLoaded() && unexpectedChunkLoads.get() == 0,
          "Chorus search loaded an unloaded candidate chunk");
      if (allowed) {
        require(
            preservedFacing, "The chorus destination discarded the facing direction at approval");
        require(
            samples.get() == 4, "Chorus did not skip unloaded, wall and waterlogged candidates");
      }
    }

    void close() {
      HandlerList.unregisterAll(this);
      packets.update("chorus sound observation", soundListener, false);
      playerParticles.thenAccept(FoliaObserverChorusParticles::close);
      audienceParticles.thenAccept(FoliaObserverChorusParticles::close);
    }
  }

  private static int biasedChorusDelta(int destination, int source) {
    return 127 + Math.min(127, Math.max(-127, destination - source));
  }

  private CompletableFuture<Void> walkAndTurn(Player player) {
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
            step.setYaw(75);
            step.setPitch(-25);
            final Class<?> move =
                Class.forName("net.minecraft.network.protocol.game.ServerboundMovePlayerPacket");
            final Object packet =
                Class.forName(move.getName() + "$PosRot")
                    .getConstructor(
                        double.class,
                        double.class,
                        double.class,
                        float.class,
                        float.class,
                        boolean.class,
                        boolean.class)
                    .newInstance(
                        step.getX(),
                        step.getY(),
                        step.getZ(),
                        step.getYaw(),
                        step.getPitch(),
                        false,
                        false);
            connection.getClass().getMethod("handleMovePlayer", move).invoke(connection, packet);
            require(
                p.getLocation().distanceSquared(step) < 0.0001,
                "The native walking packet did not move the player");
            require(
                sameFacing(p.getLocation(), step),
                "The native walking packet did not turn the player");
            return true;
          } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot drive a native player movement step", failure);
          }
        });
  }

  private static void eatChorusFruit(Player player) {
    player.setFallDistance(CHORUS_FALL_DISTANCE);
    FoliaObserverChorusFixtures.armFallImpulse(player);
    FoliaObserverChorusFixtures.consume(player, new ItemStack(Material.CHORUS_FRUIT));
  }

  private static void requireChorusFallDistance(Player player, float expected) {
    require(
        player.getFallDistance() == expected,
        "Chorus fall distance was " + player.getFallDistance() + ", expected " + expected);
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
    return once(
            player,
            () -> {
              // An item-specific write must retain the base value displaced by the earlier reload.
              final PlayerSwapHandItemsEvent swap =
                  new PlayerSwapHandItemsEvent(
                      player,
                      new ItemStack(Material.TRIDENT),
                      player.getInventory().getItemInMainHand());
              Bukkit.getPluginManager().callEvent(swap);
              require(
                  attackSpeed(player).getBaseValue() != RELOADED_SPEED,
                  "The trident did not apply its configured attack speed");
            })
        .thenCompose(ignored -> teleport(player, destination))
        .thenCompose(
            ignored ->
                await(
                    player,
                    p ->
                        netherModeset.equals(
                                PlayerStorage.getModesetForWorld(p.getUniqueId(), nether.getUID()))
                            && attackSpeed(p).getBaseValue() == ORIGINAL_SPEED))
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
