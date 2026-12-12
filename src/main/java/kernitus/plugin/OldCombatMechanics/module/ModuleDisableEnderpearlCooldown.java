/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.module;

import com.cryptomorin.xseries.XSound;
import io.papermc.paper.event.player.PlayerItemCooldownEvent;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.utilities.Messenger;
import kernitus.plugin.OldCombatMechanics.utilities.reflection.Reflector;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.SoundCategory;
import org.bukkit.Statistic;
import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerStatisticIncrementEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.projectiles.ProjectileSource;
import org.bukkit.util.Vector;

/** Allows you to throw enderpearls as often as you like, not only after a cooldown. */
public class ModuleDisableEnderpearlCooldown extends OCMModule {

  /**
   * Contains players that threw an ender pearl. As the handler calls launchProjectile, which also
   * calls ProjectileLaunchEvent, we need to ignore that event call.
   */
  private final Set<UUID> ignoredPlayers = ConcurrentHashMap.newKeySet();

  private final boolean nativeCooldownHook;
  private final boolean earlyNativeConsumption;
  private final EarlyCooldown earlyCooldown;
  private boolean earlyCooldownWarning;
  private Clock clock = Clock.systemUTC();
  private volatile Cooldown settings;

  private static final class Cooldown {
    final int seconds;
    final String message;
    final Map<UUID, Instant> lastLaunched;

    Cooldown(int seconds, String message, Cooldown previous) {
      this.seconds = seconds;
      this.message = message;
      lastLaunched =
          previous != null && previous.seconds > 0 && seconds > 0
              ? previous.lastLaunched
              : new ConcurrentHashMap<>();
    }
  }

  private static ModuleDisableEnderpearlCooldown INSTANCE;

  public ModuleDisableEnderpearlCooldown(OCMMain plugin) {
    super(plugin, "disable-enderpearl-cooldown");
    INSTANCE = this;
    nativeCooldownHook = registerNativeCooldownHook();
    earlyNativeConsumption = !nativeCooldownHook && lacksBukkitCooldownApi();
    earlyCooldown = earlyNativeConsumption ? findEarlyCooldown() : null;
    reload();
  }

  public void reload() {
    settings =
        new Cooldown(
            module().getInt("cooldown"),
            module().getBoolean("showMessage") ? module().getString("message") : null,
            settings);
  }

  public static ModuleDisableEnderpearlCooldown getInstance() {
    return INSTANCE;
  }

  private boolean registerNativeCooldownHook() {
    try {
      NativeCooldownHook.register(plugin, this);
      return true;
    } catch (NoClassDefFoundError missingEvent) {
      return false;
    }
  }

  // Keep the optional Paper event signature out of the module's registered listener methods.
  private static final class NativeCooldownHook {
    private static void register(OCMMain plugin, ModuleDisableEnderpearlCooldown module) {
      plugin
          .getServer()
          .getPluginManager()
          .registerEvent(
              PlayerItemCooldownEvent.class,
              new Listener() {},
              EventPriority.HIGHEST,
              (listener, raw) -> {
                if (!(raw instanceof PlayerItemCooldownEvent)) return;
                PlayerItemCooldownEvent event = (PlayerItemCooldownEvent) raw;
                if (event.getType() == Material.ENDER_PEARL
                    && event.getCooldown() > 0
                    && module.isEnabled(event.getPlayer())
                    && fromNativePearlUse()) {
                  event.setCancelled(true);
                }
              },
              plugin,
              true);
    }
  }

  private static boolean fromNativePearlUse() {
    // Paper also fires item cooldown events for Bukkit cooldown writes and exposes no cause.
    int listenerDepth = 0;
    for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
      final String type = frame.getClassName();
      if (type.equals("org.bukkit.plugin.RegisteredListener")
          && frame.getMethodName().equals("callEvent")
          && ++listenerDepth > 1) return false;
      if (type.startsWith("org.bukkit.craftbukkit.") && frame.getMethodName().equals("setCooldown"))
        return false;
      if (type.startsWith("net.minecraft.")
          && (type.endsWith(".ItemEnderPearl")
              || type.endsWith(".EnderpearlItem")
              || type.equals("net.minecraft.world.item.component.UseCooldown"))) return true;
    }
    return false;
  }

  private static boolean lacksBukkitCooldownApi() {
    try {
      Player.class.getMethod("getCooldown", Material.class);
      return false;
    } catch (NoSuchMethodException missingBukkitCooldownApi) {
      return true;
    }
  }

  private EarlyCooldown findEarlyCooldown() {
    try {
      return new EarlyCooldown();
    } catch (ReflectiveOperationException | RuntimeException unavailable) {
      plugin
          .getLogger()
          .warning("Could not initialise the legacy pearl cooldown tracker: " + unavailable);
      return null;
    }
  }

  /** Paper 1.9 consumes the item and writes the cooldown before firing the launch event. */
  private static final class EarlyCooldown {
    private final Method playerHandle;
    private final Method trackerGetter;
    private final Method trackerWrite;
    private final Field entries, currentTick, endTick;
    private final Object pearlItem;

    private EarlyCooldown() throws ReflectiveOperationException {
      String craft = Bukkit.getServer().getClass().getPackage().getName();
      playerHandle = Class.forName(craft + ".entity.CraftHumanEntity").getMethod("getHandle");
      trackerGetter =
          Arrays.stream(playerHandle.getReturnType().getMethods())
              .filter(
                  method ->
                      method.getParameterCount() == 0
                          && method.getReturnType().getSimpleName().equals("ItemCooldown"))
              .findFirst()
              .orElseThrow(() -> new NoSuchMethodException("Item cooldown tracker"));
      Class<?> tracker = trackerGetter.getReturnType();
      Method getItem =
          Class.forName(craft + ".util.CraftMagicNumbers").getMethod("getItem", Material.class);
      pearlItem = getItem.invoke(null, Material.ENDER_PEARL);
      trackerWrite = tracker.getMethod("a", getItem.getReturnType(), int.class);
      entries = Objects.requireNonNull(Reflector.getField(tracker, "a"));
      currentTick = Objects.requireNonNull(Reflector.getField(tracker, "b"));
      Class<?> entry = Class.forName(tracker.getName() + "$Info");
      endTick = Objects.requireNonNull(Reflector.getField(entry, "b"));
    }

    private void clearVanillaCooldown(Player player) throws ReflectiveOperationException {
      Object tracker = trackerGetter.invoke(playerHandle.invoke(player));
      Object active = ((Map<?, ?>) entries.get(tracker)).get(pearlItem);
      // Preserve a different cooldown installed by another listener during this launch.
      if (active != null && endTick.getInt(active) - currentTick.getInt(tracker) == 20)
        trackerWrite.invoke(tracker, pearlItem, 0);
    }
  }

  @EventHandler(priority = EventPriority.HIGHEST)
  public void onEarlyPearlUse(PlayerInteractEvent event) {
    final Cooldown current = settings;
    if (earlyCooldown == null
        || current.seconds <= 0
        || event.useItemInHand() == Event.Result.DENY
        || (event.getAction() != Action.RIGHT_CLICK_AIR
            && event.getAction() != Action.RIGHT_CLICK_BLOCK)
        || event.getMaterial() != Material.ENDER_PEARL
        || !isEnabled(event.getPlayer())) return;
    long remaining = getRemaining(current, event.getPlayer().getUniqueId());
    if (remaining > 0) {
      event.setUseItemInHand(Event.Result.DENY);
      if (current.message != null) Messenger.send(event.getPlayer(), current.message, remaining);
    }
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void onPlayerShoot(ProjectileLaunchEvent e) {
    final Cooldown current = settings;
    if (earlyNativeConsumption) return;
    final Player player = getEnabledPearlShooter(e.getEntity());
    if (player == null) return;
    final UUID uuid = player.getUniqueId();
    if (ignoredPlayers.contains(uuid)) return;

    final long remaining = getRemaining(current, uuid);
    if (remaining > 0) {
      e.setCancelled(true);
      if (current.message != null) Messenger.send(player, current.message, remaining);
      return;
    }

    if (nativeCooldownHook) return;

    // On older servers the cooldown cannot be vetoed independently of the launch.
    e.setCancelled(true);
    replaceLegacyPearl(player, uuid, current, e.getEntity().getVelocity());
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onPearlAccepted(ProjectileLaunchEvent e) {
    final Cooldown current = settings;
    if (earlyCooldown == null && (!nativeCooldownHook || current.seconds <= 0 || e.isCancelled()))
      return;
    final Player player = getEnabledPearlShooter(e.getEntity());
    if (player == null) return;

    if (earlyCooldown != null) {
      if (!fromNativePearlUse()) return;
      try {
        earlyCooldown.clearVanillaCooldown(player);
      } catch (ReflectiveOperationException | RuntimeException unavailable) {
        if (!earlyCooldownWarning) {
          earlyCooldownWarning = true;
          plugin.getLogger().warning("Could not clear the legacy pearl cooldown: " + unavailable);
        }
      }
    }
    if (!e.isCancelled() && current.seconds > 0)
      current.lastLaunched.put(player.getUniqueId(), clock.instant());
  }

  private Player getEnabledPearlShooter(Projectile projectile) {
    if (!(projectile instanceof EnderPearl)) return null;
    final ProjectileSource shooter = projectile.getShooter();
    return shooter instanceof Player && isEnabled((Player) shooter) ? (Player) shooter : null;
  }

  private void replaceLegacyPearl(Player player, UUID uuid, Cooldown current, Vector velocity) {
    final boolean creative = player.getGameMode() == GameMode.CREATIVE;
    final PlayerInventory inventory = player.getInventory();
    final ItemStack mainHand = inventory.getItemInMainHand();
    final ItemStack offHand = inventory.getItemInOffHand();
    final ItemStack item =
        isEnderPearl(mainHand) ? mainHand : isEnderPearl(offHand) ? offHand : null;
    if (!creative && item == null) return;

    ignoredPlayers.add(uuid);
    try {
      // Older CraftBukkit returns a wrapper even when another listener cancels insertion.
      if (!player.launchProjectile(EnderPearl.class, velocity).isValid()) return;
    } finally {
      ignoredPlayers.remove(uuid);
    }
    if (current.seconds > 0) current.lastLaunched.put(uuid, clock.instant());
    if (!creative) item.setAmount(item.getAmount() - 1);
    if (fromNativePearlUse()) {
      // Cancelling the native launch skips the successful throw's sound and use statistic.
      final float pitch = 0.4F / (0.8F + ThreadLocalRandom.current().nextFloat() * 0.4F);
      player
          .getWorld()
          .playSound(
              player.getLocation(),
              XSound.ENTITY_ENDER_PEARL_THROW.get(),
              SoundCategory.NEUTRAL,
              0.5F,
              pitch);
      LegacyPearlStatistic.award(player);
    }
  }

  /** Bukkit's statistic setter does not update native objectives or fire the increment event. */
  private static final class LegacyPearlStatistic {
    private static final LegacyPearlStatistic NATIVE_AWARD = resolve();

    private final Method playerHandle;
    private final Method increment;
    private final Object statistic;

    private LegacyPearlStatistic() throws ReflectiveOperationException {
      final String craft = Bukkit.getServer().getClass().getPackage().getName();
      playerHandle = Class.forName(craft + ".entity.CraftPlayer").getMethod("getHandle");
      final Method lookup =
          Class.forName(craft + ".CraftStatistic")
              .getMethod("getMaterialStatistic", Statistic.class, Material.class);
      statistic = lookup.invoke(null, Statistic.USE_ITEM, Material.ENDER_PEARL);
      final Class<?> playerType = playerHandle.getReturnType();
      final Class<?> statisticType = lookup.getReturnType();
      final Method modern =
          Reflector.getMethod(playerType, "awardStat", statisticType.getSimpleName());
      increment = modern != null ? modern : playerType.getMethod("b", statisticType);
    }

    private static LegacyPearlStatistic resolve() {
      try {
        return new LegacyPearlStatistic();
      } catch (ReflectiveOperationException | LinkageError | SecurityException unavailable) {
        Messenger.warn("Could not initialise the legacy pearl statistic award: %s", unavailable);
        return null;
      }
    }

    private static void award(Player player) {
      final LegacyPearlStatistic access = NATIVE_AWARD;
      if (access != null) {
        try {
          access.increment.invoke(access.playerHandle.invoke(player), access.statistic);
          return;
        } catch (InvocationTargetException failure) {
          throw new IllegalStateException(
              "Could not award the native pearl use statistic", failure.getCause());
        } catch (IllegalAccessException unavailable) {
          // The native method did not run, so the public fallback can still record the throw.
        }
      }
      final int previous = player.getStatistic(Statistic.USE_ITEM, Material.ENDER_PEARL);
      if (previous == Integer.MAX_VALUE) return;
      final PlayerStatisticIncrementEvent event =
          new PlayerStatisticIncrementEvent(
              player, Statistic.USE_ITEM, previous, previous + 1, Material.ENDER_PEARL);
      Bukkit.getPluginManager().callEvent(event);
      if (!event.isCancelled()) player.incrementStatistic(Statistic.USE_ITEM, Material.ENDER_PEARL);
    }
  }

  private boolean isEnderPearl(ItemStack itemStack) {
    return itemStack != null && itemStack.getType() == Material.ENDER_PEARL;
  }

  @EventHandler
  public void onPlayerQuit(PlayerQuitEvent e) {
    settings.lastLaunched.remove(e.getPlayer().getUniqueId());
  }

  /**
   * Get the remaining cooldown time for ender pearls for a given player.
   *
   * @param playerUUID The UUID of the player to check the cooldown for.
   * @return The remaining cooldown time in seconds, or 0 if there is no cooldown or it has expired.
   */
  public long getEnderpearlCooldown(UUID playerUUID) {
    return getRemaining(settings, playerUUID);
  }

  private long getRemaining(Cooldown current, UUID playerUUID) {
    final Instant lastLaunch = current.lastLaunched.get(playerUUID);
    if (lastLaunch == null) return 0;
    final long elapsed = Math.max(0, Duration.between(lastLaunch, clock.instant()).getSeconds());
    final long remaining = current.seconds - elapsed;
    if (remaining > 0) return remaining;
    current.lastLaunched.remove(playerUUID, lastLaunch);
    return 0;
  }
}
