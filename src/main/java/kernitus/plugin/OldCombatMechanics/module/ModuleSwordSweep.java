/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.module;

import com.cryptomorin.xseries.XEnchantment;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.utilities.PaperPlatform;
import kernitus.plugin.OldCombatMechanics.utilities.damage.NewWeaponDamage;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

/** A module to disable the sweep attack. */
public class ModuleSwordSweep extends OCMModule {

  // Attackers whose primary hit has been seen, mapped to that hit's victim. Keyed by attacker
  // rather than Location because yaw and pitch make Location unstable. Cleared by the attacker's
  // next arm swing and one tick after the first entry.
  private final Map<UUID, UUID> primaryVictims = new HashMap<>();
  private final DamageCause sweepDamageCause;
  // Recent Spigot builds report secondary sweep hits as ENTITY_ATTACK even though the sweep cause
  // exists. Paper marks them, so the cause alone is reliable there. Cleared for good once the
  // server is seen to mark a sweep that follows a primary hit.
  private boolean guessUnmarkedSweeps;
  private BukkitTask pendingClearTask;

  public ModuleSwordSweep(OCMMain plugin) {
    super(plugin, "disable-sword-sweep");

    DamageCause cause;
    try {
      // Available from 1.11 onwards
      cause = DamageCause.valueOf("ENTITY_SWEEP_ATTACK");
    } catch (IllegalArgumentException e) {
      cause = null;
    }
    sweepDamageCause = cause;
    guessUnmarkedSweeps =
        sweepDamageCause != null
            && !PaperPlatform.isAvailable(plugin.getServer().getClass().getClassLoader());

    reload();
  }

  @Override
  public void reload() {
    if (pendingClearTask != null) {
      pendingClearTask.cancel();
      pendingClearTask = null;
    }
    primaryVictims.clear();
  }

  // Changed from HIGHEST to LOWEST to support DamageIndicator plugin
  @EventHandler(priority = EventPriority.LOWEST)
  public void onEntityDamaged(EntityDamageByEntityEvent e) {
    final Entity damager = e.getDamager();

    if (!(damager instanceof Player)) return;
    if (!isEnabled(damager, e.getEntity())) return;

    if (sweepDamageCause != null) {
      if (e.getCause() == sweepDamageCause) {
        // A marked sweep that follows a recorded primary hit shows the server marks its own.
        if (guessUnmarkedSweeps && primaryVictims.containsKey(damager.getUniqueId())) {
          guessUnmarkedSweeps = false;
        }
        e.setCancelled(true);
        debug("Sweep cancelled", damager);
      } else if (guessUnmarkedSweeps && isUnmarkedSweep(e, (Player) damager)) {
        e.setCancelled(true);
        debug("Unmarked sweep cancelled", damager);
      }
      return;
    }

    final Player attacker = (Player) e.getDamager();
    final ItemStack weapon = attacker.getInventory().getItemInMainHand();

    if (isHoldingSword(weapon.getType())) onSwordAttack(e, attacker, weapon);
  }

  /**
   * Records the victim of a player's first accepted native melee hit in each tick. Damage dealt
   * through Bukkit's damage API, such as OCM's rod damage or another plugin's, cannot sweep and is
   * not recorded, and neither is a primary hit that was cancelled.
   */
  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onPrimaryAttack(EntityDamageByEntityEvent e) {
    if (!guessUnmarkedSweeps || e.getCause() != DamageCause.ENTITY_ATTACK) return;
    final Entity damager = e.getDamager();
    if (!(damager instanceof Player)) return;
    if (!isHoldingSword(((Player) damager).getInventory().getItemInMainHand().getType())) return;
    if (primaryVictims.containsKey(damager.getUniqueId()) || isDamageApiCall()) return;

    primaryVictims.put(damager.getUniqueId(), e.getEntity().getUniqueId());
    scheduleClearNextTickIfNeeded();
  }

  /**
   * A client swings its arm for every attack, so a swing separates one attack from the next. Hits
   * that follow the recorded primary hit before the next swing belong to the same attack.
   */
  @EventHandler(priority = EventPriority.MONITOR)
  public void onArmSwing(PlayerAnimationEvent e) {
    if (!guessUnmarkedSweeps || primaryVictims.isEmpty()) return;
    primaryVictims.remove(e.getPlayer().getUniqueId());
  }

  /**
   * A sword hit on a different victim that belongs to the same attack as the attacker's recorded
   * primary hit. The vanilla sweep damage depends on attack strength, attack damage attributes and
   * damage enchantments, so its amount is not compared.
   */
  private boolean isUnmarkedSweep(EntityDamageByEntityEvent e, Player attacker) {
    if (primaryVictims.isEmpty() || e.getCause() != DamageCause.ENTITY_ATTACK) return false;
    final UUID primaryVictim = primaryVictims.get(attacker.getUniqueId());
    return primaryVictim != null
        && !primaryVictim.equals(e.getEntity().getUniqueId())
        && isHoldingSword(attacker.getInventory().getItemInMainHand().getType())
        && !isDamageApiCall();
  }

  /**
   * Whether a plugin dealt this damage through Bukkit's damage API, which also reports
   * ENTITY_ATTACK for a player source. Only reached for an attacker's first sword hit in a tick and
   * for a hit that would otherwise be cancelled, while sweeps are being guessed.
   */
  private static boolean isDamageApiCall() {
    for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
      if (frame.getMethodName().equals("damage")
          && frame.getClassName().startsWith("org.bukkit.craftbukkit.")) return true;
    }
    return false;
  }

  private void onSwordAttack(EntityDamageByEntityEvent e, Player attacker, ItemStack weapon) {
    // Servers without a sweep cause: a hit with exactly the vanilla sweep damage that follows
    // another hit from the same attacker in the same tick is treated as a sweep.
    int level = 0;

    final Enchantment sweepingEdge = XEnchantment.SWEEPING_EDGE.getEnchant();
    if (sweepingEdge != null) {
      level = weapon.getEnchantmentLevel(sweepingEdge);
    }

    final Float baseDamage = NewWeaponDamage.getDamageOrNull(weapon.getType());
    if (baseDamage == null) {
      debug(
          "Unknown sword in NewWeaponDamage: " + weapon.getType() + " (passing through)", attacker);
      return;
    }
    final float damage = baseDamage * level / (level + 1) + 1;

    if (e.getDamage() == damage) {
      // Possibly a sword-sweep attack
      if (primaryVictims.containsKey(attacker.getUniqueId())) {
        debug("Cancelling sweep...", attacker);
        e.setCancelled(true);
      }
    } else {
      primaryVictims.putIfAbsent(attacker.getUniqueId(), e.getEntity().getUniqueId());
      scheduleClearNextTickIfNeeded();
    }
  }

  private void scheduleClearNextTickIfNeeded() {
    if (pendingClearTask != null) return;
    pendingClearTask =
        Bukkit.getScheduler()
            .runTaskLater(
                plugin,
                () -> {
                  primaryVictims.clear();
                  pendingClearTask = null;
                },
                1L);
  }

  private boolean isHoldingSword(Material mat) {
    return mat.toString().endsWith("_SWORD");
  }
}
