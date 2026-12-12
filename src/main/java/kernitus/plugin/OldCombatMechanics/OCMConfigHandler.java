/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import kernitus.plugin.OldCombatMechanics.utilities.CompatibilityCapabilities;
import kernitus.plugin.OldCombatMechanics.utilities.Config;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

public class OCMConfigHandler {
  private static final String CONFIG_NAME = "config.yml";
  private static final String DISABLE_ARMOUR_SWAPPING = "disable-armour-swapping";
  private static final List<String> OPEN_MAPS =
      Arrays.asList(
          "disable-attack-cooldown.held-item-attack-speeds",
          "old-tool-damage.damages",
          "old-golden-apples.golden-apple-effects",
          "old-golden-apples.enchanted-golden-apple-effects",
          "old-potion-effects.potion-durations.drinkable",
          "old-potion-effects.potion-durations.splash");
  private final OCMMain plugin;

  public OCMConfigHandler(OCMMain instance) {
    this.plugin = instance;
  }

  public <T> T loadConfig(Function<YamlConfiguration, T> validate) {
    final File configFile = getFile(CONFIG_NAME);
    setupConfigIfNotPresent();

    try {
      final YamlConfiguration defaults = loadDefaults();
      final YamlConfiguration candidate = CompatibilityCapabilities.newCommentPreservingYaml();
      candidate.load(configFile);
      if (candidate.getInt("config-version") == defaults.getInt("config-version")) {
        applyDefaults(candidate, defaults);
        return validate.apply(candidate);
      }

      return upgradeConfig(configFile.toPath(), candidate, defaults, validate);
    } catch (IOException | InvalidConfigurationException e) {
      throw new IllegalStateException("Could not load or upgrade " + configFile, e);
    }
  }

  private <T> T upgradeConfig(
      Path path,
      YamlConfiguration oldConfig,
      YamlConfiguration defaults,
      Function<YamlConfiguration, T> validate)
      throws IOException, InvalidConfigurationException {
    final boolean migrateValues =
        CompatibilityCapabilities.canPreserveYamlComments()
            || oldConfig.getBoolean("force-below-1-18-1-config-upgrade", false);
    final boolean addingArmourSwapping =
        oldConfig.getInt("config-version") == 79 && defaults.getInt("config-version") == 80;
    if (addingArmourSwapping) {
      // Version 79 inherited missing assignment lists from the bundled configuration.
      if (!oldConfig.contains("disabled_modules")) {
        final List<String> disabled = defaults.getStringList("disabled_modules");
        disabled.remove(DISABLE_ARMOUR_SWAPPING);
        oldConfig.set("disabled_modules", disabled);
      }
      if (!oldConfig.contains("always_enabled_modules")) {
        oldConfig.set("always_enabled_modules", defaults.getStringList("always_enabled_modules"));
      }
      if (!oldConfig.contains("modesets")) {
        // A server assigning everything globally has no modesets to migrate.
        final Set<String> assigned = validateModernAssignments(oldConfig);
        if (ModuleLoader.getConfigurableModuleNames().stream()
            .allMatch(name -> DISABLE_ARMOUR_SWAPPING.equals(name) || assigned.contains(name))) {
          oldConfig.createSection("modesets");
        } else {
          oldConfig.set("modesets", defaults.get("modesets"));
        }
      }
    }
    if (!migrateValues && addingArmourSwapping) {
      // Apply only the new assignment in memory, leaving legacy comments intact.
      if (!validateModernAssignments(oldConfig).contains(DISABLE_ARMOUR_SWAPPING)) {
        final List<String> disabled = oldConfig.getStringList("disabled_modules");
        disabled.add(DISABLE_ARMOUR_SWAPPING);
        oldConfig.set("disabled_modules", disabled);
      }
      oldConfig.set("config-version", 80);
      applyDefaults(oldConfig, defaults);
      return validate.apply(oldConfig);
    }

    // Version 79 already uses assignment lists, even if obsolete toggles remain.
    final boolean legacyToggles =
        oldConfig.getInt("config-version") < 79
            && (ModuleLoader.getModules().stream()
                    .anyMatch(module -> oldConfig.contains(module.getConfigName() + ".enabled"))
                || oldConfig.contains("disable-attack-sounds.enabled")
                || oldConfig.contains("disable-sword-sweep-particles.enabled"));
    if (!legacyToggles) validateModernAssignments(oldConfig);

    final YamlConfiguration upgraded;
    if (migrateValues) {
      upgraded = loadDefaults();
      migrateValues(oldConfig, upgraded);
      migrateModuleLists(oldConfig, upgraded, legacyToggles);
      applyDefaults(upgraded, defaults);
    } else {
      upgraded = defaults;
    }
    final T result = validate.apply(upgraded);

    final Path backup = getFile("config-backup.yml").toPath();
    final Path staged = Files.createTempFile(path.getParent(), "config-", ".tmp");
    try {
      if (migrateValues) {
        upgraded.save(staged.toFile());
      } else {
        // Keep the original comments when resetting on legacy Bukkit.
        try (InputStream resource = getDefaultResource()) {
          Files.copy(resource, staged, StandardCopyOption.REPLACE_EXISTING);
        }
      }

      Files.copy(path, backup, StandardCopyOption.REPLACE_EXISTING);
      try {
        Files.move(
            staged, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException ignored) {
        Files.move(staged, path, StandardCopyOption.REPLACE_EXISTING);
      }
    } finally {
      Files.deleteIfExists(staged);
    }

    plugin
        .getLogger()
        .info(
            "Config has been updated. A backup of your old config is available at config-backup.yml");
    return result;
  }

  private InputStream getDefaultResource() {
    return Objects.requireNonNull(
        plugin.getResource(CONFIG_NAME), "Missing bundled " + CONFIG_NAME);
  }

  private YamlConfiguration loadDefaults() throws IOException, InvalidConfigurationException {
    final YamlConfiguration defaults = CompatibilityCapabilities.newCommentPreservingYaml();
    try (Reader reader = new InputStreamReader(getDefaultResource(), StandardCharsets.UTF_8)) {
      defaults.load(reader);
    }
    return defaults;
  }

  private static void applyDefaults(YamlConfiguration config, YamlConfiguration defaults) {
    for (String path : OPEN_MAPS) {
      if (config.isConfigurationSection(path)) {
        defaults.set(path, null);
      }
    }
    config.setDefaults(defaults);
  }

  private static void migrateValues(YamlConfiguration oldConfig, YamlConfiguration newConfig) {
    // Keep only current fixed settings and explicitly supported optional settings.
    for (String key : newConfig.getKeys(true)) {
      if ("config-version".equals(key) || newConfig.isConfigurationSection(key)) continue;
      if (OPEN_MAPS.stream().anyMatch(path -> key.startsWith(path + "."))) continue;
      if (oldConfig.contains(key) && !oldConfig.isConfigurationSection(key)) {
        newConfig.set(key, oldConfig.get(key));
      }
    }

    for (String key :
        Arrays.asList(
            "sword-blocking.generalDamageReductionAmount",
            "sword-blocking.generalDamageReductionPercentage")) {
      if (oldConfig.contains(key) && !oldConfig.isConfigurationSection(key)) {
        newConfig.set(key, oldConfig.get(key));
      }
    }

    for (String path : OPEN_MAPS) {
      final ConfigurationSection entries = oldConfig.getConfigurationSection(path);
      if (entries != null) {
        replaceMapContents(entries, newConfig.getConfigurationSection(path));
      } else if (oldConfig.isSet(path)) {
        throw new IllegalStateException("Expected a mapping in " + path);
      }
    }
  }

  private static void replaceMapContents(
      ConfigurationSection entries, ConfigurationSection target) {
    for (String key : target.getKeys(false)) {
      if (!entries.isSet(key)) target.set(key, null);
    }
    for (String key : entries.getKeys(false)) {
      final ConfigurationSection child = entries.getConfigurationSection(key);
      if (child == null) {
        target.set(key, entries.get(key));
      } else {
        ConfigurationSection targetChild = target.getConfigurationSection(key);
        if (targetChild == null) targetChild = target.createSection(key);
        replaceMapContents(child, targetChild);
      }
    }
  }

  /** Generates new config.yml file, if not present. */
  public void setupConfigIfNotPresent() {
    if (!doesConfigExist()) {
      plugin.saveDefaultConfig();
      plugin.getLogger().info("Config file generated");
    }
  }

  private static Set<String> validateModernAssignments(YamlConfiguration config) {
    final Set<String> internalModules =
        new HashSet<>(
            Arrays.asList("modeset-listener", "attack-cooldown-tracker", "entity-damage-listener"));
    final Map<String, String> assigned = new LinkedHashMap<>();
    final Map<String, String> lists = new LinkedHashMap<>();
    lists.put("always_enabled_modules", "always_enabled_modules");
    lists.put("disabled_modules", "disabled_modules");
    final ConfigurationSection modes = config.getConfigurationSection("modesets");
    if (modes != null)
      modes.getKeys(false).forEach(name -> lists.put("modesets." + name, "modesets"));
    for (Map.Entry<String, String> list : lists.entrySet()) {
      for (String name : Config.readModuleList(config, list.getKey())) {
        final String category = assigned.putIfAbsent(name, list.getValue());
        if (internalModules.contains(name)
            || (category != null && !category.equals(list.getValue()))) {
          throw new IllegalStateException(
              "Invalid module assignment configuration: " + name + " in " + list.getKey());
        }
      }
    }
    return assigned.keySet();
  }

  private void migrateModuleLists(
      YamlConfiguration oldConfig, YamlConfiguration newConfig, boolean hasLegacyToggles) {
    final Set<String> internalModules =
        new HashSet<>(
            Arrays.asList("modeset-listener", "attack-cooldown-tracker", "entity-damage-listener"));
    final Set<String> optionalModules =
        new HashSet<>(Arrays.asList("disable-attack-sounds", "disable-sword-sweep-particles"));
    final Set<String> moduleNames =
        ModuleLoader.getModules().stream()
            .map(module -> module.getConfigName().toLowerCase(Locale.ROOT))
            .collect(Collectors.toCollection(LinkedHashSet::new));

    final ConfigurationSection oldModesets = oldConfig.getConfigurationSection("modesets");
    final Map<String, List<String>> migratedModesets = new LinkedHashMap<>();
    final Set<String> modulesInModesets = new HashSet<>();

    if (oldModesets != null) {
      for (String modesetName : oldModesets.getKeys(false)) {
        final List<String> moduleList = oldModesets.getStringList(modesetName);
        final List<String> normalisedList =
            moduleList.stream()
                .map(name -> name.toLowerCase(Locale.ROOT))
                .collect(Collectors.toList());
        normalisedList.removeIf(internalModules::contains);
        migratedModesets.put(modesetName, normalisedList);
        modulesInModesets.addAll(normalisedList);
      }
    }

    moduleNames.addAll(optionalModules);

    if (moduleNames.isEmpty()) {
      for (String key : oldConfig.getKeys(true)) {
        if (!key.endsWith(".enabled")) {
          continue;
        }
        final String moduleName =
            key.substring(0, key.length() - ".enabled".length()).toLowerCase(Locale.ROOT);
        if (internalModules.contains(moduleName)) {
          continue;
        }
        moduleNames.add(moduleName);
      }
      moduleNames.addAll(modulesInModesets);
    }

    moduleNames.removeAll(internalModules);

    final List<String> alwaysEnabled = new ArrayList<>();
    final List<String> disabledModules = new ArrayList<>();

    final Set<String> oldAlways =
        oldConfig.getStringList("always_enabled_modules").stream()
            .map(name -> name.toLowerCase(Locale.ROOT))
            .collect(Collectors.toSet());
    final Set<String> oldDisabled =
        oldConfig.getStringList("disabled_modules").stream()
            .map(name -> name.toLowerCase(Locale.ROOT))
            .collect(Collectors.toSet());
    if (!hasLegacyToggles) {
      alwaysEnabled.addAll(oldConfig.getStringList("always_enabled_modules"));
      disabledModules.addAll(oldConfig.getStringList("disabled_modules"));
    }
    // Introduce the independent throwing module in the existing old modeset only.
    // Custom configurations without that modeset can opt in explicitly.
    final String potionThrowing = "old-potion-throwing";
    if (!modulesInModesets.contains(potionThrowing)
        && !oldAlways.contains(potionThrowing)
        && !oldDisabled.contains(potionThrowing)
        && migratedModesets.containsKey("old")) {
      migratedModesets.get("old").add(potionThrowing);
      modulesInModesets.add(potionThrowing);
    }

    for (String moduleName : moduleNames) {
      if (!hasLegacyToggles) {
        if (oldDisabled.contains(moduleName) || oldAlways.contains(moduleName)) continue;
        if (modulesInModesets.contains(moduleName)) continue;
      }
      if (Arrays.asList(
              "old-projectile-trajectory",
              "projectile-shoot-offset",
              "relative-projectile-velocity")
          .contains(moduleName)) {
        if (hasLegacyToggles && oldAlways.contains(moduleName)) alwaysEnabled.add(moduleName);
        if (hasLegacyToggles && oldDisabled.contains(moduleName)) disabledModules.add(moduleName);
        if (!oldAlways.contains(moduleName)
            && !oldDisabled.contains(moduleName)
            && !modulesInModesets.contains(moduleName)) disabledModules.add(moduleName);
        continue;
      }
      if (potionThrowing.equals(moduleName) && !modulesInModesets.contains(moduleName)) {
        disabledModules.add(moduleName);
        continue;
      }
      final String enabledKey = moduleName + ".enabled";
      if ("attack-range".equals(moduleName) || DISABLE_ARMOUR_SWAPPING.equals(moduleName)) {
        disabledModules.add(moduleName);
        continue;
      }
      final boolean enabled =
          !hasLegacyToggles || !oldConfig.contains(enabledKey) || oldConfig.getBoolean(enabledKey);

      if (!enabled) {
        disabledModules.add(moduleName);
        continue;
      }

      if (!modulesInModesets.contains(moduleName)) {
        alwaysEnabled.add(moduleName);
      }
    }

    // Remove disabled modules from all modesets
    if (!disabledModules.isEmpty()) {
      for (Map.Entry<String, List<String>> entry : migratedModesets.entrySet()) {
        entry.getValue().removeIf(disabledModules::contains);
      }
    }

    newConfig.set("always_enabled_modules", alwaysEnabled);
    newConfig.set("disabled_modules", disabledModules);

    if (oldModesets != null) {
      ConfigurationSection targetModesets = newConfig.getConfigurationSection("modesets");
      if (targetModesets == null) {
        targetModesets = newConfig.createSection("modesets");
      }
      // Remove old keys that are no longer present, without deleting the section (keeps placement)
      for (String key : new ArrayList<>(targetModesets.getKeys(false))) {
        if (!migratedModesets.containsKey(key)) {
          targetModesets.set(key, null);
        }
      }
      // Apply migrated entries
      for (Map.Entry<String, List<String>> entry : migratedModesets.entrySet()) {
        targetModesets.set(entry.getKey(), entry.getValue());
      }
    }

    final ConfigurationSection oldWorlds = oldConfig.getConfigurationSection("worlds");
    if (oldWorlds == null && oldConfig.isSet("worlds")) {
      throw new IllegalStateException("Expected a mapping in worlds");
    }
    boolean hasDefaultWorld = false;
    if (oldWorlds != null) {
      hasDefaultWorld = oldWorlds.contains("__default__");
      for (String worldName : oldWorlds.getKeys(false)) {
        newConfig.set("worlds." + worldName, oldWorlds.get(worldName));
      }
    }
    if (!hasDefaultWorld) {
      final ConfigurationSection upgradedModesets = newConfig.getConfigurationSection("modesets");
      if (upgradedModesets != null) {
        newConfig.set("worlds.__default__", new ArrayList<>(upgradedModesets.getKeys(false)));
      }
    }
  }

  public YamlConfiguration getConfig(String fileName) {
    return YamlConfiguration.loadConfiguration(getFile(fileName));
  }

  public File getFile(String fileName) {
    return new File(plugin.getDataFolder(), fileName.replace('/', File.separatorChar));
  }

  public boolean doesConfigExist() {
    return getFile(CONFIG_NAME).exists();
  }
}
