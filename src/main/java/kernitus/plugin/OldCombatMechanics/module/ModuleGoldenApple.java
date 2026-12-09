/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.module;

import com.google.common.collect.ImmutableSet;
import kernitus.plugin.OldCombatMechanics.OCMMain;
import kernitus.plugin.OldCombatMechanics.utilities.Messenger;
import com.cryptomorin.xseries.XMaterial;
import com.cryptomorin.xseries.XPotion;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;


/**
 * Customise the golden apple effects.
 */
public class ModuleGoldenApple extends OCMModule {

    // Default apple effects
    // Gapple: absorption I, regen II
    private static final Set<PotionEffectType> gappleEffects = ImmutableSet.of(PotionEffectType.ABSORPTION,
            PotionEffectType.REGENERATION);
    // Napple: absorption IV, regen II, fire resistance I, resistance I
    private static final Set<PotionEffectType> nappleEffects = ImmutableSet.of(PotionEffectType.ABSORPTION,
            PotionEffectType.REGENERATION, PotionEffectType.FIRE_RESISTANCE, XPotion.RESISTANCE.get());
    private static final XMaterial ENCHANTED_GOLDEN_APPLE = XMaterial.ENCHANTED_GOLDEN_APPLE;
    private List<PotionEffect> enchantedGoldenAppleEffects, goldenAppleEffects;
    private ShapedRecipe enchantedAppleRecipe;
    private final Set<String> warnedUnknownEffectTypes = new HashSet<>();

    private Clock clock = Clock.systemUTC();
    private final Map<UUID, LastEaten> lastEaten = new WeakHashMap<>();
    private Cooldown cooldown;
    private boolean showItemCooldown;
    private final Map<Player, Map<Material, ItemCooldown>> itemCooldowns = new HashMap<>();
    private final Map<UUID, List<Consumption>> pendingConsumptions = new HashMap<>();
    private BukkitTask itemCooldownTask;
    private long itemCooldownGeneration;

    private String normalCooldownMessage, enchantedCooldownMessage;
    private static ModuleGoldenApple INSTANCE;

    public ModuleGoldenApple(OCMMain plugin) {
        super(plugin, "old-golden-apples");
        INSTANCE = this;
        plugin.addDisableListener(this::clearItemCooldowns);
    }

    @SuppressWarnings("deprecated")
    @Override
    public void reload() {
        clearItemCooldowns();
        normalCooldownMessage = module().getString("cooldown.message-normal");
        enchantedCooldownMessage = module().getString("cooldown.message-enchanted");

        cooldown = new Cooldown(
                module().getLong("cooldown.normal"),
                module().getLong("cooldown.enchanted"),
                module().getBoolean("cooldown.is-shared"));
        // Pre-1.13 enchanted apples share the GOLDEN_APPLE material, so a material cooldown would hit both types
        showItemCooldown = module().getBoolean("cooldown.show-item-cooldown")
                && Material.getMaterial("ENCHANTED_GOLDEN_APPLE") != null;
        lastEaten.clear();

        enchantedGoldenAppleEffects = getPotionEffects("enchanted-golden-apple-effects");
        goldenAppleEffects = getPotionEffects("golden-apple-effects");

        try {
            enchantedAppleRecipe = new ShapedRecipe(
                    new NamespacedKey(plugin, "MINECRAFT"),
                    createEnchantedGoldenApple());
        } catch (NoClassDefFoundError e) {
            enchantedAppleRecipe = new ShapedRecipe(createEnchantedGoldenApple());
        }
        enchantedAppleRecipe
                .shape("ggg", "gag", "ggg")
                .setIngredient('g', Material.GOLD_BLOCK)
                .setIngredient('a', Material.APPLE);

        registerCrafting();
    }

    public static ModuleGoldenApple getInstance() {
        return ModuleGoldenApple.INSTANCE;
    }

    private void registerCrafting() {
        if (isEnabled() && module().getBoolean("enchanted-golden-apple-crafting")) {
            if (!Bukkit.getRecipesFor(createEnchantedGoldenApple()).isEmpty())
                return;
            Bukkit.addRecipe(enchantedAppleRecipe);
            debug("Added napple recipe");
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPrepareItemCraft(PrepareItemCraftEvent e) {
        final ItemStack item = e.getInventory().getResult();
        if (item == null)
            return; // This should never ever ever ever run. If it does then you probably screwed
                    // something up.

        if (isEnchantedGoldenApple(item)) {
            final List<HumanEntity> viewers = e.getInventory().getViewers();
            if (viewers.isEmpty()) return;
            final HumanEntity player = viewers.get(0);

            if (isSettingEnabled("no-conflict-mode"))
                return;

            if (!isEnabled(player) || !isSettingEnabled("enchanted-golden-apple-crafting"))
                e.getInventory().setResult(null);
        }
    }

    // Intentionally avoid InventoryView#getPlayer() to prevent class/interface mismatch on 1.12.

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onItemConsume(PlayerItemConsumeEvent e) {
        final Player player = e.getPlayer();

        if (!isEnabled(player))
            return;

        final ItemStack item = e.getItem();
        final boolean enchanted = isEnchantedGoldenApple(item);
        if (!enchanted && item.getType() != Material.GOLDEN_APPLE) return;

        final UUID uuid = player.getUniqueId();
        final Instant now = clock.instant();
        final long remaining = remainingCooldown(uuid, enchanted, now);
        if (remaining > 0) {
            final String message = enchanted ? enchantedCooldownMessage : normalCooldownMessage;
            if (message != null && !message.isEmpty())
                Messenger.send(player, message.replace("%seconds%", String.valueOf(remaining)));
            e.setCancelled(true);
            return;
        }

        final Collection<PotionEffect> before =
                isSettingEnabled("old-potion-effects") ? player.getActivePotionEffects() : null;
        pendingConsumptions.computeIfAbsent(uuid, ignored -> new ArrayList<>())
                .add(new Consumption(e, enchanted, now, before));
        if (itemCooldownTask == null)
            itemCooldownTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickItemCooldowns, 1L, 1L);
    }

    private void applyConsumptionEffects(Player player, Consumption consumption) {
        if (consumption.previousEffects == null) return;
        final Set<PotionEffectType> defaults = consumption.enchanted ? nappleEffects : gappleEffects;
        player.getActivePotionEffects().stream()
                .map(PotionEffect::getType)
                .filter(defaults::contains)
                .forEach(player::removePotionEffect);
        player.addPotionEffects(consumption.previousEffects);
        applyEffects(player, consumption.enchanted ? enchantedGoldenAppleEffects : goldenAppleEffects);
    }

    private boolean applyItemCooldown(Player player, Material material, Instant started, long seconds) {
        if (seconds <= 0) return true;
        Map<Material, ItemCooldown> owned = itemCooldowns.computeIfAbsent(player,
                ignored -> new EnumMap<>(Material.class));
        ItemCooldown previous = owned.get(material);
        int current = player.getCooldown(material);
        if (previous == null ? current != 0 : !previous.matches(player, current)) return true;

        final long generation = itemCooldownGeneration;
        final ItemCooldown next = new ItemCooldown(started, seconds);
        final boolean applied = next.write(player, material, next.remainingTicks(clock.instant()));
        if (generation != itemCooldownGeneration) {
            if (applied && next.matches(player, player.getCooldown(material))) player.setCooldown(material, 0);
            return false;
        }
        if (applied) owned.put(material, next);
        else owned.remove(material);
        return true;
    }

    private void tickItemCooldowns() {
        final long generation = itemCooldownGeneration;
        // Pending events retain their final cancellation state, including changes by later HIGHEST listeners.
        for (Map.Entry<UUID, List<Consumption>> entry : new HashMap<>(pendingConsumptions).entrySet()) {
            UUID uuid = entry.getKey();
            List<Consumption> batch = entry.getValue();
            if (!pendingConsumptions.remove(uuid, batch)) continue;
            Player player = batch.get(0).event.getPlayer();
            if (!player.isOnline() || !isEnabled(player)) continue;

            batch.removeIf(consumption -> consumption.event.isCancelled());
            if (batch.isEmpty()) continue;
            LastEaten eaten = lastEaten.computeIfAbsent(uuid, ignored -> new LastEaten());
            for (Consumption consumption : batch) {
                if (consumption.enchanted) eaten.lastEnchantedEaten = consumption.started;
                else eaten.lastNormalEaten = consumption.started;
            }
            for (Consumption consumption : batch) {
                applyConsumptionEffects(player, consumption);
                if (generation != itemCooldownGeneration) return;
                if (showItemCooldown) {
                    if ((cooldown.sharedCooldown || !consumption.enchanted)
                            && !applyItemCooldown(player, Material.GOLDEN_APPLE, consumption.started, cooldown.normal))
                        return;
                    if ((cooldown.sharedCooldown || consumption.enchanted) && !applyItemCooldown(player,
                            Material.ENCHANTED_GOLDEN_APPLE, consumption.started, cooldown.enchanted))
                        return;
                }
            }
        }

        Iterator<Map.Entry<Player, Map<Material, ItemCooldown>>> players = itemCooldowns.entrySet().iterator();
        while (players.hasNext()) {
            Map.Entry<Player, Map<Material, ItemCooldown>> entry = players.next();
            Player player = entry.getKey();
            boolean active = player.isOnline() && !player.isDead() && isEnabled(player);
            Iterator<Map.Entry<Material, ItemCooldown>> materials = entry.getValue().entrySet().iterator();
            while (materials.hasNext()) {
                Map.Entry<Material, ItemCooldown> material = materials.next();
                ItemCooldown owned = material.getValue();
                int current = player.getCooldown(material.getKey());
                if (!owned.matches(player, current)) {
                    materials.remove();
                    continue;
                }
                int desired = active ? owned.remainingTicks(clock.instant()) : 0;
                // Avoid resending packets for rounding noise, but never retain an expired restriction.
                // Very long durations use renewable one-day windows to avoid native integer overflow.
                if (desired == ItemCooldown.MAX_DISPLAY_TICKS && current > 0) continue;
                if (desired == 0 || Math.abs((long) desired - current) > 1) {
                    boolean applied = owned.write(player, material.getKey(), desired);
                    if (generation != itemCooldownGeneration) {
                        if (applied && owned.matches(player, player.getCooldown(material.getKey())))
                            player.setCooldown(material.getKey(), 0);
                        return;
                    }
                    if (!applied) {
                        materials.remove();
                        continue;
                    }
                }
                if (desired == 0) materials.remove();
            }
            if (entry.getValue().isEmpty()) players.remove();
        }
        stopItemCooldownTaskIfEmpty();
    }

    private void releaseItemCooldowns(Player player) {
        itemCooldownGeneration++;
        pendingConsumptions.remove(player.getUniqueId());
        Map<Material, ItemCooldown> owned = itemCooldowns.remove(player);
        if (owned != null) owned.forEach((material, value) -> {
            if (value.matches(player, player.getCooldown(material))) player.setCooldown(material, 0);
        });
        stopItemCooldownTaskIfEmpty();
    }

    private void clearItemCooldowns() {
        itemCooldownGeneration++;
        pendingConsumptions.clear();
        for (Player player : new ArrayList<>(itemCooldowns.keySet())) releaseItemCooldowns(player);
        stopItemCooldownTaskIfEmpty();
    }

    private void stopItemCooldownTaskIfEmpty() {
        if (itemCooldowns.isEmpty() && pendingConsumptions.isEmpty() && itemCooldownTask != null) {
            itemCooldownTask.cancel();
            itemCooldownTask = null;
        }
    }

    @Override
    public void onModesetChange(Player player) {
        if (!isEnabled(player)) releaseItemCooldowns(player);
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        onModesetChange(event.getPlayer());
    }

    private static final class ItemCooldown {
        private static final int MAX_DISPLAY_TICKS = 24 * 60 * 60 * 20;
        private final Instant started;
        private final long seconds;
        private int writtenTicks;
        private int writtenAge;

        private ItemCooldown(Instant started, long seconds) {
            this.started = started;
            this.seconds = seconds;
        }

        private int remainingTicks(Instant now) {
            Duration elapsed = Duration.between(started, now);
            double remaining = seconds - elapsed.getSeconds() - elapsed.getNano() / 1_000_000_000.0;
            return (int) Math.max(0, Math.min(MAX_DISPLAY_TICKS, Math.ceil(remaining * 20.0)));
        }

        private boolean matches(Player player, int current) {
            int elapsedTicks = player.getTicksLived() - writtenAge;
            // Same-valued foreign writes cannot be distinguished through Bukkit's cooldown API.
            return elapsedTicks >= 0 && current == Math.max(0, writtenTicks - elapsedTicks);
        }

        private boolean write(Player player, Material material, int ticks) {
            player.setCooldown(material, ticks);
            writtenTicks = ticks;
            writtenAge = player.getTicksLived();
            return player.getCooldown(material) == ticks;
        }
    }

    private void applyEffects(LivingEntity target, List<PotionEffect> newEffects) {
        // Semantic gate: pre-1.13 Bukkit potion replacement needs the explicit override path to preserve the
        // legacy apple-effect split; capability detection would change behaviour on compatible-looking APIs.
        final boolean forceOverride = !kernitus.plugin.OldCombatMechanics.utilities.reflection.Reflector
                .versionIsNewerOrEqualTo(1, 13, 0);
        for (PotionEffect newEffect : newEffects) {
            // Find the existing effect of the same type with the highest amplifier
            final PotionEffect highestExistingEffect = target.getActivePotionEffects().stream()
                    .filter(e -> e.getType() == newEffect.getType())
                    .max(Comparator.comparingInt(PotionEffect::getAmplifier))
                    .orElse(null);

            if (highestExistingEffect != null) {
                // If the new effect has a higher amplifier, apply it
                if (newEffect.getAmplifier() > highestExistingEffect.getAmplifier()) {
                    if (forceOverride) {
                        target.addPotionEffect(newEffect, true);
                    } else {
                        target.addPotionEffect(newEffect);
                    }
                }
                // If the amplifiers are the same and the new effect has a longer duration,
                // refresh the duration
                else if (newEffect.getAmplifier() == highestExistingEffect.getAmplifier() &&
                        newEffect.getDuration() > highestExistingEffect.getDuration()) {
                    if (forceOverride) {
                        target.addPotionEffect(newEffect, true);
                    } else {
                        target.addPotionEffect(newEffect);
                    }
                }
                // If the new effect has a lower amplifier or shorter/equal duration, do nothing
            } else {
                // If there is no existing effect of the same type, apply the new effect
                target.addPotionEffect(newEffect);
            }
        }
    }

    @SuppressWarnings("deprecation")
    private ItemStack createEnchantedGoldenApple() {
        final ItemStack parsed = ENCHANTED_GOLDEN_APPLE.parseItem();
        if (parsed != null) {
            return parsed;
        }
        final ItemStack legacy = new ItemStack(Material.GOLDEN_APPLE, 1);
        legacy.setDurability((short) 1);
        return legacy;
    }

    private boolean isEnchantedGoldenApple(ItemStack item) {
        return item != null && ENCHANTED_GOLDEN_APPLE.isSimilar(item);
    }

    private List<PotionEffect> getPotionEffects(String path) {
        final List<PotionEffect> appleEffects = new ArrayList<>();

        final ConfigurationSection sect = module().getConfigurationSection(path);
        for (String key : sect.getKeys(false)) {
            final int duration = sect.getInt(key + ".duration") * 20; // Convert seconds to ticks
            final int amplifier = sect.getInt(key + ".amplifier");

            final PotionEffectType type = XPotion.matchXPotion(key)
                    .map(XPotion::get)
                    .orElse(null);
            if (type == null) {
                if (warnedUnknownEffectTypes.add(key)) {
                    Messenger.warn("[%s] Unknown potion effect '%s' in %s; skipping", getModuleName(), key, path);
                }
                continue;
            }

            final PotionEffect fx = new PotionEffect(type, duration, amplifier);
            appleEffects.add(fx);
        }
        return appleEffects;
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent e) {
        releaseItemCooldowns(e.getPlayer());
        lastEaten.remove(e.getPlayer().getUniqueId());
    }

    /**
     * Get player's current golden apple cooldown
     *
     * @param playerUUID The UUID of the player to check the cooldown for.
     * @return The remaining cooldown time in seconds, or 0 if there is no cooldown,
     *         or it has expired.
     */
    public long getGappleCooldown(UUID playerUUID) {
        return remainingCooldown(playerUUID, false, clock.instant());
    }

    /**
     * Get the remaining cooldown for an enchanted golden apple in seconds.
     */
    public long getNappleCooldown(UUID playerUUID) {
        return remainingCooldown(playerUUID, true, clock.instant());
    }

    private long remainingCooldown(UUID uuid, boolean enchanted, Instant now) {
        final long seconds = enchanted ? cooldown.enchanted : cooldown.normal;
        if (seconds <= 0) return 0;

        final LastEaten eaten = lastEaten.get(uuid);
        Instant latest = null;
        if (eaten != null) {
            latest = cooldown.sharedCooldown
                    ? newer(eaten.lastNormalEaten, eaten.lastEnchantedEaten)
                    : enchanted ? eaten.lastEnchantedEaten : eaten.lastNormalEaten;
        }

        // Two consumptions can be dispatched in the same tick before the pending batch is applied.
        final List<Consumption> pending = pendingConsumptions.get(uuid);
        if (pending != null) {
            for (Consumption consumption : pending) {
                if ((cooldown.sharedCooldown || consumption.enchanted == enchanted)
                        && !consumption.event.isCancelled())
                    latest = newer(latest, consumption.started);
            }
        }
        if (latest == null) return 0;
        return Math.max(0, seconds - Math.max(0, Duration.between(latest, now).getSeconds()));
    }

    private static Instant newer(Instant first, Instant second) {
        return first == null || second != null && first.isBefore(second) ? second : first;
    }

    private static final class LastEaten {
        private Instant lastNormalEaten;
        private Instant lastEnchantedEaten;
    }

    private static final class Consumption {
        private final PlayerItemConsumeEvent event;
        private final boolean enchanted;
        private final Instant started;
        private final Collection<PotionEffect> previousEffects;

        private Consumption(PlayerItemConsumeEvent event, boolean enchanted, Instant started,
                            Collection<PotionEffect> previousEffects) {
            this.event = event;
            this.enchanted = enchanted;
            this.started = started;
            this.previousEffects = previousEffects;
        }
    }

    private static class Cooldown {
        private final long normal;
        private final long enchanted;
        private final boolean sharedCooldown;

        private Cooldown(long normal, long enchanted, boolean sharedCooldown) {
            this.normal = normal;
            this.enchanted = enchanted;
            this.sharedCooldown = sharedCooldown;
        }

    }
}
