/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.module;

import java.util.List;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.utilities.CompatibilityCapabilities;
import kernitus.plugin.OldCombatMechanics.utilities.ConfigUtils;
import kernitus.plugin.OldCombatMechanics.utilities.Messenger;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.ItemStack;

/** Makes the specified materials uncraftable. */
public class ModuleDisableCrafting extends OCMModule {

  private final Listener crafterListener =
      CompatibilityCapabilities.isBukkitClassAvailable("org.bukkit.event.block.CrafterCraftEvent")
          ? new CrafterListener()
          : null;
  private volatile List<Material> denied;
  private volatile String message;

  public ModuleDisableCrafting(OCMMain plugin) {
    super(plugin, "disable-crafting");
    reload();
  }

  @Override
  public void reload() {
    denied = ConfigUtils.loadMaterialList(module(), "denied");
    message = module().getBoolean("showMessage") ? module().getString("message") : null;
  }

  @Override
  public void onListenerStateChanged(boolean enabled) {
    if (crafterListener == null) return;
    if (enabled) Bukkit.getPluginManager().registerEvents(crafterListener, plugin);
    else HandlerList.unregisterAll(crafterListener);
  }

  @EventHandler(priority = EventPriority.HIGHEST)
  public void onPrepareItemCraft(PrepareItemCraftEvent e) {
    final List<HumanEntity> viewers = e.getViewers();
    if (viewers.size() == 0) return;

    if (!isEnabled(viewers.get(0))) return;

    final CraftingInventory inv = e.getInventory();
    final ItemStack result = inv.getResult();

    if (result != null && denied.contains(result.getType())) {
      inv.setResult(null);
      if (message != null) viewers.forEach(viewer -> Messenger.send(viewer, message));
    }
  }

  private final class CrafterListener implements Listener {
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCrafterCraft(CrafterCraftEvent event) {
      if (denied.contains(event.getResult().getType()) && isEnabled(event.getBlock().getWorld())) {
        event.setCancelled(true);
      }
    }
  }
}
