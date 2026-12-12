/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, you can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.utilities.damage;

import java.util.function.IntUnaryOperator;
import javax.annotation.Nullable;

final class EnchantmentProtection {
  private EnchantmentProtection() {}

  static int effectivePoints(int total, @Nullable IntUnaryOperator roll) {
    int points = Math.min(25, total);
    if (roll != null && points > 1) {
      // 1.8 rolls uniformly from half the capped total, rounded up, through the full total.
      final int minimum = (points + 1) / 2;
      points = minimum + roll.applyAsInt(points - minimum + 1);
    }
    return Math.min(20, points);
  }
}
