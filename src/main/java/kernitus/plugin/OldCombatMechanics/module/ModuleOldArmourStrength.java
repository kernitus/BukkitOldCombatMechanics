/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.module;

import java.util.EnumMap;
import java.util.Map;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.utilities.Config;
import kernitus.plugin.OldCombatMechanics.utilities.damage.DefenceUtils;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityDamageEvent;

/**
 * Reverts the armour strength changes to 1.8 calculations, including enchantments. Also
 * recalculates resistance and absorption accordingly.
 *
 * <p>It is based on <a
 * href="https://minecraft.gamepedia.com/index.php?title=Armor&oldid=909187">this revision</a> of
 * the minecraft wiki.
 */
public class ModuleOldArmourStrength extends OCMModule {
  // Defence order is armour defence points -> resistance -> armour enchants -> absorption

  @SuppressWarnings("deprecation")
  private static final EntityDamageEvent.DamageModifier[] MODIFIERS =
      EntityDamageEvent.DamageModifier.values();

  private volatile boolean randomness;

  public ModuleOldArmourStrength(OCMMain plugin) {
    super(plugin, "old-armour-strength");
    reload();
  }

  @Override
  public void reload() {
    randomness = module().getBoolean("randomness");
  }

  @SuppressWarnings("deprecation")
  @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
  public void onEntityDamage(EntityDamageEvent e) {
    // 1.8 NMS: Damage = (damage after blocking * (25 - total armour strength)) / 25
    if (!(e.getEntity() instanceof LivingEntity)) return;

    final LivingEntity damagedEntity = (LivingEntity) e.getEntity();

    // Armour strength is defensive, so direct attacks and environmental damage are gated by the
    // damaged entity.
    if (!isEnabled(damagedEntity)) return;

    final Map<EntityDamageEvent.DamageModifier, Double> damageModifiers =
        new EnumMap<>(EntityDamageEvent.DamageModifier.class);
    for (EntityDamageEvent.DamageModifier modifier : MODIFIERS) {
      if (e.isApplicable(modifier)) damageModifiers.put(modifier, e.getDamage(modifier));
    }

    DefenceUtils.calculateDefenceDamageReduction(damagedEntity, damageModifiers, e, randomness);

    // Set the modifiers back to the event
    damageModifiers.forEach(e::setDamage);

    if (Config.debugEnabled()) {
      debug("BASE: " + damageModifiers.get(EntityDamageEvent.DamageModifier.BASE));
      debug("BLOCKING: " + damageModifiers.get(EntityDamageEvent.DamageModifier.BLOCKING));
      debug("ARMOUR: " + damageModifiers.get(EntityDamageEvent.DamageModifier.ARMOR));
      debug("RESISTANCE: " + damageModifiers.get(EntityDamageEvent.DamageModifier.RESISTANCE));
      debug("ARMOUR ENCHS: " + damageModifiers.get(EntityDamageEvent.DamageModifier.MAGIC));
      debug("ABSORPTION: " + damageModifiers.get(EntityDamageEvent.DamageModifier.ABSORPTION));
      debug("Final damage after defence calc: " + e.getFinalDamage());
    }
  }
}
