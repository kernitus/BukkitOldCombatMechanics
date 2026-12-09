/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.utilities

import org.bukkit.entity.Player
import java.util.function.BiPredicate
import java.util.function.Consumer
import java.util.function.Predicate

/** Only the adapter knows which copy of PacketEvents defines its listener objects. */
interface PacketBackend : PacketLifecycle.Backend<Any> {
    fun version(): String

    fun supportsSwordAnimation(player: Player): Boolean

    fun soundListener(
        active: Predicate<Any>,
        enabled: Predicate<Player>,
        blockSound: BiPredicate<Player, String>,
    ): Any

    fun sweepListener(
        active: Predicate<Any>,
        enabled: Predicate<Player>,
        onBlocked: Consumer<Player>,
    ): Any
}
