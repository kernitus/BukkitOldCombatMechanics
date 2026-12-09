/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package kernitus.plugin.OldCombatMechanics.utilities.storage;

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import kernitus.plugin.OldCombatMechanics.ModuleLoader;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.api.PlayerModesetChangeEvent;
import kernitus.plugin.OldCombatMechanics.module.OCMModule;
import kernitus.plugin.OldCombatMechanics.utilities.Config;
import kernitus.plugin.OldCombatMechanics.utilities.Messenger;
import kernitus.plugin.OldCombatMechanics.utilities.RegionTasks;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventException;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.plugin.RegisteredListener;
import org.jetbrains.annotations.Nullable;

/** Listens to players changing world / spawning etc. and updates modeset accordingly */
public class ModesetListener extends OCMModule {

  private static final Map<UUID, World> playerWorlds = new ConcurrentHashMap<>();

  public ModesetListener(OCMMain plugin) {
    super(plugin, "modeset-listener");
    plugin.addDisableListener(playerWorlds::clear);
    if (RegionTasks.isFolia()) {
      Bukkit.getPluginManager().registerEvents(new FoliaWorldListener(), plugin);
    }
  }

  /** The player's world for packet listeners and other callers outside an owning region. */
  public static @Nullable World worldOf(Player player) {
    if (RegionTasks.owns(player)) return player.getWorld();
    return playerWorlds.get(player.getUniqueId());
  }

  private final class FoliaWorldListener implements Listener {
    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityAdded(EntityAddToWorldEvent event) {
      if (!(event.getEntity() instanceof Player)) return;
      final Player player = (Player) event.getEntity();
      final World tracked = playerWorlds.get(player.getUniqueId());
      if (tracked == null || tracked.equals(event.getWorld())) return;

      // Folia may insert a player in the destination without dispatching a world-change event.
      // Give a native event a chance to update the snapshot, then reconcile only OCM's listeners.
      RegionTasks.later(plugin, player, () -> reconcileWorld(player), 1L);
    }

    private void reconcileWorld(Player player) {
      final World previous = playerWorlds.get(player.getUniqueId());
      if (previous == null || previous.equals(player.getWorld())) return;

      final PlayerChangedWorldEvent change = new PlayerChangedWorldEvent(player, previous);
      for (RegisteredListener listener :
          PlayerChangedWorldEvent.getHandlerList().getRegisteredListeners()) {
        if (listener.getPlugin() != plugin) continue;
        try {
          listener.callEvent(change);
        } catch (EventException failure) {
          plugin.getLogger().log(Level.SEVERE, "Could not reconcile a Folia world change", failure);
        }
      }
    }
  }

  @EventHandler(priority = EventPriority.LOWEST)
  public void onPlayerChangedWorld(PlayerChangedWorldEvent event) {
    final Player player = event.getPlayer();
    final UUID playerId = player.getUniqueId();
    if (RegionTasks.isFolia()) playerWorlds.put(playerId, player.getWorld());
    final PlayerData playerData = PlayerStorage.getPlayerData(playerId);
    final String modesetFromName = playerData.getModesetForWorld(event.getFrom().getUID());
    updateModeset(
        player, player.getWorld(), modesetFromName, PlayerModesetChangeEvent.Reason.WORLD_CHANGE);
  }

  private static void updateModeset(
      Player player, World world, String modesetFromName, PlayerModesetChangeEvent.Reason reason) {
    final UUID worldId = world.getUID();
    final UUID playerId = player.getUniqueId();
    final PlayerData playerData = PlayerStorage.getPlayerData(playerId);
    final String originalModeset = playerData.getModesetForWorld(worldId);
    String modesetName = playerData.getModesetForWorld(worldId);

    // Get modesets allowed in the target world for this player
    Set<String> allowedModesets = Config.getAllowedModesets(player);

    // If they don't have a modeset in the target world yet, or the stored one is not allowed there
    if (modesetName == null || !allowedModesets.contains(modesetName)) {
      // Try to use modeset of world they are coming from
      if (modesetFromName != null && allowedModesets.contains(modesetFromName))
        modesetName = modesetFromName;
      else // Otherwise, if the from modeset is not allowed, use default for the target world
      modesetName = allowedModesets.stream().findFirst().orElse(null);
    }

    if (modesetName == null) {
      if (originalModeset != null) {
        playerData.clearModesetForWorld(worldId);
        PlayerStorage.setPlayerData(playerId, playerData);
        PlayerStorage.scheduleSave();

        Bukkit.getPluginManager()
            .callEvent(new PlayerModesetChangeEvent(player, world, originalModeset, null, reason));

        // Re-apply things like attack speed and collision team
        ModuleLoader.notifyPlayerStateChanged(player);
      }
      return;
    }

    // If the modeset changed, set and save
    if (originalModeset == null || !originalModeset.equals(modesetName)) {
      playerData.setModesetForWorld(worldId, modesetName);
      PlayerStorage.setPlayerData(playerId, playerData);
      PlayerStorage.scheduleSave();

      Messenger.send(
          player,
          Config.getConfig()
              .getString(
                  "mode-messages.mode-set", "&4ERROR: &rmode-messages.mode-set string missing"),
          modesetName);

      Bukkit.getPluginManager()
          .callEvent(
              new PlayerModesetChangeEvent(player, world, originalModeset, modesetName, reason));

      // Re-apply things like attack speed and collision team
      ModuleLoader.notifyPlayerStateChanged(player);
    }
  }

  @EventHandler(priority = EventPriority.LOWEST)
  public void onPlayerJoin(PlayerJoinEvent event) {
    final Player player = event.getPlayer();
    final World world = player.getWorld();
    if (RegionTasks.isFolia()) playerWorlds.put(player.getUniqueId(), world);
    updateModeset(player, world, null, PlayerModesetChangeEvent.Reason.JOIN);
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onPlayerQuit(PlayerQuitEvent event) {
    final Player player = event.getPlayer();
    if (RegionTasks.isFolia()) playerWorlds.remove(player.getUniqueId());
    if (PlayerModuleOverrides.clearAll(player.getUniqueId()) && plugin.isEnabled())
      ModuleLoader.toggleModules();
  }

  @EventHandler(ignoreCancelled = false)
  public void onWorldLoad(WorldLoadEvent event) {
    final World world = event.getWorld();
    Config.addWorld(world);
    Messenger.info("Loaded configured world " + world.getName());
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onWorldUnload(WorldUnloadEvent event) {
    final World world = event.getWorld();
    Config.removeWorld(world);
    Messenger.info("Unloaded configured world " + world.getName());
  }
}
