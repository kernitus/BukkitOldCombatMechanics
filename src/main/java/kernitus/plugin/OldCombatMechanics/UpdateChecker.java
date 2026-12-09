/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics;

import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import kernitus.plugin.OldCombatMechanics.updater.SpigetUpdateChecker;
import kernitus.plugin.OldCombatMechanics.utilities.CompatibilityCapabilities;
import kernitus.plugin.OldCombatMechanics.utilities.Config;
import kernitus.plugin.OldCombatMechanics.utilities.Messenger;
import kernitus.plugin.OldCombatMechanics.utilities.RegionTasks;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;

public class UpdateChecker {
  public static final String NOTIFY_PERMISSION = "oldcombatmechanics.notify";

  private final SpigetUpdateChecker updater;
  private final boolean autoDownload;
  private final OCMMain plugin;

  public UpdateChecker(OCMMain plugin) {
    this(plugin, new SpigetUpdateChecker());
  }

  public UpdateChecker(OCMMain plugin, SpigetUpdateChecker updater) {
    this.updater = updater;
    this.plugin = plugin;
    // An empty server update path disables staging. Upgrades must also preserve the plugin config.
    autoDownload =
        !plugin.getServer().getUpdateFolder().isEmpty()
            && Config.moduleSettingEnabled("update-checker", "auto-update")
            && (CompatibilityCapabilities.canPreserveYamlComments()
                || Config.getConfig().getBoolean("force-below-1-18-1-config-upgrade", false));
  }

  public void performUpdate() {
    performUpdate(null);
  }

  public void performUpdate(@Nullable Player player) {
    final List<String> messages = checkForUpdate();
    if (player == null) {
      messages.forEach(Messenger::info);
    } else if (!messages.isEmpty() && plugin.isEnabled()) {
      RegionTasks.later(
          plugin,
          player,
          () -> {
            if (player.isOnline() && player.hasPermission(NOTIFY_PERMISSION)) {
              messages.forEach(player::sendMessage);
            }
          },
          1L);
    }
  }

  private List<String> checkForUpdate() {
    final List<String> messages = new ArrayList<>();
    if (updater.isUpdateAvailable()) {
      messages.add(
          ChatColor.BLUE
              + "An update for OldCombatMechanics to version "
              + updater.getLatestVersion()
              + " is available!");
      if (!autoDownload) {
        messages.add(
            ChatColor.BLUE
                + "Click here to download it: "
                + ChatColor.GRAY
                + updater.getUpdateURL());
      } else {
        messages.add(
            ChatColor.BLUE + "Downloading update: " + ChatColor.GRAY + updater.getUpdateURL());
        if (updater.downloadLatestVersion(
            plugin.getServer().getUpdateFolderFile(), plugin.getFile().getName())) {
          messages.add(
              ChatColor.GREEN
                  + "Update downloaded. Restart or reload server to enable new version.");
        } else {
          messages.add(
              ChatColor.RED
                  + "Error occurred while downloading update! Check console for more details");
        }
      }
    }

    return messages;
  }
}
