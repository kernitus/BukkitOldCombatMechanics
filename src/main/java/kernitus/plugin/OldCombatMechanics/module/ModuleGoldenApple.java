/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.module;

import com.cryptomorin.xseries.XMaterial;
import com.cryptomorin.xseries.XPotion;
import com.google.common.collect.ImmutableList;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.utilities.CompatibilityCapabilities;
import kernitus.plugin.OldCombatMechanics.utilities.Messenger;
import kernitus.plugin.OldCombatMechanics.utilities.RegionTasks;
import kernitus.plugin.OldCombatMechanics.utilities.potions.PotionEffects;
import kernitus.plugin.OldCombatMechanics.utilities.reflection.SpigotFunctionChooser;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

/** Customise the golden apple effects. */
public class ModuleGoldenApple extends OCMModule {

  private static final List<PotionEffect> NORMAL_NATIVE_EFFECTS =
      ImmutableList.of(
          new PotionEffect(PotionEffectType.ABSORPTION, 2400, 0, false),
          new PotionEffect(PotionEffectType.REGENERATION, 100, 1, false));
  private static final List<PotionEffect> ENCHANTED_NATIVE_EFFECTS =
      ImmutableList.of(
          new PotionEffect(PotionEffectType.ABSORPTION, 2400, 3, false),
          new PotionEffect(PotionEffectType.REGENERATION, 400, 1, false),
          new PotionEffect(PotionEffectType.FIRE_RESISTANCE, 6000, 0, false),
          new PotionEffect(XPotion.RESISTANCE.get(), 6000, 0, false));
  private static final SpigotFunctionChooser<PotionEffect, Object, Boolean> hasIcon =
      SpigotFunctionChooser.apiCompatCall(
          (effect, ignored) -> effect.hasIcon(), (effect, ignored) -> true);
  private static final XMaterial ENCHANTED_GOLDEN_APPLE = XMaterial.ENCHANTED_GOLDEN_APPLE;
  private static final String ENCHANTED_APPLE_RECIPE_KEY = "minecraft";
  private final ShapedRecipe enchantedAppleRecipe;
  private volatile boolean registeredAppleRecipe;
  private final SpigotFunctionChooser<ShapedRecipe, ShapedRecipe, Boolean> ownsAppleRecipe =
      SpigotFunctionChooser.apiCompatCall(
          (actual, expected) -> expected.getKey().equals(actual.getKey()),
          (actual, expected) -> registeredAppleRecipe && matchesLegacyRecipe(actual));
  private final Set<String> warnedUnknownEffectTypes = new HashSet<>();

  private volatile Clock clock = Clock.systemUTC();
  private final Map<UUID, LastEaten> lastEaten = new ConcurrentHashMap<>();
  private volatile Cooldown cooldown;
  private final Map<Player, Map<Material, ItemCooldown>> itemCooldowns = new ConcurrentHashMap<>();
  private final Map<UUID, List<Consumption>> pendingConsumptions = new ConcurrentHashMap<>();
  private final Map<UUID, RegionTasks.Task> playerTasks = new ConcurrentHashMap<>();
  private BukkitTask itemCooldownTask;
  private static ModuleGoldenApple INSTANCE;

  public ModuleGoldenApple(OCMMain plugin) {
    super(plugin, "old-golden-apples");
    enchantedAppleRecipe = createCraftingRecipe();
    INSTANCE = this;
    plugin.addDisableListener(this::clearItemCooldowns);
    // A Folia player can quit after reload unregisters this module and before their next tick.
    Bukkit.getPluginManager()
        .registerEvent(
            PlayerQuitEvent.class,
            new Listener() {},
            EventPriority.NORMAL,
            (listener, event) -> onPlayerQuit((PlayerQuitEvent) event),
            plugin);
    // The recipe remains in the server registry when a reload disables this module.
    Bukkit.getPluginManager()
        .registerEvent(
            PrepareItemCraftEvent.class,
            new Listener() {},
            EventPriority.HIGH,
            (listener, event) -> onPrepareItemCraft((PrepareItemCraftEvent) event),
            plugin);
    if (CompatibilityCapabilities.isBukkitClassAvailable(
        "org.bukkit.event.block.CrafterCraftEvent"))
      Bukkit.getPluginManager().registerEvents(new CrafterListener(), plugin);
  }

  @SuppressWarnings("deprecated")
  @Override
  public void reload() {
    if (!RegionTasks.isFolia()) {
      clearItemCooldowns();
      lastEaten.clear();
    }
    final Cooldown settings =
        new Cooldown(
            module().getLong("cooldown.normal"),
            module().getLong("cooldown.enchanted"),
            module().getBoolean("cooldown.is-shared"),
            // Before 1.13, both apples share a material and cannot display distinct cooldowns.
            module().getBoolean("cooldown.show-item-cooldown")
                && Material.getMaterial("ENCHANTED_GOLDEN_APPLE") != null,
            module().getString("cooldown.message-normal"),
            module().getString("cooldown.message-enchanted"),
            getPotionEffects("golden-apple-effects"),
            getPotionEffects("enchanted-golden-apple-effects"));
    cooldown = settings;
    if (RegionTasks.isFolia()) {
      lastEaten.entrySet().removeIf(entry -> entry.getValue().settings != settings);
    }

    registerCrafting();
  }

  @SuppressWarnings("deprecation")
  private ShapedRecipe createCraftingRecipe() {
    ShapedRecipe recipe;
    try {
      recipe =
          new ShapedRecipe(
              new NamespacedKey(plugin, ENCHANTED_APPLE_RECIPE_KEY), createEnchantedGoldenApple());
    } catch (NoClassDefFoundError | NoSuchMethodError e) {
      recipe = new ShapedRecipe(createEnchantedGoldenApple());
    }
    return recipe
        .shape("ggg", "gag", "ggg")
        .setIngredient('g', Material.GOLD_BLOCK)
        .setIngredient('a', Material.APPLE);
  }

  public static ModuleGoldenApple getInstance() {
    return ModuleGoldenApple.INSTANCE;
  }

  private void registerCrafting() {
    if (isEnabled() && module().getBoolean("enchanted-golden-apple-crafting")) {
      if (!Bukkit.getRecipesFor(createEnchantedGoldenApple()).isEmpty()) return;
      if (Bukkit.addRecipe(enchantedAppleRecipe)) {
        registeredAppleRecipe = true;
        debug("Added napple recipe");
      }
    }
  }

  private final class CrafterListener implements Listener {
    private final NamespacedKey recipeKey = new NamespacedKey(plugin, ENCHANTED_APPLE_RECIPE_KEY);

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCrafterCraft(CrafterCraftEvent event) {
      if (recipeKey.equals(event.getRecipe().getKey())
          && !isSettingEnabled("no-conflict-mode")
          && (!isEnabled(event.getBlock().getWorld())
              || !isSettingEnabled("enchanted-golden-apple-crafting"))) {
        event.setCancelled(true);
      }
    }
  }

  private void onPrepareItemCraft(PrepareItemCraftEvent event) {
    if (!isEnchantedGoldenApple(event.getInventory().getResult())
        || isSettingEnabled("no-conflict-mode")) return;
    if (!needsListener()) {
      final Recipe recipe = event.getRecipe();
      if (!(recipe instanceof ShapedRecipe)
          || !ownsAppleRecipe.apply((ShapedRecipe) recipe, enchantedAppleRecipe)) return;
    }
    // InventoryView changed from a class to an interface after 1.12.
    final List<HumanEntity> viewers = event.getInventory().getViewers();
    if (!viewers.isEmpty()
        && (!isEnabled(viewers.get(0)) || !isSettingEnabled("enchanted-golden-apple-crafting"))) {
      event.getInventory().setResult(null);
    }
  }

  private static boolean matchesLegacyRecipe(ShapedRecipe recipe) {
    // Paper 1.9 has no recipe keys. CraftBukkit can rename the shape's ingredient symbols.
    final String[] shape = recipe.getShape();
    if (shape.length != 3) return false;
    final Map<Character, ItemStack> ingredients = recipe.getIngredientMap();
    for (int row = 0; row < 3; row++) {
      if (shape[row].length() != 3) return false;
      for (int column = 0; column < 3; column++) {
        final ItemStack ingredient = ingredients.get(shape[row].charAt(column));
        final Material expected = row == 1 && column == 1 ? Material.APPLE : Material.GOLD_BLOCK;
        if (ingredient == null || ingredient.getType() != expected) return false;
      }
    }
    return true;
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void onItemConsume(PlayerItemConsumeEvent e) {
    final Player player = e.getPlayer();

    if (!isEnabled(player)) return;

    final ItemStack item = e.getItem();
    final boolean enchanted = isEnchantedGoldenApple(item);
    if (!enchanted && item.getType() != Material.GOLDEN_APPLE) return;

    final UUID uuid = player.getUniqueId();
    final Instant now = clock.instant();
    final Cooldown settings = cooldown;
    final long remaining = remainingCooldown(uuid, enchanted, now, settings, true);
    if (remaining > 0) {
      final String message = enchanted ? settings.enchantedMessage : settings.normalMessage;
      if (message != null && !message.isEmpty())
        Messenger.send(player, message.replace("%seconds%", String.valueOf(remaining)));
      e.setCancelled(true);
      return;
    }

    final Collection<PotionEffect> before =
        isSettingEnabled("old-potion-effects") ? player.getActivePotionEffects() : null;
    pendingConsumptions
        .computeIfAbsent(uuid, ignored -> new CopyOnWriteArrayList<>())
        .add(new Consumption(e, enchanted, now, before, player.getTicksLived(), settings));
    if (RegionTasks.isFolia()) {
      playerTasks.computeIfAbsent(
          uuid,
          ignored ->
              RegionTasks.repeatWhile(
                  plugin,
                  player,
                  () -> {
                    commitConsumptions(player);
                    reconcileItemCooldowns(player);
                    if (pendingConsumptions.containsKey(uuid) || itemCooldowns.containsKey(player))
                      return true;
                    playerTasks.remove(uuid);
                    return false;
                  },
                  1L,
                  1L));
    } else if (itemCooldownTask == null) {
      itemCooldownTask =
          Bukkit.getScheduler().runTaskTimer(plugin, this::tickItemCooldowns, 1L, 1L);
    }
  }

  private void applyConsumptionEffects(Player player, Consumption consumption) {
    if (consumption.previousEffects == null) return;
    final int elapsed = player.getTicksLived() - consumption.playerAge;
    if (elapsed < 0) return;
    final List<PotionEffect> defaults =
        consumption.enchanted ? ENCHANTED_NATIVE_EFFECTS : NORMAL_NATIVE_EFFECTS;
    for (PotionEffect nativeEffect : defaults) {
      final PotionEffectType type = nativeEffect.getType();
      final PotionEffect current = PotionEffects.getOrNull(player, type);
      // The potion tick for the consume tick can occur after our snapshot. An equal-valued
      // later grant is indistinguishable through the live effect API.
      if (!matchesEffect(current, nativeEffect, elapsed + 1L)) continue;

      final PotionEffect previous =
          consumption.previousEffects.stream()
              .filter(effect -> effect.getType().equals(type))
              .findFirst()
              .orElse(null);
      if (matchesEffect(current, previous, elapsed + 1L)) continue;

      player.removePotionEffect(type);
      if (previous != null
          && (previous.getDuration() < 0 || previous.getDuration() > elapsed)
          && PotionEffects.getOrNull(player, type) == null) {
        player.addPotionEffect(previous);
      }
    }
    applyEffects(
        player,
        consumption.enchanted
            ? consumption.settings.enchantedEffects
            : consumption.settings.normalEffects);
  }

  private static boolean matchesEffect(PotionEffect current, PotionEffect expected, long ticks) {
    if (current == null || expected == null) return false;
    final int duration = current.getDuration();
    final int expectedDuration = expected.getDuration();
    final long elapsed = (long) expectedDuration - duration;
    return (duration < 0 || expectedDuration < 0
            ? duration == expectedDuration
            : elapsed >= 0 && elapsed <= ticks)
        && current.getAmplifier() == expected.getAmplifier()
        && current.isAmbient() == expected.isAmbient()
        && current.hasParticles() == expected.hasParticles()
        && hasIcon.apply(current, null).equals(hasIcon.apply(expected, null));
  }

  private boolean applyItemCooldown(
      Player player, Material material, Instant started, long seconds, Cooldown settings) {
    if (seconds <= 0) return true;
    Map<Material, ItemCooldown> owned =
        itemCooldowns.computeIfAbsent(player, ignored -> new EnumMap<>(Material.class));
    ItemCooldown previous = owned.get(material);
    int current = player.getCooldown(material);
    if (previous == null ? current != 0 : !previous.matches(player, current)) return true;

    final ItemCooldown next = new ItemCooldown(started, seconds, settings);
    final boolean applied = next.write(player, material, next.remainingTicks(clock.instant()));
    if (settings != cooldown || itemCooldowns.get(player) != owned || !isEnabled(player)) {
      if (applied && next.matches(player, player.getCooldown(material)))
        player.setCooldown(material, 0);
      return false;
    }
    if (applied) owned.put(material, next);
    else owned.remove(material);
    return true;
  }

  private void tickItemCooldowns() {
    // Paper retains one task, and commits all pending consumptions before adjusting indicators.
    for (List<Consumption> batch : new ArrayList<>(pendingConsumptions.values())) {
      if (!batch.isEmpty()) commitConsumptions(batch.get(0).event.getPlayer());
    }
    for (Player player : new ArrayList<>(itemCooldowns.keySet())) reconcileItemCooldowns(player);
    stopItemCooldownTaskIfEmpty();
  }

  private void commitConsumptions(Player player) {
    final UUID uuid = player.getUniqueId();
    final List<Consumption> batch = pendingConsumptions.remove(uuid);
    if (batch == null || !player.isOnline() || !isEnabled(player)) return;
    final Cooldown settings = cooldown;

    batch.removeIf(consumption -> !isAccepted(consumption, settings));
    if (batch.isEmpty()) return;
    final LastEaten eaten =
        lastEaten.compute(
            uuid,
            (ignored, previous) ->
                previous == null || previous.settings != settings
                    ? new LastEaten(settings)
                    : previous);
    for (Consumption consumption : batch) {
      if (consumption.enchanted) eaten.lastEnchantedEaten = consumption.started;
      else eaten.lastNormalEaten = consumption.started;
    }
    for (Consumption consumption : batch) {
      applyConsumptionEffects(player, consumption);
      if (settings != cooldown || !isEnabled(player)) return;
      if (settings.showItemCooldown) {
        if ((settings.sharedCooldown || !consumption.enchanted)
            && !applyItemCooldown(
                player, Material.GOLDEN_APPLE, consumption.started, settings.normal, settings))
          return;
        if ((settings.sharedCooldown || consumption.enchanted)
            && !applyItemCooldown(
                player,
                Material.ENCHANTED_GOLDEN_APPLE,
                consumption.started,
                settings.enchanted,
                settings)) return;
      }
    }
  }

  private void reconcileItemCooldowns(Player player) {
    final Map<Material, ItemCooldown> ownedMaterials = itemCooldowns.get(player);
    if (ownedMaterials == null) return;
    final boolean active = player.isOnline() && !player.isDead() && isEnabled(player);
    final Iterator<Map.Entry<Material, ItemCooldown>> materials =
        ownedMaterials.entrySet().iterator();
    while (materials.hasNext()) {
      final Map.Entry<Material, ItemCooldown> material = materials.next();
      final ItemCooldown owned = material.getValue();
      final int current = player.getCooldown(material.getKey());
      if (!owned.matches(player, current)) {
        materials.remove();
        continue;
      }
      final int desired =
          active && owned.settings == cooldown ? owned.remainingTicks(clock.instant()) : 0;
      // Avoid resending packets for rounding noise and release expired settings immediately.
      // Very long durations use renewable one-day windows to avoid native integer overflow.
      if (desired == ItemCooldown.MAX_DISPLAY_TICKS && current > 0) continue;
      if (desired == 0 || Math.abs((long) desired - current) > 1) {
        final boolean applied = owned.write(player, material.getKey(), desired);
        if (itemCooldowns.get(player) != ownedMaterials) {
          if (applied
              && desired != 0
              && owned.matches(player, player.getCooldown(material.getKey())))
            player.setCooldown(material.getKey(), 0);
          return;
        }
        if (!applied) {
          materials.remove();
          continue;
        }
      }
      if (desired == 0) materials.remove();
    }
    if (ownedMaterials.isEmpty()) itemCooldowns.remove(player, ownedMaterials);
  }

  private void releaseItemCooldowns(Player player) {
    final UUID uuid = player.getUniqueId();
    pendingConsumptions.remove(uuid);
    final RegionTasks.Task task = playerTasks.remove(uuid);
    if (task != null) task.cancel();
    final Map<Material, ItemCooldown> owned = itemCooldowns.remove(player);
    if (owned != null)
      owned.forEach(
          (material, value) -> {
            if (value.matches(player, player.getCooldown(material)))
              player.setCooldown(material, 0);
          });
    stopItemCooldownTaskIfEmpty();
  }

  private void clearItemCooldowns() {
    pendingConsumptions.clear();
    for (Player player : new ArrayList<>(itemCooldowns.keySet())) {
      if (RegionTasks.owns(player)) releaseItemCooldowns(player);
    }
    playerTasks.values().forEach(RegionTasks.Task::cancel);
    playerTasks.clear();
    stopItemCooldownTaskIfEmpty();
  }

  private void stopItemCooldownTaskIfEmpty() {
    if (itemCooldowns.isEmpty() && pendingConsumptions.isEmpty() && itemCooldownTask != null) {
      itemCooldownTask.cancel();
      itemCooldownTask = null;
    }
  }

  @Override
  public void onModesetChange(Player player) {
    if (!isEnabled(player)) releaseItemCooldowns(player);
  }

  @EventHandler
  public void onWorldChange(PlayerChangedWorldEvent event) {
    onModesetChange(event.getPlayer());
  }

  private static final class ItemCooldown {
    private static final int MAX_DISPLAY_TICKS = 24 * 60 * 60 * 20;
    private final Instant started;
    private final long seconds;
    private final Cooldown settings;
    private int writtenTicks;
    private int writtenAge;

    private ItemCooldown(Instant started, long seconds, Cooldown settings) {
      this.started = started;
      this.seconds = seconds;
      this.settings = settings;
    }

    private int remainingTicks(Instant now) {
      Duration elapsed = Duration.between(started, now);
      double remaining = seconds - elapsed.getSeconds() - elapsed.getNano() / 1_000_000_000.0;
      return (int) Math.max(0, Math.min(MAX_DISPLAY_TICKS, Math.ceil(remaining * 20.0)));
    }

    private boolean matches(Player player, int current) {
      int elapsedTicks = player.getTicksLived() - writtenAge;
      // Same-valued foreign writes cannot be distinguished through Bukkit's cooldown API.
      return elapsedTicks >= 0 && current == Math.max(0, writtenTicks - elapsedTicks);
    }

    private boolean write(Player player, Material material, int ticks) {
      player.setCooldown(material, ticks);
      writtenTicks = ticks;
      writtenAge = player.getTicksLived();
      return player.getCooldown(material) == ticks;
    }
  }

  private void applyEffects(LivingEntity target, List<PotionEffect> newEffects) {
    // Semantic gate: pre-1.13 Bukkit potion replacement needs the explicit override path to
    // preserve the
    // legacy apple-effect split; capability detection would change behaviour on compatible-looking
    // APIs.
    final boolean forceOverride =
        !kernitus.plugin.OldCombatMechanics.utilities.reflection.Reflector.versionIsNewerOrEqualTo(
            1, 13, 0);
    for (PotionEffect newEffect : newEffects) {
      // Find the existing effect of the same type with the highest amplifier
      final PotionEffect highestExistingEffect =
          target.getActivePotionEffects().stream()
              .filter(e -> e.getType() == newEffect.getType())
              .max(Comparator.comparingInt(PotionEffect::getAmplifier))
              .orElse(null);

      if (highestExistingEffect != null) {
        // If the new effect has a higher amplifier, apply it
        if (newEffect.getAmplifier() > highestExistingEffect.getAmplifier()) {
          if (forceOverride) {
            target.addPotionEffect(newEffect, true);
          } else {
            target.addPotionEffect(newEffect);
          }
        }
        // If the amplifiers are the same and the new effect has a longer duration,
        // refresh the duration
        else if (newEffect.getAmplifier() == highestExistingEffect.getAmplifier()
            && newEffect.getDuration() > highestExistingEffect.getDuration()) {
          if (forceOverride) {
            target.addPotionEffect(newEffect, true);
          } else {
            target.addPotionEffect(newEffect);
          }
        }
        // If the new effect has a lower amplifier or shorter/equal duration, do nothing
      } else {
        // If there is no existing effect of the same type, apply the new effect
        target.addPotionEffect(newEffect);
      }
    }
  }

  @SuppressWarnings("deprecation")
  private ItemStack createEnchantedGoldenApple() {
    final ItemStack parsed = ENCHANTED_GOLDEN_APPLE.parseItem();
    if (parsed != null) {
      return parsed;
    }
    final ItemStack legacy = new ItemStack(Material.GOLDEN_APPLE, 1);
    legacy.setDurability((short) 1);
    return legacy;
  }

  private boolean isEnchantedGoldenApple(ItemStack item) {
    return item != null && ENCHANTED_GOLDEN_APPLE.isSimilar(item);
  }

  private boolean isAccepted(Consumption consumption, Cooldown settings) {
    if (consumption.settings != settings || consumption.event.isCancelled()) return false;
    final ItemStack item = consumption.event.getItem();
    if (isEnchantedGoldenApple(item)) return consumption.enchanted;
    return !consumption.enchanted && item.getType() == Material.GOLDEN_APPLE;
  }

  private List<PotionEffect> getPotionEffects(String path) {
    final List<PotionEffect> appleEffects = new ArrayList<>();

    final ConfigurationSection sect = module().getConfigurationSection(path);
    for (String key : sect.getKeys(false)) {
      final int duration = sect.getInt(key + ".duration") * 20; // Convert seconds to ticks
      final int amplifier = sect.getInt(key + ".amplifier");

      final PotionEffectType type = XPotion.matchXPotion(key).map(XPotion::get).orElse(null);
      if (type == null) {
        if (warnedUnknownEffectTypes.add(key)) {
          Messenger.warn(
              "[%s] Unknown potion effect '%s' in %s; skipping", getModuleName(), key, path);
        }
        continue;
      }

      final PotionEffect fx = new PotionEffect(type, duration, amplifier);
      appleEffects.add(fx);
    }
    return appleEffects;
  }

  public void onPlayerQuit(PlayerQuitEvent e) {
    releaseItemCooldowns(e.getPlayer());
    lastEaten.remove(e.getPlayer().getUniqueId());
  }

  /**
   * Get player's current golden apple cooldown
   *
   * @param playerUUID The UUID of the player to check the cooldown for.
   * @return The remaining cooldown time in seconds, or 0 if there is no cooldown, or it has
   *     expired.
   */
  public long getGappleCooldown(UUID playerUUID) {
    return remainingCooldown(playerUUID, false, clock.instant(), cooldown, ownsPlayer(playerUUID));
  }

  /** Get the remaining cooldown for an enchanted golden apple in seconds. */
  public long getNappleCooldown(UUID playerUUID) {
    return remainingCooldown(playerUUID, true, clock.instant(), cooldown, ownsPlayer(playerUUID));
  }

  private boolean ownsPlayer(UUID uuid) {
    if (!RegionTasks.isFolia()) return true;
    final Player player = Bukkit.getPlayer(uuid);
    return player != null && RegionTasks.owns(player);
  }

  private long remainingCooldown(
      UUID uuid, boolean enchanted, Instant now, Cooldown settings, boolean includePending) {
    if (settings == null) return 0;
    final long seconds = enchanted ? settings.enchanted : settings.normal;
    if (seconds <= 0) return 0;

    final LastEaten eaten = lastEaten.get(uuid);
    Instant latest = null;
    if (eaten != null && eaten.settings == settings) {
      latest =
          settings.sharedCooldown
              ? newer(eaten.lastNormalEaten, eaten.lastEnchantedEaten)
              : enchanted ? eaten.lastEnchantedEaten : eaten.lastNormalEaten;
    }

    // Two consumptions can be dispatched in the same tick before the pending batch is applied.
    final List<Consumption> pending = includePending ? pendingConsumptions.get(uuid) : null;
    if (pending != null) {
      for (Consumption consumption : pending) {
        if ((settings.sharedCooldown || consumption.enchanted == enchanted)
            && isAccepted(consumption, settings)) latest = newer(latest, consumption.started);
      }
    }
    if (latest == null) return 0;
    return Math.max(0, seconds - Math.max(0, Duration.between(latest, now).getSeconds()));
  }

  private static Instant newer(Instant first, Instant second) {
    return first == null || second != null && first.isBefore(second) ? second : first;
  }

  private static final class LastEaten {
    private final Cooldown settings;
    private volatile Instant lastNormalEaten;
    private volatile Instant lastEnchantedEaten;

    private LastEaten(Cooldown settings) {
      this.settings = settings;
    }
  }

  private static final class Consumption {
    private final PlayerItemConsumeEvent event;
    private final boolean enchanted;
    private final Instant started;
    private final Collection<PotionEffect> previousEffects;
    private final int playerAge;
    private final Cooldown settings;

    private Consumption(
        PlayerItemConsumeEvent event,
        boolean enchanted,
        Instant started,
        Collection<PotionEffect> previousEffects,
        int playerAge,
        Cooldown settings) {
      this.event = event;
      this.enchanted = enchanted;
      this.started = started;
      this.previousEffects = previousEffects;
      this.playerAge = playerAge;
      this.settings = settings;
    }
  }

  private static class Cooldown {
    private final long normal;
    private final long enchanted;
    private final boolean sharedCooldown;

    private final boolean showItemCooldown;
    private final String normalMessage;
    private final String enchantedMessage;
    private final List<PotionEffect> normalEffects;
    private final List<PotionEffect> enchantedEffects;

    private Cooldown(
        long normal,
        long enchanted,
        boolean sharedCooldown,
        boolean showItemCooldown,
        String normalMessage,
        String enchantedMessage,
        List<PotionEffect> normalEffects,
        List<PotionEffect> enchantedEffects) {
      this.normal = normal;
      this.enchanted = enchanted;
      this.sharedCooldown = sharedCooldown;
      this.showItemCooldown = showItemCooldown;
      this.normalMessage = normalMessage;
      this.enchantedMessage = enchantedMessage;
      this.normalEffects = normalEffects;
      this.enchantedEffects = enchantedEffects;
    }
  }
}
