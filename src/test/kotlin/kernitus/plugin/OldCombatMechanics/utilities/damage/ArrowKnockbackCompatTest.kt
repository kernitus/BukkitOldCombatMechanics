/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.utilities.damage

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kernitus.plugin.OldCombatMechanics.utilities.damage.ArrowKnockbackCompat.Companion.nativeHorizontal
import kernitus.plugin.OldCombatMechanics.utilities.damage.ArrowKnockbackCompat.Companion.nativeVertical
import kernitus.plugin.OldCombatMechanics.utilities.damage.ArrowKnockbackCompat.KnockbackVector.CHANGE
import kernitus.plugin.OldCombatMechanics.utilities.damage.ArrowKnockbackCompat.KnockbackVector.KICK

// Expected values follow LivingEntity.knockback(power, xd, zd, ...) in the Spigot and Paper
// sources: with kick = (xd, 0, zd).normalize().scale(power), the result is
// (current.x / 2 - kick.x, onGround ? min(0.4, current.y / 2 + power) : current.y, current.z / 2 - kick.z).
// Spigot's event exposes (-kick.x, kick.y, -kick.z) as getKnockback() and power as getForce();
// Paper's event exposes the result minus the current velocity as getKnockback().
class ArrowKnockbackCompatTest :
    StringSpec({
        // A player standing on a block carries one tick of gravity: (0 - 0.08) * 0.98.
        val standing = -0.0784000015258789
        val tolerance = 1e-9

        "Paper semantics add the event's change to the current velocity whatever the ground state" {
            nativeHorizontal(0.2, -0.3, CHANGE) shouldBe (-0.1 plusOrMinus tolerance)
            nativeVertical(standing, 0.45, 0.4, true, CHANGE) shouldBe (standing + 0.45 plusOrMinus tolerance)
            nativeVertical(-0.2, 0.05, 0.4, false, CHANGE) shouldBe (-0.15 plusOrMinus tolerance)
        }

        "Spigot semantics for a grounded stationary victim give the push and lift by the force" {
            nativeHorizontal(0.0, 0.4, KICK) shouldBe (0.4 plusOrMinus tolerance)
            // min(0.4, -0.0392 + 0.4) = 0.3608
            nativeVertical(standing, 0.0, 0.4, true, KICK) shouldBe (0.3607999992370605 plusOrMinus tolerance)
        }

        "Spigot semantics for an airborne victim keep the vertical velocity" {
            nativeVertical(-0.2, 0.0, 0.4, false, KICK) shouldBe (-0.2 plusOrMinus tolerance)
            nativeVertical(0.3, 0.0, 0.4, false, KICK) shouldBe (0.3 plusOrMinus tolerance)
        }

        "Spigot semantics halve a moving victim's horizontal velocity before adding the push" {
            nativeHorizontal(0.3, 0.0, KICK) shouldBe (0.15 plusOrMinus tolerance)
            nativeHorizontal(-0.2, 0.4, KICK) shouldBe (0.3 plusOrMinus tolerance)
        }

        "Spigot semantics cap the grounded lift at 0.4" {
            // min(0.4, 0.3 / 2 + 0.4) = 0.4
            nativeVertical(0.3, 0.0, 0.4, true, KICK) shouldBe (0.4 plusOrMinus tolerance)
        }

        "Spigot semantics lift by the resisted force" {
            // Knockback resistance 0.5 halves power before the event: min(0.4, -0.0392 + 0.2).
            nativeVertical(standing, 0.0, 0.2, true, KICK) shouldBe (0.1607999992370605 plusOrMinus tolerance)
        }
    })
