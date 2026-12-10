/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.module;

import com.cryptomorin.xseries.XAttribute;
import com.cryptomorin.xseries.XEnchantment;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.utilities.CompatibilityCapabilities;
import kernitus.plugin.OldCombatMechanics.utilities.RegionTasks;
import kernitus.plugin.OldCombatMechanics.utilities.compatibility.MythicMobsKnockbackBridge;
import kernitus.plugin.OldCombatMechanics.utilities.damage.ArrowKnockbackCompat;
import kernitus.plugin.OldCombatMechanics.utilities.damage.CombatDamageProvenance;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Entity;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

/** Reverts knockback formula to 1.8. Also disables netherite knockback resistance. */
public class ModulePlayerKnockback extends OCMModule {

  private volatile KnockbackSettings settings;

  // Knockback override for the next PlayerVelocityEvent.
  // Performance/correctness:
  // - Keep entries for at most 1 tick. If PlayerVelocityEvent does not fire, a stale entry must not
  // affect
  //   a later, unrelated velocity event (explosions, plugins, etc.).
  // Paper uses one shared cleanup task while entries exist. Folia expires each entry on its owner.
  private final Map<UUID, PendingKnockback> pendingKnockback = new ConcurrentHashMap<>();
  private final MythicMobsKnockbackBridge mythicMobsKnockbackBridge;
  private BukkitTask pendingCleanupTask;
  private long pendingTickCounter;
  private final Attribute knockbackResistanceAttribute = XAttribute.KNOCKBACK_RESISTANCE.get();

  public ModulePlayerKnockback(OCMMain plugin) {
    super(plugin, "old-player-knockback");
    mythicMobsKnockbackBridge = new MythicMobsKnockbackBridge(plugin);
    reload();
    new ArrowKnockbackCompat(plugin, this);
  }

  @Override
  public void reload() {
    pendingKnockback.clear();
    stopCleanupTaskIfIdle();
    final Object configuredFriction = module().get("knockback-friction", 2.0);
    double friction =
        configuredFriction instanceof Number
            ? ((Number) configuredFriction).doubleValue()
            : Double.NaN;
    if (!Double.isFinite(friction) || friction <= 0) {
      plugin
          .getLogger()
          .warning(
              "old-player-knockback.knockback-friction must be a positive finite number; using 2.0.");
      friction = 2.0;
    }
    settings =
        new KnockbackSettings(
            friction,
            module().getDouble("knockback-horizontal", 0.4),
            module().getDouble("knockback-vertical", 0.4),
            module().getDouble("knockback-vertical-limit", 0.4),
            module().getDouble("knockback-extra-horizontal", 0.5),
            module().getDouble("knockback-extra-vertical", 0.1),
            module().getBoolean("enable-knockback-resistance", false)
                && CompatibilityCapabilities.isKnockbackResistanceAvailable());
  }

  @EventHandler
  public void onPlayerQuit(PlayerQuitEvent e) {
    pendingKnockback.remove(e.getPlayer().getUniqueId());
    stopCleanupTaskIfIdle();
  }

  // Vanilla does its own knockback, so we need to set it again.
  // priority = lowest because we are ignoring the existing velocity, which could
  // break other plugins
  @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
  public void onPlayerVelocityEvent(PlayerVelocityEvent event) {
    final UUID uuid = event.getPlayer().getUniqueId();
    final PendingKnockback pending = pendingKnockback.remove(uuid);
    if (pending == null) return;
    if (mythicMobsKnockbackBridge.consumeNoKnockback(uuid, pending.sourceId)) {
      stopCleanupTaskIfIdle();
      return;
    }
    final Vector velocity = pending.velocity.clone();
    if (pending.nativeVelocity != null) {
      // Paper's immediate player-attack event carries its saved pre-hit vector;
      // the tracker event instead carries the actual outgoing motion.
      final Vector outgoing =
          ArrowKnockbackCompat.immediateMeleeVelocity()
              ? event.getPlayer().getVelocity()
              : event.getVelocity().clone();
      velocity.add(outgoing.subtract(pending.nativeVelocity));
    }
    event.setVelocity(velocity);
    stopCleanupTaskIfIdle();
  }

  @EventHandler
  public void onEntityDamage(EntityDamageEvent event) {
    // Disable netherite kb, the knockback resistance attribute makes the velocity
    // event not be called
    final Entity entity = event.getEntity();
    if (!(entity instanceof Player) || settings.resistance) return;
    final Player damagee = (Player) entity;
    if (!damagee.isOnline()) return;

    // This depends on the attacker's combat mode
    if (event.getCause() == EntityDamageEvent.DamageCause.ENTITY_ATTACK
        && event instanceof EntityDamageByEntityEvent) {
      final Entity damager = ((EntityDamageByEntityEvent) event).getDamager();
      if (!RegionTasks.owns(damager) || !isEnabled(damager)) return;
    } else {
      if (!isEnabled(damagee)) return;
    }

    if (event.getCause() == EntityDamageEvent.DamageCause.PROJECTILE
        && event instanceof EntityDamageByEntityEvent
        && ArrowKnockbackCompat.keepNativeArrowResistance(
            ((EntityDamageByEntityEvent) event).getDamager())) return;

    final AttributeInstance attribute =
        knockbackResistanceAttribute == null
            ? null
            : damagee.getAttribute(knockbackResistanceAttribute);
    if (attribute == null) return;
    attribute.getModifiers().forEach(attribute::removeModifier);
  }

  // Monitor priority because we don't modify anything here, but apply on velocity
  // change event
  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onEntityDamageEntity(EntityDamageByEntityEvent event) {
    if (CombatDamageProvenance.isRod(event)) return;
    final Entity damager = event.getDamager();
    if (!(damager instanceof LivingEntity) || !RegionTasks.owns(damager)) return;
    final LivingEntity attacker = (LivingEntity) damager;

    final Entity damagee = event.getEntity();
    if (!(damagee instanceof Player)) return;
    final Player victim = (Player) damagee;

    if (event.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return;
    if (event.getDamage(EntityDamageEvent.DamageModifier.BLOCKING) > 0) return;

    if (attacker instanceof HumanEntity) {
      if (!isEnabled(attacker)) return;
    } else if (!isEnabled(victim)) return;

    // Figure out base knockback direction
    Location attackerLocation = attacker.getLocation();
    Location victimLocation = victim.getLocation();
    double d0 = attackerLocation.getX() - victimLocation.getX();
    double d1;

    for (d1 = attackerLocation.getZ() - victimLocation.getZ();
        d0 * d0 + d1 * d1 < 1.0E-4D;
        d1 = (Math.random() - Math.random()) * 0.01D) {
      d0 = (Math.random() - Math.random()) * 0.01D;
    }

    final double magnitude = Math.sqrt(d0 * d0 + d1 * d1);

    // Get player knockback before any friction is applied
    final Vector playerVelocity = victim.getVelocity();
    final KnockbackSettings knockback = settings;

    // Apply friction, then add base knockback
    playerVelocity.setX(
        (playerVelocity.getX() / knockback.friction) - (d0 / magnitude * knockback.horizontal));
    playerVelocity.setY((playerVelocity.getY() / knockback.friction) + knockback.vertical);
    playerVelocity.setZ(
        (playerVelocity.getZ() / knockback.friction) - (d1 / magnitude * knockback.horizontal));

    // Calculate bonus knockback for sprinting or knockback enchantment levels
    final EntityEquipment equipment = attacker.getEquipment();
    if (equipment != null) {
      final ItemStack heldItem =
          equipment.getItemInMainHand().getType() == Material.AIR
              ? equipment.getItemInOffHand()
              : equipment.getItemInMainHand();

      int bonusKnockback;
      if (XEnchantment.KNOCKBACK.getEnchant() == null) {
        bonusKnockback = 0;
      } else {
        bonusKnockback = heldItem.getEnchantmentLevel(XEnchantment.KNOCKBACK.getEnchant());
      }
      if (attacker instanceof Player && ((Player) attacker).isSprinting()) {
        bonusKnockback++;
      }

      if (playerVelocity.getY() > knockback.verticalLimit)
        playerVelocity.setY(knockback.verticalLimit);

      if (bonusKnockback > 0) { // Apply bonus knockback
        playerVelocity.add(
            new Vector(
                (-Math.sin(attacker.getLocation().getYaw() * 3.1415927F / 180.0F)
                    * (float) bonusKnockback
                    * knockback.extraHorizontal),
                knockback.extraVertical,
                Math.cos(attacker.getLocation().getYaw() * 3.1415927F / 180.0F)
                    * (float) bonusKnockback
                    * knockback.extraHorizontal));
      }
    }

    if (knockback.resistance) {
      // Allow netherite to affect the horizontal knockback. Each piece of armour
      // yields 10% resistance
      final AttributeInstance attribute =
          knockbackResistanceAttribute == null
              ? null
              : victim.getAttribute(knockbackResistanceAttribute);
      if (attribute != null) {
        final double resistance = 1 - attribute.getValue();
        playerVelocity.multiply(new Vector(resistance, 1, resistance));
      }
    }

    final UUID victimId = victim.getUniqueId();
    if (mythicMobsKnockbackBridge.consumeNoKnockback(victimId, attacker.getUniqueId())) {
      return;
    }

    // Knockback is sent immediately in 1.8+, there is no reason to send packets
    // manually
    final PendingKnockback pending =
        new PendingKnockback(playerVelocity, attacker.getUniqueId(), pendingTickCounter + 1);
    pendingKnockback.put(victimId, pending);
    if (RegionTasks.isFolia()) {
      final Runnable expire = () -> pendingKnockback.remove(victimId, pending);
      RegionTasks.later(plugin, victim, expire, expire, 1L);
    } else {
      ensureCleanupTaskRunning();
    }
  }

  /** Reconcile a queued melee result with motion added after its final native stage. */
  public Vector arrowInput(Player victim, Vector nativeVelocity) {
    final PendingKnockback pending = pendingKnockback.get(victim.getUniqueId());
    if (pending == null || pending.nativeVelocity == null) return nativeVelocity.clone();
    return pending.velocity.clone().add(nativeVelocity.clone().subtract(pending.nativeVelocity));
  }

  /** Independently calculated legacy base; the native arrow retains ownership of Punch. */
  public Vector arrowBase(Player victim, Entity shooter, Vector input) {
    final KnockbackSettings knockback = settings;
    final Vector direction =
        shooter.getLocation().toVector().subtract(victim.getLocation().toVector()).setY(0);
    if (direction.lengthSquared() < 1.0E-4) return null;
    final Vector result =
        input
            .clone()
            .multiply(1.0 / knockback.friction)
            .subtract(direction.normalize().multiply(knockback.horizontal));
    result.setY(
        Math.min(knockback.verticalLimit, input.getY() / knockback.friction + knockback.vertical));
    if (knockback.resistance) {
      final AttributeInstance attribute =
          knockbackResistanceAttribute == null
              ? null
              : victim.getAttribute(knockbackResistanceAttribute);
      if (attribute != null)
        result.multiply(
            new Vector(
                Math.max(0, 1 - attribute.getValue()), 1, Math.max(0, 1 - attribute.getValue())));
    }
    return result;
  }

  /** Final native event snapshots prevent a queued melee replacement from erasing later arrows. */
  public void observeNativeKnockback(Player victim, Entity source, Vector outgoing, boolean arrow) {
    final PendingKnockback pending = pendingKnockback.get(victim.getUniqueId());
    if (pending == null) return;
    if (arrow) {
      // An accepted arrow has already transformed the reconciled melee input.
      // Native Punch and subsequent foreign additions remain a delta at packet time.
      pending.velocity = outgoing.clone();
      pending.nativeVelocity = outgoing.clone();
    } else if (pending.sourceId.equals(source.getUniqueId())) {
      pending.nativeVelocity = outgoing.clone();
    }
  }

  private void ensureCleanupTaskRunning() {
    if (pendingCleanupTask != null) return;
    // Keep the clock across restarts: pending entries already use this time base.

    // Delay by 1 tick so we never expire entries in the same tick they were created.
    pendingCleanupTask =
        Bukkit.getScheduler()
            .runTaskTimer(
                plugin,
                () -> {
                  pendingTickCounter++;
                  if (pendingKnockback.isEmpty()) {
                    stopCleanupTaskIfIdle();
                    return;
                  }

                  final Iterator<Map.Entry<UUID, PendingKnockback>> it =
                      pendingKnockback.entrySet().iterator();
                  while (it.hasNext()) {
                    final PendingKnockback pending = it.next().getValue();
                    if (pending == null || pending.expiresAtTick <= pendingTickCounter) {
                      it.remove();
                    }
                  }

                  stopCleanupTaskIfIdle();
                },
                1L,
                1L);
  }

  private void stopCleanupTaskIfIdle() {
    if (pendingCleanupTask == null) return;
    if (!pendingKnockback.isEmpty()) return;
    pendingCleanupTask.cancel();
    pendingCleanupTask = null;
  }

  private static final class KnockbackSettings {
    private final double friction,
        horizontal,
        vertical,
        verticalLimit,
        extraHorizontal,
        extraVertical;
    private final boolean resistance;

    private KnockbackSettings(
        double friction,
        double horizontal,
        double vertical,
        double verticalLimit,
        double extraHorizontal,
        double extraVertical,
        boolean resistance) {
      this.friction = friction;
      this.horizontal = horizontal;
      this.vertical = vertical;
      this.verticalLimit = verticalLimit;
      this.extraHorizontal = extraHorizontal;
      this.extraVertical = extraVertical;
      this.resistance = resistance;
    }
  }

  private static final class PendingKnockback {
    private Vector velocity;
    private Vector nativeVelocity;
    private final UUID sourceId;
    private final long expiresAtTick;

    private PendingKnockback(Vector velocity, UUID sourceId, long expiresAtTick) {
      // Defensive clone: callers may re-use/mutate the Vector instance.
      this.velocity = velocity == null ? new Vector() : velocity.clone();
      this.sourceId = sourceId;
      this.expiresAtTick = expiresAtTick;
    }
  }
}
