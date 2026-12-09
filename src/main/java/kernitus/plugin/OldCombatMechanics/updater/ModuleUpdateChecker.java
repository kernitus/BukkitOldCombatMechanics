/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.updater;

import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.UpdateChecker;
import kernitus.plugin.OldCombatMechanics.module.OCMModule;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.player.PlayerJoinEvent;

import java.util.function.Supplier;

public class ModuleUpdateChecker extends OCMModule {
    private final Supplier<UpdateChecker> updater;

    public ModuleUpdateChecker(OCMMain plugin) {
        this(plugin, () -> new UpdateChecker(plugin));
    }

    public ModuleUpdateChecker(OCMMain plugin, Supplier<UpdateChecker> updater) {
        super(plugin, "update-checker");
        this.updater = updater;
    }

    @EventHandler
    public void onPlayerLogin(PlayerJoinEvent e) {
        final Player player = e.getPlayer();
        if (isEnabled(player) && player.hasPermission(UpdateChecker.NOTIFY_PERMISSION)) {
            final UpdateChecker checker = updater.get();
            Bukkit.getScheduler().runTaskLaterAsynchronously(plugin,
                    () -> checker.performUpdate(player), 20L);
        }
    }
}
