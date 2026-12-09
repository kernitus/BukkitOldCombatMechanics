/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.utilities.storage

import org.bson.BsonBinaryReader
import org.bson.BsonBinaryWriter
import org.bson.Document
import org.bson.codecs.BsonValueCodecProvider
import org.bson.codecs.DecoderContext
import org.bson.codecs.DocumentCodec
import org.bson.codecs.EncoderContext
import org.bson.codecs.ValueCodecProvider
import org.bson.codecs.configuration.CodecRegistries
import org.bson.io.BasicOutputBuffer
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal class PlayerDataStore(
    path: Path,
    private val schedule: (() -> Unit) -> (() -> Unit),
    private val onSaveFailure: (Exception) -> Unit,
    private val replaceFile: (
        Path,
        Path,
    ) -> Unit = { source, target -> Files.move(source, target, ATOMIC_MOVE, REPLACE_EXISTING) },
) : AutoCloseable {
    private val stateLock = Any()
    private val writeLock = Any()
    private val path = resolveDataPath(path)
    private val documentCodec =
        DocumentCodec(
            CodecRegistries.fromRegistries(
                CodecRegistries.fromCodecs(DocumentCodec(), PlayerDataCodec()),
                CodecRegistries.fromProviders(BsonValueCodecProvider(), ValueCodecProvider()),
            ),
        )

    // Published player records are replaced as a unit and never shared with callers.
    private val players = ConcurrentHashMap(load())
    private var dirty = false
    private var pending: SaveTask? = null
    private var closed = false

    fun getPlayerData(uuid: UUID): PlayerData =
        synchronized(stateLock) {
            val player =
                players[uuid] ?: PlayerData().also {
                    check(!closed) { "Player storage is closed" }
                    players[uuid] = it
                    dirty = true
                    scheduleSaveLocked()
                }
            player.copy()
        }

    fun setPlayerData(
        uuid: UUID,
        playerData: PlayerData,
    ) {
        synchronized(stateLock) {
            check(!closed) { "Player storage is closed" }
            players[uuid] = playerData.copy()
            dirty = true
        }
    }

    fun getModesetForWorld(
        playerId: UUID,
        worldId: UUID,
    ): String? = players[playerId]?.getModesetForWorld(worldId)

    fun scheduleSave() {
        synchronized(stateLock) { scheduleSaveLocked() }
    }

    private fun scheduleSaveLocked() {
        if (closed || !dirty || pending != null) return
        val task = SaveTask()
        pending = task
        try {
            task.cancel = schedule { performScheduledSave(task) }
        } catch (failure: RuntimeException) {
            pending = null
            throw failure
        }
    }

    private fun performScheduledSave(task: SaveTask) {
        synchronized(writeLock) {
            val snapshot =
                synchronized(stateLock) {
                    if (pending !== task) return
                    takeSnapshot()
                }
            val saved = save(snapshot)
            synchronized(stateLock) {
                val changedWhileWriting = dirty
                dirty = dirty || !saved
                if (pending === task) pending = null
                if (changedWhileWriting) scheduleSaveLocked()
            }
        }
    }

    fun flush() {
        synchronized(writeLock) {
            val snapshot =
                synchronized(stateLock) {
                    cancelPendingSave()
                    takeSnapshot()
                }
            if (!save(snapshot)) synchronized(stateLock) { dirty = true }
        }
    }

    override fun close() {
        synchronized(stateLock) {
            if (closed) return
            closed = true
            cancelPendingSave()
        }
        flush()
    }

    private fun cancelPendingSave() {
        pending?.cancel?.invoke()
        pending = null
    }

    private fun takeSnapshot(): Map<UUID, PlayerData>? {
        if (!dirty) return null
        return HashMap(players).also { dirty = false }
    }

    private fun load(): MutableMap<UUID, PlayerData> {
        val bytes =
            try {
                Files.readAllBytes(path)
            } catch (failure: NoSuchFileException) {
                if (Files.notExists(path, NOFOLLOW_LINKS)) return HashMap()
                throw UncheckedIOException("Error loading player data from $path", failure)
            } catch (failure: IOException) {
                throw UncheckedIOException("Error loading player data from $path", failure)
            }

        try {
            BsonBinaryReader(ByteBuffer.wrap(bytes)).use { reader ->
                val document = documentCodec.decode(reader, DecoderContext.builder().build())
                check(reader.bsonInput.position == bytes.size) { "Unexpected data after the player records" }
                return document.entries.associateTo(HashMap()) { (uuid, player) ->
                    UUID.fromString(uuid) to PlayerData.fromDocument(player as Document)
                }
            }
        } catch (failure: RuntimeException) {
            throw IllegalStateException("Invalid player data in $path", failure)
        }
    }

    private fun resolveDataPath(path: Path): Path =
        try {
            // Replace the target of an existing symbolic link, preserving the link itself.
            path.toRealPath()
        } catch (failure: NoSuchFileException) {
            if (!Files.notExists(path, NOFOLLOW_LINKS)) {
                throw UncheckedIOException("Error locating player data at $path", failure)
            }
            path.toAbsolutePath()
        } catch (failure: IOException) {
            throw UncheckedIOException("Error locating player data at $path", failure)
        }

    private fun save(snapshot: Map<UUID, PlayerData>?): Boolean {
        if (snapshot == null) return true

        return try {
            val document = Document()
            snapshot.forEach { (uuid, player) -> document[uuid.toString()] = player }
            BasicOutputBuffer().use { buffer ->
                BsonBinaryWriter(buffer).use { writer ->
                    documentCodec.encode(
                        writer,
                        document,
                        EncoderContext.builder().isEncodingCollectibleDocument(true).build(),
                    )
                }
                val staged = Files.createTempFile(path.parent, "players-", ".bson.tmp")
                try {
                    FileChannel.open(staged, WRITE).use { channel ->
                        buffer.pipe(Channels.newOutputStream(channel))
                        channel.force(true)
                    }
                    replaceFile(staged, path)
                } finally {
                    Files.deleteIfExists(staged)
                }
            }
            true
        } catch (failure: Exception) {
            onSaveFailure(failure)
            false
        }
    }

    private fun PlayerData.copy() = PlayerData().also { it.modesetByWorld = HashMap(modesetByWorld) }

    private class SaveTask {
        var cancel: (() -> Unit)? = null
    }
}
