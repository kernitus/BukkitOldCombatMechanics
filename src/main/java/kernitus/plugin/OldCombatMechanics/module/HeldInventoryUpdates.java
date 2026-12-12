/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.module;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;
import kernitus.plugin.OldCombatMechanics.utilities.RegionTasks;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerPickupItemEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.Plugin;

/** Reconciles the selected slot after an inventory transfer takes effect. */
final class HeldInventoryUpdates implements Listener {
  private final Set<Player> pending = ConcurrentHashMap.newKeySet();
  private final Plugin plugin;
  private final Predicate<Player> active;
  private final Consumer<ItemStack> clearTransferred;
  private final Consumer<Player> reconcile;

  HeldInventoryUpdates(
      Plugin plugin,
      Predicate<Player> active,
      Consumer<ItemStack> clearTransferred,
      Consumer<Player> reconcile) {
    this.plugin = plugin;
    this.active = active;
    this.clearTransferred = clearTransferred;
    this.reconcile = reconcile;
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onClick(InventoryClickEvent event) {
    final InventoryAction action = event.getAction();
    if (action == InventoryAction.NOTHING || !(event.getWhoClicked() instanceof Player)) return;

    final Player player = (Player) event.getWhoClicked();
    final PlayerInventory inventory = player.getInventory();
    final int held = inventory.getHeldItemSlot();
    final boolean usesSelected =
        event.getHotbarButton() == held
            || (event.getSlot() == held && inventory.equals(event.getClickedInventory()));
    if (!usesSelected
        && (action != InventoryAction.MOVE_TO_OTHER_INVENTORY || !selectedEmpty(inventory))) {
      return;
    }

    if (!active.test(player)) return;
    if (usesSelected) {
      // The server can transfer the original stack or copy it to a destination we cannot predict.
      clearTransferred.accept(inventory.getItemInMainHand());
    }

    reconcileLater(player);
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onDrag(InventoryDragEvent event) {
    if (!(event.getWhoClicked() instanceof Player)) return;
    final Player player = (Player) event.getWhoClicked();
    final PlayerInventory inventory = player.getInventory();
    if (!event.getInventorySlots().contains(inventory.getHeldItemSlot())
        || !selectedEmpty(inventory)
        || !active.test(player)) {
      return;
    }

    // Slot numbers can overlap across the two inventories. Check that the drag reached the
    // player's inventory, then observe the actual held item once the transaction has finished.
    final int topSize = event.getInventory().getSize();
    for (int rawSlot : event.getRawSlots()) {
      if (rawSlot >= topSize) {
        reconcileLater(player);
        return;
      }
    }
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onDrop(PlayerDropItemEvent event) {
    final Player player = event.getPlayer();
    if (!active.test(player)) return;
    clearTransferred.accept(event.getItemDrop().getItemStack());
    if (selectedEmpty(player.getInventory())) reconcileLater(player);
  }

  @SuppressWarnings("deprecation") // Also fired on Paper 1.9, before EntityPickupItemEvent.
  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onPickup(PlayerPickupItemEvent event) {
    final Player player = event.getPlayer();
    if (active.test(player) && selectedEmpty(player.getInventory())) reconcileLater(player);
  }

  void reconcileLater(Player player) {
    if (!pending.add(player)) return;

    RegionTasks.later(
        plugin,
        player,
        () -> {
          pending.remove(player);
          if (player.isOnline()) reconcile.accept(player);
        },
        () -> pending.remove(player),
        1L);
  }

  private static boolean selectedEmpty(PlayerInventory inventory) {
    return inventory.getItemInMainHand().getType() == Material.AIR;
  }
}
