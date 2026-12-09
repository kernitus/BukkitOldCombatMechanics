/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.module;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.utilities.Messenger;
import kernitus.plugin.OldCombatMechanics.utilities.RegionTasks;
import kernitus.plugin.OldCombatMechanics.utilities.damage.BlockingDamageRecalculation;
import kernitus.plugin.OldCombatMechanics.utilities.damage.CombatDamageProvenance;
import kernitus.plugin.OldCombatMechanics.utilities.damage.DamageTypeTags;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.entity.EntityDamageEvent.DamageModifier;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

/** Allows customising the shield damage reduction percentages. */
public class ModuleShieldDamageReduction extends OCMModule {

  private volatile Reduction generalReduction;
  private volatile Reduction projectileReduction;

  // When a hit is fully blocked (0 final damage), vanilla can still damage armour durability.
  // We cancel that armour durability for one tick only (just long enough for PlayerItemDamageEvent
  // to fire).
  //
  // Paper uses one shared cleanup task while entries exist. Folia expires each entry on its owner.
  private final Map<UUID, FullyBlockedArmour> fullyBlocked = new ConcurrentHashMap<>();
  private BukkitTask fullyBlockedCleanupTask;
  private long fullyBlockedTickCounter;
  private final AtomicBoolean warnedRecalculationUnavailable = new AtomicBoolean();

  public ModuleShieldDamageReduction(OCMMain plugin) {
    super(plugin, "shield-damage-reduction");
    reload();
  }

  @Override
  public void reload() {
    generalReduction =
        new Reduction(
            module().getInt("generalDamageReductionAmount", 1),
            module().getInt("generalDamageReductionPercentage", 50));
    projectileReduction =
        new Reduction(
            module().getInt("projectileDamageReductionAmount", 1),
            module().getInt("projectileDamageReductionPercentage", 50));
  }

  @EventHandler(priority = EventPriority.LOWEST)
  public void onItemDamage(PlayerItemDamageEvent e) {
    final Player player = e.getPlayer();
    if (isOfflinePlayerReference(player)) return;
    // Shield-blocked armour wear is defender-owned, even when a player attacker caused it.
    if (!isEnabled(player)) return;
    final UUID uuid = player.getUniqueId();
    final ItemStack item = e.getItem();

    if (fullyBlocked.containsKey(uuid)) {
      final FullyBlockedArmour data = fullyBlocked.get(uuid);
      if (data == null) return;
      final List<ItemStack> armour = data.armour;
      // ItemStack.equals() checks material, durability and quantity to make sure nothing changed in
      // the meantime
      // We're checking all the pieces this way just in case they're wearing two helmets or
      // something strange
      final List<ItemStack> matchedPieces =
          armour.stream().filter(piece -> piece.equals(item)).collect(Collectors.toList());
      armour.removeAll(matchedPieces);
      debug("Ignoring armour durability damage due to full block", player);
      if (!matchedPieces.isEmpty()) {
        e.setCancelled(true);
      }
    }
  }

  @EventHandler(priority = EventPriority.LOWEST)
  public void onHit(EntityDamageByEntityEvent e) {
    final Entity entity = e.getEntity();

    if (!(entity instanceof Player)) return;

    final Player player = (Player) entity;
    if (isOfflinePlayerReference(player)) return;

    // Shield reduction is defender-owned, even when the incoming hit has a player attacker.
    if (!isEnabled(player)) return;

    // Paper sword blocking sets the BLOCKING modifier to emulate 1.8 sword blocking. This module is
    // for
    // shield blocking only; do not double-apply a second reduction when the player is blocking with
    // a sword.
    final ModuleSwordBlocking swordBlocking = ModuleSwordBlocking.getInstance();
    if (swordBlocking != null && swordBlocking.isPaperSwordBlocking(player)) return;

    // Blocking is calculated after base and hard hat, and before armour etc.
    final double baseDamage =
        e.getDamage(DamageModifier.BASE) + e.getDamage(DamageModifier.HARD_HAT);
    if (!shieldBlockedDamage(baseDamage, e.getDamage(DamageModifier.BLOCKING))) return;

    final double damageReduction =
        CombatDamageProvenance.isUnchangedChip(e, baseDamage)
            ? 0
            : getDamageReduction(
                baseDamage,
                DamageTypeTags.from(e)
                    .matches("is_projectile", e.getCause() == DamageCause.PROJECTILE));
    if (!BlockingDamageRecalculation.replaceBlocking(e, -damageReduction)) {
      if (warnedRecalculationUnavailable.compareAndSet(false, true)) {
        Messenger.warn(
            "Shield damage reduction could not recalculate this server's defences; retaining the original block");
      }
      return;
    }
    final double currentDamage = baseDamage - damageReduction;

    debug("Blocking: " + baseDamage + " - " + damageReduction + " = " + currentDamage, player);
    debug("Blocking: " + baseDamage + " - " + damageReduction + " = " + currentDamage);

    final UUID uuid = player.getUniqueId();

    if (currentDamage <= 0) { // Make sure armour is not damaged if fully blocked
      final List<ItemStack> armour =
          Arrays.stream(player.getInventory().getArmorContents())
              .filter(Objects::nonNull)
              .collect(Collectors.toList());
      final FullyBlockedArmour data = new FullyBlockedArmour(armour, fullyBlockedTickCounter + 1L);
      fullyBlocked.put(uuid, data);
      if (RegionTasks.isFolia()) {
        final Runnable expire = () -> fullyBlocked.remove(uuid, data);
        RegionTasks.later(plugin, player, expire, expire, 1L);
      } else {
        ensureFullyBlockedCleanupTaskRunning();
      }
    }
  }

  private void ensureFullyBlockedCleanupTaskRunning() {
    if (fullyBlockedCleanupTask != null) return;
    // Keep the clock across restarts: pending entries already use this time base.

    fullyBlockedCleanupTask =
        Bukkit.getScheduler()
            .runTaskTimer(
                plugin,
                () -> {
                  fullyBlockedTickCounter++;
                  if (fullyBlocked.isEmpty()) {
                    stopFullyBlockedCleanupTaskIfIdle();
                    return;
                  }

                  final Iterator<Map.Entry<UUID, FullyBlockedArmour>> it =
                      fullyBlocked.entrySet().iterator();
                  while (it.hasNext()) {
                    final FullyBlockedArmour data = it.next().getValue();
                    if (data == null || data.expiresAtTick <= fullyBlockedTickCounter) {
                      it.remove();
                    }
                  }

                  stopFullyBlockedCleanupTaskIfIdle();
                },
                1L,
                1L);
  }

  private static boolean isOfflinePlayerReference(Player player) {
    return player instanceof OfflinePlayer && !((OfflinePlayer) player).isOnline();
  }

  private void stopFullyBlockedCleanupTaskIfIdle() {
    if (fullyBlockedCleanupTask == null) return;
    if (!fullyBlocked.isEmpty()) return;
    fullyBlockedCleanupTask.cancel();
    fullyBlockedCleanupTask = null;
  }

  private static final class FullyBlockedArmour {
    private final List<ItemStack> armour;
    private final long expiresAtTick;

    private FullyBlockedArmour(List<ItemStack> armour, long expiresAtTick) {
      this.armour = armour;
      this.expiresAtTick = expiresAtTick;
    }
  }

  private double getDamageReduction(double damage, boolean projectile) {
    if (damage <= 0) return 0;
    // EntityPlayer.damageEntity in MCP 1.8.9 applies (damage + 1) / 2 to positive hits.
    // The resulting reduction is signed: small positive hits become larger.
    final Reduction reduction = projectile ? projectileReduction : generalReduction;
    return (damage - reduction.amount) * (reduction.percentage / 100.0);
  }

  private static final class Reduction {
    private final int amount, percentage;

    private Reduction(int amount, int percentage) {
      this.amount = amount;
      this.percentage = percentage;
    }
  }

  private boolean shieldBlockedDamage(double attackDamage, double blockingReduction) {
    // The native reduction establishes that this source actually met the shield.
    return attackDamage > 0 && blockingReduction < 0;
  }
}
