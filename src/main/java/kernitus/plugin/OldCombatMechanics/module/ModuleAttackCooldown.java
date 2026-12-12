/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.module;

import com.cryptomorin.xseries.XAttribute;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.utilities.Config;
import kernitus.plugin.OldCombatMechanics.utilities.ConfigUtils;
import kernitus.plugin.OldCombatMechanics.utilities.RegionTasks;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerItemBreakEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/** Disables the attack cooldown. */
public class ModuleAttackCooldown extends OCMModule {

  private static final Material TRIDENT = Material.matchMaterial("TRIDENT");

  private final Map<UUID, OwnedAttackSpeed> ownedAttackSpeeds = new ConcurrentHashMap<>();
  private final HeldInventoryUpdates inventoryUpdates;
  private volatile AttackSpeeds attackSpeeds = new AttackSpeeds(40.0, Collections.emptyMap());

  public ModuleAttackCooldown(OCMMain plugin) {
    super(plugin, "disable-attack-cooldown");
    inventoryUpdates =
        new HeldInventoryUpdates(
            plugin,
            player -> !attackSpeeds.heldItemAttackSpeeds.isEmpty() && isEnabled(player),
            item -> {},
            player -> adjustAttackSpeed(player, player.getInventory().getItemInMainHand(), true));
    // Keep cleanup registered while reload changes reach players.
    Bukkit.getPluginManager()
        .registerEvent(
            PlayerQuitEvent.class,
            new Listener() {},
            EventPriority.HIGH,
            (listener, event) -> onPlayerQuit((PlayerQuitEvent) event),
            plugin);
  }

  @Override
  public void reload() {
    final Map<Material, Double> heldItemAttackSpeeds =
        module().isConfigurationSection("held-item-attack-speeds")
            ? ConfigUtils.loadMaterialDoubleMap(
                module().getConfigurationSection("held-item-attack-speeds"))
            : Collections.emptyMap();
    attackSpeeds =
        new AttackSpeeds(module().getDouble("generic-attack-speed", 40.0), heldItemAttackSpeeds);

    RegionTasks.forEachPlayer(plugin, this::adjustAttackSpeed);
  }

  @Override
  public void onListenerStateChanged(boolean enabled) {
    if (enabled) Bukkit.getPluginManager().registerEvents(inventoryUpdates, plugin);
    else HandlerList.unregisterAll(inventoryUpdates);
  }

  @EventHandler(priority = EventPriority.HIGH)
  public void onPlayerLogin(PlayerJoinEvent e) {
    adjustAttackSpeed(e.getPlayer());
  }

  @EventHandler(priority = EventPriority.HIGH)
  public void onWorldChange(PlayerChangedWorldEvent e) {
    adjustAttackSpeed(e.getPlayer());
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onRespawn(PlayerRespawnEvent event) {
    if (!attackSpeeds.heldItemAttackSpeeds.isEmpty()) {
      inventoryUpdates.reconcileLater(event.getPlayer());
    }
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onHotbarChange(PlayerItemHeldEvent e) {
    if (e.isCancelled()) {
      adjustAttackSpeed(e.getPlayer());
    } else {
      adjustAttackSpeed(e.getPlayer(), e.getPlayer().getInventory().getItem(e.getNewSlot()));
    }
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onSwapHandItems(PlayerSwapHandItemsEvent e) {
    if (e.isCancelled()) {
      adjustAttackSpeed(e.getPlayer());
    } else {
      adjustAttackSpeed(e.getPlayer(), e.getMainHandItem());
    }
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onTridentLaunch(ProjectileLaunchEvent event) {
    if (TRIDENT == null
        || !attackSpeeds.heldItemAttackSpeeds.containsKey(TRIDENT)
        || !event.getEntityType().name().equals("TRIDENT")
        || !(event.getEntity().getShooter() instanceof Player)) return;

    final Player player = (Player) event.getEntity().getShooter();
    if (isEnabled(player) && player.getInventory().getItemInMainHand().getType() == TRIDENT) {
      // The selected trident may be consumed only after this launch has been accepted.
      inventoryUpdates.reconcileLater(player);
    }
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onItemBreak(PlayerItemBreakEvent event) {
    final Player player = event.getPlayer();
    if (attackSpeeds.heldItemAttackSpeeds.containsKey(event.getBrokenItem().getType())
        && isEnabled(player)) {
      inventoryUpdates.reconcileLater(player);
    }
  }

  public void onPlayerQuit(PlayerQuitEvent e) {
    restoreOwnedAttackSpeed(e.getPlayer());
  }

  /**
   * Applies the configured attack speed or restores the previous base value on disable.
   *
   * @param player the player to set the attack speed for
   */
  private void adjustAttackSpeed(Player player) {
    adjustAttackSpeed(player, player.getInventory().getItemInMainHand());
  }

  private void adjustAttackSpeed(Player player, ItemStack mainHand) {
    adjustAttackSpeed(player, mainHand, false);
  }

  private void adjustAttackSpeed(Player player, ItemStack mainHand, boolean onlyChangedTarget) {
    if (!isEnabled(player)) {
      restoreOwnedAttackSpeed(player);
      return;
    }

    final AttributeInstance attribute = player.getAttribute(XAttribute.ATTACK_SPEED.get());
    if (attribute == null) return;

    final UUID id = player.getUniqueId();
    final double attackSpeed = getConfiguredAttackSpeedBaseValue(mainHand);
    final OwnedAttackSpeed previous = ownedAttackSpeeds.get(id);
    if (onlyChangedTarget && previous != null && previous.target == attackSpeed) return;

    final double before = setAttackSpeed(player, attribute, attackSpeed);
    if (previous == null || previous.target != before || before != attackSpeed) {
      // Keep the original across OCM writes. A later foreign value starts a new period of
      // ownership. Remember targets that already match so unrelated transfers leave them alone.
      final double original =
          previous != null && previous.target == before ? previous.original : before;
      ownedAttackSpeeds.put(id, new OwnedAttackSpeed(original, attackSpeed));
    }
  }

  private void restoreOwnedAttackSpeed(Player player) {
    final OwnedAttackSpeed owned = ownedAttackSpeeds.remove(player.getUniqueId());
    if (owned == null) return;

    final AttributeInstance attribute = player.getAttribute(XAttribute.ATTACK_SPEED.get());
    if (attribute != null && attribute.getBaseValue() == owned.target) {
      setAttackSpeed(player, attribute, owned.original);
    }
  }

  private static final class OwnedAttackSpeed {
    final double original;
    final double target;

    OwnedAttackSpeed(double original, double target) {
      this.original = original;
      this.target = target;
    }
  }

  @Override
  public void onModesetChange(Player player) {
    adjustAttackSpeed(player, player.getInventory().getItemInMainHand(), true);
  }

  private double getConfiguredAttackSpeedBaseValue(ItemStack itemStack) {
    final AttackSpeeds speeds = attackSpeeds;
    final Double heldItemAttackSpeed =
        itemStack == null ? null : speeds.heldItemAttackSpeeds.get(itemStack.getType());
    if (heldItemAttackSpeed == null) return speeds.genericAttackSpeed;

    final double defaultAttackSpeedAddNumber = getDefaultAttackSpeedAddNumber(itemStack.getType());
    if (heldItemAttackSpeed + defaultAttackSpeedAddNumber <= 0.0) {
      return heldItemAttackSpeed - defaultAttackSpeedAddNumber;
    }

    return heldItemAttackSpeed;
  }

  private static final class AttackSpeeds {
    private final double genericAttackSpeed;
    private final Map<Material, Double> heldItemAttackSpeeds;

    private AttackSpeeds(double genericAttackSpeed, Map<Material, Double> heldItemAttackSpeeds) {
      this.genericAttackSpeed = genericAttackSpeed;
      this.heldItemAttackSpeeds = heldItemAttackSpeeds;
    }
  }

  private double getDefaultAttackSpeedAddNumber(Material material) {
    final Attribute attackSpeedAttribute = XAttribute.ATTACK_SPEED.get();
    if (attackSpeedAttribute == null) return 0.0;

    try {
      double addNumber = 0.0;
      for (AttributeModifier modifier :
          material.getDefaultAttributeModifiers(EquipmentSlot.HAND).get(attackSpeedAttribute)) {
        if (modifier.getOperation() == AttributeModifier.Operation.ADD_NUMBER) {
          addNumber += modifier.getAmount();
        }
      }
      return addNumber;
    } catch (NoSuchMethodError ignored) {
      return 0.0;
    }
  }

  /**
   * Sets the attack speed to the given value.
   *
   * @param player the player to set it for
   * @param attackSpeed the attack speed to set it to
   */
  public void setAttackSpeed(Player player, double attackSpeed) {
    final AttributeInstance attribute = player.getAttribute(XAttribute.ATTACK_SPEED.get());
    if (attribute != null) setAttackSpeed(player, attribute, attackSpeed);
  }

  /** Returns the previous base value so the owning region can restore it later. */
  private double setAttackSpeed(Player player, AttributeInstance attribute, double attackSpeed) {
    final double baseValue = attribute.getBaseValue();
    if (baseValue != attackSpeed) {
      if (Config.debugEnabled()) {
        debug(
            String.format("Setting attack speed to %.2f (was: %.2f)", attackSpeed, baseValue),
            player);
      }
      attribute.setBaseValue(attackSpeed);
    }
    return baseValue;
  }
}
