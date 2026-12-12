/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.utilities.damage;

import com.cryptomorin.xseries.XEnchantment;
import java.util.Map;
import kernitus.plugin.OldCombatMechanics.utilities.reflection.SpigotFunctionChooser;
import org.bukkit.Tag;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Horse;
import org.bukkit.inventory.ItemStack;

public class MobDamage {

  private static final Enchantment SMITE = XEnchantment.SMITE.getEnchant();
  private static final Enchantment BANE_OF_ARTHROPODS =
      XEnchantment.BANE_OF_ARTHROPODS.getEnchant();
  private static final SpigotFunctionChooser<EntityType, Entity, Boolean> SMITE_TARGET =
      SpigotFunctionChooser.apiCompatCall(
          (entity, unused) -> ModernTags.smite(entity),
          (entity, victim) ->
              legacyEnchantment(entity) == SMITE
                  || (entity == EntityType.HORSE
                      && victim instanceof Horse
                      && isUndeadHorse((Horse) victim)));
  private static final SpigotFunctionChooser<EntityType, Object, Boolean> BANE_TARGET =
      SpigotFunctionChooser.apiCompatCall(
          (entity, unused) -> ModernTags.bane(entity),
          (entity, unused) -> legacyEnchantment(entity) == BANE_OF_ARTHROPODS);

  private static final class ModernTags {
    // Tag.isTagged uses Keyed, which the JVM would try to verify before the chooser runs.
    private static boolean smite(EntityType entity) {
      return Tag.ENTITY_TYPES_SENSITIVE_TO_SMITE.isTagged(entity);
    }

    private static boolean bane(EntityType entity) {
      return Tag.ENTITY_TYPES_SENSITIVE_TO_BANE_OF_ARTHROPODS.isTagged(entity);
    }
  }

  private static Enchantment legacyEnchantment(EntityType entity) {
    switch (entity.name()) {
      case "SKELETON":
      case "ZOMBIE":
      case "WITHER":
      case "WITHER_SKELETON":
      case "PIG_ZOMBIE":
      case "ZOMBIFIED_PIGLIN":
      case "SKELETON_HORSE":
      case "STRAY":
      case "HUSK":
      case "PHANTOM":
      case "DROWNED":
      case "ZOGLIN":
      case "ZOMBIE_HORSE":
      case "ZOMBIE_VILLAGER":
        return SMITE;
      case "SPIDER":
      case "CAVE_SPIDER":
      case "BEE":
      case "SILVERFISH":
      case "ENDERMITE":
        return BANE_OF_ARTHROPODS;
      default:
        return null;
    }
  }

  @SuppressWarnings("removal")
  private static boolean isUndeadHorse(Horse horse) {
    // Legacy Paper shares the HORSE type across ordinary and undead variants.
    final Horse.Variant variant = horse.getVariant();
    return variant == Horse.Variant.SKELETON_HORSE || variant == Horse.Variant.UNDEAD_HORSE;
  }

  /**
   * Gets damage due to Smite and Bane of Arthropods enchantments, when applicable
   *
   * @param entity The type of entity that was attacked
   * @param item The enchanted weapon used in the attack
   * @return The damage due to the enchantments
   */
  public static double getEntityEnchantmentsDamage(EntityType entity, ItemStack item) {
    return getEntityEnchantmentsDamage(entity, null, item.getEnchantments());
  }

  static double getEntityEnchantmentsDamage(Entity victim, Map<Enchantment, Integer> enchantments) {
    return getEntityEnchantmentsDamage(victim.getType(), victim, enchantments);
  }

  private static double getEntityEnchantmentsDamage(
      EntityType entity, Entity victim, Map<Enchantment, Integer> enchantments) {
    if (entity == EntityType.UNKNOWN) return 0;
    final int smite = enchantments.getOrDefault(SMITE, 0);
    final int bane = enchantments.getOrDefault(BANE_OF_ARTHROPODS, 0);
    final int smiteLevel = smite > 0 && SMITE_TARGET.apply(entity, victim) ? smite : 0;
    final int baneLevel = bane > 0 && BANE_TARGET.apply(entity, null) ? bane : 0;
    return 2.5 * ((double) smiteLevel + baneLevel);
  }
}
