/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.utilities;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.stream.Collectors;
import javax.annotation.Nullable;
import kernitus.plugin.OldCombatMechanics.ModuleLoader;
import kernitus.plugin.OldCombatMechanics.OCMConfigHandler;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.module.OCMModule;
import kernitus.plugin.OldCombatMechanics.utilities.damage.WeaponDamages;
import kernitus.plugin.OldCombatMechanics.utilities.storage.ModesetListener;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

public class Config {

  private static final String DEFAULT_WORLD_KEY = "__default__";
  private static final String MODESET_PERMISSION_PREFIX = "oldcombatmechanics.modeset.";
  private static OCMMain plugin;
  private static OCMConfigHandler configHandler;
  private static volatile Settings active;
  private static final Set<String> optionalModules =
      Collections.unmodifiableSet(
          new HashSet<>(Arrays.asList("disable-attack-sounds", "disable-sword-sweep-particles")));
  private static final Set<String> internalModules =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
                  "modeset-listener", "attack-cooldown-tracker", "entity-damage-listener")));

  public static void initialise(OCMMain plugin, OCMConfigHandler configHandler) {
    Config.plugin = plugin;
    Config.configHandler = configHandler;
    active = null;
    active =
        new Settings(
            plugin.getConfig(),
            Collections.emptyMap(),
            Collections.emptySet(),
            Collections.emptySet(),
            new ConcurrentHashMap<>());
  }

  /** The current config, once the plugin has begun loading its modules. */
  public static @Nullable FileConfiguration getActiveConfig() {
    final Settings settings = active;
    return settings == null ? null : settings.config;
  }

  public static synchronized void reload() {
    final Settings settings = configHandler.loadConfig(Config::readSettings);
    active = settings;
    final FileConfiguration config = settings.config;

    Messenger.reloadConfig(config.getBoolean("debug.enabled"), config.getString("message-prefix"));
    WeaponDamages.initialise(plugin);

    // Dynamically registers / unregisters all event listeners for optimal performance!
    ModuleLoader.toggleModules();

    // On Paper, reconcile stored selections before reload hooks apply player state.
    if (!RegionTasks.isFolia()) ModesetListener.reconcileReloadedWorlds(plugin);

    ModuleLoader.getModules()
        .forEach(
            module -> {
              try {
                module.reload();
              } catch (Exception e) {
                plugin
                    .getLogger()
                    .log(Level.WARNING, "Error reloading module '" + module.toString() + "'", e);
              }
            });

    // Folia may run player and chunk refreshes in a different order. Reapply the affected
    // player's state from the owning region after all module settings have been read.
    if (RegionTasks.isFolia()) ModesetListener.reconcileReloadedWorlds(plugin);
  }

  private static Settings readSettings(FileConfiguration config) {
    final Map<String, Set<String>> modesets = new LinkedHashMap<>();
    final Set<String> alwaysEnabledModules = new HashSet<>();
    final Set<String> disabledModules = new HashSet<>();

    final Set<String> moduleNames =
        ModuleLoader.getModules().stream()
            .map(OCMModule::getConfigName)
            .map(Config::normaliseModuleName)
            .collect(Collectors.toSet());
    final Set<String> knownModuleNames = new HashSet<>(moduleNames);
    knownModuleNames.addAll(optionalModules);
    final Set<String> configurableModuleNames = new HashSet<>(knownModuleNames);
    configurableModuleNames.removeAll(internalModules);
    final ConfigurationSection modesetsSection = config.getConfigurationSection("modesets");
    if (modesetsSection == null) {
      throw new IllegalStateException(
          "Missing 'modesets' section in config. Every module must be assigned to a modeset, always_enabled_modules, or disabled_modules.");
    }

    final List<String> errors = new ArrayList<>();

    // A set to keep track of all the modules that are already in a modeset
    final Set<String> modulesInModesets = new HashSet<>();

    for (String moduleName : readModuleList(config, "always_enabled_modules")) {
      if (internalModules.contains(moduleName)) {
        errors.add("Internal module should not be configured: " + moduleName);
        continue;
      }
      if (!configurableModuleNames.contains(moduleName)) {
        Messenger.warn("Unknown module in always_enabled_modules: %s", moduleName);
        continue;
      }
      alwaysEnabledModules.add(moduleName);
    }

    for (String moduleName : readModuleList(config, "disabled_modules")) {
      if (internalModules.contains(moduleName)) {
        errors.add("Internal module should not be configured: " + moduleName);
        continue;
      }
      if (!configurableModuleNames.contains(moduleName)) {
        Messenger.warn("Unknown module in disabled_modules: %s", moduleName);
        continue;
      }
      disabledModules.add(moduleName);
    }

    for (String moduleName : alwaysEnabledModules) {
      if (disabledModules.contains(moduleName)) {
        errors.add(
            "Module listed in both always_enabled_modules and disabled_modules: " + moduleName);
      }
    }

    final Map<String, String> originalNames = new HashMap<>();
    for (String key : modesetsSection.getKeys(false)) {
      final String modesetName = normaliseModesetName(key);
      final String previous = originalNames.putIfAbsent(modesetName, key);
      if (previous != null) {
        errors.add("Duplicate modeset names: '" + previous + "' and '" + key + "'");
      }
      final Set<String> moduleSet = new HashSet<>();
      for (String moduleName :
          readModuleList(config, modesetsSection.getCurrentPath() + "." + key)) {
        if (internalModules.contains(moduleName)) {
          errors.add("Internal module should not be configured: " + moduleName);
          continue;
        }
        if (!configurableModuleNames.contains(moduleName)) {
          Messenger.warn("Unknown module in modeset '%s': %s", key, moduleName);
          continue;
        }
        if (disabledModules.contains(moduleName)) {
          errors.add("Module listed in disabled_modules and modeset '" + key + "': " + moduleName);
          continue;
        }
        if (alwaysEnabledModules.contains(moduleName)) {
          errors.add(
              "Module listed in always_enabled_modules and modeset '" + key + "': " + moduleName);
          continue;
        }
        moduleSet.add(moduleName);
      }

      // Add the current modeset and its modules to the map
      modesets.put(modesetName, Collections.unmodifiableSet(moduleSet));

      // Add all modules in the current modeset to the tracking set
      modulesInModesets.addAll(moduleSet);
    }

    for (String moduleName : configurableModuleNames) {
      if (disabledModules.contains(moduleName)) {
        continue;
      }
      if (alwaysEnabledModules.contains(moduleName)) {
        continue;
      }
      if (modulesInModesets.contains(moduleName)) {
        continue;
      }
      errors.add("Module not assigned to any list: " + moduleName);
    }

    if (!errors.isEmpty()) {
      final String message =
          "Invalid module assignment configuration:\n - "
              + String.join("\n - ", errors)
              + "\nEvery module must appear in exactly one of always_enabled_modules, disabled_modules, or modesets.";
      throw new IllegalStateException(message);
    }

    alwaysEnabledModules.addAll(internalModules);
    for (String path :
        Arrays.asList(
            "old-tool-damage.damages",
            "old-golden-apples.golden-apple-effects",
            "old-golden-apples.enchanted-golden-apple-effects",
            "old-potion-effects.potion-durations.drinkable",
            "old-potion-effects.potion-durations.splash")) {
      if (!config.isConfigurationSection(path)) {
        throw new IllegalStateException("Expected a mapping in " + path);
      }
    }

    return new Settings(
        config,
        Collections.unmodifiableMap(modesets),
        alwaysEnabledModules,
        disabledModules,
        readWorlds(config, modesets.keySet()));
  }

  public static Set<String> readModuleList(ConfigurationSection config, String path) {
    final Set<String> modules = new LinkedHashSet<>();
    if (!config.contains(path)) return modules;
    requireNameList(config, path, path);
    for (String entry : config.getStringList(path)) {
      final String name = normaliseModuleName(entry);
      if (!modules.add(name)) {
        throw new IllegalStateException(
            "Invalid module assignment configuration: duplicate " + name + " in " + path);
      }
    }
    return modules;
  }

  private static void requireNameList(ConfigurationSection section, String key, String path) {
    final Object value = section.get(key);
    if (!(value instanceof List)
        || !((List<?>) value).stream().allMatch(String.class::isInstance)) {
      throw new IllegalStateException("Expected a list of names in " + path);
    }
  }

  private static Map<UUID, Set<String>> readWorlds(FileConfiguration config, Set<String> names) {
    final Map<UUID, Set<String>> worlds = new ConcurrentHashMap<>();
    final ConfigurationSection worldsSection = config.getConfigurationSection("worlds");
    if (worldsSection == null) {
      if (config.isSet("worlds")) throw new IllegalStateException("Expected a mapping in worlds");
      return worlds;
    }

    for (String worldName : worldsSection.getKeys(false)) {
      if (!worldsSection.isSet(worldName)) continue;
      requireNameList(worldsSection, worldName, "worlds." + worldName);
      if (DEFAULT_WORLD_KEY.equals(worldName)) continue;
      final World world = Bukkit.getWorld(worldName);
      if (world == null) {
        Messenger.warn(
            "Configured world %s not found. Its settings will apply when it loads.", worldName);
        continue;
      }
      addWorld(world, worldsSection, worlds, names);
    }

    if (worldsSection.isSet(DEFAULT_WORLD_KEY)) {
      for (World world : Bukkit.getWorlds()) {
        if (!worldsSection.isSet(world.getName())) {
          addWorld(world, worldsSection, worlds, names);
        }
      }
    }
    return worlds;
  }

  public static void addWorld(World world) {
    final Settings settings = active;
    addWorld(
        world,
        settings.config.getConfigurationSection("worlds"),
        settings.worlds,
        settings.modesetNames);
  }

  private static void addWorld(
      World world,
      ConfigurationSection worldsSection,
      Map<UUID, Set<String>> worlds,
      Set<String> names) {
    if (worldsSection == null) return;

    final String worldKey =
        worldsSection.isSet(world.getName()) ? world.getName() : DEFAULT_WORLD_KEY;
    if (!worldsSection.isSet(worldKey)) return;

    final Set<String> allowed = new LinkedHashSet<>();
    for (String modesetName : worldsSection.getStringList(worldKey)) {
      allowed.add(normaliseModesetName(modesetName));
    }
    // An explicitly empty list is unrestricted. A list of only stale names allows no modesets.
    if (allowed.isEmpty()) {
      worlds.remove(world.getUID());
      return;
    }
    allowed.retainAll(names);
    worlds.put(world.getUID(), Collections.unmodifiableSet(allowed));
  }

  public static Set<String> getAllowedModesets(UUID worldId) {
    final Settings settings = active;
    return settings.worlds.getOrDefault(worldId, settings.modesetNames);
  }

  public static Set<String> getAllowedModesets(World world) {
    if (world == null) {
      return getModesetNames();
    }
    return getAllowedModesets(world.getUID());
  }

  public static Set<String> getAllowedModesets(Player player) {
    if (player == null) {
      return getModesetNames();
    }

    final Set<String> allowedModesets = getAllowedModesets(player.getWorld().getUID());
    if (!modePermissionsEnabled()) {
      return allowedModesets;
    }

    final LinkedHashSet<String> permittedModesets =
        allowedModesets.stream()
            .filter(modesetName -> canUseModeset(player, modesetName))
            .collect(Collectors.toCollection(LinkedHashSet::new));
    return Collections.unmodifiableSet(permittedModesets);
  }

  public static boolean modePermissionsEnabled() {
    return active.modePermissionsEnabled;
  }

  public static boolean canUseModeset(Player player, String modesetName) {
    if (!modePermissionsEnabled()) return true;
    if (player == null) return false;

    final String permission = getModesetPermission(modesetName);
    return player.hasPermission(permission)
        || (!player.isPermissionSet(permission)
            && player.hasPermission(MODESET_PERMISSION_PREFIX + "*"));
  }

  public static String getModesetPermission(String modesetName) {
    return MODESET_PERMISSION_PREFIX + normaliseModesetName(modesetName);
  }

  public static Set<String> getModesetNames() {
    return active.modesetNames;
  }

  public static void removeWorld(World world) {
    active.worlds.remove(world.getUID());
  }

  /**
   * Get the default modeset for the given world.
   *
   * @param worldId The UUID for the world to check the allowed modesets for
   * @return The default modeset, if found. Otherwise null.
   */
  public static @Nullable Set<String> getDefaultModeset(UUID worldId) {
    final Settings settings = active;
    return getDefaultModeset(settings, settings.worlds.get(worldId));
  }

  private static @Nullable Set<String> getDefaultModeset(Settings settings, Set<String> allowed) {
    if (allowed == null || allowed.isEmpty()) return null;

    return settings.modesets.get(allowed.iterator().next());
  }

  /**
   * Checks whether the module is present in the default modeset for the specified world
   *
   * @param world The world to get the default modeset for
   * @return Whether the module is enabled for the found modeset
   */
  public static boolean moduleEnabled(String moduleName, World world) {
    final String normalised = normaliseModuleName(moduleName);
    final Settings settings = active;
    if (settings.disabledModules.contains(normalised)) return false;
    if (settings.alwaysEnabledModules.contains(normalised)) return true;
    final Set<String> allowed = world == null ? null : settings.worlds.get(world.getUID());
    if (allowed == null) return isModuleInAnyModeset(settings, normalised);
    final Set<String> defaultModeset = getDefaultModeset(settings, allowed);
    return defaultModeset != null && defaultModeset.contains(normalised);
  }

  /**
   * Check if module is globally enable under its own config section
   *
   * @param moduleName The name of the module to check
   * @return Whether the module has enabled: true in its config section
   */
  public static boolean moduleEnabled(String moduleName) {
    return moduleEnabled(moduleName, null);
  }

  public static boolean debugEnabled() {
    return getConfig().getBoolean("debug.enabled");
  }

  public static boolean moduleSettingEnabled(String moduleName, String moduleSettingName) {
    return getConfig().getBoolean(moduleName + "." + moduleSettingName);
  }

  /**
   * Only use if you can't access config through plugin instance
   *
   * @return config.yml instance
   */
  public static FileConfiguration getConfig() {
    return plugin.getConfig();
  }

  public static Map<String, Set<String>> getModesets() {
    return active.modesets;
  }

  public static boolean isModuleAlwaysEnabled(String moduleName) {
    return active.alwaysEnabledModules.contains(normaliseModuleName(moduleName));
  }

  public static boolean isModuleDisabled(String moduleName) {
    return active.disabledModules.contains(normaliseModuleName(moduleName));
  }

  public static boolean isModuleInAnyModeset(String moduleName) {
    return isModuleInAnyModeset(active, normaliseModuleName(moduleName));
  }

  private static boolean isModuleInAnyModeset(Settings settings, String normalisedModuleName) {
    return settings.modesets.values().stream().anyMatch(set -> set.contains(normalisedModuleName));
  }

  public static Map<UUID, Set<String>> getWorlds() {
    return Collections.unmodifiableMap(active.worlds);
  }

  private static String normaliseModuleName(String moduleName) {
    return moduleName == null ? "" : moduleName.toLowerCase(Locale.ROOT);
  }

  public static String normaliseModesetName(String modesetName) {
    return modesetName == null ? "" : modesetName.toLowerCase(Locale.ROOT);
  }

  private static final class Settings {
    private final FileConfiguration config;
    private final Map<String, Set<String>> modesets;
    private final Set<String> modesetNames;
    private final Set<String> alwaysEnabledModules;
    private final Set<String> disabledModules;
    private final Map<UUID, Set<String>> worlds;
    private final boolean modePermissionsEnabled;

    private Settings(
        FileConfiguration config,
        Map<String, Set<String>> modesets,
        Set<String> alwaysEnabledModules,
        Set<String> disabledModules,
        Map<UUID, Set<String>> worlds) {
      this.config = config;
      this.modesets = modesets;
      this.modesetNames = modesets.keySet();
      this.alwaysEnabledModules = alwaysEnabledModules;
      this.disabledModules = disabledModules;
      this.worlds = worlds;
      this.modePermissionsEnabled = config.getBoolean("mode-permissions.enabled", false);
    }
  }
}
