/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.module;

import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.utilities.damage.DamageUtils;
import kernitus.plugin.OldCombatMechanics.utilities.damage.OCMEntityDamageByEntityEvent;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.EventHandler;

public class ModuleOldCriticalHits extends OCMModule {

  private volatile boolean allowSprinting;
  private volatile double multiplier;

  public ModuleOldCriticalHits(OCMMain plugin) {
    super(plugin, "old-critical-hits");
    reload();
  }

  @Override
  public void reload() {
    final ConfigurationSection settings = module();
    allowSprinting =
        settings.getBoolean("allow-sprinting", settings.getBoolean("allowSprinting", true));
    multiplier = settings.getDouble("multiplier", 1.5);
  }

  @EventHandler
  public void onOCMDamage(OCMEntityDamageByEntityEvent e) {
    if (!e.isPrimaryMeleeAttack()) return;
    if (!isEnabled(e.getDamager(), e.getDamagee())) return;

    boolean isCritical = e.was1_8Crit();
    if (!isCritical && e.getDamager() instanceof HumanEntity) {
      isCritical = DamageUtils.isCriticalHit1_8((HumanEntity) e.getDamager());
    }

    // In 1.9, a critical hit requires the player not to be sprinting
    if (isCritical && (allowSprinting || !e.wasSprinting())) e.setCriticalMultiplier(multiplier);
  }
}
