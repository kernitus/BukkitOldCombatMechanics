/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics

import kotlinx.coroutines.suspendCancellableCoroutine
import org.bukkit.Bukkit
import org.bukkit.plugin.java.JavaPlugin
import kotlin.coroutines.resume

/**
 * Resumes in the scheduler phase after exactly [ticks] server ticks.
 *
 * Tasks already due in that tick run first, except on Paper 1.9, which leaves their order undefined. A test that runs
 * there and observes a task due in n ticks must wait n + 1.
 */
internal suspend fun awaitServerTicks(
    plugin: JavaPlugin,
    ticks: Int = 1,
) {
    require(ticks > 0) { "Tick wait must be positive, got $ticks" }
    repeat(ticks) {
        suspendCancellableCoroutine<Unit> { continuation ->
            val task = Bukkit.getScheduler().runTaskLater(plugin, Runnable { continuation.resume(Unit) }, 1L)
            continuation.invokeOnCancellation { task.cancel() }
        }
    }
}

/** Checks [condition] once per server tick. [maxTicks] only guards against a hang, so choose it generously. */
internal suspend fun awaitCondition(
    plugin: JavaPlugin,
    description: String,
    maxTicks: Int = 400,
    condition: () -> Boolean,
) {
    repeat(maxTicks) {
        if (condition()) return
        awaitServerTicks(plugin)
    }
    check(condition()) { "$description did not happen within $maxTicks server ticks" }
}
