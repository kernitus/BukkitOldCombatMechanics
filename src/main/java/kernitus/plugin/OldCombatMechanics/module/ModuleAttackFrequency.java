/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.module;

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.utilities.CompatibilityCapabilities;
import kernitus.plugin.OldCombatMechanics.utilities.Config;
import kernitus.plugin.OldCombatMechanics.utilities.RegionTasks;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;

public class ModuleAttackFrequency extends OCMModule {

  // Paper's event reports every mob entering a world. Elsewhere spawn and load events report most
  // arrivals, but not a mob moved between worlds where the transfer fires no spawn event.
  private static final boolean ENTITY_ADD_EVENT_AVAILABLE =
      CompatibilityCapabilities.isBukkitClassAvailable(
          "com.destroystokyo.paper.event.entity.EntityAddToWorldEvent");
  private static final boolean ENTITIES_LOAD_EVENT_AVAILABLE =
      CompatibilityCapabilities.isBukkitClassAvailable("org.bukkit.event.world.EntitiesLoadEvent");

  private final Map<UUID, Delay> playerDelays = new ConcurrentHashMap<>();
  // Bukkit keeps the wrapper while the mob is loaded. A record must not keep an unloaded mob alive.
  private final Map<LivingEntity, Delay> mobDelays =
      Collections.synchronizedMap(new WeakHashMap<>());
  private volatile int playerDelay, mobDelay;
  private final Listener arrivals = arrivalListener();

  public ModuleAttackFrequency(OCMMain plugin) {
    super(plugin, "attack-frequency");
    readDelays();
    // Folia shutdown cannot schedule writes on the regions that own these mobs.
    if (!RegionTasks.isFolia()) plugin.addDisableListener(this::restoreMobDelays);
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
            updateMobDelay(entity, entity.getWorld());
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

  @Override
  public void onListenerStateChanged(boolean enabled) {
    if (enabled) Bukkit.getPluginManager().registerEvents(arrivals, plugin);
    else HandlerList.unregisterAll(arrivals);
  }

  private Listener arrivalListener() {
    if (ENTITY_ADD_EVENT_AVAILABLE) return new EntityAddedListener();
    if (ENTITIES_LOAD_EVENT_AVAILABLE) return new EntitiesLoadedListener();
    return new ChunkLoadedListener();
  }

  private void onMobArrived(Entity entity) {
    if (!(entity instanceof LivingEntity) || entity instanceof Player) return;

    // Cross-world transfers can recreate the native entity and lose its previous delay.
    RegionTasks.onEntity(
        plugin, entity, () -> updateMobDelay((LivingEntity) entity, entity.getWorld()));
  }

  // Kept apart so Bukkit can register the module's other handlers when the event class is absent.
  private final class EntityAddedListener implements Listener {
    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityAdded(EntityAddToWorldEvent e) {
      onMobArrived(e.getEntity());
    }
  }

  // Bukkit fires this for spawned living entities other than players, before adding them to the
  // world. Mobs placed by world generation arrive with their chunk instead.
  private class SpawnListener implements Listener {
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCreatureSpawn(CreatureSpawnEvent e) {
      onMobArrived(e.getEntity());
    }
  }

  // Stored entities do not keep the native delay, so each load needs it again.
  private final class EntitiesLoadedListener extends SpawnListener {
    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesLoad(EntitiesLoadEvent e) {
      for (Entity entity : e.getEntities()) onMobArrived(entity);
    }
  }

  // Servers without EntitiesLoadEvent add a chunk's stored entities to the world before this event.
  private final class ChunkLoadedListener extends SpawnListener {
    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent e) {
      for (Entity entity : e.getChunk().getEntities()) onMobArrived(entity);
    }
  }

  private void updateMobDelay(LivingEntity mob, World world) {
    if (!isEnabled(world)) {
      restoreMobDelay(mob, mobDelays.remove(mob));
      return;
    }

    final int live = mob.getMaximumNoDamageTicks();
    final int delay = mobDelay;
    final Delay previous = mobDelays.get(mob);
    if (live == delay) {
      if (previous != null && previous.written != live) mobDelays.remove(mob);
      return;
    }

    final int original = previous != null && previous.written == live ? previous.original : live;
    mob.setMaximumNoDamageTicks(delay);
    mobDelays.put(mob, new Delay(original, delay));
  }

  private static void restoreMobDelay(LivingEntity mob, Delay owned) {
    if (owned != null && mob.getMaximumNoDamageTicks() == owned.written) {
      mob.setMaximumNoDamageTicks(owned.original);
    }
  }

  private void restoreMobDelays() {
    mobDelays.forEach(
        (mob, owned) -> {
          if (mob.isValid()) restoreMobDelay(mob, owned);
        });
    mobDelays.clear();
  }
}
