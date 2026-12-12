/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.module;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.Equippable;
import io.papermc.paper.event.player.PlayerSwapWithEquipmentSlotEvent;
import java.util.function.Function;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.utilities.CompatibilityCapabilities;
import kernitus.plugin.OldCombatMechanics.utilities.reflection.Reflector;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/** Prevents right-click armour replacements while allowing empty slots to be filled. */
public class ModuleDisableArmourSwapping extends OCMModule {
  private ModuleDisableArmourSwapping(OCMMain plugin) {
    super(plugin, "disable-armour-swapping");
  }

  public static ModuleDisableArmourSwapping create(OCMMain plugin) {
    if (CompatibilityCapabilities.isBukkitClassAvailable(
        "io.papermc.paper.event.player.PlayerSwapWithEquipmentSlotEvent")) {
      return new PaperSwapListener(plugin);
    }
    // The Bukkit interact event predates armour swapping, which vanilla added in 1.19.4.
    if (Reflector.versionIsNewerOrEqualTo(1, 19, 4)) return new InteractListener(plugin);
    return new ModuleDisableArmourSwapping(plugin);
  }

  @Override
  public final String getModuleName() {
    return ModuleDisableArmourSwapping.class.getSimpleName();
  }

  private static boolean isArmourSlot(EquipmentSlot slot) {
    return slot == EquipmentSlot.HEAD
        || slot == EquipmentSlot.CHEST
        || slot == EquipmentSlot.LEGS
        || slot == EquipmentSlot.FEET;
  }

  private static boolean hasItem(ItemStack item) {
    return item != null && item.getType() != Material.AIR && item.getAmount() > 0;
  }

  private static final class PaperSwapListener extends ModuleDisableArmourSwapping {
    private PaperSwapListener(OCMMain plugin) {
      super(plugin);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onArmourSwap(PlayerSwapWithEquipmentSlotEvent event) {
      if (isArmourSlot(event.getSlot())
          && hasItem(event.getItemToSwap())
          && isEnabled(event.getPlayer())) {
        event.setCancelled(true);
      }
    }
  }

  private static final class InteractListener extends ModuleDisableArmourSwapping {
    private final Function<ItemStack, EquipmentSlot> swapSlot = findSwapSlot();

    private InteractListener(OCMMain plugin) {
      super(plugin);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onArmourUse(PlayerInteractEvent event) {
      if ((event.getAction() != Action.RIGHT_CLICK_AIR
              && event.getAction() != Action.RIGHT_CLICK_BLOCK)
          || event.useItemInHand() == Event.Result.DENY) return;

      final ItemStack item = event.getItem();
      // The interaction event also precedes ordinary block placement.
      if (!hasItem(item)
          || (event.getAction() == Action.RIGHT_CLICK_BLOCK && item.getType().isBlock())) return;
      final EquipmentSlot slot = swapSlot.apply(item);
      if (!isArmourSlot(slot)) return;
      final Player player = event.getPlayer();
      if (isEnabled(player) && hasItem(player.getInventory().getItem(slot))) {
        event.setUseItemInHand(Event.Result.DENY);
      }
    }

    private static Function<ItemStack, EquipmentSlot> findSwapSlot() {
      try {
        PaperComponents.swappableSlot(new ItemStack(Material.LEATHER_HELMET));
        return PaperComponents::swappableSlot;
      } catch (NoClassDefFoundError | IncompatibleClassChangeError unavailable) {
        return item -> item.getType().isBlock() ? null : item.getType().getEquipmentSlot();
      }
    }
  }

  private static final class PaperComponents {
    private static EquipmentSlot swappableSlot(ItemStack item) {
      final Equippable equippable = item.getData(DataComponentTypes.EQUIPPABLE);
      if (equippable == null || !equippable.swappable()) return null;
      // Consuming takes precedence over swapping in native item use.
      return item.hasData(DataComponentTypes.CONSUMABLE) ? null : equippable.slot();
    }
  }
}
