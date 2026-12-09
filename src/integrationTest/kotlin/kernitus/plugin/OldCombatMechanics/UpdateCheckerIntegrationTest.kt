/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package kernitus.plugin.OldCombatMechanics

import io.kotest.common.ExperimentalKotest
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kernitus.plugin.OldCombatMechanics.updater.ModuleUpdateChecker
import kernitus.plugin.OldCombatMechanics.updater.SpigetUpdateChecker
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import org.bukkit.Bukkit
import org.bukkit.ChatColor
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.plugin.java.JavaPlugin
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.lang.reflect.Proxy
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.zip.CRC32

@OptIn(ExperimentalKotest::class)
class UpdateCheckerIntegrationTest :
    FunSpec({
        val testPlugin = JavaPlugin.getPlugin(OCMTestMain::class.java)
        val ocm = JavaPlugin.getPlugin(OCMMain::class.java)
        val fileName = "OldCombatMechanics.jar"
        val payload = "ordinary fixture contents stored without compression".toByteArray()

        extensions(MainThreadDispatcherExtension(testPlugin))

        fun pluginJar(
            version: String,
            name: String = "OldCombatMechanics",
        ): ByteArray {
            val main = OCMMain::class.java.name
            val mainClass = main.replace('.', '/') + ".class"
            val buffer = ByteArrayOutputStream()
            JarOutputStream(buffer).use { jar ->
                jar.putNextEntry(JarEntry("plugin.yml"))
                jar.write("name: $name\nversion: $version\nmain: $main\n".toByteArray())
                jar.closeEntry()
                jar.putNextEntry(JarEntry(mainClass))
                checkNotNull(OCMMain::class.java.classLoader.getResourceAsStream(mainClass)).use { it.copyTo(jar) }
                jar.closeEntry()
                jar.putNextEntry(
                    JarEntry("payload.txt").apply {
                        method = JarEntry.STORED
                        size = payload.size.toLong()
                        crc = CRC32().apply { update(payload) }.value
                    },
                )
                jar.write(payload)
                jar.closeEntry()
            }
            return buffer.toByteArray()
        }

        fun checker(
            size: Int,
            stream: () -> InputStream,
        ): SpigetUpdateChecker =
            object : SpigetUpdateChecker() {
                override fun openDownloadConnection(): HttpURLConnection =
                    object : HttpURLConnection(URI("https://example.invalid").toURL()) {
                        override fun connect() = Unit

                        override fun disconnect() = Unit

                        override fun usingProxy() = false

                        override fun getResponseCode() = HTTP_OK

                        override fun getContentLengthLong() = size.toLong()

                        override fun getInputStream(): InputStream = stream()
                    }
            }

        test("updater exposes a replacement only after download and validation") {
            val parent = Files.createTempDirectory(ocm.dataFolder.toPath(), "update-test-").toFile()
            try {
                val updates = parent.resolve("update")
                check(updates.mkdir())
                val destination = updates.resolve(fileName)
                val previous = pluginJar("1.0")
                val replacement = pluginJar("2.0")
                destination.writeBytes(previous)

                val complete =
                    checker(replacement.size) {
                        destination.readBytes().toList() shouldBe previous.toList()
                        updates.listFiles().orEmpty().toList() shouldBe listOf(destination)
                        ByteArrayInputStream(replacement)
                    }

                complete.downloadLatestVersion(updates, fileName) shouldBe true
                destination.readBytes().toList() shouldBe replacement.toList()
                parent.listFiles().orEmpty().toList() shouldBe listOf(updates)
            } finally {
                check(parent.deleteRecursively())
            }
        }

        test("updater preserves a staged plugin through incomplete or invalid responses") {
            val parent = Files.createTempDirectory(ocm.dataFolder.toPath(), "update-test-").toFile()
            try {
                val updates = parent.resolve("update")
                check(updates.mkdir())
                val destination = updates.resolve(fileName)
                val previous = pluginJar("1.0")
                val replacement = pluginJar("2.0")
                destination.writeBytes(previous)

                val corruptJar = replacement.clone()
                val payloadOffset =
                    corruptJar.indices.first { index ->
                        index + payload.size <= corruptJar.size &&
                            payload.indices.all { corruptJar[index + it] == payload[it] }
                    }
                corruptJar[payloadOffset] = 0

                val interrupted =
                    checker(replacement.size) {
                        object : InputStream() {
                            var firstRead = true

                            override fun read(): Int = error("Expected a bulk read")

                            override fun read(
                                target: ByteArray,
                                offset: Int,
                                length: Int,
                            ): Int {
                                if (firstRead) {
                                    firstRead = false
                                    val count = minOf(length, replacement.size / 2)
                                    replacement.copyInto(target, offset, 0, count)
                                    return count
                                }
                                destination.readBytes().toList() shouldBe previous.toList()
                                throw IOException("Disconnected during the response")
                            }
                        }
                    }
                val unusable =
                    listOf(
                        replacement.copyOf(replacement.size / 2),
                        "<html>Download returned an error page</html>".toByteArray(),
                        pluginJar("2.0", "OtherPlugin"),
                        corruptJar,
                    ).map { bytes -> checker(bytes.size) { ByteArrayInputStream(bytes) } }

                for (response in listOf(interrupted) + unusable) {
                    response.downloadLatestVersion(updates, fileName) shouldBe false
                    destination.readBytes().toList() shouldBe previous.toList()
                    parent.listFiles().orEmpty().toList() shouldBe listOf(updates)
                    updates.listFiles().orEmpty().toList() shouldBe listOf(destination)
                }
            } finally {
                check(parent.deleteRecursively())
            }
        }

        for (scenario in listOf("still permitted", "permission revoked", "disconnected")) {
            test("join update notice when player is $scenario") {
                val remoteChecked = AtomicBoolean()
                val remoteWasAsync = AtomicBoolean()
                val permitted = AtomicBoolean(true)
                val online = AtomicBoolean(true)
                val finished = CompletableDeferred<Unit>()
                val messages = mutableListOf<String>()
                val uuid = UUID.randomUUID()
                val player =
                    Player::class.java.cast(
                        Proxy.newProxyInstance(
                            Player::class.java.classLoader,
                            arrayOf(Player::class.java),
                        ) { _, method, args ->
                            when (method.name) {
                                "getUniqueId" -> {
                                    uuid
                                }

                                "isOnline" -> {
                                    Bukkit.isPrimaryThread() shouldBe true
                                    if (remoteChecked.get()) {
                                        // This callback runs inside delivery. The next main-thread task
                                        // can only complete the signal after that delivery has returned.
                                        Bukkit.getScheduler().runTask(testPlugin, Runnable { finished.complete(Unit) })
                                    }
                                    online.get()
                                }

                                "hasPermission" -> {
                                    Bukkit.isPrimaryThread() shouldBe true
                                    args.single() shouldBe "oldcombatmechanics.notify"
                                    permitted.get()
                                }

                                "sendMessage" -> {
                                    Bukkit.isPrimaryThread() shouldBe true
                                    messages.add(ChatColor.stripColor(args.single() as String)!!)
                                    null
                                }

                                else -> {
                                    error("Unexpected player method ${method.name}")
                                }
                            }
                        },
                    )
                val remote =
                    object : SpigetUpdateChecker() {
                        override fun isUpdateAvailable(): Boolean {
                            remoteWasAsync.set(!Bukkit.isPrimaryThread())
                            if (scenario == "permission revoked") permitted.set(false)
                            if (scenario == "disconnected") online.set(false)
                            remoteChecked.set(true)
                            return true
                        }

                        override fun getLatestVersion() = "9.0.0"

                        override fun getUpdateURL() = "https://example.invalid/update"

                        override fun downloadLatestVersion(
                            updateFolderFile: File,
                            fileName: String,
                        ): Boolean = error("Update notice should only provide a manual download link")
                    }
                val autoUpdatePath = "update-checker.auto-update"
                val forceUpgradePath = "force-below-1-18-1-config-upgrade"
                val previousAutoUpdate = ocm.config.get(autoUpdatePath)
                val previousForceUpgrade = ocm.config.get(forceUpgradePath)
                val checker =
                    try {
                        // When a fixture disables the server's update directory, its policy must
                        // take precedence over OCM's auto-update setting.
                        ocm.config.set(autoUpdatePath, ocm.server.updateFolder.isEmpty())
                        ocm.config.set(forceUpgradePath, true)
                        UpdateChecker(ocm, remote)
                    } finally {
                        ocm.config.set(autoUpdatePath, previousAutoUpdate)
                        ocm.config.set(forceUpgradePath, previousForceUpgrade)
                    }
                val module = ModuleUpdateChecker(ocm) { checker }

                module.onPlayerLogin(PlayerJoinEvent(player, ""))
                withTimeout(10_000) { finished.await() }

                remoteWasAsync.get() shouldBe true
                messages shouldBe
                    if (scenario == "still permitted") {
                        listOf(
                            "An update for OldCombatMechanics to version 9.0.0 is available!",
                            "Click here to download it: https://example.invalid/update",
                        )
                    } else {
                        emptyList()
                    }
            }
        }
    })
