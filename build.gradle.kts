/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import groovy.json.JsonSlurper
import io.papermc.hangarpublishplugin.model.Platforms
import org.gradle.api.Action
import org.gradle.api.attributes.java.TargetJvmVersion
import org.gradle.api.file.FileCopyDetails
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.workers.WorkAction
import org.gradle.workers.WorkParameters
import org.gradle.workers.WorkerExecutor
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import xyz.jpenilla.runpaper.task.RunServer
import java.io.Closeable
import java.io.Serializable
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

val paperVersions: List<String> =
    (property("paperVersions") as String)
        .split(",")
        .map { it.trim() }

plugins {
    `java-library`
    kotlin("jvm") version "2.5.0"
    id("com.diffplug.spotless") version "8.12.0"
    id("com.gradleup.shadow") version "9.6.1"
    id("xyz.jpenilla.run-paper") version "3.1.0"
    idea
    id("io.papermc.hangar-publish-plugin") version "0.1.4"
}

spotless {
    java {
        target("src/**/*.java")
        googleJavaFormat("1.30.0")
    }

    kotlin {
        target("src/**/*.kt")
        ktlint()
        suppressLintsFor {
            step = "ktlint"
            shortCode = "standard:package-name"
        }
    }

    kotlinGradle {
        target("*.gradle.kts", "gradle/**/*.gradle.kts")
        ktlint()
        endWithNewline()
    }

    format("misc") {
        target("*.md", "*.yml", "*.yaml", "*.properties", ".editorconfig")
        trimTrailingWhitespace()
        endWithNewline()
    }
}

tasks.named("check") {
    dependsOn("spotlessCheck", "integrationTestClasses", "apiSmokeTestClasses")
}

// Make sure javadocs are available to IDE
idea {
    module {
        isDownloadJavadoc = true
        isDownloadSources = true
    }
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://oss.sonatype.org/content/repositories/snapshots")
    maven("https://oss.sonatype.org/content/repositories/central")
    // PacketEvents
    maven("https://repo.codemc.io/repository/maven-releases/")
    maven("https://repo.codemc.io/repository/maven-snapshots/")
    // Placeholder API
    maven("https://repo.extendedclip.com/content/repositories/placeholderapi/")
    // CodeMC Repo for bStats
    maven("https://repo.codemc.org/repository/maven-public/")
    // Auth library from Minecraft
    maven("https://libraries.minecraft.net/")
}

group = "kernitus.plugin.OldCombatMechanics"
version = "2.8.2-SNAPSHOT" // x-release-please-version
description = "OldCombatMechanics"

java {
    toolchain {
        // Read the modern Paper API while retaining Java 8 plugin bytecode below.
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

sourceSets {
    val integrationTest by creating {
        kotlin.setSrcDirs(listOf("src/integrationTest/kotlin"))
        resources.setSrcDirs(listOf("src/integrationTest/resources"))
        compileClasspath += main.get().output
        runtimeClasspath += output + main.get().output
    }
    val apiSmokeTest by creating {
        java.setSrcDirs(listOf("src/apiSmokeTest/java"))
        resources.setSrcDirs(listOf("src/apiSmokeTest/resources"))
        compileClasspath += main.get().output
        runtimeClasspath += output + main.get().output
    }
}

configurations {
    val integrationTestImplementation by getting {
        extendsFrom(configurations.implementation.get())
    }
    create("integrationTestServerPlugins") {
        isCanBeConsumed = false
        isCanBeResolved = true
    }
}

configurations.named("compileClasspath") {
    attributes.attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25)
}
configurations.named("integrationTestCompileClasspath") {
    attributes.attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25)
}
configurations.named("apiSmokeTestCompileClasspath") {
    attributes.attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25)
}

val paperApi = "io.papermc.paper:paper-api:26.3.build.277-stable"
val packetEventsVersion = "2.15.1"

dependencies {
    implementation("org.bstats:bstats-bukkit:3.2.1")
    // Server-provided: intentionally pinned to the oldest supported runtime baseline
    // (Minecraft 1.9.4 / Netty 4.0.23.Final) so compile-only code cannot use newer Netty APIs unavailable on legacy servers.
    compileOnly("io.netty:netty-all:4.0.23.Final")
    // Placeholder API
    compileOnly("me.clip:placeholderapi:2.12.3")
    // For BSON file serialisation
    implementation("org.mongodb:bson:5.17.0")
    // Paper is supplied by the server and must remain compile-only.
    compileOnly(paperApi)
    testImplementation("io.kotest:kotest-runner-junit5-jvm:5.9.1")
    testImplementation("io.kotest:kotest-assertions-core-jvm:5.9.1")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    // JSR-305 annotations (javax.annotation.Nullable)
    compileOnly("com.google.code.findbugs:jsr305:3.0.2")
    // PacketEvents
    implementation("com.github.retrooper:packetevents-spigot:$packetEventsVersion")
    // XSeries
    implementation("com.github.cryptomorin:XSeries:14.1.0")

    // For ingametesting
    // Mojang mappings for NMS

    /*
    compileOnly("com.mojang:authlib:6.0.54")
    paperweight.paperDevBundle("1.19.2-R0.1-SNAPSHOT")
    // For reflection remapping
    implementation("xyz.jpenilla:reflection-remapper:0.1.3")
     */

    // Integration test dependencies
    implementation("org.jetbrains.kotlin:kotlin-stdlib-jdk8:2.5.0")
    add("integrationTestImplementation", "org.jetbrains.kotlin:kotlin-stdlib-jdk8:2.5.0")
    add("integrationTestImplementation", "org.jetbrains.kotlin:kotlin-test:2.5.0")
    add("integrationTestImplementation", "org.jetbrains.kotlin:kotlin-reflect:2.5.0")
    add("integrationTestImplementation", "io.kotest:kotest-runner-junit5-jvm:5.9.1")
    add("integrationTestImplementation", "io.kotest:kotest-assertions-core-jvm:5.9.1")
    add("integrationTestImplementation", "xyz.jpenilla:reflection-remapper:0.1.3")
    add("integrationTestCompileOnly", paperApi)
    add("integrationTestCompileOnly", "com.mojang:authlib:6.0.54")
    add("integrationTestCompileOnly", "io.netty:netty-all:4.0.23.Final")

    // Java-only API smoke plugin dependencies
    add("apiSmokeTestCompileOnly", sourceSets.main.get().output)
    add("apiSmokeTestCompileOnly", paperApi)
    add("apiSmokeTestCompileOnly", "io.netty:netty-all:4.0.23.Final")
    add("apiSmokeTestCompileOnly", "com.github.retrooper:packetevents-api:$packetEventsVersion")
}

// Substitute ${pluginVersion} in plugin.yml with version defined above
class ExpandPluginVersionAction(
    private val version: String,
) : Action<FileCopyDetails>,
    Serializable {
    override fun execute(details: FileCopyDetails) {
        details.expand(mapOf("pluginVersion" to version))
    }
}

class ExpandBuildCommitAction(
    private val commit: String,
) : Action<FileCopyDetails>,
    Serializable {
    override fun execute(details: FileCopyDetails) {
        details.expand(mapOf("buildCommit" to commit))
    }
}

val gitShortHashProvider =
    providers
        .exec {
            commandLine("git", "rev-parse", "--short", "HEAD")
        }.standardOutput.asText
        .map { it.trim() }

val pluginVersion = project.version.toString()
tasks.named<Copy>("processResources") {
    val buildCommit = runCatching { gitShortHashProvider.get() }.getOrDefault("")
    inputs.property("pluginVersion", pluginVersion)
    inputs.property("buildCommit", buildCommit)
    filesMatching("plugin.yml", ExpandPluginVersionAction(pluginVersion))
    filesMatching("ocm-build.properties", ExpandBuildCommitAction(buildCommit))
}

tasks.withType<JavaCompile>().configureEach {
    mustRunAfter("spotlessCheck")
    options.encoding = "UTF-8"
    options.release.set(8)
    // Java 8 and deprecated Bukkit APIs are required for older servers.
    options.compilerArgs.addAll(listOf("-Xlint:divzero,empty,fallthrough,finally,-options,-removal", "-Werror"))
}

tasks.test {
    mustRunAfter("integrationTestClasses", "apiSmokeTestClasses")
    useJUnitPlatform()
    failFast = true
}

val packetAdapterPackage = "kernitus.plugin.OldCombatMechanics.packet.adapter"
val packetEventsDependencies = "com.github.retrooper:packetevents-.*"

// Compile the adapter once. The relocated copy links to bundled PacketEvents while the
// original class in the final jar links to the standalone plugin through softdepend.
val relocateBundledPacketEvents =
    tasks.register<ShadowJar>("relocateBundledPacketEvents") {
        archiveClassifier.set("bundled-packetevents")
        destinationDirectory.set(layout.buildDirectory.dir("intermediates/packetevents"))
        configurations = listOf(project.configurations.runtimeClasspath.get())
        from(sourceSets.main.get().output) {
            include("${packetAdapterPackage.replace('.', '/')}/**")
        }
        dependencies {
            include(dependency(packetEventsDependencies))
        }
        relocate(packetAdapterPackage, "kernitus.plugin.OldCombatMechanics.packet.bundled")
        relocate("com.github.retrooper.packetevents", "kernitus.plugin.OldCombatMechanics.lib.packetevents.api")
        relocate("io.github.retrooper.packetevents", "kernitus.plugin.OldCombatMechanics.lib.packetevents.impl")
    }

val shadowJarTask =
    tasks.named<ShadowJar>("shadowJar") {
        dependsOn("jar")
        archiveFileName.set("${project.name}.jar")
        from(relocateBundledPacketEvents.flatMap { it.archiveFile }.map { zipTree(it.asFile) }) {
            exclude("META-INF/MANIFEST.MF")
        }
        dependencies {
            exclude(dependency(packetEventsDependencies))
        }
        relocate("org.bstats", "kernitus.plugin.OldCombatMechanics.lib.bstats")
        relocate("com.cryptomorin.xseries", "kernitus.plugin.OldCombatMechanics.lib.xseries")
    }

// Keep packaging behind verification when both are requested by build.
tasks.withType<ShadowJar>().configureEach {
    mustRunAfter("check")
}

// For ingametesting

/*
tasks.reobfJar {
    outputJar.set(File(buildDir, "libs/${project.name}.jar"))
}
 */

tasks.assemble {
    // For ingametesting
    // dependsOn("reobfJar")
    dependsOn("shadowJar")
}

kotlin {
    jvmToolchain(25)
}

tasks.withType<KotlinCompile>().configureEach {
    mustRunAfter("spotlessCheck")
    compilerOptions.jvmTarget.set(JvmTarget.JVM_1_8)
    // Kotlin uses 0 to select one code generation thread per available processor.
    compilerOptions.freeCompilerArgs.add("-Xbackend-threads=0")
}

tasks.named<KotlinCompile>("compileKotlin") {
    compilerOptions.freeCompilerArgs.add("-Xjdk-release=1.8")
}

val relocateIntegrationTestClasses =
    tasks.register<ShadowJar>("relocateIntegrationTestClasses") {
        archiveClassifier.set("tests-relocated")
        dependsOn("compileIntegrationTestKotlin")
        configurations = emptyList()
        from(sourceSets["integrationTest"].output)
        relocate("com.github.retrooper.packetevents", "kernitus.plugin.OldCombatMechanics.lib.packetevents.api")
        relocate("io.github.retrooper.packetevents", "kernitus.plugin.OldCombatMechanics.lib.packetevents.impl")
    }

val integrationTestStandalonePacketEventsJar =
    providers.gradleProperty("integrationTestStandalonePacketEventsJar").map { file(it) }

val integrationTestJarTask =
    tasks.register<Jar>("integrationTestJar") {
        archiveClassifier.set("tests")
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE

        if (integrationTestStandalonePacketEventsJar.isPresent) {
            from(sourceSets["integrationTest"].output)
        } else {
            dependsOn(relocateIntegrationTestClasses)
            from(relocateIntegrationTestClasses.flatMap { it.archiveFile }.map { zipTree(it.asFile) })
        }

        project.configurations["integrationTestRuntimeClasspath"].forEach { file: File ->
            if (file.name.contains("packetevents", ignoreCase = true)) {
                return@forEach
            }
            from(if (file.isDirectory) file else zipTree(file))
        }

        exclude("META-INF/*.SF")
        exclude("META-INF/*.DSA")
        exclude("META-INF/*.RSA")
        exclude("META-INF/*.EC")
        exclude("META-INF/*.MF")
        exclude("module-info.class")
        exclude("META-INF/versions/**/module-info.class")
    }

val apiSmokeTestJarTask =
    tasks.register<Jar>("apiSmokeTestJar") {
        archiveClassifier.set("api-smoke-test")
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE

        dependsOn("apiSmokeTestClasses")

        from(sourceSets["apiSmokeTest"].output)

        exclude("META-INF/*.SF")
        exclude("META-INF/*.DSA")
        exclude("META-INF/*.RSA")
        exclude("META-INF/*.EC")
        exclude("META-INF/*.MF")
        exclude("module-info.class")
        exclude("META-INF/versions/**/module-info.class")
    }

val integrationTestMinecraftVersion =
    (findProperty("integrationTestMinecraftVersion") as String?) ?: "1.19.2"

val defaultIntegrationTestVersions =
    listOf(integrationTestMinecraftVersion, "26.4.1", "26.1.2", "1.21.11", "1.12", "1.9.4")
        .distinct()

val integrationTestVersions: List<String> =
    (findProperty("integrationTestVersions") as String?)
        ?.split(",")
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() }
        ?.ifEmpty { defaultIntegrationTestVersions }
        ?: defaultIntegrationTestVersions

val integrationTestJavaVersionLegacy =
    (findProperty("integrationTestJavaVersionLegacy") as String?)?.toInt() ?: 17
val integrationTestJavaVersionLegacyPre13 =
    (findProperty("integrationTestJavaVersionLegacyPre13") as String?)?.toInt()
val integrationTestJavaVersionLegacy16 =
    (findProperty("integrationTestJavaVersionLegacy16") as String?)?.toInt()
val integrationTestJavaVersionModern =
    (findProperty("integrationTestJavaVersionModern") as String?)?.toInt() ?: 25
val apiSmokeTestMinecraftVersion =
    (findProperty("apiSmokeTestMinecraftVersion") as String?) ?: "1.19.2"

fun parseMinecraftVersion(version: String): Triple<Int, Int, Int> {
    val parts = version.split(".")
    val major = parts.getOrNull(0)?.toIntOrNull() ?: 0
    val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
    val patch = parts.getOrNull(2)?.toIntOrNull() ?: 0
    return Triple(major, minor, patch)
}

fun needsLegacyVanillaJar(version: String): Boolean {
    val (major, minor, _) = parseMinecraftVersion(version)
    return major == 1 && minor <= 12
}

fun usesLegacyPaperclip(version: String): Boolean {
    val (major, minor, _) = parseMinecraftVersion(version)
    return major == 1 && minor <= 16
}

fun requiresModernJava(version: String): Boolean {
    val (major, minor, patch) = parseMinecraftVersion(version)
    if (major > 1) return true
    if (minor > 20) return true
    return minor == 20 && patch >= 5
}

fun requiredJavaVersion(
    version: String,
    kotest: Boolean = false,
): Int {
    if (needsLegacyVanillaJar(version)) return integrationTestJavaVersionLegacyPre13 ?: if (kotest) 17 else 8
    if (requiresModernJava(version)) return integrationTestJavaVersionModern
    if (usesLegacyPaperclip(version)) return integrationTestJavaVersionLegacy16 ?: if (kotest) 17 else 11
    return integrationTestJavaVersionLegacy
}

fun supportsDamageTypeIntegrationDatapack(version: String): Boolean {
    val (major, minor, patch) = parseMinecraftVersion(version)
    if (major > 1) return true
    if (major < 1) return false
    if (minor > 21) return true
    return minor == 21 && patch >= 11
}

data class KotestSummary(
    val specsPassed: Int?,
    val specsFailed: Int?,
    val specsTotal: Int?,
    val testsPassed: Int?,
    val testsFailed: Int?,
    val testsIgnored: Int?,
    val testsTotal: Int?,
    val failures: List<String>,
    val failureDetails: List<String>,
)

fun parseKotestSummary(logFile: File): KotestSummary? {
    if (!logFile.exists()) return null

    val lines = logFile.readLines()
    var inFailures = false
    var blockContext: String? = null // "specs" or "tests"

    var specsPassed: Int? = null
    var specsFailed: Int? = null
    var specsTotal: Int? = null

    var testsPassed: Int? = null
    var testsFailed: Int? = null
    var testsIgnored: Int? = null
    var testsTotal: Int? = null

    val failures = mutableListOf<String>()
    val failureDetails = mutableListOf<String>()

    val numberLine = Regex("^(\\d+) (passed|failed|ignored|total)$")
    val inlineSpecsLine = Regex("^Specs:\\s*(\\d+) passed,\\s*(\\d+) failed,\\s*(\\d+) total$")
    val inlineTestsLine = Regex("^Tests:\\s*(\\d+) passed,\\s*(\\d+) failed,\\s*(\\d+) ignored,\\s*(\\d+) total$")
    val stackTopLine = Regex("^\\s*[^\\s].*\\(([^)]+:\\d+)\\)\\s*$")

    var lastTestName: String? = null
    var pendingFailureName: String? = null
    var pendingFailureMessage: String? = null

    for (raw in lines) {
        val line = raw.substringAfter("]:", raw).trim()

        when {
            line.startsWith(">> There were test failures") -> {
                inFailures = true
                blockContext = null
            }

            line.startsWith("Specs:") -> {
                inFailures = false
                val inline = inlineSpecsLine.matchEntire(line)
                if (inline != null) {
                    specsPassed = inline.groupValues[1].toInt()
                    specsFailed = inline.groupValues[2].toInt()
                    specsTotal = inline.groupValues[3].toInt()
                    blockContext = null
                } else {
                    blockContext = "specs"
                }
            }

            line.startsWith("Tests:") -> {
                inFailures = false
                val inline = inlineTestsLine.matchEntire(line)
                if (inline != null) {
                    testsPassed = inline.groupValues[1].toInt()
                    testsFailed = inline.groupValues[2].toInt()
                    testsIgnored = inline.groupValues[3].toInt()
                    testsTotal = inline.groupValues[4].toInt()
                    blockContext = null
                } else {
                    blockContext = "tests"
                }
            }

            inFailures -> {
                val cleaned = line.removePrefix("-").trim()
                if (cleaned.isNotBlank()) {
                    failures.add(cleaned)
                }
            }

            line.startsWith("- ") -> {
                lastTestName = line.removePrefix("-").trim()
            }

            line == "FAILED" -> {
                pendingFailureName = lastTestName
                pendingFailureMessage = null
            }

            pendingFailureName != null && pendingFailureMessage == null && line.isNotBlank() -> {
                // First line after FAILED is usually the assertion message.
                pendingFailureMessage = line
            }

            pendingFailureName != null && pendingFailureMessage != null -> {
                val match = stackTopLine.matchEntire(line)
                if (match != null) {
                    val location = match.groupValues[1]
                    val name = pendingFailureName!!
                    val message = pendingFailureMessage!!
                    failureDetails.add("$name: $message ($location)")
                    pendingFailureName = null
                    pendingFailureMessage = null
                }
            }

            blockContext != null -> {
                val match = numberLine.matchEntire(line)
                if (match != null) {
                    val value = match.groupValues[1].toInt()
                    when (blockContext) {
                        "specs" -> {
                            when (match.groupValues[2]) {
                                "passed" -> specsPassed = value
                                "failed" -> specsFailed = value
                                "total" -> specsTotal = value
                            }
                        }

                        "tests" -> {
                            when (match.groupValues[2]) {
                                "passed" -> testsPassed = value
                                "failed" -> testsFailed = value
                                "ignored" -> testsIgnored = value
                                "total" -> testsTotal = value
                            }
                        }
                    }
                }
            }
        }
    }

    if (
        specsPassed == null && specsFailed == null && specsTotal == null &&
        testsPassed == null && testsFailed == null && testsIgnored == null && testsTotal == null &&
        failures.isEmpty()
    ) {
        return null
    }

    return KotestSummary(
        specsPassed,
        specsFailed,
        specsTotal,
        testsPassed,
        testsFailed,
        testsIgnored,
        testsTotal,
        failures,
        failureDetails.distinct(),
    )
}

fun sha1(file: File): String {
    val digest = MessageDigest.getInstance("SHA-1")
    file.inputStream().use { input ->
        val buffer = ByteArray(8192)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

// One version's failures must not stop the others from running and reporting.
if (gradle.startParameter.taskNames.any { it.removePrefix(":") in setOf("integrationTest", "integrationTestMatrix") }) {
    gradle.startParameter.isContinueOnFailure = true
}

tasks.register("integrationTest") {
    group = "verification"
    description = "Runs integration tests against all configured Paper versions."
    dependsOn("integrationTestMatrix")
}

tasks.named<RunServer>("runServer") {
    enabled = false
    description = "Disabled. Use integrationTest/integrationTestMatrix instead."
}

tasks.withType<RunServer>().configureEach {
    notCompatibleWithConfigurationCache("run-paper tasks access Project at execution time.")
}

// Patch using the same download service as the server tasks without touching their plugins.
abstract class PrepareLegacyPaper : RunServer() {
    override fun preExec(workingDir: Path) = Unit
}

// Gradle runs tasks of one project in sequence unless they hand their work to the Worker API.
abstract class IntegrationTestServers : BuildService<BuildServiceParameters.None> {
    val launches = ConcurrentHashMap<String, () -> Unit>()
}

interface ServerLaunchParameters : WorkParameters {
    val servers: Property<IntegrationTestServers>
    val taskPath: Property<String>
}

abstract class ServerLaunch : WorkAction<ServerLaunchParameters> {
    override fun execute() =
        parameters.servers
            .get()
            .launches
            .remove(parameters.taskPath.get())!!()
}

abstract class IntegrationTestServer : RunServer() {
    @get:Internal
    abstract val servers: Property<IntegrationTestServers>

    @get:Inject
    abstract val workers: WorkerExecutor

    override fun exec() {
        val key = path
        val pool = servers
        pool.get().launches[key] = {
            try {
                super.exec()
            } finally {
                (standardOutput as? Closeable)?.close()
            }
        }
        workers.noIsolation().submit(ServerLaunch::class.java) {
            servers.set(pool)
            taskPath.set(key)
        }
    }
}

val integrationTestServers =
    gradle.sharedServices.registerIfAbsent("integrationTestServers", IntegrationTestServers::class) {
        // Each server uses up to 3 GB of memory.
        maxParallelUsages.set(
            providers.gradleProperty("integrationTestParallelServers").map { it.toInt() }.orElse(3),
        )
    }

val integrationTestMatrixTasks = mutableListOf<TaskProvider<Task>>()
val integrationTestServerJar = providers.gradleProperty("integrationTestServerJar").map { file(it) }

val kotestSpecFilterProvider = providers.systemProperty("kotest.filter.specs")
val kotestTestFilterProvider = providers.systemProperty("kotest.filter.tests")

fun versionTaskSuffix(version: String): String = version.replace(Regex("[^A-Za-z0-9]"), "_")

for (version in integrationTestVersions) {
    val suffix = versionTaskSuffix(version)
    val runDir = file("run/$version")
    val resultFile = runDir.resolve("plugins/OldCombatMechanicsTest/test-results.txt")
    val countsFile = runDir.resolve("plugins/OldCombatMechanicsTest/test-counts.txt")
    val failuresFile = runDir.resolve("plugins/OldCombatMechanicsTest/test-failures.txt")
    val vanillaCacheFile = runDir.resolve("cache/mojang_$version.jar")
    val patchedPaperJar = runDir.resolve("cache/patched_$version.jar")
    val logFile = layout.buildDirectory.file("integration-test-logs/$suffix.log")
    val datapackSourceDir = layout.projectDirectory.dir("src/integrationTest/datapacks")
    val kotestLauncher =
        javaToolchains.launcherFor {
            val javaVersion = requiredJavaVersion(version, kotest = true)
            require(javaVersion >= 17) { "The Paper $version Kotest suite requires Java 17 or newer." }
            languageVersion.set(JavaLanguageVersion.of(javaVersion))
        }

    val writePropsTask =
        tasks.register<WriteProperties>("writeProperties$suffix") {
            encoding = "UTF-8"
            property("online-mode", false)
            property("server-ip", "127.0.0.1")
            // Let the system choose a free port so that servers can overlap.
            property("server-port", 0)
            destinationFile.set(runDir.resolve("server.properties"))
        }

    val downloadVanillaTask =
        if (usesLegacyPaperclip(version) && !integrationTestServerJar.isPresent) {
            tasks.register("downloadVanilla$suffix") {
                outputs.file(vanillaCacheFile)
                notCompatibleWithConfigurationCache("Downloads vanilla server jar for legacy Paper versions.")
                doLast {
                    val slurper = JsonSlurper()
                    val manifestText =
                        URI("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json")
                            .toURL()
                            .readText()
                    val manifest = slurper.parseText(manifestText) as Map<*, *>
                    val versionsList =
                        manifest["versions"] as? List<Map<*, *>>
                            ?: throw GradleException("Invalid Mojang manifest format: missing 'versions' list.")
                    val versionEntry =
                        versionsList.firstOrNull { it["id"] == version }
                            ?: throw GradleException("Minecraft version '$version' not found in Mojang manifest.")
                    val versionUrl = versionEntry["url"] as String
                    val versionMetaText = URI(versionUrl).toURL().readText()
                    val versionMeta = slurper.parseText(versionMetaText) as Map<*, *>
                    val downloads = versionMeta["downloads"] as Map<*, *>
                    val serverInfo = downloads["server"] as Map<*, *>
                    val serverUrl = serverInfo["url"] as String
                    val serverSha1 = serverInfo["sha1"] as String

                    if (vanillaCacheFile.exists()) {
                        val existingSha1 = sha1(vanillaCacheFile)
                        if (existingSha1.equals(serverSha1, ignoreCase = true)) {
                            return@doLast
                        }
                    } else {
                        vanillaCacheFile.parentFile.mkdirs()
                    }

                    val tmpFile = Files.createTempFile("mc-server-$version-", ".jar").toFile()
                    URI(serverUrl).toURL().openStream().use { input ->
                        tmpFile.outputStream().use { output -> input.copyTo(output) }
                    }
                    val downloadedSha1 = sha1(tmpFile)
                    if (!downloadedSha1.equals(serverSha1, ignoreCase = true)) {
                        tmpFile.delete()
                        throw GradleException(
                            "Downloaded Minecraft server jar hash mismatch for $version. Expected $serverSha1, got $downloadedSha1.",
                        )
                    }
                    tmpFile.copyTo(vanillaCacheFile, overwrite = true)
                    tmpFile.delete()
                }
            }
        } else {
            null
        }

    val prepareLegacyPaperTask =
        downloadVanillaTask?.let {
            tasks.register<PrepareLegacyPaper>("prepareLegacyPaper$suffix") {
                dependsOn(it)
                runDirectory.set(runDir)
                minecraftVersion(version)
                displayName.set("Paper $version patcher")
                systemProperty("paperclip.patchonly", true)
                javaLauncher.set(kotestLauncher)
                doLast {
                    if (!patchedPaperJar.isFile) {
                        throw GradleException("Paper $version did not create $patchedPaperJar.")
                    }
                }
            }
        }

    val runServerTask =
        tasks.register<IntegrationTestServer>("runServer$suffix") {
            dependsOn(writePropsTask)
            servers.set(integrationTestServers)
            usesService(integrationTestServers)
            maxHeapSize = "2g"
            runDirectory.set(runDir)
            minecraftVersion(version)
            if (prepareLegacyPaperTask != null) {
                dependsOn(prepareLegacyPaperTask)
                serverJar(patchedPaperJar)
            } else {
                integrationTestServerJar.orNull?.let { serverJar(it) }
            }
            if (usesLegacyPaperclip(version)) ignoreUnsupportedJvm()
            jvmArgs("-Dcom.mojang.eula.agree=true")
            kotestSpecFilterProvider.orNull?.takeIf { it.isNotBlank() }?.let {
                jvmArgs("-Dkotest.filter.specs=$it")
            }
            kotestTestFilterProvider.orNull?.takeIf { it.isNotBlank() }?.let {
                jvmArgs("-Dkotest.filter.tests=$it")
            }
            if (needsLegacyVanillaJar(version)) {
                // Skip the legacy Paper "outdated build" startup sleep.
                jvmArgs("-DIReallyKnowWhatIAmDoingISwear=true")
            }
            javaLauncher.set(kotestLauncher)

            pluginJars.from(shadowJarTask.flatMap { it.archiveFile })
            pluginJars.from(integrationTestJarTask.flatMap { it.archiveFile })
            pluginJars.from(configurations["integrationTestServerPlugins"])
            integrationTestStandalonePacketEventsJar.orNull?.let { pluginJars.from(it) }

            doFirst {
                val damageTypeDatapackDir = runDir.resolve("world/datapacks/ocmtest-bypasses-cooldown")
                if (supportsDamageTypeIntegrationDatapack(version)) {
                    copy {
                        from(datapackSourceDir)
                        into(runDir.resolve("world/datapacks"))
                    }
                } else if (damageTypeDatapackDir.exists()) {
                    delete(damageTypeDatapackDir)
                }

                val log = logFile.get().asFile
                log.parentFile.mkdirs()
                val stream = log.outputStream()
                standardOutput = stream
                errorOutput = stream
            }

            doFirst {
                if (resultFile.exists()) {
                    resultFile.delete()
                }
                countsFile.delete()
                if (failuresFile.exists()) {
                    failuresFile.delete()
                }
                val ocmConfigFile = runDir.resolve("plugins/OldCombatMechanics/config.yml")
                if (ocmConfigFile.exists()) {
                    ocmConfigFile.delete()
                }
            }
        }

    val checkTask =
        tasks.register("checkTestResults$suffix") {
            doLast {
                if (!resultFile.exists()) {
                    throw GradleException("Test results file not found for $version. Tests may not have run correctly.")
                }
                val result = resultFile.readText().trim()
                if (countsFile.isFile) logger.lifecycle("[$version] ${countsFile.readText()}")
                val log = logFile.get().asFile
                val summary = parseKotestSummary(log)
                summary?.let {
                    val parts = mutableListOf<String>()
                    if (it.specsTotal != null) {
                        parts.add(
                            "Specs: ${it.specsPassed ?: "?"} passed, ${it.specsFailed ?: "?"} failed, ${it.specsTotal} total",
                        )
                    }
                    if (it.testsTotal != null) {
                        parts.add(
                            "Tests: ${it.testsPassed ?: "?"} passed, ${it.testsFailed ?: "?"} failed, ${it.testsIgnored ?: 0} ignored, ${it.testsTotal} total",
                        )
                    }
                    if (it.failures.isNotEmpty()) {
                        parts.add("Failures: ${it.failures.joinToString(", ")}")
                    }
                    if (it.failureDetails.isNotEmpty()) {
                        parts.add("Reasons: ${it.failureDetails.take(2).joinToString("; ")}")
                    }
                    if (parts.isNotEmpty()) {
                        logger.lifecycle("[$version] ${parts.joinToString(" | ")}")
                    }
                } ?: run {
                    val rel = log.relativeToOrNull(project.layout.projectDirectory.asFile)?.path ?: log.absolutePath
                    logger.lifecycle("[$version] No Kotest summary parsed. Full log: $rel")
                }
                run {
                    val rel = log.relativeToOrNull(project.layout.projectDirectory.asFile)?.path ?: log.absolutePath
                    logger.lifecycle("[$version] Log: $rel")
                }
                if (failuresFile.exists()) {
                    val lines = failuresFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }
                    if (lines.isNotEmpty()) {
                        logger.lifecycle("[$version] Failure details: ${lines.take(5).joinToString(" | ")}")
                    }
                }
                if (result == "FAIL") {
                    throw GradleException("Integration tests failed for $version.")
                } else if (result != "PASS") {
                    throw GradleException("Unknown test result for $version: $result")
                }
                logger.lifecycle("Integration tests passed for $version.")
            }
        }

    val testTask =
        tasks.register("integrationTest$suffix") {
            group = "verification"
            description = "Runs integration tests with a live Paper server ($version)."
            dependsOn(shadowJarTask, integrationTestJarTask, runServerTask)
            finalizedBy(checkTask)
        }

    integrationTestMatrixTasks.add(testTask)
}

tasks.register("integrationTestMatrix") {
    group = "verification"
    description = "Runs integration tests against multiple Paper versions."
    dependsOn(integrationTestMatrixTasks)
}

// Independent startup observer has no dependency on OCM and checks Paper and non-Paper startup.
val platformObserverJarTask =
    tasks.register<Jar>("platformObserverJar") {
        archiveClassifier.set("platform-observer")
        dependsOn("apiSmokeTestClasses")
        from(sourceSets["apiSmokeTest"].output) {
            include("**/PlatformStartupObserver*.class", "**/ExternalPacketObserver*.class")
        }
        from("src/apiSmokeTest/platform-plugin.yml") { rename { "plugin.yml" } }
    }
val platformVersion = providers.gradleProperty("platformTestVersion").getOrElse("1.19.2")
val platformRunName = providers.gradleProperty("platformTestRunName").getOrElse(platformVersion)
val platformRunDir = file("run/platform-$platformRunName")
val platformResult = platformRunDir.resolve("plugins/OldCombatMechanicsPlatformObserver/test-results.txt")
val platformPacketEventsJar = providers.gradleProperty("platformTestPacketEventsJar").map { file(it) }
val platformStandalonePackets =
    providers
        .gradleProperty(
            "platformTestExpectedStandalonePacketEvents",
        ).getOrElse("false")
val platformExpectedPaper = providers.gradleProperty("platformTestExpectedPaper").getOrElse("true").toBoolean()
val platformProperties =
    tasks.register<WriteProperties>("writePlatformProperties") {
        destinationFile.set(platformRunDir.resolve("server.properties"))
        property("online-mode", false)
        property("server-ip", "127.0.0.1")
        property("server-port", providers.gradleProperty("platformTestServerPort").getOrElse("25575"))
        property("view-distance", 2)
        property("spawn-protection", 0)
        // An idle server stops ticking, which would stall the observer's chunk events.
        property("pause-when-empty-seconds", -1)
        // Spigot crashes when a structure event from chunk generation fires during shutdown.
        property("generate-structures", false)
    }
val platformRun =
    tasks.register<RunServer>("runPlatformServer") {
        dependsOn(platformProperties, shadowJarTask, platformObserverJarTask)
        runDirectory.set(platformRunDir)
        minecraftVersion(platformVersion)
        providers.gradleProperty("platformTestServerJar").orNull?.let { serverJar(file(it)) }
        jvmArgs(
            "-Dcom.mojang.eula.agree=true",
            "-DIReallyKnowWhatIAmDoingISwear=true",
            "-Docm.platform.expected=$platformExpectedPaper",
            "-Docm.platform.standalonePackets=$platformStandalonePackets",
        )
        javaLauncher.set(
            javaToolchains.launcherFor {
                languageVersion.set(
                    JavaLanguageVersion.of(
                        providers
                            .gradleProperty(
                                "platformTestJavaVersion",
                            ).orNull
                            ?.toInt() ?: requiredJavaVersion(platformVersion),
                    ),
                )
            },
        )
        pluginJars.from(shadowJarTask.flatMap { it.archiveFile }, platformObserverJarTask.flatMap { it.archiveFile })
        platformPacketEventsJar.orNull?.let { pluginJars.from(it) }
        // Spigot and CraftBukkit reject Paper's --add-plugin option, so copy the jars into plugins/.
        if (!platformExpectedPaper) legacyPluginLoading()
        doFirst {
            // Refuse old plugin state: callers must choose a fresh fixture directory.
            if (platformRunDir.resolve("plugins/OldCombatMechanics").exists()) {
                throw GradleException("Platform startup requires fresh OCM data: $platformRunDir")
            }
            platformResult.delete()
            platformRunDir.resolve("eula.txt").writeText("eula=true\n")
            val log = file("build/integration-test-logs/platform-$platformRunName.log")
            log.parentFile.mkdirs()
            standardOutput = log.outputStream()
            errorOutput = standardOutput
        }
        doLast { (standardOutput as? Closeable)?.close() }
    }
val platformCheck =
    tasks.register("checkPlatformResults") {
        doLast {
            val result = if (platformResult.exists()) platformResult.readText().trim() else "MISSING"
            logger.lifecycle("Platform startup $platformVersion: $result")
            if (result != "PASS") throw GradleException("Platform startup failed: $result")
        }
    }
tasks.register("platformTest") {
    group = "verification"
    dependsOn(platformRun)
    finalizedBy(platformCheck)
}

val foliaVersion = providers.gradleProperty("foliaTestVersion").getOrElse("26.3")
val foliaRunName = providers.gradleProperty("foliaTestRunName").getOrElse(foliaVersion)
val foliaRunDir = file("run/folia-$foliaRunName")
val foliaResult = foliaRunDir.resolve("plugins/OldCombatMechanicsFoliaObserver/test-results.txt")
val foliaObserverJar =
    tasks.register<Jar>("foliaObserverJar") {
        archiveClassifier.set("folia-observer")
        dependsOn("apiSmokeTestClasses")
        from(sourceSets["apiSmokeTest"].output) { include("**/FoliaObserver*.class") }
        from("src/apiSmokeTest/folia-plugin.yml") { rename { "plugin.yml" } }
    }
val foliaProperties =
    tasks.register<WriteProperties>("writeFoliaTestProperties") {
        destinationFile.set(foliaRunDir.resolve("server.properties"))
        property("online-mode", false)
        property("enforce-secure-profile", false)
        property("white-list", false)
        property("server-ip", "127.0.0.1")
        property("server-port", providers.gradleProperty("foliaTestServerPort").getOrElse("25576"))
        property("view-distance", 3)
        property("simulation-distance", 3)
        property("pause-when-empty-seconds", -1)
        property("level-type", "minecraft:flat")
        property(
            "generator-settings",
            """{"biome":"minecraft:plains","layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:grass_block","height":1}]}""",
        )
        property("generate-structures", false)
        property("spawn-protection", 0)
    }
val foliaThreadConfiguration =
    tasks.register<Copy>("writeFoliaTestThreadConfiguration") {
        from("src/apiSmokeTest/folia-paper-global.yml")
        into(foliaRunDir.resolve("config"))
        rename { "paper-global.yml" }
    }
val foliaPluginFiles = foliaRunDir.resolve("observer-jars")
val foliaPacketEventsJar = providers.gradleProperty("foliaTestPacketEventsJar").map { file(it) }
val stageFoliaTestPlugins =
    tasks.register<Sync>("stageFoliaTestPlugins") {
        from(shadowJarTask.flatMap { it.archiveFile }, foliaObserverJar.flatMap { it.archiveFile })
        foliaPacketEventsJar.orNull?.let {
            if (!it.isFile) throw GradleException("Folia PacketEvents JAR does not exist or is not a file: $it")
            from(it)
        }
        into(foliaPluginFiles)
    }
val foliaRun =
    tasks.register<RunServer>("runFoliaTestServer") {
        dependsOn(foliaProperties, foliaThreadConfiguration, stageFoliaTestPlugins)
        // The observer's in-server timeout only starts if its dependencies enable successfully.
        timeout.set(Duration.ofMinutes(3))
        runDirectory.set(foliaRunDir)
        minecraftVersion(foliaVersion)
        val foliaJar = providers.gradleProperty("foliaTestServerJar").map { file(it) }
        foliaJar.orNull?.let { serverJar(it) }
        javaLauncher.set(
            javaToolchains.launcherFor {
                languageVersion.set(JavaLanguageVersion.of(requiredJavaVersion(foliaVersion)))
            },
        )
        val withPlayers = providers.gradleProperty("foliaTestWithPlayers").getOrElse("false")
        jvmArgs(
            "-Dcom.mojang.eula.agree=true",
            "-Docm.folia.testPlayers=$withPlayers",
            "-Docm.folia.standalonePackets=${foliaPacketEventsJar.isPresent}",
        )
        // A server loads classes lazily while other Gradle invocations may replace build outputs.
        pluginJars.from(fileTree(foliaPluginFiles) { include("*.jar") })
        doFirst {
            if (!foliaJar.isPresent) throw GradleException("Set -PfoliaTestServerJar to an official Folia server JAR.")
            foliaResult.delete()
            foliaRunDir.resolve("eula.txt").writeText("eula=true\n")
            val log =
                layout.buildDirectory
                    .file("integration-test-logs/folia-$foliaRunName.log")
                    .get()
                    .asFile
            log.parentFile.mkdirs()
            standardOutput = log.outputStream()
            errorOutput = standardOutput
        }
        doLast { (standardOutput as? Closeable)?.close() }
    }
val foliaCheck =
    tasks.register("checkFoliaTestResults") {
        doLast {
            val result = if (foliaResult.isFile) foliaResult.readText().trim() else "MISSING"
            logger.lifecycle("Folia $foliaVersion: $result")
            if (!result.startsWith("PASS\n")) throw GradleException("Folia compatibility test failed: $result")
        }
    }
foliaRun.configure { finalizedBy(foliaCheck) }
tasks.register("foliaTest") {
    group = "verification"
    description = "Checks combat and lifecycle on a live Folia server."
    dependsOn(foliaRun)
}

val apiSmokeTestSuffix = versionTaskSuffix(apiSmokeTestMinecraftVersion)
val apiSmokeRunDir = file("run/api-smoke-$apiSmokeTestMinecraftVersion")
val apiSmokeResultFile = apiSmokeRunDir.resolve("plugins/OldCombatMechanicsApiSmokeTest/test-results.txt")
val apiSmokeWritePropertiesTask =
    tasks.register<WriteProperties>("writeApiSmokeProperties$apiSmokeTestSuffix") {
        encoding = "UTF-8"
        property("online-mode", false)
        property("server-ip", "127.0.0.1")
        destinationFile.set(apiSmokeRunDir.resolve("server.properties"))
    }

val runApiSmokeServerTask =
    tasks.register<RunServer>("runApiSmokeServer$apiSmokeTestSuffix") {
        dependsOn(apiSmokeWritePropertiesTask, shadowJarTask, apiSmokeTestJarTask)
        runDirectory.set(apiSmokeRunDir)
        minecraftVersion(apiSmokeTestMinecraftVersion)
        jvmArgs("-Dcom.mojang.eula.agree=true")
        javaLauncher.set(
            javaToolchains.launcherFor {
                languageVersion.set(JavaLanguageVersion.of(requiredJavaVersion(apiSmokeTestMinecraftVersion)))
            },
        )

        pluginJars.from(shadowJarTask.flatMap { it.archiveFile })
        pluginJars.from(apiSmokeTestJarTask.flatMap { it.archiveFile })

        doFirst {
            if (apiSmokeResultFile.exists()) {
                apiSmokeResultFile.delete()
            }
            val ocmConfigFile = apiSmokeRunDir.resolve("plugins/OldCombatMechanics/config.yml")
            if (ocmConfigFile.exists()) {
                ocmConfigFile.delete()
            }
            val pluginNames = pluginJars.files.map { it.name }
            if (pluginNames.any { it.contains("tests", ignoreCase = true) }) {
                throw GradleException("apiSmokeTest must not load the integration-test plugin jar: $pluginNames")
            }
            logger.lifecycle("API smoke server plugins: ${pluginNames.joinToString(", ")}")
        }
    }

val checkApiSmokeResultsTask =
    tasks.register("checkApiSmokeResults$apiSmokeTestSuffix") {
        doLast {
            if (!apiSmokeResultFile.exists()) {
                throw GradleException(
                    "API smoke result file not found for $apiSmokeTestMinecraftVersion: ${apiSmokeResultFile.relativeTo(
                        projectDir,
                    )}",
                )
            }
            val result = apiSmokeResultFile.readText().trim()
            logger.lifecycle("API smoke result for $apiSmokeTestMinecraftVersion: $result")
            if (result != "PASS") {
                throw GradleException("API smoke test failed for $apiSmokeTestMinecraftVersion: $result")
            }
        }
    }

tasks.register("apiSmokeTest") {
    group = "verification"
    description = "Runs the Java API smoke plugin against a live Paper server ($apiSmokeTestMinecraftVersion)."
    dependsOn(runApiSmokeServerTask)
    finalizedBy(checkApiSmokeResultsTask)
}

val versionStringProvider = providers.provider { project.version.toString() }
val isReleaseProvider = versionStringProvider.map { !it.contains('-') }

val gitChangelogProvider =
    providers
        .exec {
            commandLine("git", "log", "-1", "--pretty=%B")
        }.standardOutput.asText
        .map { it.trim() }

val suffixedVersionProvider =
    providers.provider {
        val version = project.version.toString()
        if (!version.contains('-')) {
            version
        } else {
            "$version+${gitShortHashProvider.get()}"
        }
    }

val changelogProvider = providers.environmentVariable("HANGAR_CHANGELOG").orElse(gitChangelogProvider)

tasks.register("printIsRelease") {
    doLast {
        println(if (!project.version.toString().contains('-')) "true" else "false")
    }
}

hangarPublish {
    publications.register("plugin") {
        version.set(suffixedVersionProvider)
        channel.set(isReleaseProvider.map { if (it) "Release" else "Snapshot" })
        id.set("OldCombatMechanics")
        apiKey.set(System.getenv("HANGAR_API_TOKEN"))
        changelog.set(changelogProvider)
        platforms {
            register(Platforms.PAPER) {
                jar.set(tasks.shadowJar.flatMap { it.archiveFile })
                platformVersions.set(paperVersions)
            }
        }
    }
}
