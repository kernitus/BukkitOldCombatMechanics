/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.module;

import java.util.Locale;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.utilities.damage.CombatDamageProvenance;
import org.bukkit.entity.EntityType;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;

/** Adds knockback to eggs, snowballs and ender pearls. */
public class ModuleProjectileKnockback extends OCMModule {

  public ModuleProjectileKnockback(OCMMain plugin) {
    super(plugin, "projectile-knockback");
  }

  @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
  public void onEntityHit(EntityDamageByEntityEvent e) {
    if (!isEnabled(e.getDamager(), e.getEntity())) return;

    final EntityType type = e.getDamager().getType();

    switch (type) {
      case SNOWBALL:
      case EGG:
      case ENDER_PEARL:
        if (e.getDamage() == 0.0) { // So we don't override enderpearl fall damage
          final double damage =
              module().getDouble("damage." + type.toString().toLowerCase(Locale.ROOT));
          e.setDamage(damage);
          if (damage == 0.0001) CombatDamageProvenance.markChip(e);
          if (e.isApplicable(EntityDamageEvent.DamageModifier.ABSORPTION))
            e.setDamage(EntityDamageEvent.DamageModifier.ABSORPTION, 0);
        }
    }
  }
}
