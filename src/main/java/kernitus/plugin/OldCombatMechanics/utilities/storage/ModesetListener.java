/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package kernitus.plugin.OldCombatMechanics.utilities.storage;

import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.ModuleLoader;
import kernitus.plugin.OldCombatMechanics.api.PlayerModesetChangeEvent;
import kernitus.plugin.OldCombatMechanics.module.OCMModule;
import kernitus.plugin.OldCombatMechanics.utilities.Config;
import kernitus.plugin.OldCombatMechanics.utilities.Messenger;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.world.WorldUnloadEvent;

import java.util.Set;
import java.util.UUID;

/**
 * Listens to players changing world / spawning etc.
 * and updates modeset accordingly
 */
public class ModesetListener extends OCMModule {

    public ModesetListener(OCMMain plugin) {
        super(plugin, "modeset-listener");
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlayerChangedWorld(PlayerChangedWorldEvent event) {
        final Player player = event.getPlayer();
        final UUID playerId = player.getUniqueId();
        final PlayerData playerData = PlayerStorage.getPlayerData(playerId);
        final String modesetFromName = playerData.getModesetForWorld(event.getFrom().getUID());
        updateModeset(player, player.getWorld(), modesetFromName, PlayerModesetChangeEvent.Reason.WORLD_CHANGE);
    }

    private static void updateModeset(
            Player player,
            World world,
            String modesetFromName,
            PlayerModesetChangeEvent.Reason reason
    ) {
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

                Bukkit.getPluginManager().callEvent(new PlayerModesetChangeEvent(
                        player,
                        world,
                        originalModeset,
                        null,
                        reason
                ));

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

            Messenger.send(player,
                    Config.getConfig().getString("mode-messages.mode-set",
                            "&4ERROR: &rmode-messages.mode-set string missing"),
                    modesetName
            );

            Bukkit.getPluginManager().callEvent(new PlayerModesetChangeEvent(
                    player,
                    world,
                    originalModeset,
                    modesetName,
                    reason
            ));

            // Re-apply things like attack speed and collision team
            ModuleLoader.notifyPlayerStateChanged(player);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlayerJoin(PlayerJoinEvent event) {
        final Player player = event.getPlayer();
        updateModeset(player, player.getWorld(), null, PlayerModesetChangeEvent.Reason.JOIN);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        final Player player = event.getPlayer();
        if (PlayerModuleOverrides.clearAll(player) && plugin.isEnabled()) ModuleLoader.toggleModules();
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
