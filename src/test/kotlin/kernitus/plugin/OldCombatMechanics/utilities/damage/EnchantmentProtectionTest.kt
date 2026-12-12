/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, you can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.utilities.damage

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class EnchantmentProtectionTest :
    StringSpec({
        "the roll can use either of the two protection values for Protection II" {
            EnchantmentProtection.effectivePoints(2) { 0 } shouldBe 1
            EnchantmentProtection.effectivePoints(2) { choices -> choices - 1 } shouldBe 2
        }

        "the lower bound for an odd total rounds up" {
            EnchantmentProtection.effectivePoints(5) { 0 } shouldBe 3
            EnchantmentProtection.effectivePoints(5) { choices -> choices - 1 } shouldBe 5
        }

        "the roll uses at most 25 points and the result uses at most 20" {
            EnchantmentProtection.effectivePoints(40) { 0 } shouldBe 13
            EnchantmentProtection.effectivePoints(40) { choices -> choices - 1 } shouldBe 20
        }

        "deterministic protection uses the full total up to 20" {
            EnchantmentProtection.effectivePoints(0, null) shouldBe 0
            EnchantmentProtection.effectivePoints(13, null) shouldBe 13
            EnchantmentProtection.effectivePoints(40, null) shouldBe 20
        }
    })
