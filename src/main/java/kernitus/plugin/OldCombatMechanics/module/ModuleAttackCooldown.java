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
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/** Disables the attack cooldown. */
public class ModuleAttackCooldown extends OCMModule {

  private static final double VANILLA_ATTACK_SPEED = 4.0;

  private final Map<UUID, OwnedAttackSpeed> ownedAttackSpeeds = new ConcurrentHashMap<>();
  private volatile AttackSpeeds attackSpeeds = new AttackSpeeds(40.0, Collections.emptyMap());

  public ModuleAttackCooldown(OCMMain plugin) {
    super(plugin, "disable-attack-cooldown");
    // Keep ownership cleanup registered while configuration changes reach individual regions.
    if (RegionTasks.isFolia()) {
      Bukkit.getPluginManager()
          .registerEvent(
              PlayerQuitEvent.class,
              new Listener() {},
              EventPriority.HIGH,
              (listener, event) -> restoreOwnedAttackSpeed(((PlayerQuitEvent) event).getPlayer()),
              plugin);
    }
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

  @EventHandler(priority = EventPriority.HIGH)
  public void onPlayerLogin(PlayerJoinEvent e) {
    adjustAttackSpeed(e.getPlayer());
  }

  @EventHandler(priority = EventPriority.HIGH)
  public void onWorldChange(PlayerChangedWorldEvent e) {
    adjustAttackSpeed(e.getPlayer());
  }

  @EventHandler(priority = EventPriority.HIGHEST)
  public void onHotbarChange(PlayerItemHeldEvent e) {
    if (e.isCancelled()) {
      adjustAttackSpeed(e.getPlayer());
    } else {
      adjustAttackSpeed(e.getPlayer(), e.getPlayer().getInventory().getItem(e.getNewSlot()));
    }
  }

  @EventHandler(priority = EventPriority.HIGHEST)
  public void onSwapHandItems(PlayerSwapHandItemsEvent e) {
    if (e.isCancelled()) {
      adjustAttackSpeed(e.getPlayer());
    } else {
      adjustAttackSpeed(e.getPlayer(), e.getMainHandItem());
    }
  }

  @EventHandler(priority = EventPriority.HIGH)
  public void onPlayerQuit(PlayerQuitEvent e) {
    if (!RegionTasks.isFolia()) setAttackSpeed(e.getPlayer(), VANILLA_ATTACK_SPEED);
  }

  /**
   * Adjusts the attack speed to the default or configured value, depending on whether the module is
   * enabled.
   *
   * @param player the player to set the attack speed for
   */
  private void adjustAttackSpeed(Player player) {
    adjustAttackSpeed(player, player.getInventory().getItemInMainHand());
  }

  private void adjustAttackSpeed(Player player, ItemStack mainHand) {
    final boolean enabled = isEnabled(player);
    if (!RegionTasks.isFolia()) {
      setAttackSpeed(
          player, enabled ? getConfiguredAttackSpeedBaseValue(mainHand) : VANILLA_ATTACK_SPEED);
      return;
    }
    if (!enabled) {
      restoreOwnedAttackSpeed(player);
      return;
    }

    final AttributeInstance attribute = player.getAttribute(XAttribute.ATTACK_SPEED.get());
    if (attribute == null) return;

    final UUID id = player.getUniqueId();
    final double attackSpeed = getConfiguredAttackSpeedBaseValue(mainHand);
    final OwnedAttackSpeed previous = ownedAttackSpeeds.get(id);
    final double before = setAttackSpeed(player, attribute, attackSpeed);
    if (before != attackSpeed) {
      // Keep the original across OCM writes. A later foreign value starts a new period of
      // ownership.
      final double original =
          previous != null && previous.written == before ? previous.original : before;
      ownedAttackSpeeds.put(id, new OwnedAttackSpeed(original, attackSpeed));
    } else if (previous != null && previous.written != before) {
      ownedAttackSpeeds.remove(id);
    }
  }

  private void restoreOwnedAttackSpeed(Player player) {
    final OwnedAttackSpeed owned = ownedAttackSpeeds.remove(player.getUniqueId());
    if (owned == null) return;

    final AttributeInstance attribute = player.getAttribute(XAttribute.ATTACK_SPEED.get());
    if (attribute != null && attribute.getBaseValue() == owned.written) {
      setAttackSpeed(player, attribute, owned.original);
    }
  }

  private static final class OwnedAttackSpeed {
    final double original;
    final double written;

    OwnedAttackSpeed(double original, double written) {
      this.original = original;
      this.written = written;
    }
  }

  @Override
  public void onModesetChange(Player player) {
    adjustAttackSpeed(player);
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
      debug(
          String.format("Setting attack speed to %.2f (was: %.2f)", attackSpeed, baseValue),
          player);
      attribute.setBaseValue(attackSpeed);
    }
    return baseValue;
  }
}
