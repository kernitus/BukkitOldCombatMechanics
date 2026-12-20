/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.module;

import com.cryptomorin.xseries.XPotion;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.utilities.ConfigUtils;
import kernitus.plugin.OldCombatMechanics.utilities.Messenger;
import kernitus.plugin.OldCombatMechanics.utilities.RegionTasks;
import kernitus.plugin.OldCombatMechanics.utilities.damage.OCMEntityDamageByEntityEvent;
import kernitus.plugin.OldCombatMechanics.utilities.potions.PotionDurations;
import kernitus.plugin.OldCombatMechanics.utilities.potions.PotionEffects;
import kernitus.plugin.OldCombatMechanics.utilities.potions.PotionKey;
import kernitus.plugin.OldCombatMechanics.utilities.potions.WeaknessCompensation;
import kernitus.plugin.OldCombatMechanics.utilities.projectile.NativeLaunchIdentity;
import kernitus.plugin.OldCombatMechanics.utilities.reflection.SpigotFunctionChooser;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.ThrownPotion;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.potion.PotionData;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;
import org.bukkit.projectiles.ProjectileSource;

/** Allows configurable potion effect durations. */
public class ModuleOldPotionEffects extends OCMModule {
  private static final Set<String> NON_EFFECT_POTION_TYPES =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
                  "AWKWARD",
                  "MUNDANE",
                  "THICK",
                  "WATER",
                  "UNCRAFTABLE",
                  "HARMING",
                  "STRONG_HARMING",
                  "HEALING",
                  "STRONG_HEALING",
                  "INSTANT_DAMAGE",
                  "INSTANT_HEAL",
                  "INSTANT_HEALTH")));

  private volatile Map<PotionKey, PotionDurations> durations;
  private final Set<String> warnedUnknownPotionTypes = ConcurrentHashMap.newKeySet();
  private volatile boolean weaknessAmplifierClamped;
  private boolean potionEffectListenerAttempted;
  private volatile boolean potionEffectListenerBroken;
  private Listener potionEffectListener;
  private Method potionEffectGetEntity;
  private Method potionEffectGetNewEffect;
  private Method potionEffectGetOldEffect;
  private static final String ENTITY_POTION_EFFECT_EVENT =
      "org.bukkit.event.entity.EntityPotionEffectEvent";
  private static final SpigotFunctionChooser<ThrownPotion, ItemStack, Void> SET_POTION_ITEM =
      SpigotFunctionChooser.apiCompatCall(
          (potion, item) -> {
            potion.setItem(item);
            return null;
          },
          (potion, item) -> {
            LegacyPotionItem.set(potion, item);
            return null;
          });

  public ModuleOldPotionEffects(OCMMain plugin) {
    super(plugin, "old-potion-effects");

    reload();
  }

  @Override
  public void reload() {
    durations = ConfigUtils.loadPotionDurationsList(module());
    weaknessAmplifierClamped = detectWeaknessAmplifierClamp();
    syncWeaknessCompensation();
    updatePotionEffectListener();
  }

  /** Change the duration using values defined in config for drinking potions */
  @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGHEST)
  public void onPlayerDrinksPotion(PlayerItemConsumeEvent event) {
    final Player player = event.getPlayer();
    if (!isEnabled(player)) return;

    final ItemStack potionItem = event.getItem();
    if (potionItem.getType() != Material.POTION) return;

    adjustPotion(potionItem, false);
    event.setItem(potionItem);
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void onPotionDispense(BlockDispenseEvent event) {
    if (!isEnabled(event.getBlock().getWorld())) return;

    final ItemStack item = event.getItem();
    final Material material = item.getType();

    if (material == Material.SPLASH_POTION || material == Material.LINGERING_POTION)
      adjustPotion(item, true);
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void onPotionThrow(ProjectileLaunchEvent event) {
    if (!(event.getEntity() instanceof ThrownPotion)) return;
    final ThrownPotion potion = (ThrownPotion) event.getEntity();
    final ProjectileSource shooter = potion.getShooter();
    if (!(shooter instanceof Player)) return;
    final Player player = (Player) shooter;
    if (!RegionTasks.owns(player)
        || !isEnabled(player)
        || !NativeLaunchIdentity.nativePotionDispatch()) return;

    final ItemStack item = potion.getItem();
    if ((item.getType() == Material.SPLASH_POTION || item.getType() == Material.LINGERING_POTION)
        && adjustPotion(item, true)) {
      SET_POTION_ITEM.apply(potion, item);
    }
  }

  /** Older CraftBukkit can read a thrown potion's payload but exposes no Bukkit setter. */
  private static final class LegacyPotionItem {
    private static volatile LegacyPotionItem setter = resolve();
    private final Method handle;
    private final Method asNativeCopy;
    private final Method setItem;

    private LegacyPotionItem() throws ReflectiveOperationException {
      final String craft = Bukkit.getServer().getClass().getPackage().getName();
      handle = Class.forName(craft + ".entity.CraftThrownPotion").getMethod("getHandle");
      asNativeCopy =
          Class.forName(craft + ".inventory.CraftItemStack")
              .getMethod("asNMSCopy", ItemStack.class);
      setItem = handle.getReturnType().getMethod("setItem", asNativeCopy.getReturnType());
    }

    private static LegacyPotionItem resolve() {
      try {
        return new LegacyPotionItem();
      } catch (ReflectiveOperationException | LinkageError | SecurityException e) {
        warn(e);
        return null;
      }
    }

    private static void set(ThrownPotion potion, ItemStack item) {
      final LegacyPotionItem access = setter;
      if (access == null) return;
      try {
        access.setItem.invoke(access.handle.invoke(potion), access.asNativeCopy.invoke(null, item));
      } catch (ReflectiveOperationException e) {
        setter = null;
        warn(e);
      }
    }

    private static void warn(Throwable error) {
      Messenger.warn("[old-potion-effects] Could not update legacy thrown potion: %s", error);
    }
  }

  @EventHandler(priority = EventPriority.NORMAL)
  public void onWorldChange(PlayerChangedWorldEvent event) {
    // The destination can already have a valid selection, with no modeset change to notify us.
    onModesetChange(event.getPlayer());
  }

  @Override
  public void onModesetChange(Player player) {
    if (!weaknessAmplifierClamped) {
      WeaknessCompensation.remove(player);
      return;
    }
    applyWeaknessCompensation(player);
  }

  private void updatePotionEffectListener() {
    if (!weaknessAmplifierClamped) {
      unregisterPotionEffectListener();
      return;
    }

    ensurePotionEffectListener();
  }

  private void ensurePotionEffectListener() {
    if (potionEffectListenerAttempted || potionEffectListenerBroken) return;
    // EntityPotionEffectEvent exists from 1.13 onwards, and from ~1.20 NMS clamps
    // Weakness amplifiers to non-negative values which breaks old-damage detection.
    // Use feature detection (class presence + behaviour checks) rather than version
    // numbers because some servers backport these APIs/behaviours.
    potionEffectListenerAttempted = true;
    final Class<?> eventClass = resolveEntityPotionEffectEvent();
    if (eventClass == null) {
      potionEffectListenerAttempted = false;
      return;
    }

    try {
      potionEffectGetEntity = eventClass.getMethod("getEntity");
      potionEffectGetNewEffect = eventClass.getMethod("getNewEffect");
      potionEffectGetOldEffect = eventClass.getMethod("getOldEffect");
    } catch (NoSuchMethodException e) {
      Messenger.warn(
          "[%s] Unable to resolve EntityPotionEffectEvent accessors; weakness compensation is disabled.",
          getModuleName());
      potionEffectListenerBroken = true;
      return;
    }

    potionEffectListener = new Listener() {};
    @SuppressWarnings("unchecked")
    final Class<? extends Event> typedEvent = (Class<? extends Event>) eventClass;
    plugin
        .getServer()
        .getPluginManager()
        .registerEvent(
            typedEvent,
            potionEffectListener,
            EventPriority.MONITOR,
            new EventExecutor() {
              @Override
              public void execute(Listener listener, Event event) {
                handleEntityPotionEffectEvent(event);
              }
            },
            plugin,
            true);
  }

  private void unregisterPotionEffectListener() {
    if (potionEffectListener == null) return;
    HandlerList.unregisterAll(potionEffectListener);
    potionEffectListener = null;
    potionEffectListenerAttempted = false;
    potionEffectListenerBroken = false;
    potionEffectGetEntity = null;
    potionEffectGetNewEffect = null;
    potionEffectGetOldEffect = null;
  }

  private Class<?> resolveEntityPotionEffectEvent() {
    try {
      return Class.forName(
          ENTITY_POTION_EFFECT_EVENT, false, ModuleOldPotionEffects.class.getClassLoader());
    } catch (ClassNotFoundException e) {
      return null;
    }
  }

  private void handleEntityPotionEffectEvent(Event event) {
    if (potionEffectListenerBroken || !weaknessAmplifierClamped) return;

    final Entity entity = extractEntity(event);
    if (!(entity instanceof LivingEntity)) return;
    final LivingEntity livingEntity = (LivingEntity) entity;

    if (livingEntity instanceof OfflinePlayer && !((OfflinePlayer) livingEntity).isOnline()) {
      WeaknessCompensation.remove(livingEntity);
      return;
    }

    if (!isEnabled(livingEntity)) {
      WeaknessCompensation.remove(livingEntity);
      return;
    }

    final PotionEffect newEffect = extractPotionEffect(event, potionEffectGetNewEffect);
    final PotionEffect oldEffect = extractPotionEffect(event, potionEffectGetOldEffect);
    final PotionEffectType type =
        newEffect != null ? newEffect.getType() : (oldEffect != null ? oldEffect.getType() : null);
    final PotionEffectType weakness = XPotion.WEAKNESS.get();
    if (type == null || weakness == null || !type.equals(weakness)) return;

    if (newEffect != null && newEffect.getAmplifier() >= 0) {
      WeaknessCompensation.apply(livingEntity);
    } else {
      WeaknessCompensation.remove(livingEntity);
    }
  }

  private Entity extractEntity(Event event) {
    final Method accessor = potionEffectGetEntity;
    if (potionEffectListenerBroken || accessor == null) return null;
    try {
      return (Entity) accessor.invoke(event);
    } catch (ReflectiveOperationException e) {
      potionEffectListenerBroken = true;
      Messenger.warn(
          "[%s] Failed to read EntityPotionEffectEvent entity; weakness compensation is disabled.",
          getModuleName());
      return null;
    }
  }

  private PotionEffect extractPotionEffect(Event event, Method accessor) {
    if (potionEffectListenerBroken || accessor == null) return null;
    try {
      return (PotionEffect) accessor.invoke(event);
    } catch (ReflectiveOperationException e) {
      potionEffectListenerBroken = true;
      Messenger.warn(
          "[%s] Failed to read EntityPotionEffectEvent effect; weakness compensation is disabled.",
          getModuleName());
      return null;
    }
  }

  /** Applies configured effects and reports whether the stack accepted the adjusted metadata. */
  private boolean adjustPotion(ItemStack potionItem, boolean splash) {
    final PotionMeta potionMeta = (PotionMeta) potionItem.getItemMeta();
    if (potionMeta == null) return false;

    PotionType potionType;
    String potionTypeName;
    try {
      potionType = potionMeta.getBasePotionType();
      if (potionType == null) return false;
      potionTypeName = potionType.name();
    } catch (NoSuchMethodError e) {
      potionType = potionMeta.getBasePotionData().getType();
      potionTypeName = potionType.name();
    }

    final PotionKey potionKey = PotionKey.fromPotionMeta(potionMeta).orElse(null);
    if (potionKey == null) {
      if (!NON_EFFECT_POTION_TYPES.contains(potionTypeName)
          && warnedUnknownPotionTypes.add(potionTypeName)) {
        Messenger.warn(
            "[%s] Unknown potion type '%s' encountered; old-potion-effects will not adjust it",
            getModuleName(), potionTypeName);
      }
      return false;
    }

    final Integer duration = getPotionDuration(potionKey, splash);
    if (duration == null) {
      debug("Potion type " + potionKey.getDebugName() + " not found in config, leaving as is...");
      return false;
    }

    int amplifier = potionKey.isStrong() ? 1 : 0;

    if (potionKey.isPotion(XPotion.WEAKNESS)) {
      // Set level to 0 so that it doesn't prevent the EntityDamageByEntityEvent from being called
      // due to damage being lower than 0 as some 1.9 weapons deal less damage
      amplifier = -1;
    }

    List<PotionEffectType> potionEffects;
    try {
      potionEffects =
          potionType.getPotionEffects().stream()
              .map(PotionEffect::getType)
              .collect(Collectors.toList());
    } catch (NoSuchMethodError e) {
      potionEffects = Collections.singletonList(potionType.getEffectType());
    }

    for (PotionEffectType effectType : potionEffects) {
      potionMeta.addCustomEffect(new PotionEffect(effectType, duration, amplifier), false);
    }

    try { // For >=1.20
      potionMeta.setBasePotionType(PotionType.WATER);
    } catch (NoSuchMethodError e) {
      potionMeta.setBasePotionData(new PotionData(PotionType.WATER));
    }

    return potionItem.setItemMeta(potionMeta);
  }

  @EventHandler(ignoreCancelled = true)
  public void onDamageByEntity(OCMEntityDamageByEntityEvent event) {
    if (!event.isPrimaryMeleeAttack()) return;
    final Entity damager = event.getDamager();
    if (!isEnabled(damager, event.getDamagee())) return;

    if (event.hasWeakness()) {
      event.setIsWeaknessModifierMultiplier(module().getBoolean("weakness.multiplier"));
      final double newWeaknessModifier = module().getDouble("weakness.modifier");
      event.setWeaknessModifier(newWeaknessModifier);
      event.setWeaknessLevel(1);
      debug(
          "Old weakness modifier: " + event.getWeaknessLevel() + " New: " + newWeaknessModifier,
          damager);
    }

    final double strengthModifier = event.getStrengthModifier();

    if (strengthModifier > 0) {
      event.setIsStrengthModifierMultiplier(module().getBoolean("strength.multiplier"));
      event.setIsStrengthModifierAddend(module().getBoolean("strength.addend"));
      final double newStrengthModifier = module().getDouble("strength.modifier");
      event.setStrengthModifier(newStrengthModifier);
      debug("Old strength modifier: " + strengthModifier + " New: " + newStrengthModifier, damager);
    }
  }

  private Integer getPotionDuration(PotionKey potionKey, boolean splash) {
    final PotionDurations potionDurations = durations.get(potionKey);
    if (potionDurations == null) return null;
    final int duration = splash ? potionDurations.splash() : potionDurations.drinkable();

    debug("Potion type: " + potionKey.getDebugName() + " Duration: " + duration + " ticks");

    return duration;
  }

  private boolean detectWeaknessAmplifierClamp() {
    try {
      final PotionEffectType weakness = XPotion.WEAKNESS.get();
      if (weakness == null) return false;
      final ItemStack item = new ItemStack(Material.POTION);
      final PotionMeta meta = (PotionMeta) item.getItemMeta();
      if (meta == null) return false;
      meta.addCustomEffect(new PotionEffect(weakness, 20, -1), true);
      item.setItemMeta(meta);
      // A plain Bukkit stack can keep its meta unconverted. Storing it in a server inventory
      // builds the effect through the same native constructor that live effects use.
      final Inventory inventory = Bukkit.createInventory(null, 9);
      inventory.setItem(0, item);
      final ItemStack stored = inventory.getItem(0);
      if (stored == null) return false;
      final PotionMeta updated = (PotionMeta) stored.getItemMeta();
      if (updated == null) return false;
      final PotionEffect effect =
          updated.getCustomEffects().stream()
              .filter(potionEffect -> potionEffect.getType().equals(weakness))
              .findFirst()
              .orElse(null);
      return effect != null && effect.getAmplifier() != -1;
    } catch (Throwable ignored) {
      return false;
    }
  }

  private void syncWeaknessCompensation() {
    if (!weaknessAmplifierClamped) {
      removeWeaknessCompensation();
      return;
    }

    RegionTasks.forEachLivingEntity(plugin, this::applyWeaknessCompensation);
  }

  private void removeWeaknessCompensation() {
    RegionTasks.forEachLivingEntity(plugin, WeaknessCompensation::remove);
  }

  private void applyWeaknessCompensation(LivingEntity entity) {
    if (!isEnabled(entity)) {
      WeaknessCompensation.remove(entity);
      return;
    }
    final PotionEffectType weakness = XPotion.WEAKNESS.get();
    if (weakness == null) return;
    final PotionEffect effect = PotionEffects.getOrNull(entity, weakness);
    if (effect != null && effect.getAmplifier() >= 0) {
      WeaknessCompensation.apply(entity);
    } else {
      WeaknessCompensation.remove(entity);
    }
  }
}
