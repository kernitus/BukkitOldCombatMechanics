/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.module;

import io.papermc.paper.event.player.PlayerItemCooldownEvent;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.utilities.Messenger;
import kernitus.plugin.OldCombatMechanics.utilities.reflection.Reflector;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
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
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.projectiles.ProjectileSource;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Clock;
import java.util.*;

/**
 * Allows you to throw enderpearls as often as you like, not only after a cooldown.
 */
public class ModuleDisableEnderpearlCooldown extends OCMModule {

    /**
     * Contains players that threw an ender pearl. As the handler calls launchProjectile,
     * which also calls ProjectileLaunchEvent, we need to ignore that event call.
     */
    private final Set<UUID> ignoredPlayers = new HashSet<>();
    private final boolean nativeCooldownHook;
    private final boolean earlyNativeConsumption;
    private final EarlyCooldown earlyCooldown;
    private boolean earlyCooldownWarning;
    private Clock clock = Clock.systemUTC();
    private Map<UUID, Long> lastLaunched;
    private int cooldown;
    private String message;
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
        cooldown = module().getInt("cooldown");
        if (cooldown > 0) {
            // Performance/correctness:
            // - Use a normal HashMap; WeakHashMap<UUID, ...> can drop entries unpredictably.
            // - Avoid a recurring cleanup task: expired entries are dropped lazily during checks.
            if (lastLaunched == null) lastLaunched = new HashMap<>();
        } else lastLaunched = null;

        message = module().getBoolean("showMessage") ? module().getString("message") : null;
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
            plugin.getServer().getPluginManager().registerEvent(PlayerItemCooldownEvent.class, new Listener() {},
                    EventPriority.HIGHEST, (listener, raw) -> {
                        if (!(raw instanceof PlayerItemCooldownEvent)) return;
                        PlayerItemCooldownEvent event = (PlayerItemCooldownEvent) raw;
                        if (event.getType() == Material.ENDER_PEARL && event.getCooldown() > 0
                                && module.isEnabled(event.getPlayer()) && fromNativePearlUse()) {
                            event.setCancelled(true);
                        }
                    }, plugin, true);
        }

    }

    private static boolean fromNativePearlUse() {
        // Paper also fires item cooldown events for Bukkit cooldown writes and exposes no cause.
        int listenerDepth = 0;
        for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
            final String type = frame.getClassName();
            if (type.equals("org.bukkit.plugin.RegisteredListener") && frame.getMethodName().equals("callEvent")
                    && ++listenerDepth > 1) return false;
            if (type.startsWith("org.bukkit.craftbukkit.") && frame.getMethodName().equals("setCooldown"))
                return false;
            if (type.startsWith("net.minecraft.") && (type.endsWith(".ItemEnderPearl")
                    || type.endsWith(".EnderpearlItem") || type.equals("net.minecraft.world.item.component.UseCooldown")))
                return true;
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
            plugin.getLogger().warning("Could not initialise the legacy pearl cooldown tracker: " + unavailable);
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
            trackerGetter = Arrays.stream(playerHandle.getReturnType().getMethods())
                    .filter(method -> method.getParameterCount() == 0
                            && method.getReturnType().getSimpleName().equals("ItemCooldown"))
                    .findFirst().orElseThrow(() -> new NoSuchMethodException("Item cooldown tracker"));
            Class<?> tracker = trackerGetter.getReturnType();
            Method getItem = Class.forName(craft + ".util.CraftMagicNumbers").getMethod("getItem", Material.class);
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
        if (earlyCooldown == null || lastLaunched == null || event.useItemInHand() == Event.Result.DENY
                || (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK)
                || event.getMaterial() != Material.ENDER_PEARL || !isEnabled(event.getPlayer())) return;
        long remaining = getEnderpearlCooldown(event.getPlayer().getUniqueId());
        if (remaining > 0) {
            event.setUseItemInHand(Event.Result.DENY);
            if (message != null) Messenger.send(event.getPlayer(), message, remaining);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerShoot(ProjectileLaunchEvent e) {
        if (earlyNativeConsumption) return;
        final Player player = getEnabledPearlShooter(e.getEntity());
        if (player == null) return;
        final UUID uuid = player.getUniqueId();
        if (ignoredPlayers.contains(uuid)) return;

        final long remaining = getEnderpearlCooldown(uuid);
        if (remaining > 0) {
            e.setCancelled(true);
            if (message != null) Messenger.send(player, message, remaining);
            return;
        }

        if (nativeCooldownHook) return;

        // On older servers the cooldown cannot be vetoed independently of the launch.
        e.setCancelled(true);
        replaceLegacyPearl(player, uuid);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPearlAccepted(ProjectileLaunchEvent e) {
        if (earlyCooldown == null && (!nativeCooldownHook || lastLaunched == null || e.isCancelled())) return;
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
        if (!e.isCancelled() && lastLaunched != null)
            lastLaunched.put(player.getUniqueId(), clock.instant().getEpochSecond());
    }

    private Player getEnabledPearlShooter(Projectile projectile) {
        if (!(projectile instanceof EnderPearl)) return null;
        final ProjectileSource shooter = projectile.getShooter();
        return shooter instanceof Player && isEnabled((Player) shooter) ? (Player) shooter : null;
    }

    private void replaceLegacyPearl(Player player, UUID uuid) {
        final boolean creative = player.getGameMode() == GameMode.CREATIVE;
        final PlayerInventory inventory = player.getInventory();
        final ItemStack mainHand = inventory.getItemInMainHand();
        final ItemStack offHand = inventory.getItemInOffHand();
        final ItemStack item = isEnderPearl(mainHand) ? mainHand : isEnderPearl(offHand) ? offHand : null;
        if (!creative && item == null) return;

        if (lastLaunched != null) lastLaunched.put(uuid, clock.instant().getEpochSecond());
        ignoredPlayers.add(uuid);
        try {
            player.launchProjectile(EnderPearl.class, player.getEyeLocation().getDirection().multiply(2));
        } finally {
            ignoredPlayers.remove(uuid);
        }
        if (!creative) item.setAmount(item.getAmount() - 1);
    }

    private boolean isEnderPearl(ItemStack itemStack) {
        return itemStack != null && itemStack.getType() == Material.ENDER_PEARL;
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent e) {
        if (lastLaunched != null) lastLaunched.remove(e.getPlayer().getUniqueId());
    }

    /**
     * Get the remaining cooldown time for ender pearls for a given player.
     * @param playerUUID The UUID of the player to check the cooldown for.
     * @return The remaining cooldown time in seconds, or 0 if there is no cooldown or it has expired.
     */
    public long getEnderpearlCooldown(UUID playerUUID) {
        if (lastLaunched != null && lastLaunched.containsKey(playerUUID)) {
            final long currentTime = clock.instant().getEpochSecond();
            final long lastLaunchTime = lastLaunched.get(playerUUID); // Last launch time in seconds
            final long elapsedSeconds = currentTime - lastLaunchTime;
            final long cooldownRemaining = cooldown - elapsedSeconds;
            if (cooldownRemaining <= 0) {
                // Lazy expiry cleanup: if the cooldown has elapsed, drop the entry.
                lastLaunched.remove(playerUUID);
                return 0;
            }
            return Math.max(cooldownRemaining, 0); // Return the remaining cooldown or 0 if it has expired
        }
        return 0;
    }
}
