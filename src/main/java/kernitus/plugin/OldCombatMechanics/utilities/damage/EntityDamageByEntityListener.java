/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.utilities.damage;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.api.PlayerModuleOverride;
import kernitus.plugin.OldCombatMechanics.module.ModuleSwordBlocking;
import kernitus.plugin.OldCombatMechanics.module.OCMModule;
import kernitus.plugin.OldCombatMechanics.utilities.Config;
import kernitus.plugin.OldCombatMechanics.utilities.RegionTasks;
import kernitus.plugin.OldCombatMechanics.utilities.storage.PlayerModuleOverrides;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Entity;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;

public class EntityDamageByEntityListener extends OCMModule {

  private static EntityDamageByEntityListener INSTANCE;
  private volatile boolean enabled;
  private volatile boolean enabledByConfig;
  private final Map<UUID, Double> lastDamages = new ConcurrentHashMap<>();
  private final Map<UUID, Long> lastDamageExpiryTicks = new ConcurrentHashMap<>();
  private final Map<UUID, Object> regionalExpiry = new ConcurrentHashMap<>();
  private final Map<UUID, ClearedHistory> clearedNativeHistories = new ConcurrentHashMap<>();
  private volatile long historyGeneration;
  private long tickCounter;
  private final Map<EntityDamageEvent, PendingDamage> pendingDamages =
      Collections.synchronizedMap(new IdentityHashMap<>());
  private final Map<UUID, Long> acceptedDamageSequences = new ConcurrentHashMap<>();
  private final AtomicLong damageSequence = new AtomicLong();
  private int expirySweepTaskId = -1;
  private static final long EXPIRY_SWEEP_INTERVAL_TICKS = 20L;
  private static final long MIN_LAST_DAMAGE_TTL_TICKS = 20L;
  private static final String[] DAMAGE_TYPE_REGISTRIES = {"damage_type", "damage_types"};
  private static final String BYPASSES_COOLDOWN_TAG = "bypasses_cooldown";
  private static final String[] DAMAGE_MODULES = {
    "old-tool-damage",
    "old-potion-effects",
    "old-critical-hits",
    "old-armour-strength",
    "sword-blocking"
  };
  private volatile DamageSourceCooldownBypassSupport damageSourceCooldownBypassSupport;
  private final AtomicBoolean warnedImmunityRecalculation = new AtomicBoolean();

  public EntityDamageByEntityListener(OCMMain plugin) {
    super(plugin, "entity-damage-listener");
    INSTANCE = this;
    AttackCooldownSnapshot.register(plugin);
    plugin.addDisableListener(() -> AttackCooldownSnapshot.setEnabled(false));
    if (RegionTasks.isFolia()) {
      // Run after the ordered LOWEST group. A re-enabled listener can reclaim this victim first.
      Bukkit.getPluginManager()
          .registerEvent(
              EntityDamageEvent.class,
              new Listener() {},
              EventPriority.LOW,
              (listener, event) -> {
                EntityDamageEvent damage = (EntityDamageEvent) event;
                if (damage.getEntity() instanceof LivingEntity) {
                  finishHandover((LivingEntity) damage.getEntity(), damage);
                }
              },
              plugin,
              true);
    }
  }

  public static EntityDamageByEntityListener getINSTANCE() {
    return INSTANCE;
  }

  @Override
  public boolean isEnabled() {
    return enabled;
  }

  public synchronized void updateActivation() {
    boolean configured = false;
    boolean enabledByOverride = false;
    for (String moduleName : DAMAGE_MODULES) {
      configured |= Config.moduleEnabled(moduleName);
      enabledByOverride |= PlayerModuleOverrides.hasForceEnabledPlayer(moduleName);
    }
    enabledByConfig = configured;
    setEnabled(configured || enabledByOverride);
  }

  private void setEnabled(boolean enabled) {
    if (this.enabled == enabled) return;
    if (!enabled) historyGeneration++;
    // Publish capture before opening the damage path on other regions.
    if (enabled) AttackCooldownSnapshot.setEnabled(true);
    this.enabled = enabled;
    if (enabled) {
      startExpirySweeperIfNeeded();
    } else {
      AttackCooldownSnapshot.setEnabled(false);
      stopExpirySweeperIfNeeded();
      pendingDamages.clear();
      if (RegionTasks.isFolia()) {
        clearedNativeHistories.forEach(
            (id, history) -> {
              LivingEntity target = history.victim;
              if (RegionTasks.owns(target)) finishHandover(target, null);
              else RegionTasks.later(plugin, target, () -> finishHandover(target, null), 1);
            });
        // Only a victim whose native baseline was cleared needs to retain its history.
        lastDamages
            .keySet()
            .removeIf(
                id -> {
                  if (clearedNativeHistories.containsKey(id)) return false;
                  regionalExpiry.remove(id);
                  acceptedDamageSequences.remove(id);
                  return true;
                });
        return;
      }
      clearedNativeHistories.forEach(
          (uuid, history) -> {
            LivingEntity target = history.victim;
            final Double baseline = lastDamages.get(uuid);
            if (baseline == null) return;
            if (target.isValid() && target.getLastDamage() == 0 && hasImmunity(target)) {
              target.setLastDamage(baseline);
            }
          });
      clearedNativeHistories.clear();
      lastDamages.clear();
      lastDamageExpiryTicks.clear();
      regionalExpiry.clear();
      acceptedDamageSequences.clear();
    }
  }

  private void finishHandover(LivingEntity victim, EntityDamageEvent event) {
    final UUID id = victim.getUniqueId();
    final ClearedHistory history = clearedNativeHistories.get(id);
    if (history == null || history.victim != victim || history.generation == historyGeneration)
      return;
    final Double baseline = lastDamages.get(id);
    if (baseline != null
        && victim.isValid()
        && victim.getLastDamage() == 0
        && hasImmunity(victim)) {
      if (event == null || damageSourceBypassesCooldown(event)) victim.setLastDamage(baseline);
      else reconcileNativeImmunity(event, victim, baseline, false);
    }
    clearStoredDamage(id);
  }

  private void startExpirySweeperIfNeeded() {
    if (RegionTasks.isFolia()) return;
    if (expirySweepTaskId != -1) return;
    expirySweepTaskId =
        Bukkit.getScheduler()
            .scheduleSyncRepeatingTask(
                plugin,
                () -> {
                  tickCounter++;
                  if (tickCounter % EXPIRY_SWEEP_INTERVAL_TICKS != 0) return;
                  sweepExpiredEntries();
                },
                1L,
                1L);
  }

  private void stopExpirySweeperIfNeeded() {
    if (expirySweepTaskId == -1) return;
    Bukkit.getScheduler().cancelTask(expirySweepTaskId);
    expirySweepTaskId = -1;
  }

  private void touchExpiry(LivingEntity damagee) {
    final UUID uuid = damagee.getUniqueId();
    // Some implementations / test setups set maximumNoDamageTicks to 0, but damage immunity
    // bookkeeping can
    // still matter for a short period (e.g. cancelled fire ticks during invulnerability). Keep a
    // small minimum.
    final long delayTicks = Math.max(MIN_LAST_DAMAGE_TTL_TICKS, damagee.getMaximumNoDamageTicks());
    if (RegionTasks.isFolia()) {
      final Object token = new Object();
      regionalExpiry.put(uuid, token);
      final Runnable expire =
          () -> {
            if (regionalExpiry.remove(uuid, token)) clearStoredDamage(uuid);
          };
      RegionTasks.later(plugin, damagee, expire, expire, delayTicks);
      return;
    }
    final long candidateExpiry = tickCounter + delayTicks;
    final Long existingExpiry = lastDamageExpiryTicks.get(uuid);
    if (existingExpiry == null || candidateExpiry > existingExpiry) {
      lastDamageExpiryTicks.put(uuid, candidateExpiry);
    }
  }

  private void sweepExpiredEntries() {
    final Iterator<Map.Entry<UUID, Long>> it = lastDamageExpiryTicks.entrySet().iterator();
    while (it.hasNext()) {
      final Map.Entry<UUID, Long> entry = it.next();
      if (entry.getValue() > tickCounter) continue;
      final UUID uuid = entry.getKey();
      it.remove();
      lastDamages.remove(uuid);
      acceptedDamageSequences.remove(uuid);
      clearedNativeHistories.remove(uuid);
    }
  }

  @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
  public void onEntityDamage(EntityDamageEvent event) {
    if (!enabled) return;
    if (RegionTasks.isFolia() && event.getEntity() instanceof LivingEntity) {
      final UUID id = event.getEntity().getUniqueId();
      final ClearedHistory history = clearedNativeHistories.get(id);
      if (history != null && history.generation != historyGeneration) {
        synchronized (this) {
          if (!enabled) return;
          clearedNativeHistories.replace(
              id, history, new ClearedHistory(history.victim, historyGeneration));
        }
      }
    }
    if (!enabledByConfig && !hasApplicableOverride(event)) {
      reconcileNativeImmunity(event);
      return;
    }
    try (AttackCooldownSnapshot.Scope scope = AttackCooldownSnapshot.enter(event)) {
      processEntityDamage(event, BlockingDamageRecalculation.captureImmunityState(event));
    }
  }

  private static boolean hasApplicableOverride(EntityDamageEvent event) {
    final Entity victim = event.getEntity();
    if (isForceEnabled(victim, "old-armour-strength")) return true;
    if (!(event instanceof EntityDamageByEntityEvent)) return false;
    final Entity attacker = ((EntityDamageByEntityEvent) event).getDamager();
    final Entity modesetOwner = attacker instanceof HumanEntity ? attacker : victim;
    if (victim instanceof Player && isForceEnabled(modesetOwner, "sword-blocking")) return true;
    return (isForceEnabled(attacker, "old-tool-damage")
            || isForceEnabled(modesetOwner, "old-potion-effects")
            || isForceEnabled(modesetOwner, "old-critical-hits"))
        && isPrimaryMeleeAttack(event);
  }

  private static boolean isForceEnabled(Entity entity, String module) {
    return entity instanceof HumanEntity
        && (!RegionTasks.owns(entity)
            || !(entity instanceof OfflinePlayer)
            || ((OfflinePlayer) entity).isOnline())
        && PlayerModuleOverrides.getOverride(entity.getUniqueId(), module)
            == PlayerModuleOverride.FORCE_ENABLED;
  }

  private static boolean hasImmunity(LivingEntity target) {
    return (float) target.getNoDamageTicks() > (float) target.getMaximumNoDamageTicks() / 2.0F;
  }

  private void reconcileNativeImmunity(EntityDamageEvent event) {
    if (!(event.getEntity() instanceof LivingEntity)) return;
    final LivingEntity victim = (LivingEntity) event.getEntity();
    final Double baseline = resolveStoredDamage(victim);
    if (baseline == null || damageSourceBypassesCooldown(event)) return;
    if (!hasImmunity(victim)) {
      clearStoredDamage(victim);
      return;
    }

    reconcileNativeImmunity(event, victim, baseline, true);
  }

  private void reconcileNativeImmunity(
      EntityDamageEvent event, LivingEntity victim, double baseline, boolean trackHistory) {
    final double nativeHistory = victim.getLastDamage();
    final BlockingDamageRecalculation.OriginalDamage original =
        BlockingDamageRecalculation.captureImmunityState(event);
    final double incoming =
        original != null ? original.getNativeBaseline() : event.getDamage() + nativeHistory;
    if (nativeHistory != baseline) {
      victim.setLastDamage(baseline);
      if (incoming <= baseline) {
        event.setDamage(0);
        event.setCancelled(true);
        return;
      }
      if (original == null) {
        event.setDamage(incoming - baseline);
      } else if (!BlockingDamageRecalculation.replaceNativeImmunity(event, -baseline)) {
        retainOriginalNativeDamage(event, original, trackHistory);
        if (!trackHistory) victim.setLastDamage(baseline);
        return;
      }
    }
    if (trackHistory && enabled)
      pendingDamages.put(event, new PendingDamage(incoming, damageSequence.incrementAndGet()));
  }

  private void processEntityDamage(
      EntityDamageEvent event, BlockingDamageRecalculation.OriginalDamage original) {
    final Entity damagee = event.getEntity();

    if (!(event instanceof EntityDamageByEntityEvent)) {
      // Damage immunity only applies to living entities
      if (!(damagee instanceof LivingEntity)) return;
      final LivingEntity livingDamagee = ((LivingEntity) damagee);

      final Double storedDamage = lastDamages.get(livingDamagee.getUniqueId());
      debug(
          "Non-entity damage before restore: lastDamage="
              + livingDamagee.getLastDamage()
              + " stored="
              + storedDamage,
          livingDamagee);
      debug(
          "Non-entity damage before restore: lastDamage="
              + livingDamagee.getLastDamage()
              + " stored="
              + storedDamage);

      restoreLastDamage(livingDamagee);
      debug(
          "Non-entity damage after restore: lastDamage=" + livingDamagee.getLastDamage(),
          livingDamagee);
      debug("Non-entity damage after restore: lastDamage=" + livingDamagee.getLastDamage());

      double newDamage = event.getDamage(); // base damage, before defence calculations

      // Overdamage due to immunity
      // Invulnerability will cause less damage if they attack with a stronger weapon while
      // vulnerable
      // That is, the difference in damage will be dealt, but only if new attack is stronger than
      // previous one
      newDamage = checkOverdamage(livingDamagee, event, newDamage);

      if (newDamage < 0) {
        debug("Damage was " + newDamage + " setting to 0");
        newDamage = 0;
      }

      // Set damage, this should scale effects in the 1.9 way in case some of our modules are
      // disabled
      setDamageAfterImmunity(event, newDamage, 0, original);
      debug("Attack damage (before defence): " + newDamage);

    } else {
      AttackCooldownTracker.prepareAttack((EntityDamageByEntityEvent) event);
      final Entity damager = ((EntityDamageByEntityEvent) event).getDamager();

      // Call event constructor before setting lastDamage back, because we need it for calculations
      final OCMEntityDamageByEntityEvent e =
          new OCMEntityDamageByEntityEvent(
              damager,
              damagee,
              event.getCause(),
              event.getDamage(),
              isPrimaryMeleeAttack(event),
              damageSourceBypassesCooldown(event),
              BlockingDamageRecalculation.hasImmunityModifier(event));

      // Set last damage to actual value for other modules and plugins to use
      // This will be set back to 0 in MONITOR listener on the next tick to detect all potential
      // overdamages.
      // If there is large delay between last time an entity was damaged and the next damage,
      // the last damage might have been removed from the weak hash map. This is intended, as the
      // immunity
      // ticks tends to be a short period of time anyway and last damage is irrelevant after
      // immunity has expired.
      if (damagee instanceof LivingEntity) restoreLastDamage((LivingEntity) damagee);

      // Call event for the other modules to make their modifications
      plugin.getServer().getPluginManager().callEvent(e);

      if (e.isCancelled()) {
        // Projectiles bypass offensive reconstruction but still meet a raised Paper sword.
        // Preserve explicit cancellation of ordinary living-attacker OCM events.
        if (!(damager instanceof LivingEntity)) {
          final ModuleSwordBlocking swordBlocking = ModuleSwordBlocking.getInstance();
          if (swordBlocking != null) {
            final double reduction =
                swordBlocking.applyPaperBlockingReduction(
                    (EntityDamageByEntityEvent) event, event.getDamage());
            if (reduction != 0) BlockingDamageRecalculation.replaceBlocking(event, -reduction);
          }
        }
        return;
      }

      // Now we re-calculate damage modified by the modules and set it back to original event
      // Attack components order: (Base + Potion effects, scaled by attack delay) + Critical Hit +
      // (Enchantments, scaled by attack delay)
      // Hurt components order: Overdamage - Armour - Resistance - Armour enchants - Absorption
      double newDamage = e.getBaseDamage();

      if (e.isPrimaryMeleeAttack()) {
        debug("Base: " + e.getBaseDamage(), damager);
        debug("Base: " + e.getBaseDamage());

        // Weakness potion
        final double weaknessModifier = e.getWeaknessModifier() * e.getWeaknessLevel();
        final double weaknessAddend =
            e.isWeaknessModifierMultiplier() ? newDamage * weaknessModifier : weaknessModifier;
        // Don't modify newDamage yet so both potion effects are calculated off of the base damage
        debug("Weak: " + weaknessAddend);
        debug("Weak: " + weaknessAddend, damager);

        // Strength potion
        debug("Strength level: " + e.getStrengthLevel());
        debug("Strength level: " + e.getStrengthLevel(), damager);
        double strengthModifier = e.getStrengthModifier() * e.getStrengthLevel();
        if (!e.isStrengthModifierMultiplier()) newDamage += strengthModifier;
        else if (e.isStrengthModifierAddend()) newDamage *= ++strengthModifier;
        else newDamage *= strengthModifier;

        debug("Strength: " + strengthModifier);
        debug("Strength: " + strengthModifier, damager);

        newDamage += weaknessAddend;

        // Scale by attack delay
        // float currentItemAttackStrengthDelay = 1.0D / GenericAttributes.ATTACK_SPEED * 20.0D
        // attack strength ticker goes up by 1 every tick, is reset to 0 after an attack
        // float f2 = MathHelper.clamp((attackStrengthTicker + 0.5) /
        // currentItemAttackStrengthDelay, 0.0F, 1.0F);
        // f *= 0.2F + f2 * f2 * 0.8F;
        // the multiplier is equivalent to y = 0.8x^2 + 0.2
        // because x (f2) is always between 0 and 1, the multiplier will always be between 0.2 and 1
        // this implies 40 speed is the minimum to always have full attack strength
        if (damager instanceof HumanEntity) {
          final float cooldown =
              DamageUtils.getAttackCooldown.apply((HumanEntity) damager, 0.5F); // i.e. f2
          debug("Scale by attack delay: " + newDamage + " *= 0.2 + " + cooldown + "^2 * 0.8");
          newDamage *= 0.2F + cooldown * cooldown * 0.8F;
        }

        // Critical hit
        final double criticalMultiplier = e.getCriticalMultiplier();
        debug("Crit " + newDamage + " *= " + criticalMultiplier);
        newDamage *= criticalMultiplier;

        // Enchantment damage, scaled by attack cooldown
        double enchantmentDamage = e.getMobEnchantmentsDamage() + e.getSharpnessDamage();
        if (damager instanceof HumanEntity) {
          final float cooldown = DamageUtils.getAttackCooldown.apply((HumanEntity) damager, 0.5F);
          debug("Scale enchantments by attack delay: " + enchantmentDamage + " *= " + cooldown);
          enchantmentDamage *= cooldown;
        }
        newDamage += enchantmentDamage;
        debug(
            "Mob "
                + e.getMobEnchantmentsDamage()
                + " Sharp: "
                + e.getSharpnessDamage()
                + " Scaled: "
                + enchantmentDamage,
            damager);
      }

      // Paper sword blocking (consumable-based, no shield)
      final ModuleSwordBlocking swordBlocking = ModuleSwordBlocking.getInstance();
      double paperBlockReduction = 0;
      if (event instanceof EntityDamageByEntityEvent && swordBlocking != null) {
        paperBlockReduction =
            swordBlocking.applyPaperBlockingReduction((EntityDamageByEntityEvent) event, newDamage);
        if (paperBlockReduction != 0) {
          final double preBlockDamage = newDamage;
          newDamage = Math.max(0, newDamage - paperBlockReduction);
          debug(
              "Sword block (Paper): "
                  + preBlockDamage
                  + " - "
                  + paperBlockReduction
                  + " = "
                  + newDamage,
              damager);
        }
      }

      if (damagee instanceof LivingEntity) {
        // Overdamage due to immunity
        // Invulnerability will cause less damage if they attack with a stronger weapon while
        // vulnerable
        // That is, the difference in damage will be dealt, but only if new attack is stronger than
        // previous one
        // Value before overdamage will become new "last damage"
        newDamage = checkOverdamage(((LivingEntity) damagee), event, newDamage);
      }

      if (newDamage < 0) {
        debug("Damage was " + newDamage + " setting to 0", damager);
        newDamage = 0;
      }

      // Recalculate the native defences once, after immunity. Calling setDamage again
      // after replacing BLOCKING would reset the downstream native modifier functions.
      setDamageAfterImmunity(event, newDamage, paperBlockReduction, original);
      debug("New Damage: " + newDamage, damager);
      debug("Attack damage (before defence): " + newDamage);
    }
  }

  private void setDamageAfterImmunity(
      EntityDamageEvent event,
      double appliedDamage,
      double paperBlockReduction,
      BlockingDamageRecalculation.OriginalDamage original) {
    final boolean modernImmunity = BlockingDamageRecalculation.hasImmunityModifier(event);
    final double block = event.isCancelled() ? 0 : paperBlockReduction;
    final double baseDamage = Math.max(0, appliedDamage + block);
    event.setDamage(baseDamage);
    if (modernImmunity) {
      // OCM BASE already contains the immunity delta. The native function captured the
      // pre-listener history, so remove its second subtraction and update downstream defences.
      if (!removeNativeImmunity(event, original)) return;
    }
    if (block != 0 && !BlockingDamageRecalculation.replaceBlocking(event, -block)) {
      if (modernImmunity) {
        retainOriginalNativeDamage(event, original);
        return;
      }
      event.setDamage(appliedDamage);
    }
  }

  private boolean removeNativeImmunity(
      EntityDamageEvent event, BlockingDamageRecalculation.OriginalDamage original) {
    if (BlockingDamageRecalculation.removeNativeImmunity(event)) return true;
    retainOriginalNativeDamage(event, original);
    return false;
  }

  private void retainOriginalNativeDamage(
      EntityDamageEvent event, BlockingDamageRecalculation.OriginalDamage original) {
    retainOriginalNativeDamage(event, original, true);
  }

  private void retainOriginalNativeDamage(
      EntityDamageEvent event,
      BlockingDamageRecalculation.OriginalDamage original,
      boolean trackHistory) {
    final PendingDamage pending = pendingDamages.remove(event);
    if (original != null) original.restore();
    if (trackHistory
        && enabled
        && original != null
        && !event.isCancelled()
        && event.getEntity() instanceof LivingEntity) {
      // MONITOR must retain the accepted native baseline, because an earlier hit may already
      // have scheduled the usual next-tick history clear. Keep this event's ordering token.
      pendingDamages.put(
          event,
          new PendingDamage(
              original.getNativeBaseline(),
              pending != null ? pending.sequence : damageSequence.incrementAndGet()));
    }
    if (warnedImmunityRecalculation.compareAndSet(false, true)) {
      plugin
          .getLogger()
          .warning(
              "Could not recalculate native immunity defences; retaining the original native damage");
    }
  }

  private static boolean isPrimaryMeleeAttack(EntityDamageEvent event) {
    if (event.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return false;
    // Bukkit also labels attributed custom command damage ENTITY_ATTACK. Only native melee
    // types carry the attacker's offensive components; legacy APIs retain cause-based routing.
    final String key = DamageTypeTags.from(event).getKey();
    return key == null
        || key.equals("minecraft:player_attack")
        || key.equals("minecraft:mob_attack")
        || key.equals("minecraft:mob_attack_no_aggro")
        || key.equals("minecraft:sting")
        || key.equals("minecraft:mace_smash")
        || key.equals("minecraft:spear");
  }

  /**
   * Set entity's last damage to 0 a tick after the event so all overdamage attacks get through. The
   * last damage is overridden by NMS code regardless of what the actual damage is set to via
   * Spigot. Finally, the LOWEST priority listener above will set the last damage back to the
   * correct value for other plugins to use the next time the entity is damaged.
   */
  @EventHandler(priority = EventPriority.MONITOR)
  public void afterEntityDamage(EntityDamageEvent event) {
    final Entity damagee = event.getEntity();
    final PendingDamage pending = pendingDamages.remove(event);
    if (!enabled) return;
    if (pending != null && !event.isCancelled() && damagee instanceof LivingEntity) {
      final UUID uuid = damagee.getUniqueId();
      // A nested accepted event must not be overwritten when an older outer event finishes.
      if (pending.sequence > acceptedDamageSequences.getOrDefault(uuid, -1L)) {
        lastDamages.put(uuid, pending.damage);
        acceptedDamageSequences.put(uuid, pending.sequence);
        touchExpiry((LivingEntity) damagee);
      }
    }

    if (event instanceof EntityDamageByEntityEvent) {
      if (damagee instanceof LivingEntity && lastDamages.containsKey(damagee.getUniqueId())) {
        // Set last damage to 0, so we can detect attacks even by weapons with a weaker attack value
        // than what OCM would calculate
        final LivingEntity livingDamagee = (LivingEntity) damagee;
        final long generation = historyGeneration;
        RegionTasks.later(
            plugin, livingDamagee, () -> clearNativeHistory(livingDamagee, generation), 1L);
      }
    } else {
      // A rejected environmental hit must not discard a successful hit's baseline.
      if (event.isCancelled()) return;
      // if not EDBYE then we leave last damage as is
      if (damagee instanceof LivingEntity) {
        final LivingEntity livingDamagee = (LivingEntity) damagee;
        if ((float) livingDamagee.getNoDamageTicks()
                > (float) livingDamagee.getMaximumNoDamageTicks() / 2.0F
            && lastDamages.containsKey(livingDamagee.getUniqueId())) {
          debug(
              "Non-entity damage inside invulnerability window, keeping stored last damage",
              livingDamagee);
          debug("Non-entity damage inside invulnerability window, keeping stored last damage");
          return;
        }
        clearStoredDamage(livingDamagee);
      }
      debug("Non-entity damage, using default last damage", damagee);
      debug("Non-entity damage, using default last damage");
    }
  }

  // Publish a cleared history before a concurrent Folia deactivation schedules its restoration.
  private void clearNativeHistory(LivingEntity victim, long generation) {
    synchronized (this) {
      if (!enabled || generation != historyGeneration || resolveStoredDamage(victim) == null)
        return;
      victim.setLastDamage(0);
      clearedNativeHistories.put(victim.getUniqueId(), new ClearedHistory(victim, generation));
    }
    debug("Set last damage to 0", victim);
    debug("Set last damage to 0");
  }

  private static final class ClearedHistory {
    final LivingEntity victim;
    final long generation;

    ClearedHistory(LivingEntity victim, long generation) {
      this.victim = victim;
      this.generation = generation;
    }
  }

  /**
   * Restored the correct last damage for the given entity
   *
   * @param damagee The living entity to try to restore the last damage for
   */
  private void restoreLastDamage(LivingEntity damagee) {
    final Double lastStoredDamage = resolveStoredDamage(damagee);
    if (lastStoredDamage != null) {
      final LivingEntity livingDamagee = damagee;
      livingDamagee.setLastDamage(lastStoredDamage);
      lastDamages.put(livingDamagee.getUniqueId(), lastStoredDamage);
      touchExpiry(livingDamagee);
      debug("Set last damage back to " + lastStoredDamage, livingDamagee);
      debug("Set last damage back to " + lastStoredDamage);
    } else {
      debug("No stored last damage to restore", damagee);
      debug("No stored last damage to restore");
    }
  }

  private double checkOverdamage(
      LivingEntity livingDamagee, EntityDamageEvent event, double newDamage) {
    if (damageSourceBypassesCooldown(event)) {
      debug("Damage source bypasses cooldown, skipping overdamage immunity", livingDamagee);
      debug("Damage source bypasses cooldown, skipping overdamage immunity");
      return newDamage;
    }

    final double incomingDamage =
        newDamage; // base damage (before defence), used for baseline tracking
    final double newLastDamage = Math.max(0, incomingDamage);

    /*
     * Vanilla 1.12 EntityLiving#damageEntity(DamageSource, float) flow:
     * - If noDamageTicks > maxNoDamageTicks / 2:
     *     - If damage <= lastDamage -> return false (cancel)
     *     - Else call damageEntity0(source, damage - lastDamage)
     *     - Then lastDamage = damage
     * - Else:
     *     - Call damageEntity0(source, damage)
     *     - lastDamage = damage
     *     - Set noDamageTicks = maxNoDamageTicks, etc.
     *
     * This means any successful fire tick overwrites lastDamage, so we must restore
     * the correct baseline before applying our overdamage checks.
     */
    if ((float) livingDamagee.getNoDamageTicks()
        > (float) livingDamagee.getMaximumNoDamageTicks() / 2.0F) {
      // Last damage was either set to correct value above in this listener, or we're using the
      // server's value
      // If other plugins later modify BASE damage, they should either be taking last damage into
      // account,
      // or ignoring the event if it is cancelled
      final Double storedDamage = resolveStoredDamage(livingDamagee);
      final double lastDamage = storedDamage != null ? storedDamage : livingDamagee.getLastDamage();
      if (newDamage <= lastDamage) {
        event.setDamage(0);
        event.setCancelled(true);
        debug("Was fake overdamage, cancelling " + newDamage + " <= " + lastDamage);
        // Do not overwrite the stored baseline with this cancelled damage (e.g. fire tick),
        // otherwise the next attack can incorrectly bypass immunity.
        lastDamages.put(livingDamagee.getUniqueId(), lastDamage);
        touchExpiry(livingDamagee);
        return 0;
      }

      debug("Overdamage: " + newDamage + " - " + lastDamage);
      // We must subtract previous damage from new weapon damage for this attack
      newDamage -= lastDamage;

      debug(
          "Last damage "
              + lastDamage
              + " new damage: "
              + newLastDamage
              + " applied: "
              + newDamage
              + " ticks: "
              + livingDamagee.getNoDamageTicks()
              + " /"
              + livingDamagee.getMaximumNoDamageTicks());
    }
    // Other plugins can still reject this hit. Commit its baseline only at MONITOR,
    // so cancelled hits cannot suppress later or nested accepted damage.
    pendingDamages.put(event, new PendingDamage(newLastDamage, damageSequence.incrementAndGet()));

    return newDamage;
  }

  private Double resolveStoredDamage(LivingEntity damagee) {
    final UUID uuid = damagee.getUniqueId();
    final Long expiresAtTick = lastDamageExpiryTicks.get(uuid);
    if (expiresAtTick != null && expiresAtTick <= tickCounter) {
      lastDamageExpiryTicks.remove(uuid);
      lastDamages.remove(uuid);
      acceptedDamageSequences.remove(uuid);
      clearedNativeHistories.remove(uuid);
      return null;
    }
    return lastDamages.get(uuid);
  }

  private void clearStoredDamage(LivingEntity damagee) {
    clearStoredDamage(damagee.getUniqueId());
  }

  private void clearStoredDamage(UUID uuid) {
    lastDamageExpiryTicks.remove(uuid);
    regionalExpiry.remove(uuid);
    lastDamages.remove(uuid);
    acceptedDamageSequences.remove(uuid);
    clearedNativeHistories.remove(uuid);
  }

  private static final class PendingDamage {
    private final double damage;
    private final long sequence;

    private PendingDamage(double damage, long sequence) {
      this.damage = damage;
      this.sequence = sequence;
    }
  }

  private boolean damageSourceBypassesCooldown(EntityDamageEvent event) {
    if (damageSourceCooldownBypassSupport == null) {
      damageSourceCooldownBypassSupport = DamageSourceCooldownBypassSupport.create();
    }
    return damageSourceCooldownBypassSupport.isBypassed(event);
  }

  private static final class DamageSourceCooldownBypassSupport {
    private final Method getDamageSourceMethod;
    private final Method getDamageTypeMethod;
    private final Method isTaggedMethod;
    private final Object bypassesCooldownTag;

    private DamageSourceCooldownBypassSupport(
        Method getDamageSourceMethod,
        Method getDamageTypeMethod,
        Method isTaggedMethod,
        Object bypassesCooldownTag) {
      this.getDamageSourceMethod = getDamageSourceMethod;
      this.getDamageTypeMethod = getDamageTypeMethod;
      this.isTaggedMethod = isTaggedMethod;
      this.bypassesCooldownTag = bypassesCooldownTag;
    }

    private static DamageSourceCooldownBypassSupport create() {
      try {
        final Class<?> damageSourceClass = Class.forName("org.bukkit.damage.DamageSource");
        final Class<?> damageTypeClass = Class.forName("org.bukkit.damage.DamageType");
        final Method getDamageSourceMethod = EntityDamageEvent.class.getMethod("getDamageSource");
        final Method getDamageTypeMethod = damageSourceClass.getMethod("getDamageType");
        final Object tag = findBypassesCooldownTag(damageTypeClass);
        if (tag == null) return unsupported();
        final Method isTaggedMethod = findIsTaggedMethod(tag);
        if (isTaggedMethod == null) return unsupported();
        return new DamageSourceCooldownBypassSupport(
            getDamageSourceMethod, getDamageTypeMethod, isTaggedMethod, tag);
      } catch (ClassNotFoundException | NoSuchMethodException ignored) {
        return unsupported();
      } catch (Exception ignored) {
        return unsupported();
      }
    }

    private static DamageSourceCooldownBypassSupport unsupported() {
      return new DamageSourceCooldownBypassSupport(null, null, null, null);
    }

    private static Object findBypassesCooldownTag(Class<?> damageTypeClass) {
      for (String registry : DAMAGE_TYPE_REGISTRIES) {
        try {
          final Object tag =
              Bukkit.class
                  .getMethod("getTag", String.class, NamespacedKey.class, Class.class)
                  .invoke(
                      null,
                      registry,
                      NamespacedKey.minecraft(BYPASSES_COOLDOWN_TAG),
                      damageTypeClass);
          if (tag != null) return tag;
        } catch (Exception ignored) {
          // Try the next registry spelling; older APIs may not expose damage-type tags at all.
        }
      }
      return null;
    }

    private static Method findIsTaggedMethod(Object tag) {
      for (Method method : tag.getClass().getMethods()) {
        if (!"isTagged".equals(method.getName()) || method.getParameterTypes().length != 1)
          continue;
        return method;
      }
      return null;
    }

    private boolean isBypassed(EntityDamageEvent event) {
      if (bypassesCooldownTag == null) return false;
      try {
        final Object damageSource = getDamageSourceMethod.invoke(event);
        if (damageSource == null) return false;
        final Object damageType = getDamageTypeMethod.invoke(damageSource);
        if (damageType == null) return false;
        return Boolean.TRUE.equals(isTaggedMethod.invoke(bypassesCooldownTag, damageType));
      } catch (Exception ignored) {
        return false;
      }
    }
  }
}
