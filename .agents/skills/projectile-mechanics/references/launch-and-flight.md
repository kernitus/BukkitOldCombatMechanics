# Projectile launch and flight

## Ownership and launch attribution

- `old-projectile-trajectory`, `projectile-shoot-offset` and `relative-projectile-velocity` default to disabled. Config version 76 adds unassigned entries to `disabled_modules`. The relative module removes inherited movement per attributed launch and leaves world settings intact. Trajectory alone keeps native inheritance. Enabled `old-potion-throwing` owns the entire player splash launch, restoring its launch geometry and Gaussian spread. Lingering potions, witch throws and dispenser launches remain native.
- Check effective player enablement before native attribution. Require genuine native item dispatch, the actual held Craft stack identity and an unborn projectile. Paper throwable events identify main-hand use even with identical offhand items. Bow events retain the observed original identity and reject ordinary API replacements. A reflectively built unborn replacement before the first observer is indistinguishable through the Bukkit event API. Preserve native launches on platforms that cannot establish attribution. Thrown launches need Paper's `PlayerLaunchProjectileEvent`; bow launches use Bukkit's `EntityShootBowEvent` and need no Paper event, subject to the movement and draw limits in the public API audit.
- Always allow vanilla `BOW` through the bow eligibility check. Read additional materials from `projectile-launch.custom-bows` on reload. Version 79 retains the version 78 tooltip migration. These materials still need native bow dispatch and a matching held stack.
- Capture cloned native inheritance and original launch geometry at the first attributed LOWEST observer. Later movement, ground state, Paper flags, teleports and stance must leave that snapshot intact. Earlier foreign changes remain indistinguishable. Only run the highest-priority attribution check for a captured launch. Keep nested redispatch from consuming an outer context and clear pending contexts on cancellation and reload.

## Insertion and physics

- `ProjectileInsertion` shares detected modern section insertion and legacy Paper post-add safeguards. Finish the move before launch completes where supported to avoid section movement guards and chunk-boundary removal. Cache native handles per Craft wrapper and inspect actual returned handle classes because covariant bridge methods can declare interface return types.
- The next-tick relative offset fallback preserves travelled distance but approximates the first collision. Stop its task once pending work is empty, including after late cancellation.
- Use one age-aware task for custom splash potion gravity. Keep native drag and tick order, including the first native tick.
- Opt-in bow boosting requires a native main-hand bow launch by an unmounted player with `relative-projectile-velocity` enabled and a successful movement correction. Use Paper's public shooter collision API on the arrow's owning region after four flight ticks. Keep native collision, damage, Punch and cancellation, and preserve native shooter collision when the API is unavailable.

## Pearl cooldowns

- A Paper item cooldown event can preserve the native pearl projectile. Bukkit cooldown writes can also fire that event, so veto only attributed native pearl use.
- Paper 1.9 consumes the item and applies cooldown before launch. Check the configured cooldown on item interaction and clear the native tracker only on an attributed launch. Preserve a different cooldown written by another listener and leave native behaviour intact when the tracker is unavailable.
- Paper with Bukkit cooldown support but no Paper cooldown event retains the legacy replacement route. Carry the original launch velocity into the replacement and measure cooldowns from the full launch timestamp. Only successful replacements consume an item or start the cooldown. Restore the throw sound and use statistic for successful native throws.

## Useful checks

- Use actual held native stacks, native bow release and native connection movement packets in `ProjectileLaunchFidelityIntegrationTest`. Temporarily force-load the origin chunk where supported and restore its previous state, since fake connections may leave it unticked. Newer fake clients acknowledge player loading before movement.
- The 8,192-launch distribution case checks variance and fourth moment against disabled native controls. Small samples alone cannot distinguish Gaussian and triangular spread.
- Derive custom bow fixtures from the configuration. Stock Paper checks parsing, reload, vanilla bow retention and configured crossbow rejection. A missing custom material warrants an explicit capability skip because stock Paper cannot exercise its native dispatch. The same applies to crossbow and trident cases on versions lacking those items.
- Use native item use and consecutive native flight positions in `OldPotionThrowingIntegrationTest` and `FishingGravityIntegrationTest`. Synthetic launch dispatch or manual entity ticks cannot verify this native flight path.
