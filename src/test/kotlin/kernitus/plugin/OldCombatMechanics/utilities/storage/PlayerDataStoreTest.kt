/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.utilities.storage

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import org.bson.BsonBinaryWriter
import org.bson.Document
import org.bson.codecs.DocumentCodec
import org.bson.codecs.EncoderContext
import org.bson.io.BasicOutputBuffer
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger

class PlayerDataStoreTest :
    StringSpec({
        val player = UUID.randomUUID()
        val world = UUID.randomUUID()

        "coalesces a new record, a modeset assignment and repeated save requests in one write" {
            withDataFile { path ->
                val scheduler = SaveScheduler()
                var writes = 0
                PlayerDataStore(path, scheduler::schedule, ::unexpectedFailure, { source, target ->
                    writes++
                    replace(source, target)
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

        "reads old BSON records directly and keeps mutable copies away from persisted state" {
            withDataFile { path ->
                val otherWorld = UUID.randomUUID()
                val document =
                    Document(
                        player.toString(),
                        Document(
                            "modesetByWorld",
                            Document(world.toString(), "old").append(otherWorld.toString(), "new"),
                        ),
                    )
                BasicOutputBuffer().use { buffer ->
                    BsonBinaryWriter(buffer).use { writer ->
                        DocumentCodec().encode(
                            writer,
                            document,
                            EncoderContext.builder().isEncodingCollectibleDocument(true).build(),
                        )
                    }
                    Files.write(path, buffer.toByteArray())
                }
                val scheduler = SaveScheduler()
                PlayerDataStore(path, scheduler::schedule, ::unexpectedFailure).use { store ->
                    store.getModesetForWorld(player, world) shouldBe "old"
                    store.getModesetForWorld(player, otherWorld) shouldBe "new"
                    store.getModesetForWorld(UUID.randomUUID(), world) shouldBe null
                    scheduler.submitted shouldBe 0

                    val copy = store.getPlayerData(player)
                    copy.clearModesetForWorld(world)
                    store.getModesetForWorld(player, world) shouldBe "old"
                    store.setPlayerData(player, copy)
                    copy.clearModesetForWorld(otherWorld)
                    store.getModesetForWorld(player, otherWorld) shouldBe "new"
                }
                readModeset(path, player, world) shouldBe null
                readModeset(path, player, otherWorld) shouldBe "new"
            }
        }

        "writes changes made during a scheduled save in a second snapshot" {
            withDataFile { path ->
                val scheduler = SaveScheduler()
                val staged = CountDownLatch(1)
                val release = CountDownLatch(1)
                val writes = AtomicInteger()
                val writer = Executors.newSingleThreadExecutor()
                val anotherPlayer = UUID.randomUUID()
                PlayerDataStore(path, scheduler::schedule, ::unexpectedFailure, { source, target ->
                    if (writes.incrementAndGet() == 1) {
                        staged.countDown()
                        release.awaitSignal()
                    }
                    replace(source, target)
                }).use { store ->
                    try {
                        store.setPlayerData(player, playerData(world, "old"))
                        store.scheduleSave()
                        val firstWrite = writer.submit(scheduler.next())
                        staged.awaitSignal()

                        store.setPlayerData(player, playerData(world, "new"))
                        store.setPlayerData(anotherPlayer, playerData(world, "old"))
                        scheduler.submitted shouldBe 1

                        release.countDown()
                        firstWrite.get(10, SECONDS)
                        readModeset(path, player, world) shouldBe "old"
                        readModeset(path, anotherPlayer, world) shouldBe null
                        scheduler.submitted shouldBe 2
                        scheduler.next()()
                        readModeset(path, player, world) shouldBe "new"
                        readModeset(path, anotherPlayer, world) shouldBe "old"
                    } finally {
                        release.countDown()
                        writer.shutdownNow()
                    }
                }
                writes.get() shouldBe 2
            }
        }

        "finishes the active write before the final shutdown flush" {
            withDataFile { path ->
                val cancelled = CountDownLatch(1)
                val scheduler = SaveScheduler(cancelled::countDown)
                val staged = CountDownLatch(1)
                val release = CountDownLatch(1)
                val writes = AtomicInteger()
                val workers = Executors.newFixedThreadPool(2)
                PlayerDataStore(path, scheduler::schedule, ::unexpectedFailure, { source, target ->
                    if (writes.incrementAndGet() == 1) {
                        staged.countDown()
                        release.awaitSignal()
                    }
                    replace(source, target)
                }).use { store ->
                    try {
                        store.setPlayerData(player, playerData(world, "old"))
                        store.scheduleSave()
                        val firstWrite = workers.submit(scheduler.next())
                        staged.awaitSignal()

                        store.setPlayerData(player, playerData(world, "new"))
                        val shutdown = workers.submit(store::close)
                        cancelled.awaitSignal()

                        release.countDown()
                        shutdown.get(10, SECONDS)
                        firstWrite.get(10, SECONDS)
                        readModeset(path, player, world) shouldBe "new"
                        scheduler.submitted shouldBe 1
                    } finally {
                        release.countDown()
                        workers.shutdownNow()
                    }
                }
                writes.get() shouldBe 2
            }
        }

        "keeps the previous file if replacement fails and retries the dirty snapshot on flush" {
            withDataFile { path ->
                val scheduler = SaveScheduler()
                PlayerDataStore(path, scheduler::schedule, ::unexpectedFailure).use { store ->
                    store.setPlayerData(player, playerData(world, "old"))
                }
                val previous = Files.readAllBytes(path)
                val failures = mutableListOf<Exception>()
                val injectedFailure = IOException("Replacement failed")
                var fail = true
                PlayerDataStore(path, scheduler::schedule, failures::add, { source, target ->
                    readModeset(source, player, world) shouldBe "new"
                    if (fail) throw injectedFailure
                    replace(source, target)
                }).use { store ->
                    store.setPlayerData(player, playerData(world, "new"))
                    store.scheduleSave()
                    scheduler.next()()
                    failures shouldBe listOf(injectedFailure)
                    Files.readAllBytes(path).contentEquals(previous) shouldBe true
                    Files.list(path.parent).use { it.count() } shouldBe 1L

                    fail = false
                    store.flush()
                    readModeset(path, player, world) shouldBe "new"
                }
            }
        }

        "fails initialisation when an existing player data path is unreadable or malformed" {
            withDataFile { path ->
                val scheduler = SaveScheduler()
                Files.createDirectory(path)
                val sentinel = Files.createFile(path.resolve("existing"))
                shouldThrow<UncheckedIOException> {
                    PlayerDataStore(path, scheduler::schedule, ::unexpectedFailure)
                }
                Files.exists(sentinel) shouldBe true
                Files.delete(sentinel)
                Files.delete(path)

                val malformed = byteArrayOf(5, 0, 0, 0)
                Files.write(path, malformed)
                shouldThrow<IllegalStateException> {
                    PlayerDataStore(path, scheduler::schedule, ::unexpectedFailure)
                }
                Files.readAllBytes(path).contentEquals(malformed) shouldBe true
                scheduler.submitted shouldBe 0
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

private fun playerData(
    world: UUID,
    modeset: String,
) = PlayerData().also { it.setModesetForWorld(world, modeset) }

private fun readModeset(
    path: Path,
    player: UUID,
    world: UUID,
): String? =
    PlayerDataStore(path, { error("Read should never schedule a save") }, ::unexpectedFailure).use {
        it.getModesetForWorld(player, world)
    }

private fun unexpectedFailure(failure: Exception): Nothing =
    throw AssertionError("Unexpected player data write failure", failure)

private fun replace(
    source: Path,
    target: Path,
) {
    Files.move(source, target, ATOMIC_MOVE, REPLACE_EXISTING)
}

private fun CountDownLatch.awaitSignal() {
    check(await(10, SECONDS)) { "Test operation did not reach the barrier" }
}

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
