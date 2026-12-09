/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.utilities;

import com.cryptomorin.xseries.XAttribute;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.WorldBorder;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

/** Runtime API capability checks shared by compatibility-sensitive call sites. */
public final class CompatibilityCapabilities {
  private static final Method PLAYER_ATTACK_METHOD =
      findMethod(Player.class, "attack", Entity.class);
  private static final Method YAML_PARSE_COMMENTS_METHOD = findYamlParseCommentsMethod();
  private static volatile boolean blockIsPassableAvailable = true;
  private static volatile boolean borderIsInsideAvailable = true;

  private CompatibilityCapabilities() {}

  public static boolean isBlockPassable(Block block) {
    if (!blockIsPassableAvailable) {
      return legacyBlockPassable(block);
    }

    try {
      // Chorus-fruit safe-location checks may call passability several times per teleport attempt;
      // direct calls with a cached linkage fallback avoid repeated reflective invocation on
      // supported runtimes.
      return block.isPassable();
    } catch (IncompatibleClassChangeError ignored) {
      blockIsPassableAvailable = false;
      return legacyBlockPassable(block);
    }
  }

  private static boolean legacyBlockPassable(Block block) {
    return !block.getType().isSolid();
  }

  public static boolean isInsideWorldBorder(Location location) {
    final WorldBorder border = location.getWorld().getWorldBorder();
    if (borderIsInsideAvailable) {
      try {
        return border.isInside(location);
      } catch (NoSuchMethodError absent) {
        borderIsInsideAvailable = false;
      }
    }
    // Older servers consider a block inside if it overlaps the border on both horizontal axes.
    final Location centre = border.getCenter();
    final double radius = border.getSize() / 2.0;
    final int x = location.getBlockX();
    final int z = location.getBlockZ();
    return x + 1.0 > centre.getX() - radius
        && x < centre.getX() + radius
        && z + 1.0 > centre.getZ() - radius
        && z < centre.getZ() + radius;
  }

  public static boolean canPreserveYamlComments() {
    return YAML_PARSE_COMMENTS_METHOD != null;
  }

  public static boolean isMaterialAvailable(String materialName) {
    return Material.matchMaterial(materialName) != null;
  }

  public static boolean isBukkitClassAvailable(String className) {
    try {
      Class.forName(className, false, CompatibilityCapabilities.class.getClassLoader());
      return true;
    } catch (ClassNotFoundException | LinkageError ignored) {
      return false;
    }
  }

  public static boolean isPlayerAttackApiAvailable(Class<?> playerClass) {
    return PLAYER_ATTACK_METHOD != null && findMethod(playerClass, "attack", Entity.class) != null;
  }

  public static boolean isKnockbackResistanceAvailable() {
    final Attribute knockbackResistanceAttribute = XAttribute.KNOCKBACK_RESISTANCE.get();
    return isMaterialAvailable("NETHERITE_BOOTS") && knockbackResistanceAttribute != null;
  }

  public static YamlConfiguration newCommentPreservingYaml() {
    final YamlConfiguration configuration = new YamlConfiguration();
    if (YAML_PARSE_COMMENTS_METHOD != null) {
      try {
        YAML_PARSE_COMMENTS_METHOD.invoke(configuration.options(), true);
      } catch (IllegalAccessException | InvocationTargetException e) {
        throw new IllegalStateException("Could not enable parsing YAML comments", e);
      }
    }
    return configuration;
  }

  private static Method findMethod(Class<?> clazz, String name) {
    try {
      return clazz.getMethod(name);
    } catch (NoSuchMethodException ignored) {
      return null;
    }
  }

  private static Method findMethod(Class<?> clazz, String name, Class<?>... parameterTypes) {
    try {
      return clazz.getMethod(name, parameterTypes);
    } catch (NoSuchMethodException ignored) {
      return null;
    }
  }

  private static Method findYamlParseCommentsMethod() {
    final Method method = findMethod(YamlConfiguration.class, "options");
    if (method == null) {
      return null;
    }
    try {
      return method.getReturnType().getMethod("parseComments", boolean.class);
    } catch (NoSuchMethodException ignored) {
      return null;
    }
  }
}
