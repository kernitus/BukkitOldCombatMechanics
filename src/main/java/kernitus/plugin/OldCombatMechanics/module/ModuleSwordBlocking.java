/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.module;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.utilities.RegionTasks;
import kernitus.plugin.OldCombatMechanics.utilities.damage.CombatDamageProvenance;
import kernitus.plugin.OldCombatMechanics.utilities.reflection.Reflector;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockCanBuildEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.*;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.scheduler.BukkitTask;

public class ModuleSwordBlocking extends OCMModule {

  // Not using WeakHashMaps here, for extra reliability
  private final Map<UUID, ItemStack> storedItems = new ConcurrentHashMap<>();
  private final Map<UUID, LegacySwordBlockState> legacyStates = new ConcurrentHashMap<>();
  private BukkitTask legacyTask;
  private final Map<Class<?>, Field> legacyShieldHandleFields =
      Collections.synchronizedMap(new HashMap<>());
  private long tickCounter;
  private volatile int restoreDelay;
  private boolean paperSupported;
  private Object paperAdapter;
  private java.lang.reflect.Method paperApply;
  private java.lang.reflect.Method paperClear;
  private java.lang.reflect.Method paperIsBlockingSword;
  private volatile boolean startUsingItemApiMissing;
  private volatile boolean itemUseFailureReported;
  private volatile boolean playerIsHandRaisedUnavailable;
  private volatile Method craftPlayerGetHandleMethod;
  private final Map<Class<?>, Method> nmsStartUsingItemCache =
      Collections.synchronizedMap(new HashMap<>());
  private Object legacyShieldMarkerKey;
  private Object legacyShieldMarkerByteType;
  private Method itemMetaGetPersistentDataContainer;
  private Method persistentDataContainerSet;
  private Method persistentDataContainerHas;
  private volatile boolean directUnbreakableUnavailable;
  private static final long ENTITY_INTERACTION_DEDUPE_WINDOW_NANOS = 75_000_000L;
  private static final long ENTITY_INTERACTION_PRUNE_INTERVAL_NANOS = 250_000_000L;
  private static final int ENTITY_INTERACTION_FORCE_PRUNE_SIZE = 128;
  private final Map<EntityInteractionKey, Long> handledEntityInteractions = new HashMap<>();
  private long nextEntityInteractionPruneAtNanos;
  private static ModuleSwordBlocking INSTANCE;
  private volatile boolean blockCanBuildEventPlayerAvailable;
  private volatile boolean blockCanBuildEventPlayerUnavailable;

  // Used until BlockCanBuildEvent#getPlayer() is confirmed available, and retained on legacy Bukkit
  // APIs where it is not available.
  private volatile Map<Location, UUID> lastInteractedBlocks;

  public ModuleSwordBlocking(OCMMain plugin) {
    super(plugin, "sword-blocking");
    INSTANCE = this;

    // Legacy semantic/API bridge: older servers expose failed block placement without the player,
    // so keep
    // the last clicked block until direct BlockCanBuildEvent#getPlayer() is known to work on this
    // runtime.
    lastInteractedBlocks = Collections.synchronizedMap(new WeakHashMap<>());

    initialisePaperAdapter();
    initialiseLegacyShieldMarker();
    Bukkit.getPluginManager().registerEvents(new LegacyShieldLifecycleHandler(), plugin);
    Bukkit.getPluginManager().registerEvents(new ConsumableLifecycleHandler(), plugin);
  }

  @Override
  public void reload() {
    restoreDelay = module().getInt("restoreDelay", 40);
    synchronized (handledEntityInteractions) {
      handledEntityInteractions.clear();
      nextEntityInteractionPruneAtNanos = 0L;
    }
    final boolean cleanComponents =
        paperSupported && paperAdapter != null && !(isEnabled() && isPaperAnimationEnabled());

    RegionTasks.forEachPlayer(
        plugin,
        player -> {
          if (!isEnabled(player)) restoreOwnedLegacyShield(player);
          if (cleanComponents) sweepConsumableState(player, true);
        });
  }

  private void restoreOwnedLegacyShield(Player player) {
    final UUID id = player.getUniqueId();
    if (!areItemsStored(id)) return;

    if (ownsLegacyShield(player)) restore(player, true);
    else discardLegacyShield(id);
  }

  private boolean ownsLegacyShield(Player player) {
    final ItemStack offhand = player.getInventory().getItemInOffHand();
    final LegacySwordBlockState state = legacyStates.get(player.getUniqueId());
    return hasTemporaryLegacyShieldMarker(offhand)
        || (state != null
            && state.nativeShield != null
            && state.nativeShield == nativeShieldIdentity(offhand));
  }

  private void discardLegacyShield(UUID id) {
    storedItems.remove(id);
    removeLegacyState(id);
    stopLegacyTaskIfIdle();
  }

  @Override
  public void onModesetChange(Player player) {
    if (player == null) return;

    if (!isEnabled(player)) {
      restore(player, true);
    }

    // Paper component path: when sword-blocking becomes disabled for a player, strip the consumable
    // component
    // from their items so swords do not remain tainted after mode/world changes.
    sweepConsumableState(player, true);
  }

  private void initialisePaperAdapter() {
    try {
      // Isolate optional modern types from legacy JVM verification. The adapter independently
      // selects
      // public components and active-item inspection before resolving any native fallback.
      final Class<?> adapterClass =
          Class.forName("kernitus.plugin.OldCombatMechanics.paper.PaperSwordBlocking");
      paperAdapter = adapterClass.getConstructor().newInstance();
      paperApply = adapterClass.getMethod("applyComponents", ItemStack.class);
      paperClear = adapterClass.getMethod("clearComponents", ItemStack.class);
      paperIsBlockingSword = adapterClass.getMethod("isBlockingSword", Player.class);
      paperSupported = true;
      if (isPaperDataComponentApiPresent()) {
        plugin
            .getLogger()
            .info("Paper sword blocking components enabled (no offhand shield swap).");
      }
    } catch (Throwable t) {
      paperSupported = false;
      paperAdapter = null;
      paperApply = null;
      paperClear = null;
      paperIsBlockingSword = null;
      // Feature-gated warning: only warn when the Paper data component API is present, otherwise
      // this is a
      // normal Spigot/non-Paper environment where the Paper path is not expected to work.
      if (isPaperDataComponentApiPresent()) {
        final Throwable root =
            (t instanceof java.lang.reflect.InvocationTargetException
                    && ((java.lang.reflect.InvocationTargetException) t).getTargetException()
                        != null)
                ? ((java.lang.reflect.InvocationTargetException) t).getTargetException()
                : t;
        plugin
            .getLogger()
            .warning(
                "Paper sword blocking components unavailable; falling back to legacy offhand shield swap. ("
                    + root.getClass().getSimpleName()
                    + (root.getMessage() == null ? "" : (": " + root.getMessage()))
                    + ")");
      }
    }
  }

  private void initialiseLegacyShieldMarker() {
    try {
      final Class<?> namespacedKeyClass = Class.forName("org.bukkit.NamespacedKey");
      final Class<?> pluginClass = Class.forName("org.bukkit.plugin.Plugin");
      final Class<?> itemMetaClass = Class.forName("org.bukkit.inventory.meta.ItemMeta");
      final Class<?> persistentDataContainerClass =
          Class.forName("org.bukkit.persistence.PersistentDataContainer");
      final Class<?> persistentDataTypeClass =
          Class.forName("org.bukkit.persistence.PersistentDataType");

      legacyShieldMarkerKey =
          namespacedKeyClass
              .getConstructor(pluginClass, String.class)
              .newInstance(plugin, "temporary_legacy_shield");
      legacyShieldMarkerByteType = persistentDataTypeClass.getField("BYTE").get(null);
      itemMetaGetPersistentDataContainer = itemMetaClass.getMethod("getPersistentDataContainer");
      persistentDataContainerSet =
          persistentDataContainerClass.getMethod(
              "set", namespacedKeyClass, persistentDataTypeClass, Object.class);
      persistentDataContainerHas =
          persistentDataContainerClass.getMethod(
              "has", namespacedKeyClass, persistentDataTypeClass);
    } catch (Throwable ignored) {
      legacyShieldMarkerKey = null;
      legacyShieldMarkerByteType = null;
      itemMetaGetPersistentDataContainer = null;
      persistentDataContainerSet = null;
      persistentDataContainerHas = null;
    }
  }

  private boolean supportsPaperAnimation(Player player) {
    if (!paperSupported || paperAdapter == null) return false;
    if (player == null) return false;
    if (!isPaperAnimationEnabled()) return false;
    return plugin.getPacketSupport().supportsSwordAnimation(player);
  }

  private boolean isPaperDataComponentApiPresent() {
    try {
      Class.forName("io.papermc.paper.datacomponent.DataComponentTypes");
      return true;
    } catch (Throwable ignored) {
      return false;
    }
  }

  @EventHandler(priority = EventPriority.HIGHEST)
  public void onBlockPlace(BlockCanBuildEvent e) {
    if (e.isBuildable()) return;

    Player player = getBlockCanBuildEventPlayerIfSupported(e);
    if (player == null && blockCanBuildEventPlayerUnavailable) {
      final Location blockLocation = e.getBlock().getLocation();
      final Map<Location, UUID> blocks = lastInteractedBlocks;
      final UUID uuid = blocks == null ? null : blocks.remove(blockLocation);
      player = uuid == null ? null : Bukkit.getServer().getPlayer(uuid);
    }

    if (player == null || !RegionTasks.owns(player) || !isEnabled(player)) return;

    doShieldBlock(player);
  }

  @EventHandler(priority = EventPriority.HIGHEST)
  public void onRightClick(PlayerInteractEvent e) {
    final Action action = e.getAction();
    final Player player = e.getPlayer();

    if (!isEnabled(player)) return;

    if (action != Action.RIGHT_CLICK_BLOCK && action != Action.RIGHT_CLICK_AIR) return;
    // If they clicked on an interactive block, the 2nd event with the offhand won't fire
    // This is also the case if the main hand item was used, e.g. a bow
    if (action == Action.RIGHT_CLICK_BLOCK && e.getHand() == EquipmentSlot.HAND) return;
    if (e.isBlockInHand()) {
      final Map<Location, UUID> blocks = lastInteractedBlocks;
      if (!blockCanBuildEventPlayerAvailable && blocks != null) {
        final Block clickedBlock = e.getClickedBlock();
        if (clickedBlock != null) blocks.put(clickedBlock.getLocation(), player.getUniqueId());
      }
      return; // Handle failed block place in separate listener
    }

    doShieldBlock(player);
  }

  @EventHandler(priority = EventPriority.HIGHEST)
  public void onRightClickEntity(PlayerInteractEntityEvent event) {
    handleEntityRightClick(event.getPlayer(), event.getRightClicked(), event.getHand());
  }

  @EventHandler(priority = EventPriority.HIGHEST)
  public void onRightClickEntityAt(PlayerInteractAtEntityEvent event) {
    handleEntityRightClick(event.getPlayer(), event.getRightClicked(), event.getHand());
  }

  private void handleEntityRightClick(
      Player player, org.bukkit.entity.Entity clickedEntity, EquipmentSlot hand) {
    if (player == null || clickedEntity == null) return;
    if (!isEnabled(player)) return;
    if (hand != EquipmentSlot.HAND) return;
    if (!markEntityInteractionHandled(player, clickedEntity, hand)) return;
    doShieldBlock(player);
  }

  private boolean markEntityInteractionHandled(
      Player player, org.bukkit.entity.Entity clickedEntity, EquipmentSlot hand) {
    synchronized (handledEntityInteractions) {
      final long now = System.nanoTime();
      lazyPruneHandledEntityInteractions(now, false);

      final EntityInteractionKey key =
          new EntityInteractionKey(player.getUniqueId(), clickedEntity.getUniqueId(), hand);
      final Long expiresAt = handledEntityInteractions.get(key);
      if (expiresAt != null && expiresAt > now) {
        return false;
      }

      handledEntityInteractions.put(key, now + ENTITY_INTERACTION_DEDUPE_WINDOW_NANOS);
      lazyPruneHandledEntityInteractions(
          now, handledEntityInteractions.size() >= ENTITY_INTERACTION_FORCE_PRUNE_SIZE);
      return true;
    }
  }

  private void lazyPruneHandledEntityInteractions(long nowNanos, boolean force) {
    if (!force && nowNanos < nextEntityInteractionPruneAtNanos) return;

    final Iterator<Map.Entry<EntityInteractionKey, Long>> it =
        handledEntityInteractions.entrySet().iterator();
    while (it.hasNext()) {
      if (it.next().getValue() <= nowNanos) {
        it.remove();
      }
    }
    nextEntityInteractionPruneAtNanos = nowNanos + ENTITY_INTERACTION_PRUNE_INTERVAL_NANOS;
  }

  private void doShieldBlock(Player player) {
    final PlayerInventory inventory = player.getInventory();

    final ItemStack mainHandItem = inventory.getItemInMainHand();
    final ItemStack offHandItem = inventory.getItemInOffHand();

    if (!isHoldingSword(mainHandItem.getType())) return;

    if (module().getBoolean("use-permission")
        && !player.hasPermission("oldcombatmechanics.swordblock")) return;

    if (supportsPaperAnimation(player)) {
      // Modern Paper path: we can provide a sword blocking animation via components, without
      // swapping an
      // offhand shield. This avoids the legacy polling/restore tasks and avoids interfering with
      // offhand
      // gameplay items (totems, food, etc.).
      // Set first, then re-read and patch the inventory-backed stack (CraftItemStack) so NMS
      // components
      // are applied to the real server-side item.
      inventory.setItemInMainHand(mainHandItem);
      final ItemStack invMain = inventory.getItemInMainHand();
      if (applyConsumableComponent(player, invMain)) {
        inventory.setItemInMainHand(invMain);
      }
      startUsingMainHandIfSupported(player);
      return;
    }

    if (stripConsumable(mainHandItem)) {
      inventory.setItemInMainHand(mainHandItem);
    }

    final UUID id = player.getUniqueId();

    if (!isPlayerBlocking(player)) {
      if (hasShield(inventory)) return;
      final ItemStack temporaryShield = createTemporaryLegacyShield();
      if (temporaryShield == null) return;
      debug("Storing " + offHandItem, player);
      storedItems.put(id, offHandItem);

      inventory.setItemInOffHand(temporaryShield);
      legacyStates.put(
          id,
          new LegacySwordBlockState(
              canMarkTemporaryLegacyShield()
                  ? null
                  : nativeShieldIdentity(inventory.getItemInOffHand())));
      // Force an inventory update to avoid ghost items
      player.updateInventory();
      // Best-effort: ask the server to start using the offhand item so blocking becomes visible
      // immediately
      // (and works for fake players / synthetic events). If the API is not present, we fall back
      // silently.
      startUsingItemIfSupported(player, EquipmentSlot.OFF_HAND);
    }
    // Legacy path: per-player state is required because we temporarily equip a shield. We restore
    // the
    // original offhand item once the player stops blocking or after a configurable delay.
    scheduleLegacyRestore(player);

    applyConsumableComponent(player, mainHandItem);
  }

  @EventHandler
  public void onHotBarChange(PlayerItemHeldEvent e) {
    restore(e.getPlayer(), true);
  }

  @EventHandler(priority = EventPriority.HIGHEST)
  public void onWorldChange(PlayerChangedWorldEvent e) {
    restore(e.getPlayer(), true);
  }

  @EventHandler(priority = EventPriority.HIGHEST)
  public void onPlayerJoin(PlayerJoinEvent e) {
    restore(e.getPlayer(), true);
    stripConsumableState(e.getPlayer(), true);
  }

  private boolean isTemporaryOffhandShieldClick(InventoryClickEvent event) {
    if (event.getClickedInventory() == null) return false;
    if (event.getClickedInventory().getType() != InventoryType.PLAYER) return false;
    if (event.getSlot() != 40) return false;

    final ItemStack current = event.getCurrentItem();
    return current != null && current.getType() == Material.SHIELD;
  }

  private boolean isSwapOffhandClick(InventoryClickEvent event) {
    try {
      return event.getClick() == ClickType.SWAP_OFFHAND;
    } catch (NoSuchFieldError ignored) {
      return false;
    }
  }

  private ItemStack createTemporaryLegacyShield() {
    final ItemStack shield = new ItemStack(Material.SHIELD);
    // The restore checks ownership of the equipped shield. Native durability must leave it there.
    final ItemMeta meta = shield.getItemMeta();
    if (meta == null || !makeUnbreakable(meta) || !shield.setItemMeta(meta)) return null;
    markTemporaryLegacyShield(shield);
    return shield;
  }

  private boolean makeUnbreakable(ItemMeta meta) {
    if (!directUnbreakableUnavailable) {
      try {
        meta.setUnbreakable(true);
        return true;
      } catch (NoSuchMethodError | AbstractMethodError unavailable) {
        directUnbreakableUnavailable = true;
      }
    }
    return LegacyUnbreakable.apply(meta);
  }

  private static final class LegacyUnbreakable {
    // The public 1.9 API exposes this through ItemMeta.Spigot, absent on modern servers.
    private static final Method SPIGOT_META = Reflector.getMethod(ItemMeta.class, "spigot", 0);
    private static final Method SET_UNBREAKABLE =
        SPIGOT_META == null
            ? null
            : Reflector.getMethod(SPIGOT_META.getReturnType(), "setUnbreakable", "boolean");

    static boolean apply(ItemMeta meta) {
      if (SET_UNBREAKABLE == null) return false;
      try {
        SET_UNBREAKABLE.invoke(SPIGOT_META.invoke(meta), true);
        return true;
      } catch (ReflectiveOperationException unavailable) {
        return false;
      }
    }
  }

  private void markTemporaryLegacyShield(ItemStack item) {
    if (!canMarkTemporaryLegacyShield()) return;
    if (item == null || item.getType() != Material.SHIELD) return;
    try {
      final ItemMeta meta = item.getItemMeta();
      if (meta == null) return;
      final Object persistentDataContainer = itemMetaGetPersistentDataContainer.invoke(meta);
      if (persistentDataContainer == null) return;
      persistentDataContainerSet.invoke(
          persistentDataContainer,
          legacyShieldMarkerKey,
          legacyShieldMarkerByteType,
          Byte.valueOf((byte) 1));
      item.setItemMeta(meta);
    } catch (Throwable ignored) {
    }
  }

  private boolean canMarkTemporaryLegacyShield() {
    return legacyShieldMarkerKey != null
        && legacyShieldMarkerByteType != null
        && itemMetaGetPersistentDataContainer != null
        && persistentDataContainerSet != null
        && persistentDataContainerHas != null;
  }

  private boolean isTemporaryLegacyShieldDrop(ItemStack item) {
    if (item == null || item.getType() != Material.SHIELD) return false;
    if (!canMarkTemporaryLegacyShield()) {
      // Safety-first fallback: without marker support we cannot reliably distinguish temporary
      // shields from
      // legitimate plain shields, so avoid rewriting any shield drops.
      return false;
    }
    return hasTemporaryLegacyShieldMarker(item);
  }

  private boolean hasTemporaryLegacyShieldMarker(ItemStack item) {
    if (!canMarkTemporaryLegacyShield()) return false;
    try {
      final ItemMeta meta = item.getItemMeta();
      if (meta == null) return false;
      final Object persistentDataContainer = itemMetaGetPersistentDataContainer.invoke(meta);
      if (persistentDataContainer == null) return false;
      final Object marked =
          persistentDataContainerHas.invoke(
              persistentDataContainer, legacyShieldMarkerKey, legacyShieldMarkerByteType);
      return marked instanceof Boolean && (Boolean) marked;
    } catch (Throwable ignored) {
      return false;
    }
  }

  private void restore(Player p, boolean force) {
    restore(p, force, false);
  }

  private void restore(Player p, boolean force, boolean fromLegacyTask) {
    final UUID id = p.getUniqueId();

    if (!areItemsStored(id)) return;

    // On Folia, the restore timer may run before a reload's cleanup reaches this player.
    if (RegionTasks.isFolia() && !ownsLegacyShield(p)) {
      discardLegacyShield(id);
      return;
    }

    // If they are still blocking with the shield, postpone restoring
    if (!force && isPlayerBlocking(p)) {
      if (!fromLegacyTask) {
        scheduleLegacyRestore(p);
      } else {
        // When running inside the legacy tick task, do not touch the map structure while iterating.
        // Just extend the restore deadline.
        final LegacySwordBlockState state = legacyStates.get(id);
        if (state != null) {
          state.restoreAtTick = currentRestoreTick(state) + Math.max(0, restoreDelay);
        }
      }
      return;
    }

    p.getInventory().setItemInOffHand(storedItems.remove(id));
    if (!fromLegacyTask) {
      removeLegacyState(id);
      stopLegacyTaskIfIdle();
    }
  }

  private void scheduleLegacyRestore(Player p) {
    final UUID id = p.getUniqueId();
    final LegacySwordBlockState state =
        legacyStates.computeIfAbsent(id, ignored -> new LegacySwordBlockState(null));
    final long tick = currentRestoreTick(state);
    state.restoreAtTick = tick + Math.max(0, restoreDelay);
    state.nextBlockingCheckTick = tick + 10L;
    if (RegionTasks.isFolia()) {
      if (state.task == null) {
        state.task =
            RegionTasks.repeatWhile(
                plugin,
                p,
                () -> {
                  if (!p.isOnline() || legacyStates.get(id) != state) return false;
                  state.tick++;
                  tickLegacyRestore(p, state, state.tick);
                  return legacyStates.get(id) == state;
                },
                1L,
                1L);
      }
    } else {
      ensureLegacyTaskRunning();
    }
  }

  private long currentRestoreTick(LegacySwordBlockState state) {
    return RegionTasks.isFolia() ? state.tick : legacyTask == null ? 0L : tickCounter;
  }

  private LegacySwordBlockState removeLegacyState(UUID id) {
    final LegacySwordBlockState state = legacyStates.remove(id);
    if (state != null && state.task != null) state.task.cancel();
    return state;
  }

  private void tickLegacyRestore(Player player, LegacySwordBlockState state, long tick) {
    final UUID id = player.getUniqueId();
    if (tick >= state.nextBlockingCheckTick) {
      if (!isPlayerBlocking(player)) {
        restore(player, false, true);
        removeLegacyState(id);
        return;
      }
      state.nextBlockingCheckTick += 2L;
    }
    if (tick >= state.restoreAtTick) {
      restore(player, false, true);
      if (!storedItems.containsKey(id)) removeLegacyState(id);
    }
  }

  // Older Bukkit has no persistent item marker. Retain the exact native stack, never infer
  // ownership from equal values.
  private Object nativeShieldIdentity(ItemStack item) {
    if (item == null || item.getType() != Material.SHIELD) return null;
    final Class<?> type = item.getClass();
    if (!legacyShieldHandleFields.containsKey(type)) {
      Field field = null;
      try {
        field = Reflector.getField(type, "handle");
      } catch (RuntimeException ignored) {
        // Unknown wrappers cannot establish ownership safely.
      }
      legacyShieldHandleFields.put(type, field);
    }
    final Field field = legacyShieldHandleFields.get(type);
    if (field == null) return null;
    try {
      return field.get(item);
    } catch (IllegalAccessException ignored) {
      return null;
    }
  }

  private boolean areItemsStored(UUID uuid) {
    return storedItems.containsKey(uuid);
  }

  /**
   * Checks whether player is blocking or they have just begun to and shield is not fully up yet.
   */
  private boolean isPlayerBlocking(Player player) {
    if (!hasShield(player.getInventory())) return false;

    return player.isBlocking() || isHandRaisedIfSupported(player);
  }

  private boolean isHandRaisedIfSupported(Player player) {
    if (player == null || playerIsHandRaisedUnavailable) return false;
    try {
      return player.isHandRaised();
    } catch (NoSuchMethodError | AbstractMethodError ignored) {
      playerIsHandRaisedUnavailable = true;
      return false;
    }
  }

  private Player getBlockCanBuildEventPlayerIfSupported(BlockCanBuildEvent e) {
    if (blockCanBuildEventPlayerUnavailable) return null;
    try {
      final Player player = e.getPlayer();
      blockCanBuildEventPlayerAvailable = true;
      lastInteractedBlocks = null;
      return player;
    } catch (NoSuchMethodError | AbstractMethodError ignored) {
      blockCanBuildEventPlayerUnavailable = true;
      if (lastInteractedBlocks == null) {
        lastInteractedBlocks = Collections.synchronizedMap(new WeakHashMap<>());
      }
      return null;
    }
  }

  private boolean hasShield(PlayerInventory inventory) {
    return inventory.getItemInOffHand().getType() == Material.SHIELD;
  }

  private boolean isHoldingSword(Material mat) {
    return mat.toString().endsWith("_SWORD");
  }

  public static ModuleSwordBlocking getInstance() {
    return INSTANCE;
  }

  /**
   * Paper path: compute 1.8-style blocking reduction for sword blocking without offhand shield.
   *
   * @param event underlying damage event
   * @param incomingDamage current damage value before blocking is applied (attack side only)
   * @return reduction amount to subtract from damage, or 0 if not blocking/unsupported.
   */
  public double applyPaperBlockingReduction(
      org.bukkit.event.entity.EntityDamageByEntityEvent event, double incomingDamage) {
    if (incomingDamage <= 0 || CombatDamageProvenance.isUnchangedChip(event, incomingDamage))
      return 0;
    if (!paperSupported || paperAdapter == null) return 0;
    if (!(event.getEntity() instanceof Player)) return 0;
    final Player player = (Player) event.getEntity();
    if (!isPaperAnimationEnabled()) return 0;
    if (!isEnabled(event.getDamager(), player)) return 0;
    if (!isHoldingSword(player.getInventory().getItemInMainHand().getType())) return 0;
    if (!isPaperSwordBlocking(player)) return 0;

    final int amount =
        plugin
            .getConfig()
            .getInt(
                "sword-blocking.generalDamageReductionAmount",
                plugin
                    .getConfig()
                    .getInt("shield-damage-reduction.generalDamageReductionAmount", 1));
    final int percent =
        plugin
            .getConfig()
            .getInt(
                "sword-blocking.generalDamageReductionPercentage",
                plugin
                    .getConfig()
                    .getInt("shield-damage-reduction.generalDamageReductionPercentage", 50));
    double reduction = (incomingDamage - amount) * (percent / 100.0);
    if (reduction > incomingDamage) reduction = incomingDamage;
    return reduction;
  }

  public boolean isPaperSwordBlocking(Player player) {
    if (!paperSupported || paperAdapter == null) return false;
    if (player == null) return false;
    if (!isPaperAnimationEnabled()) return false;
    try {
      if (paperIsBlockingSword != null) {
        final Object result = paperIsBlockingSword.invoke(paperAdapter, player);
        if (result instanceof Boolean) {
          return (Boolean) result;
        }
      }
    } catch (Throwable ignored) {
    }
    // Fallback: may work on some combinations, but is not reliable for consumable-based sword
    // blocking.
    return player.isBlocking() || isHandRaisedIfSupported(player);
  }

  /* ---------- Paper consumable component (animation-only) ---------- */

  private boolean applyConsumableComponent(Player player, ItemStack item) {
    if (!supportsPaperAnimation(player) || paperApply == null) return false;
    if (item == null || item.getType() == Material.AIR || !isHoldingSword(item.getType()))
      return false;
    if (!isEnabled(player)) return false;
    try {
      // The adapter also repairs exact marked components from older OCM builds.
      return Boolean.TRUE.equals(paperApply.invoke(paperAdapter, item));
    } catch (Throwable ignored) {
      return false;
    }
  }

  private void startUsingMainHandIfSupported(Player player) {
    startUsingItemIfSupported(player, EquipmentSlot.HAND);
  }

  private void startUsingItemIfSupported(Player player, EquipmentSlot slot) {
    if (player == null || slot == null) return;
    if (!startUsingItemApiMissing) {
      try {
        player.startUsingItem(slot);
        return;
      } catch (NoSuchMethodError missing) {
        startUsingItemApiMissing = true;
      } catch (RuntimeException failure) {
        reportItemUseFailure(failure);
        return;
      }
    }
    startUsingItemNmsIfSupported(player, slot == EquipmentSlot.OFF_HAND);
  }

  private void reportItemUseFailure(Throwable failure) {
    if (itemUseFailureReported) return;
    itemUseFailureReported = true;
    plugin.getLogger().warning("Sword blocking item activation failed: " + failure);
  }

  private void startUsingItemNmsIfSupported(Player player, boolean offhand) {
    // Ultra-legacy fallback for environments without LivingEntity#startUsingItem(EquipmentSlot).
    // We reflect into NMS to call LivingEntity#startUsingItem(InteractionHand/EnumHand).
    if (player == null) return;
    try {
      final Class<?> craftPlayerClass = player.getClass();
      Method getHandle = craftPlayerGetHandleMethod;
      if (getHandle == null) {
        getHandle = Reflector.getMethod(craftPlayerClass, "getHandle");
        if (getHandle == null) return;
        craftPlayerGetHandleMethod = getHandle;
      }
      final Object handle = getHandle.invoke(player);
      if (handle == null) return;

      final Class<?> handleClass = handle.getClass();
      Method startUsing = nmsStartUsingItemCache.get(handleClass);
      if (!nmsStartUsingItemCache.containsKey(handleClass)) {
        startUsing = resolveNmsStartUsingItem(handleClass);
        nmsStartUsingItemCache.put(handleClass, startUsing);
      }
      if (startUsing == null) return;

      final Class<?> handType = startUsing.getParameterTypes()[0];
      if (!handType.isEnum()) return;
      final Object hand = enumConstantByName(handType, offhand ? "OFF_HAND" : "MAIN_HAND");
      if (hand == null) return;

      startUsing.invoke(handle, hand);
    } catch (ReflectiveOperationException | RuntimeException failure) {
      reportItemUseFailure(failure);
    }
  }

  private java.lang.reflect.Method resolveNmsStartUsingItem(Class<?> handleClass) {
    // Prefer Mojang-named method where available.
    final Method direct = Reflector.getMethod(handleClass, "startUsingItem", 1);
    if (direct != null
        && direct.getReturnType() == void.class
        && direct.getParameterTypes()[0].isEnum()) {
      final Class<?> hand = direct.getParameterTypes()[0];
      if (enumHasConstant(hand, "MAIN_HAND") && enumHasConstant(hand, "OFF_HAND")) {
        return direct;
      }
    }

    // Heuristic fallback: any void method taking an enum hand with MAIN_HAND/OFF_HAND constants.
    Method best = null;
    int bestScore = -1;
    Class<?> current = handleClass;
    while (current != null && current != Object.class) {
      for (Method m : current.getDeclaredMethods()) {
        if (m.getParameterCount() != 1) continue;
        if (m.getReturnType() != void.class) continue;
        final Class<?> param = m.getParameterTypes()[0];
        if (!param.isEnum()) continue;
        if (!enumHasConstant(param, "MAIN_HAND") || !enumHasConstant(param, "OFF_HAND")) continue;

        int score = 0;
        if (m.getName().equals("startUsingItem")) score += 100;
        if (m.getName().equals("c")) score += 50;
        if (m.getName().equals("a")) score += 40;
        final String owner = m.getDeclaringClass().getSimpleName();
        if (owner.contains("Living")) score += 20;
        if (owner.contains("Entity")) score += 10;
        if (score > bestScore) {
          bestScore = score;
          best = m;
        }
      }
      current = current.getSuperclass();
    }

    if (best != null) {
      best.setAccessible(true);
    }
    return best;
  }

  private boolean enumHasConstant(Class<?> enumClass, String name) {
    return enumConstantByName(enumClass, name) != null;
  }

  private Object enumConstantByName(Class<?> enumClass, String name) {
    try {
      for (Object constant : enumClass.getEnumConstants()) {
        if (constant instanceof Enum && ((Enum<?>) constant).name().equals(name)) {
          return constant;
        }
      }
    } catch (Throwable ignored) {
    }
    return null;
  }

  private boolean stripConsumable(ItemStack item) {
    if (!paperSupported || paperAdapter == null || paperClear == null || item == null) return false;
    if (item.getType() == Material.AIR || !isHoldingSword(item.getType())) return false;
    try {
      return Boolean.TRUE.equals(paperClear.invoke(paperAdapter, item));
    } catch (Throwable ignored) {
      return false;
    }
  }

  private boolean shouldHandleConsumable(Player player) {
    return paperSupported
        && paperAdapter != null
        && player != null
        && isEnabled(player)
        && isPaperAnimationEnabled();
  }

  private boolean isPaperAnimationEnabled() {
    return module().getBoolean("paper-animation", true);
  }

  private void sweepConsumableState(Player player, boolean includeStorage) {
    if (!paperSupported || paperAdapter == null || player == null) return;

    final PlayerInventory inv = player.getInventory();
    final boolean enabled = isEnabled(player);
    final boolean supportsAnimation = supportsPaperAnimation(player);

    // Offhand should never carry the component.
    final ItemStack off = inv.getItemInOffHand();
    if (stripConsumable(off)) {
      inv.setItemInOffHand(off);
    }

    final ItemStack main = inv.getItemInMainHand();
    if (supportsAnimation && enabled) {
      if (applyConsumableComponent(player, main)) {
        inv.setItemInMainHand(main);
      }
      if (!includeStorage) {
        return;
      }

      // Keep only the held slot eligible for the component.
      final int held = inv.getHeldItemSlot();
      final ItemStack[] storage = inv.getStorageContents();
      for (int i = 0; i < storage.length; i++) {
        if (i == held) continue;
        final ItemStack item = storage[i];
        if (stripConsumable(item)) {
          inv.setItem(i, item);
        }
      }
      return;
    }

    if (stripConsumable(main)) {
      inv.setItemInMainHand(main);
    }

    if (!includeStorage) {
      return;
    }

    final ItemStack[] storage = inv.getStorageContents();
    for (int i = 0; i < storage.length; i++) {
      final ItemStack item = storage[i];
      if (stripConsumable(item)) {
        inv.setItem(i, item);
      }
    }
  }

  private void stripConsumableState(Player player, boolean includeStorage) {
    if (!paperSupported || paperAdapter == null || player == null) return;

    final PlayerInventory inv = player.getInventory();

    final ItemStack main = inv.getItemInMainHand();
    if (stripConsumable(main)) {
      inv.setItemInMainHand(main);
    }

    final ItemStack off = inv.getItemInOffHand();
    if (stripConsumable(off)) {
      inv.setItemInOffHand(off);
    }

    if (!includeStorage) {
      return;
    }

    final ItemStack[] storage = inv.getStorageContents();
    for (int i = 0; i < storage.length; i++) {
      final ItemStack item = storage[i];
      if (stripConsumable(item)) {
        inv.setItem(i, item);
      }
    }
  }

  // A reload can unregister the blocking listeners before the owning region restores the item.
  private class LegacyShieldLifecycleHandler implements Listener {
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onQuit(PlayerQuitEvent event) {
      restoreOwnedLegacyShield(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPlayerDeath(PlayerDeathEvent e) {
      if (!RegionTasks.isFolia()) finishLegacyDeath(e);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFoliaDeath(PlayerDeathEvent e) {
      // Folia consumes the drops as soon as dispatch returns. Reconcile our item here once all
      // HIGHEST listeners have decided whether the death goes ahead and what it keeps.
      if (RegionTasks.isFolia()) finishLegacyDeath(e);
    }

    private void finishLegacyDeath(PlayerDeathEvent e) {
      final Player p = e.getEntity();
      final UUID id = p.getUniqueId();
      if (!areItemsStored(id) && !legacyStates.containsKey(id)) return;
      final boolean restoreKeptOffhand = !RegionTasks.isFolia() || ownsLegacyShield(p);
      final boolean hadMarkedTemporaryOffhand =
          hasTemporaryLegacyShieldMarker(p.getInventory().getItemInOffHand());
      final ItemStack storedOffhand = storedItems.remove(id);
      final LegacySwordBlockState removedLegacyState = removeLegacyState(id);
      if (storedOffhand == null && removedLegacyState == null) return;

      stopLegacyTaskIfIdle();

      if (storedOffhand == null) {
        return;
      }

      if (e.getKeepInventory()) {
        if (RegionTasks.isFolia()) {
          e.getDrops().removeIf(ModuleSwordBlocking.this::isTemporaryLegacyShieldDrop);
        }
        if (restoreKeptOffhand) p.getInventory().setItemInOffHand(storedOffhand);
        return;
      }

      final List<ItemStack> drops = e.getDrops();
      int temporaryShieldDropIndex = -1;
      for (int i = 0; i < drops.size(); i++) {
        if (isTemporaryLegacyShieldDrop(drops.get(i))) {
          temporaryShieldDropIndex = i;
          break;
        }
      }

      // Synthetic/manual death events may construct shield drops without preserving item metadata.
      // If we know the player had our marked temporary shield in offhand, allow a single shield
      // rewrite.
      if (temporaryShieldDropIndex < 0
          && !RegionTasks.isFolia()
          && hadMarkedTemporaryOffhand
          && canMarkTemporaryLegacyShield()) {
        temporaryShieldDropIndex = firstShieldDropIndex(drops);
      }

      if (temporaryShieldDropIndex >= 0) {
        if (storedOffhand.getType() == Material.AIR) {
          drops.remove(temporaryShieldDropIndex);
        } else {
          drops.set(temporaryShieldDropIndex, storedOffhand);
        }
        return;
      }

      if (storedOffhand.getType() != Material.AIR) {
        drops.add(storedOffhand);
      }
    }

    private int firstShieldDropIndex(List<ItemStack> drops) {
      for (int i = 0; i < drops.size(); i++) {
        final ItemStack item = drops.get(i);
        if (item != null && item.getType() == Material.SHIELD) {
          return i;
        }
      }
      return -1;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPlayerSwapHandItems(PlayerSwapHandItemsEvent e) {
      final Player player = e.getPlayer();
      final UUID uuid = player.getUniqueId();
      if (!areItemsStored(uuid)) return;

      if (RegionTasks.isFolia()) {
        if (!ownsLegacyShield(player)) {
          discardLegacyShield(uuid);
          return;
        }
        e.setCancelled(true);
        if (!isEnabled(player) || supportsPaperAnimation(player)) restore(player, true);
        return;
      }

      if (supportsPaperAnimation(player)) {
        restore(player, true);
        return;
      }

      e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryClick(InventoryClickEvent e) {
      if (!(e.getWhoClicked() instanceof Player)) {
        return;
      }
      final Player player = (Player) e.getWhoClicked();
      if (!areItemsStored(player.getUniqueId())) {
        return;
      }

      if (isSwapOffhandClick(e) || isTemporaryOffhandShieldClick(e)) {
        if (RegionTasks.isFolia() && !ownsLegacyShield(player)) {
          discardLegacyShield(player.getUniqueId());
          return;
        }
        e.setCancelled(true);
        restore(player, true);
      }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onItemDrop(PlayerDropItemEvent e) {
      final Player p = e.getPlayer();
      if (areItemsStored(p.getUniqueId())
          && e.getItemDrop().getItemStack().getType() == Material.SHIELD) {
        // Do not cancel here: this event can represent unrelated shield drops from
        // inventory/hotbar.
        // We only need to end legacy temporary-shield state immediately.
        restore(p, true);
      }
    }
  }

  private class ConsumableLifecycleHandler implements Listener {
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHeld(PlayerItemHeldEvent event) {
      if (!shouldHandleConsumable(event.getPlayer()) || !supportsPaperAnimation(event.getPlayer()))
        return;
      final PlayerInventory inv = event.getPlayer().getInventory();
      final ItemStack prev = inv.getItem(event.getPreviousSlot());
      if (stripConsumable(prev)) {
        inv.setItem(event.getPreviousSlot(), prev);
      }

      final ItemStack next = inv.getItem(event.getNewSlot());
      if (applyConsumableComponent(event.getPlayer(), next)) {
        inv.setItem(event.getNewSlot(), next);
      }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
      final Player player = event.getPlayer();
      if (!shouldHandleConsumable(player) || !supportsPaperAnimation(player)) return;
      final int heldSlotAtEvent = player.getInventory().getHeldItemSlot();
      final org.bukkit.inventory.InventoryView viewAtEvent = player.getOpenInventory();
      // Apply/strip against the actual inventory after the swap has taken place.
      RegionTasks.later(
          plugin,
          player,
          () -> {
            final PlayerInventory inv = player.getInventory();
            final ItemStack main = inv.getItemInMainHand();
            final ItemStack off = inv.getItemInOffHand();
            final boolean mainStripped = stripConsumable(main);
            final boolean offStripped = stripConsumable(off);
            final org.bukkit.inventory.InventoryView currentView = player.getOpenInventory();
            final boolean viewMatches = currentView == viewAtEvent;
            final boolean mainApplied =
                shouldHandleConsumable(player)
                    && supportsPaperAnimation(player)
                    && inv.getHeldItemSlot() == heldSlotAtEvent
                    && viewMatches
                    && applyConsumableComponent(player, main);
            if (mainStripped || mainApplied) {
              inv.setItemInMainHand(main);
            }
            if (offStripped) {
              inv.setItemInOffHand(off);
            }
          },
          1L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
      if (!shouldHandleConsumable(event.getPlayer()) || !supportsPaperAnimation(event.getPlayer()))
        return;
      stripConsumable(event.getItemDrop().getItemStack());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
      if (!shouldHandleConsumable(event.getEntity()) || !supportsPaperAnimation(event.getEntity()))
        return;
      event.getDrops().forEach(ModuleSwordBlocking.this::stripConsumable);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onQuit(PlayerQuitEvent event) {
      stripConsumableState(event.getPlayer(), true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWorldChange(PlayerChangedWorldEvent event) {
      stripConsumableState(event.getPlayer(), true);
    }
  }

  private void ensureLegacyTaskRunning() {
    if (legacyTask != null) return;
    tickCounter = 0;
    // Performance: previously, sword blocking could schedule per-player repeating tasks. When many
    // players
    // block at once this scales poorly (scheduler overhead + allocations). Instead, keep per-player
    // state in
    // a map and run one shared tick task while there is any active legacy blocking state.
    legacyTask =
        Bukkit.getScheduler()
            .runTaskTimer(
                plugin,
                () -> {
                  tickCounter++;
                  if (legacyStates.isEmpty()) {
                    stopLegacyTaskIfIdle();
                    return;
                  }

                  // Iterate over a snapshot to avoid ConcurrentModificationException if
                  // legacyStates is mutated by other
                  // events during this tick (quit/world change, additional right-clicks, etc.).
                  final List<UUID> uuids = new ArrayList<>(legacyStates.keySet());
                  for (UUID uuid : uuids) {
                    final LegacySwordBlockState state = legacyStates.get(uuid);
                    if (state == null) continue;
                    if (!storedItems.containsKey(uuid)) {
                      continue;
                    }

                    final Player player = Bukkit.getPlayer(uuid);
                    if (player == null) {
                      // Cannot restore cleanly; drop state and stored item reference.
                      storedItems.remove(uuid);
                      legacyStates.remove(uuid);
                      continue;
                    }

                    tickLegacyRestore(player, state, tickCounter);
                  }

                  stopLegacyTaskIfIdle();
                },
                1L,
                1L);
  }

  private void stopLegacyTaskIfIdle() {
    if (legacyTask == null) return;
    if (!legacyStates.isEmpty()) return;
    legacyTask.cancel();
    legacyTask = null;
  }

  private static final class LegacySwordBlockState {
    private final Object nativeShield;

    private LegacySwordBlockState(Object nativeShield) {
      this.nativeShield = nativeShield;
    }

    private long restoreAtTick;
    private long nextBlockingCheckTick;
    private long tick;
    private RegionTasks.Task task;
  }

  private static final class EntityInteractionKey {
    private final UUID playerId;
    private final UUID entityId;
    private final EquipmentSlot hand;

    private EntityInteractionKey(UUID playerId, UUID entityId, EquipmentSlot hand) {
      this.playerId = playerId;
      this.entityId = entityId;
      this.hand = hand;
    }

    @Override
    public boolean equals(Object o) {
      if (this == o) return true;
      if (o == null || getClass() != o.getClass()) return false;
      final EntityInteractionKey that = (EntityInteractionKey) o;
      return Objects.equals(playerId, that.playerId)
          && Objects.equals(entityId, that.entityId)
          && hand == that.hand;
    }

    @Override
    public int hashCode() {
      return Objects.hash(playerId, entityId, hand);
    }
  }
}
