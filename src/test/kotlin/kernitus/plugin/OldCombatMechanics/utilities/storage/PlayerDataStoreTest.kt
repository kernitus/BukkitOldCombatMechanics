/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.utilities.storage

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import org.bson.BsonBinaryReader
import org.bson.Document
import org.bson.codecs.DecoderContext
import org.bson.codecs.DocumentCodec
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.util.ArrayDeque
import java.util.UUID

class PlayerDataStoreTest :
    StringSpec({
        val player = UUID.randomUUID()
        val world = UUID.randomUUID()

        "coalesces a new record, a modeset assignment and repeated save requests in one write" {
            withDataFile { path ->
                val scheduler = SaveScheduler()
                var writes = 0
                PlayerDataStore(path, scheduler::schedule, ::unexpectedFailure, { target, bytes ->
                    writes++
                    Files.write(target, bytes)
                }).use { store ->
                    val data = store.getPlayerData(player)
                    data.setModesetForWorld(world, "old")
                    store.setPlayerData(player, data)
                    repeat(10) { store.scheduleSave() }
                    scheduler.submitted shouldBe 1
                    scheduler.next()()
                    writes shouldBe 1
                    readModeset(path, player, world) shouldBe "old"
                }
                writes shouldBe 1
            }
        }
    })

private fun withDataFile(test: (Path) -> Unit) {
    val directory = Files.createTempDirectory("ocm-player-data")
    try {
        test(directory.resolve("players.bson"))
    } finally {
        check(directory.toFile().deleteRecursively()) { "Could not delete test directory $directory" }
    }
}

private fun readModeset(
    path: Path,
    player: UUID,
    world: UUID,
): String? =
    BsonBinaryReader(ByteBuffer.wrap(Files.readAllBytes(path))).use { reader ->
        val records = DocumentCodec().decode(reader, DecoderContext.builder().build())
        val record = records[player.toString()] as? Document
        record?.let { PlayerData.fromDocument(it).getModesetForWorld(world) }
    }

private fun unexpectedFailure(failure: Exception): Nothing =
    throw AssertionError("Unexpected player data write failure", failure)

private class SaveScheduler(
    private val onCancelled: () -> Unit = {},
) {
    private val queue = ArrayDeque<() -> Unit>()

    @Volatile
    var submitted = 0
        private set

    @Synchronized
    fun schedule(task: () -> Unit): () -> Unit {
        submitted++
        queue.addLast(task)
        return {
            synchronized(this) { queue.remove(task) }
            onCancelled()
        }
    }

    @Synchronized
    fun next(): () -> Unit = queue.removeFirst()
}
