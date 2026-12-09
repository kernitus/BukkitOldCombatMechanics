/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package kernitus.plugin.OldCombatMechanics

import io.kotest.common.ExperimentalKotest
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kernitus.plugin.OldCombatMechanics.updater.SpigetUpdateChecker
import org.bukkit.plugin.java.JavaPlugin
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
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
    })
