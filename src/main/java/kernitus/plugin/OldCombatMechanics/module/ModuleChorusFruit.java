/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.module;

import com.cryptomorin.xseries.XAttribute;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.Consumable;
import io.papermc.paper.datacomponent.item.consumable.ConsumeEffect;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.DoubleSupplier;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.utilities.CompatibilityCapabilities;
import kernitus.plugin.OldCombatMechanics.utilities.MathsHelper;
import kernitus.plugin.OldCombatMechanics.utilities.RegionTasks;
import kernitus.plugin.OldCombatMechanics.utilities.reflection.Reflector;
import kernitus.plugin.OldCombatMechanics.utilities.reflection.SpigotFunctionChooser;
import org.bukkit.Bukkit;
import org.bukkit.Effect;
import org.bukkit.EntityEffect;
import org.bukkit.Fluid;
import org.bukkit.GameEvent;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.NumberConversions;

/** A module to control chorus fruits. */
public class ModuleChorusFruit extends OCMModule {

  private static final int VANILLA_HUNGER = 4;
  private static final float VANILLA_SATURATION = 2.4f;
  private static volatile boolean paperCollisionAvailable = true;
  private static final SpigotFunctionChooser<FoodLevelChangeEvent, Object, ItemStack> foodItem =
      SpigotFunctionChooser.apiCompatCall(
          (event, ignored) -> event.getItem(), (event, ignored) -> null);
  private static final SpigotFunctionChooser<World, Object, Integer> minimumHeight =
      SpigotFunctionChooser.apiCompatCall(
          (world, ignored) -> world.getMinHeight(), (world, ignored) -> 0);

  private final ConcurrentHashMap<UUID, Search> searches = new ConcurrentHashMap<>();
  private final ConcurrentHashMap<UUID, PlayerItemConsumeEvent> chorusConsumptions =
      new ConcurrentHashMap<>();
  private final ConcurrentHashMap<UUID, Nutrition> pendingNutrition = new ConcurrentHashMap<>();
  private final AtomicBoolean warnedTeleportSequence = new AtomicBoolean();
  private final AtomicBoolean warnedImpulseReset = new AtomicBoolean();

  private DoubleSupplier random = () -> ThreadLocalRandom.current().nextDouble();
  private BiFunction<Location, Double, Location> foliaCandidate = this::candidate;

  public ModuleChorusFruit(OCMMain plugin) {
    super(plugin, "chorus-fruit");
    plugin.addDisableListener(this::reload);
  }

  @Override
  public void reload() {
    searches.clear();
    chorusConsumptions.clear();
    pendingNutrition.clear();
  }

  @EventHandler
  public void onEat(PlayerItemConsumeEvent e) {
    if (e.getItem().getType() != Material.CHORUS_FRUIT) return;
    final Player player = e.getPlayer();

    if (!isEnabled(player)) return;

    if (module().getBoolean("prevent-eating")) {
      e.setCancelled(true);
      return;
    }

    final int hungerValue = module().getInt("hunger-value");
    final double saturationValue = module().getDouble("saturation-value");
    final int previousFoodLevel = player.getFoodLevel();
    final float previousSaturation = player.getSaturation();
    final UUID id = player.getUniqueId();
    final Nutrition nutrition = new Nutrition(e);
    pendingNutrition.put(id, nutrition);

    // Let the server act on the final consume and food events before adjusting its result.
    RegionTasks.later(
        plugin,
        player,
        () -> {
          if (!pendingNutrition.remove(id, nutrition)
              || !isEnabled(player)
              || e.isCancelled()
              || e.getItem().getType() != Material.CHORUS_FRUIT) return;

          final FoodLevelChangeEvent food = nutrition.food;
          final int vanillaTarget = previousFoodLevel + VANILLA_HUNGER;
          if (food != null && (food.isCancelled() || food.getFoodLevel() != vanillaTarget)) return;
          final int expectedFood = food == null ? previousFoodLevel : Math.min(vanillaTarget, 20);
          final float expectedSaturation =
              food == null
                  ? previousSaturation
                  : Math.min(previousSaturation + VANILLA_SATURATION, expectedFood);
          if (player.getFoodLevel() != expectedFood
              || Float.compare(player.getSaturation(), expectedSaturation) != 0) return;

          final int newFoodLevel = Math.min(hungerValue + previousFoodLevel, 20);
          final float newSaturation =
              Math.min((float) (saturationValue + previousSaturation), newFoodLevel);

          player.setFoodLevel(newFoodLevel);
          player.setSaturation(newSaturation);

          debug(
              "Food level changed from: " + previousFoodLevel + " to " + player.getFoodLevel(),
              player);
        },
        () -> pendingNutrition.remove(id, nutrition),
        2L);
  }

  @EventHandler(priority = EventPriority.LOWEST)
  public void onFoodChange(FoodLevelChangeEvent event) {
    final Nutrition nutrition = pendingNutrition.get(event.getEntity().getUniqueId());
    if (nutrition == null
        || nutrition.consume.isCancelled()
        || nutrition.consume.getItem().getType() != Material.CHORUS_FRUIT) return;
    final ItemStack item = foodItem.apply(event, null);
    if (item != null ? item.getType() == Material.CHORUS_FRUIT : isLegacyChorusFoodEvent()) {
      nutrition.food = event;
    }
  }

  private static boolean isLegacyChorusFoodEvent() {
    int listeners = 0;
    boolean food = false;
    for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
      final String owner = frame.getClassName();
      if (owner.equals("org.bukkit.plugin.RegisteredListener")
          && frame.getMethodName().equals("callEvent")
          && ++listeners > 1) return false;
      if (!owner.startsWith("net.minecraft.")) continue;
      if (owner.endsWith(".FoodMetaData")) food = true;
      if (owner.endsWith(".ItemChorusFruit")) return food;
    }
    return false;
  }

  private static final class Nutrition {
    final PlayerItemConsumeEvent consume;
    FoodLevelChangeEvent food;

    Nutrition(PlayerItemConsumeEvent consume) {
      this.consume = consume;
    }
  }

  @EventHandler
  public void onTeleport(PlayerTeleportEvent e) {
    if (RegionTasks.isFolia() || e.getCause() != PlayerTeleportEvent.TeleportCause.CHORUS_FRUIT)
      return;

    final Player player = e.getPlayer();
    if (!isEnabled(player)) return;

    final double distance = getMaxTeleportationDistance();

    if (distance == 8) {
      debug("Using vanilla teleport implementation!", player);
      return;
    }

    if (distance <= 0) {
      debug("Chorus teleportation is not allowed", player);
      e.setCancelled(true);
      return;
    }

    // Not sure when this can occur, but it is marked as @Nullable
    final Location toLocation = e.getTo();

    if (toLocation == null) {
      debug("Teleport target is null", player);
      return;
    }

    final Location origin = player.getLocation();
    Location chosen = null;
    // Mirror vanilla chorus fruit: up to 16 attempts to find a safe spot
    for (int i = 0; i < 16; i++) {
      final Location candidate = candidate(origin, distance);
      if (!CompatibilityCapabilities.isInsideWorldBorder(candidate)) continue;
      if (!isSafe(player, origin, candidate)) continue;

      chosen = candidate;
      break;
    }

    if (chosen == null) {
      debug(
          "No safe chorus teleport found within distance " + distance + ", keeping vanilla target",
          player);
      return;
    }

    chosen.setYaw(toLocation.getYaw());
    chosen.setPitch(toLocation.getPitch());
    e.setTo(chosen);
    debug("Chorus teleport redirected to safe location " + chosen, player);
  }

  private Location candidate(Location origin, double distance) {
    final World world = origin.getWorld();
    final double radius = Math.floor(distance);
    double x = origin.getX() + (random.getAsDouble() - 0.5D) * 2 * distance;
    double y =
        MathsHelper.clamp(
            origin.getY() + Math.floor(random.getAsDouble() * (2 * radius + 1)) - radius,
            minimumHeight.apply(world, null),
            world.getMaxHeight() - 1);
    double z = origin.getZ() + (random.getAsDouble() - 0.5D) * 2 * distance;
    return new Location(world, x, y, z);
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onFoliaConsume(PlayerItemConsumeEvent event) {
    if (!RegionTasks.isFolia()) return;
    final Player player = event.getPlayer();
    final UUID id = player.getUniqueId();
    final boolean chorusFruit = event.getItem().getType() == Material.CHORUS_FRUIT;
    if (!chorusFruit && !chorusConsumptions.containsKey(id)) return;
    final double distance = getMaxTeleportationDistance();
    if (Double.isNaN(distance) || distance == 8 || !isEnabled(player)) return;
    if (!fromNativeConsumption(false)) return;
    if (event.isCancelled() || !chorusFruit) {
      chorusConsumptions.remove(id);
      return;
    }

    // Modern Paper aliases CHORUS_FRUIT to CONSUMABLE_EFFECT for any item. The event's item
    // is the one the server actually consumes, including replacements supplied by listeners.
    chorusConsumptions.put(id, event);
    final Runnable clear = () -> chorusConsumptions.remove(id, event);
    RegionTasks.later(plugin, player, clear, clear, 1);
  }

  // Folia has no hook between the last cancellable listener and the native move. Defer the move
  // at MONITOR so protection through HIGHEST can veto the original before OCM cancels it.
  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onFoliaTeleport(PlayerTeleportEvent event) {
    if (!RegionTasks.isFolia()
        || event.getCause() != PlayerTeleportEvent.TeleportCause.CHORUS_FRUIT) return;
    final Player player = event.getPlayer();
    final double distance = getMaxTeleportationDistance();
    if (Double.isNaN(distance) || distance == 8 || event.getTo() == null || !isEnabled(player))
      return;
    final PlayerItemConsumeEvent consumption = chorusConsumptions.get(player.getUniqueId());
    if (consumption == null
        || consumption.getPlayer() != player
        || consumption.isCancelled()
        || consumption.getItem().getType() != Material.CHORUS_FRUIT
        || !fromNativeConsumption(true)) return;
    chorusConsumptions.remove(player.getUniqueId(), consumption);
    if (distance <= 0) {
      event.setCancelled(true);
      return;
    }
    final Search search;
    try {
      search = new Search(player, distance, consumption.getItem());
    } catch (ReflectiveOperationException | RuntimeException unavailable) {
      if (warnedTeleportSequence.compareAndSet(false, true))
        plugin
            .getLogger()
            .warning(
                "Cannot track intervening Folia teleports. Keeping the native chorus destination: "
                    + unavailable);
      return;
    }
    final Location fallback = event.getTo().clone();
    searches.put(search.id, search);
    event.setCancelled(true);
    RegionTasks.later(
        plugin,
        player,
        () -> {
          if (!event.isCancelled() || !search.canCommit()) search.discard();
          else search.tryNext(16, fallback);
        },
        search::discard,
        1);
  }

  @EventHandler
  public void onQuit(PlayerQuitEvent event) {
    final UUID id = event.getPlayer().getUniqueId();
    searches.remove(id);
    chorusConsumptions.remove(id);
    pendingNutrition.remove(id);
  }

  /**
   * Candidate block reads belong to the destination region. Teleport requests belong to the player.
   */
  private final class Search {
    final UUID id;
    final Player player;
    final Location origin;
    final BoundingBox localBounds;
    final double checkedWidth;
    final double checkedHeight;
    final double checkedScale;
    final double distance;
    final boolean directionalParticles;
    final Object connection;
    final Field teleportSequence;
    final int expectedSequence;

    Search(Player player, double distance, ItemStack consumedItem)
        throws ReflectiveOperationException {
      this.player = player;
      this.id = player.getUniqueId();
      this.origin = player.getLocation();
      this.localBounds =
          player.getBoundingBox().shift(-origin.getX(), -origin.getY(), -origin.getZ());
      this.checkedWidth = player.getWidth();
      this.checkedHeight = player.getHeight();
      this.checkedScale = scaleOf(player);
      this.distance = distance;
      this.directionalParticles = DirectionalParticles.enabled(consumedItem);
      // Folia can teleport a player within a region without a Bukkit event. Its connection
      // advances this sequence for teleports, including corrections, but not for walking.
      final Object handle = player.getClass().getMethod("getHandle").invoke(player);
      final Field connectionField = handle.getClass().getField("connection");
      this.connection = connectionField.get(handle);
      this.teleportSequence = Reflector.getField(connectionField.getType(), "awaitingTeleport");
      final int sequence = teleportSequence.getInt(connection);
      // When the native connection dispatches this event, cancellation sends exactly one
      // correction back to the source. It uses the same counter as a successful teleport.
      this.expectedSequence = (sequence + 1) % Integer.MAX_VALUE;
    }

    boolean stillAtSource() {
      if (player.getWorld() != origin.getWorld()) return false;
      try {
        return teleportSequence.getInt(connection) == expectedSequence;
      } catch (IllegalAccessException unavailable) {
        return false;
      }
    }

    boolean current() {
      return searches.get(id) == this;
    }

    boolean canCommit() {
      return current() && player.isOnline() && stillAtSource() && isEnabled(player);
    }

    void discard() {
      searches.remove(id, this);
    }

    void tryNext(int remaining, Location fallback) {
      if (!current()) return;
      if (remaining == 0) {
        finish(null, fallback);
        return;
      }
      final Location target = foliaCandidate.apply(origin, distance);
      if (!Double.isFinite(target.getX())
          || !Double.isFinite(target.getY())
          || !Double.isFinite(target.getZ())
          || !CompatibilityCapabilities.isInsideWorldBorder(target)) {
        tryNext(remaining - 1, fallback);
        return;
      }
      final BoundingBox bounds = localBounds.clone().shift(target);
      final World world = target.getWorld();
      if (!Landing.chunksAvailable(world, bounds, false)) {
        tryNext(remaining - 1, fallback);
        return;
      }
      RegionTasks.at(
          plugin,
          target,
          () -> {
            if (!current()) return;
            try {
              if (Landing.canStand(target, bounds)) finish(target, fallback);
              else tryNext(remaining - 1, fallback);
            } catch (NoSuchMethodError | NoClassDefFoundError unavailable) {
              // Keep the native destination on Folia builds without the collision and fluid APIs.
              finish(null, fallback);
            }
          });
    }

    boolean stillFits() {
      return player.getWidth() <= checkedWidth
          && player.getHeight() <= checkedHeight
          && scaleOf(player) <= checkedScale;
    }

    void finish(Location candidate, Location fallback) {
      RegionTasks.later(
          plugin, player, () -> requestTeleport(candidate, fallback), this::discard, 1);
    }

    void requestTeleport(Location candidate, Location fallback) {
      if (!canCommit()) {
        discard();
        return;
      }

      final boolean customLanding = candidate != null && stillFits();
      final Location destination = customLanding ? candidate : fallback;
      // Folia may omit the event for teleportAsync. Ask protection listeners before moving
      // and use the exact destination they approve, including any redirect.
      final Location source = player.getLocation();
      final Location requested = destination.clone();
      if (customLanding) {
        requested.setYaw(source.getYaw());
        requested.setPitch(source.getPitch());
      }
      final PlayerTeleportEvent decision =
          new PlayerTeleportEvent(
              player, source.clone(), requested, PlayerTeleportEvent.TeleportCause.CHORUS_FRUIT);
      Bukkit.getPluginManager().callEvent(decision);
      if (decision.isCancelled() || decision.getTo() == null || !canCommit()) {
        discard();
        return;
      }

      final Location approved = decision.getTo().clone();
      // A listener can also change the player's pose or scale during the decision.
      if (customLanding && sameCoordinates(destination, approved) && !stillFits()) {
        discard();
        return;
      }
      try {
        player
            .teleportAsync(approved, PlayerTeleportEvent.TeleportCause.PLUGIN)
            .thenAccept(
                success -> {
                  if (!success) discard();
                  else if (RegionTasks.owns(player)) playTeleportEffects(source);
                  else
                    RegionTasks.later(
                        plugin, player, () -> playTeleportEffects(source), this::discard, 1);
                })
            .exceptionally(
                failure -> {
                  discard();
                  reportTeleportFailure(failure);
                  return null;
                });
      } catch (IllegalArgumentException | IllegalStateException failure) {
        discard();
        reportTeleportFailure(failure);
      }
    }

    void playTeleportEffects(Location source) {
      try {
        final Location destination = player.getLocation();
        player.setFallDistance(0);
        resetImpulseContext(player);
        player.playEffect(EntityEffect.TELEPORT_ENDER);
        destination
            .getWorld()
            .playSound(
                destination, Sound.ITEM_CHORUS_FRUIT_TELEPORT, SoundCategory.PLAYERS, 1f, 1f);
        RegionTasks.at(plugin, source, () -> playDepartureEffects(source, destination));
      } catch (RuntimeException failure) {
        discard();
        reportTeleportFailure(failure);
      }
    }

    void playDepartureEffects(Location source, Location destination) {
      try {
        // Folia requires the event's source entity to belong to this region too.
        source
            .getWorld()
            .sendGameEvent(
                RegionTasks.owns(player) ? player : null, GameEvent.TELEPORT, source.toVector());
        if (directionalParticles && source.getWorld() == destination.getWorld()) {
          DirectionalParticles.play(source, destination);
        }
      } catch (RuntimeException failure) {
        reportTeleportFailure(failure);
      } finally {
        discard();
      }
    }
  }

  private static boolean sameCoordinates(Location first, Location second) {
    return first.getWorld() == second.getWorld()
        && first.getX() == second.getX()
        && first.getY() == second.getY()
        && first.getZ() == second.getZ();
  }

  private static double scaleOf(Player player) {
    final Attribute attribute = XAttribute.SCALE.get();
    final AttributeInstance scale = attribute == null ? null : player.getAttribute(attribute);
    // Attribute writes can precede the corresponding dimensions update.
    return scale == null ? 1 : scale.getValue();
  }

  private void reportTeleportFailure(Throwable failure) {
    plugin.getLogger().warning("Could not complete the chorus-fruit teleport: " + failure);
  }

  private void resetImpulseContext(Player player) {
    try {
      final Object handle = player.getClass().getMethod("getHandle").invoke(player);
      final Method reset = ImpulseReset.METHOD.get(handle.getClass());
      if (reset != null) reset.invoke(handle);
    } catch (ReflectiveOperationException | RuntimeException failure) {
      if (warnedImpulseReset.compareAndSet(false, true))
        plugin
            .getLogger()
            .warning("Could not clear the Folia chorus teleport's fall impulse: " + failure);
    }
  }

  // Bukkit can reset the reported fall distance. Native impulse grace has its own lifecycle.
  private static final class ImpulseReset {
    private static final ClassValue<Method> METHOD =
        new ClassValue<Method>() {
          @Override
          protected Method computeValue(Class<?> type) {
            return Reflector.getMethod(type, "resetCurrentImpulseContext", 0);
          }
        };
  }

  private static boolean fromNativeConsumption(boolean teleport) {
    int listeners = 0;
    boolean connectionTeleport = false;
    boolean randomEffect = false;
    for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
      final String owner = frame.getClassName();
      final String method = frame.getMethodName();
      // Stop attribution if a Bukkit listener dispatched a different event inside item use.
      if (owner.equals("org.bukkit.plugin.RegisteredListener")
          && method.equals("callEvent")
          && ++listeners > 1) return false;
      if (!owner.startsWith("net.minecraft.")) continue;
      if (owner.endsWith(".ServerGamePacketListenerImpl") && method.equals("teleport"))
        connectionTeleport = true;
      if ((owner.endsWith(".TeleportRandomlyConsumeEffect") && method.equals("apply"))
          || (owner.endsWith(".ChorusFruitItem") && method.equals("finishUsingItem")))
        randomEffect = true;
      if (owner.endsWith(".LivingEntity") && method.equals("completeUsingItem"))
        return !teleport || (connectionTeleport && randomEffect);
    }
    return false;
  }

  private static final class Landing {
    private static volatile boolean fluidDataAvailable = true;

    static boolean chunksAvailable(World world, BoundingBox bounds, boolean requireOwner) {
      // The collision query also visits neighbouring blocks and nearby hard-colliding entities.
      final int minX = (NumberConversions.floor(bounds.getMinX()) - 2) >> 4;
      final int maxX = (NumberConversions.floor(bounds.getMaxX()) + 2) >> 4;
      final int minZ = (NumberConversions.floor(bounds.getMinZ()) - 2) >> 4;
      final int maxZ = (NumberConversions.floor(bounds.getMaxZ()) + 2) >> 4;
      if (requireOwner && !Bukkit.isOwnedByCurrentRegion(world, minX, minZ, maxX, maxZ))
        return false;
      return chunksLoaded(world, minX, maxX, minZ, maxZ);
    }

    static boolean canStand(Location target, BoundingBox bounds) {
      final World world = target.getWorld();
      if (!chunksAvailable(world, bounds, RegionTasks.isFolia())
          || bounds.getMinY() <= world.getMinHeight()
          || bounds.getMaxY() > world.getMaxHeight()
          || world.hasCollisionsIn(bounds)
          || !world
              .getType(target.getBlockX(), target.getBlockY() - 1, target.getBlockZ())
              .isSolid()) return false;
      // Like the native liquid check, inspect every block cell overlapping the player volume.
      for (int x = NumberConversions.floor(bounds.getMinX()); x < bounds.getMaxX(); ++x) {
        for (int y = NumberConversions.floor(bounds.getMinY()); y < bounds.getMaxY(); ++y) {
          for (int z = NumberConversions.floor(bounds.getMinZ()); z < bounds.getMaxZ(); ++z) {
            if (!isDry(world, x, y, z)) return false;
          }
        }
      }
      return true;
    }

    private static boolean isDry(World world, int x, int y, int z) {
      if (fluidDataAvailable) {
        try {
          return world.getFluidData(x, y, z).getFluidType() == Fluid.EMPTY;
        } catch (NoSuchMethodError | NoClassDefFoundError absent) {
          if (RegionTasks.isFolia()) throw absent;
          fluidDataAvailable = false;
        }
      }
      // These Paper builds can check shapes but cannot expose fluids inside other blocks.
      return world.getType(x, y, z).isAir();
    }
  }

  // The directional visual was added after the entity effect. Resolve it only on Folia.
  private static final class DirectionalParticles {
    private static final Effect EFFECT = findEffect();

    private static Effect findEffect() {
      try {
        return Effect.valueOf("CONSUME_EFFECT_TELEPORT");
      } catch (IllegalArgumentException unavailable) {
        return null;
      }
    }

    static boolean enabled(ItemStack item) {
      if (EFFECT == null) return false;
      try {
        final Consumable consumable = item.getData(DataComponentTypes.CONSUMABLE);
        if (consumable == null) return false;
        for (ConsumeEffect effect : consumable.consumeEffects()) {
          if (effect instanceof ConsumeEffect.TeleportRandomly)
            return ((ConsumeEffect.TeleportRandomly) effect).directionalParticles();
        }
      } catch (NoSuchMethodError | NoClassDefFoundError unavailable) {
        // The entity effect remains available on servers without this data component API.
      }
      return false;
    }

    static void play(Location source, Location destination) {
      // The level effect uses one byte per block offset, each biased by 127.
      final int data =
          packOffset(destination.getBlockX() - source.getBlockX()) << 16
              | packOffset(destination.getBlockY() - source.getBlockY()) << 8
              | packOffset(destination.getBlockZ() - source.getBlockZ());
      source.getWorld().playEffect(source, EFFECT, data, 64);
    }

    private static int packOffset(int offset) {
      return Math.max(-127, Math.min(127, offset)) + 127;
    }
  }

  private double getMaxTeleportationDistance() {
    return module().getDouble("max-teleportation-distance");
  }

  private static boolean isSafe(Player player, Location origin, Location target) {
    if (paperCollisionAvailable) {
      try {
        final BoundingBox bounds =
            player
                .getBoundingBox()
                .shift(
                    target.getX() - origin.getX(),
                    target.getY() - origin.getY(),
                    target.getZ() - origin.getZ());
        return Landing.canStand(target, bounds);
      } catch (NoSuchMethodError | NoClassDefFoundError absent) {
        paperCollisionAvailable = false;
      }
    }
    return legacyCanStand(target);
  }

  private static boolean legacyCanStand(Location target) {
    // Use the native standing dimensions and reject shapes we cannot inspect around the feet.
    final double halfWidth = 0.6F / 2.0;
    final double height = 1.8F;
    final int minX = NumberConversions.floor(target.getX() - halfWidth);
    final int maxX = NumberConversions.ceil(target.getX() + halfWidth) - 1;
    final int minZ = NumberConversions.floor(target.getZ() - halfWidth);
    final int maxZ = NumberConversions.ceil(target.getZ() + halfWidth) - 1;
    final int feetY = target.getBlockY();
    final int topY = NumberConversions.ceil(target.getY() + height);
    final World world = target.getWorld();
    if (feetY <= minimumHeight.apply(world, null)
        || topY > world.getMaxHeight()
        || !chunksLoaded(world, minX >> 4, maxX >> 4, minZ >> 4, maxZ >> 4)
        || !world
            .getBlockAt(target.getBlockX(), feetY - 1, target.getBlockZ())
            .getType()
            .isOccluding()) return false;
    for (int x = minX; x <= maxX; ++x) {
      for (int z = minZ; z <= maxZ; ++z) {
        final Block surface = world.getBlockAt(x, feetY - 1, z);
        if (!surface.isEmpty() && !surface.getType().isOccluding()) return false;
        for (int y = feetY; y < topY; ++y) {
          if (!world.getBlockAt(x, y, z).isEmpty()) return false;
        }
      }
    }
    return true;
  }

  private static boolean chunksLoaded(World world, int minX, int maxX, int minZ, int maxZ) {
    for (int x = minX; x <= maxX; ++x) {
      for (int z = minZ; z <= maxZ; ++z) {
        if (!world.isChunkLoaded(x, z)) return false;
      }
    }
    return true;
  }
}
