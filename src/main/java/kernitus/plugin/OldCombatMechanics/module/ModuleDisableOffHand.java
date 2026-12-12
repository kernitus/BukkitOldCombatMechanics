/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.module;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.utilities.ConfigUtils;
import kernitus.plugin.OldCombatMechanics.utilities.Messenger;
import kernitus.plugin.OldCombatMechanics.utilities.RegionTasks;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/** Disables usage of the off-hand. */
public class ModuleDisableOffHand extends OCMModule {

  private static final int OFFHAND_SLOT = 40;
  private final ModuleAttackCooldown attackCooldown;
  private final ModuleAttackRange attackRange;
  private final ModuleOldToolDamage toolDamage;
  private volatile Predicate<Material> allowed;
  private volatile String deniedMessage;

  public ModuleDisableOffHand(
      OCMMain plugin,
      ModuleAttackCooldown attackCooldown,
      ModuleAttackRange attackRange,
      ModuleOldToolDamage toolDamage) {
    super(plugin, "disable-offhand");
    this.attackCooldown = attackCooldown;
    this.attackRange = attackRange;
    this.toolDamage = toolDamage;
    readConfig();
  }

  @Override
  public void reload() {
    readConfig();
    if (needsListener()) RegionTasks.forEachPlayer(plugin, this::onModesetChange);
  }

  private void readConfig() {
    final BlockType blockType =
        module().getBoolean("whitelist") ? BlockType.WHITELIST : BlockType.BLACKLIST;
    final List<Material> materials = ConfigUtils.loadMaterialList(module(), "items");
    allowed = material -> blockType.isAllowed(materials, material);
    deniedMessage = module().getString("denied-message", "");
  }

  private void sendDeniedMessage(CommandSender sender) {
    if (!deniedMessage.trim().isEmpty()) Messenger.send(sender, deniedMessage);
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void onSwapHandItems(PlayerSwapHandItemsEvent e) {
    final Player player = e.getPlayer();
    if (isEnabled(player) && isItemBlocked(e.getOffHandItem())) {
      e.setCancelled(true);
      sendDeniedMessage(player);
    }
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void onInventoryClick(InventoryClickEvent e) {
    final HumanEntity player = e.getWhoClicked();
    if (!isEnabled(player)) return;
    final ClickType clickType = e.getClick();

    try {
      if (clickType == ClickType.SWAP_OFFHAND) {
        // The clicked stack enters the offhand; the cursor is unrelated to this swap.
        if (isItemBlocked(e.getCurrentItem())) {
          e.setResult(Event.Result.DENY);
          sendDeniedMessage(player);
        }
        return;
      }
    } catch (NoSuchFieldError ignored) {
    } // For versions below 1.16

    final Inventory clickedInventory = e.getClickedInventory();
    if (clickedInventory == null) return;
    final InventoryType inventoryType = clickedInventory.getType();
    // Source inventory must be PLAYER
    if (inventoryType != InventoryType.PLAYER) return;

    if (e.getInventory().getType() != InventoryType.CRAFTING) return;

    // Prevent shift-clicking a shield into the offhand item slot
    final ItemStack currentItem = e.getCurrentItem();
    if (currentItem != null
        && currentItem.getType() == Material.SHIELD
        && isItemBlocked(currentItem)
        && e.getSlot() != OFFHAND_SLOT
        && player.getInventory().getItemInOffHand().getType() == Material.AIR
        && e.isShiftClick()) {
      e.setResult(Event.Result.DENY);
      sendDeniedMessage(player);
    }

    if (e.getSlot() != OFFHAND_SLOT) return;

    final ItemStack incoming;
    if (clickType == ClickType.NUMBER_KEY) {
      incoming = clickedInventory.getItem(e.getHotbarButton());
    } else {
      final InventoryAction action = e.getAction();
      if (action != InventoryAction.PLACE_ALL
          && action != InventoryAction.PLACE_ONE
          && action != InventoryAction.PLACE_SOME
          && action != InventoryAction.SWAP_WITH_CURSOR)
        return; // Taking or dropping an item does not put the cursor into the offhand.
      incoming = e.getCursor();
    }
    if (isItemBlocked(incoming)) {
      e.setResult(Event.Result.DENY);
      sendDeniedMessage(player);
    }
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void onInventoryDrag(InventoryDragEvent e) {
    final HumanEntity player = e.getWhoClicked();
    if (!isEnabled(player)
        || e.getInventory().getType() != InventoryType.CRAFTING
        || !e.getInventorySlots().contains(OFFHAND_SLOT)) return;

    if (isItemBlocked(e.getOldCursor())) {
      e.setResult(Event.Result.DENY);
      sendDeniedMessage(player);
    }
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void onWorldChange(PlayerChangedWorldEvent e) {
    onModesetChange(e.getPlayer());
  }

  @EventHandler(priority = EventPriority.HIGHEST)
  public void onJoin(PlayerJoinEvent e) {
    onModesetChange(e.getPlayer());
  }

  @Override
  public void onModesetChange(Player player) {
    if (!isEnabled(player)) return;

    final PlayerInventory inventory = player.getInventory();
    final ItemStack offHandItem = inventory.getItemInOffHand();

    final ModuleSwordBlocking swordBlocking = ModuleSwordBlocking.getInstance();
    if (offHandItem != null
        && offHandItem.getType() == Material.SHIELD
        && swordBlocking != null
        && swordBlocking.reconcileStoredOffhand(
            player, this::isItemBlocked, item -> returnToInventory(player, item))) return;

    if (isItemBlocked(offHandItem)) {
      inventory.setItemInOffHand(new ItemStack(Material.AIR));
      returnToInventory(player, offHandItem);
    }
  }

  private void returnToInventory(Player player, ItemStack item) {
    final PlayerInventory inventory = player.getInventory();
    final Material previousHeldItem = inventory.getItemInMainHand().getType();
    final Map<Integer, ItemStack> leftovers = inventory.addItem(item);
    // Bukkit inserts items without a held-item event, including when it fills the selected slot.
    if (inventory.getItemInMainHand().getType() != previousHeldItem) {
      attackCooldown.onModesetChange(player);
      attackRange.applyToHeld(player);
      toolDamage.applyTooltip(player, inventory.getItemInMainHand());
    }
    for (ItemStack leftover : leftovers.values()) {
      player.getWorld().dropItemNaturally(player.getLocation(), leftover);
    }
    sendDeniedMessage(player);
  }

  private boolean isItemBlocked(ItemStack item) {
    if (item == null || item.getType() == Material.AIR) {
      return false;
    }

    return !allowed.test(item.getType());
  }

  private enum BlockType {
    WHITELIST(Collection::contains),
    BLACKLIST(not(Collection::contains));

    private final BiPredicate<Collection<Material>, Material> filter;

    BlockType(BiPredicate<Collection<Material>, Material> filter) {
      this.filter = filter;
    }

    /**
     * Checks whether the given material is allowed.
     *
     * @param list the list to use for checking
     * @param toCheck the material to check
     * @return true if the item is allowed, based on the list and the current mode
     */
    boolean isAllowed(Collection<Material> list, Material toCheck) {
      return filter.test(list, toCheck);
    }
  }

  private static <T, U> BiPredicate<T, U> not(BiPredicate<T, U> predicate) {
    return predicate.negate();
  }
}
