/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.module;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.utilities.Config;
import kernitus.plugin.OldCombatMechanics.utilities.RegionTasks;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;

public class ModuleAttackFrequency extends OCMModule {

  private static final int DEFAULT_DELAY = 20;
  private final Map<UUID, Delay> playerDelays = new ConcurrentHashMap<>();
  private volatile int playerDelay, mobDelay;

  public ModuleAttackFrequency(OCMMain plugin) {
    super(plugin, "attack-frequency");
    readDelays();
    // Keep cleanup registered while reload changes reach players.
    Bukkit.getPluginManager()
        .registerEvent(
            PlayerQuitEvent.class,
            new Listener() {},
            EventPriority.HIGH,
            (listener, event) -> restorePlayerDelay(((PlayerQuitEvent) event).getPlayer()),
            plugin);
  }

  private void readDelays() {
    playerDelay = module().getInt("playerDelay");
    mobDelay = module().getInt("mobDelay");
  }

  @Override
  public void reload() {
    readDelays();
    RegionTasks.forEachLivingEntity(
        plugin,
        entity -> {
          if (entity instanceof Player) {
            updatePlayerDelay((Player) entity, true);
          } else {
            entity.setMaximumNoDamageTicks(isEnabled(entity.getWorld()) ? mobDelay : DEFAULT_DELAY);
          }
        });
  }

  @EventHandler
  public void onPlayerJoin(PlayerJoinEvent e) {
    updatePlayerDelay(e.getPlayer(), true);
  }

  @EventHandler
  public void onPlayerChangeWorld(PlayerChangedWorldEvent e) {
    updatePlayerDelay(e.getPlayer(), true);
  }

  @EventHandler
  public void onPlayerRespawn(PlayerRespawnEvent e) {
    updatePlayerDelay(e.getPlayer(), true);
  }

  @Override
  public void onModesetChange(Player player) {
    updatePlayerDelay(player, false);
  }

  private void updatePlayerDelay(Player player, boolean reapply) {
    if (!isEnabled(player)) {
      restorePlayerDelay(player);
      return;
    }

    final UUID id = player.getUniqueId();
    final Delay previous = playerDelays.get(id);
    // A modeset or API update can leave this module enabled.
    if (previous != null && !reapply) return;

    final int live = player.getMaximumNoDamageTicks();
    final int delay = playerDelay;
    if (previous != null && previous.written == live && live == delay) return;

    final int original = previous != null && previous.written == live ? previous.original : live;
    if (live != delay) setDelay(player, delay);
    playerDelays.put(id, new Delay(original, delay));
  }

  private void restorePlayerDelay(Player player) {
    final Delay owned = playerDelays.remove(player.getUniqueId());
    if (owned != null
        && owned.original != owned.written
        && player.getMaximumNoDamageTicks() == owned.written) {
      setDelay(player, owned.original);
    }
  }

  private static final class Delay {
    final int original;
    final int written;

    Delay(int original, int written) {
      this.original = original;
      this.written = written;
    }
  }

  private void setDelay(Player player, int delay) {
    player.setMaximumNoDamageTicks(delay);
    if (Config.debugEnabled()) debug("Set hit delay to " + delay, player);
  }

  @EventHandler
  public void onCreatureSpawn(CreatureSpawnEvent e) {
    final LivingEntity livingEntity = e.getEntity();
    final World world = livingEntity.getWorld();
    if (isEnabled(world)) livingEntity.setMaximumNoDamageTicks(mobDelay);
  }

  @EventHandler
  public void onEntityTeleportEvent(EntityTeleportEvent e) {
    // This event is only fired for non-player entities
    final Entity entity = e.getEntity();
    if (!(entity instanceof LivingEntity)) return;
    final LivingEntity livingEntity = (LivingEntity) entity;

    final World fromWorld = e.getFrom().getWorld();
    final Location toLocation = e.getTo();
    if (toLocation == null) return;
    final World toWorld = toLocation.getWorld();
    if (fromWorld.getUID() != toWorld.getUID())
      livingEntity.setMaximumNoDamageTicks(isEnabled(toWorld) ? mobDelay : DEFAULT_DELAY);
  }
}
