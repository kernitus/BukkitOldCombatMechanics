/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.utilities.storage

import kernitus.plugin.OldCombatMechanics.OCMMain
import kernitus.plugin.OldCombatMechanics.utilities.RegionTasks
import org.bukkit.plugin.IllegalPluginAccessException
import java.util.UUID
import java.util.logging.Level

/** Stores player data across server restarts. */
object PlayerStorage {
    private const val SAVE_DELAY_TICKS = 2400L

    @Volatile
    private var store: PlayerDataStore? = null

    @JvmStatic
    @Synchronized
    fun initialise(plugin: OCMMain) {
        if (store != null) return

        val path = plugin.dataFolder.toPath().resolve("players.bson")
        store =
            PlayerDataStore(
                path,
                schedule = { save ->
                    try {
                        val task =
                            RegionTasks.asyncLater(
                                plugin,
                                Runnable(save),
                                SAVE_DELAY_TICKS,
                            )
                        task::cancel
                    } catch (failure: IllegalPluginAccessException) {
                        // The final flush also covers writes requested during plugin disable.
                        if (plugin.isEnabled) throw failure
                        val cancel = {}
                        cancel
                    }
                },
                onSaveFailure = { plugin.logger.log(Level.SEVERE, "Error saving player data to $path", it) },
            )
    }

    @JvmStatic
    @Synchronized
    fun close() {
        store?.close()
        store = null
    }

    @JvmStatic
    fun instantSave() {
        activeStore().flush()
    }

    @JvmStatic
    fun scheduleSave() {
        activeStore().scheduleSave()
    }

    @JvmStatic
    fun getPlayerData(uuid: UUID): PlayerData = activeStore().getPlayerData(uuid)

    @JvmStatic
    fun setPlayerData(
        uuid: UUID,
        playerData: PlayerData,
    ) {
        activeStore().setPlayerData(uuid, playerData)
    }

    @JvmStatic
    fun getModesetForWorld(
        playerId: UUID,
        worldId: UUID,
    ): String? = activeStore().getModesetForWorld(playerId, worldId)

    private fun activeStore(): PlayerDataStore = checkNotNull(store) { "Player storage has not been initialised" }
}
