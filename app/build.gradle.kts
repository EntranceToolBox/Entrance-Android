import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest

plugins {
    id("com.android.application")
}

val entranceRepo = providers.environmentVariable("ENTRANCE_REPO").orElse(
    rootProject.layout.projectDirectory.dir("../Entrance").asFile.absolutePath
)
val nodeVersion = "24.22.0-0"
val nodeArchiveName = "nodejs-mobile-android-$nodeVersion.zip"
val nodeArchiveUrl = "https://github.com/fogtape/nodejs-mobile/releases/download/v$nodeVersion/$nodeArchiveName"
val nodeArchiveSha256 = "9b068f4ad4c755f26c04b31883c536f037a4831e6575847a699cdf5fa72dde25"
val nodeArchive = rootProject.layout.buildDirectory.file("nodeMobile/$nodeArchiveName")
val downloadedRuntime = rootProject.layout.buildDirectory.dir("nodeMobile/libnode-$nodeVersion")
val localRuntime = rootProject.layout.projectDirectory.dir("toolchain/libnode").asFile
val runtimeOverride = providers.environmentVariable("ANDROID_NODE_RUNTIME").orNull?.let { file(it) }
    ?: localRuntime.takeIf {
        it.resolve("bin/arm64-v8a/libnode.so").isFile && it.resolve("include/node/node.h").isFile
    }
val nodeRelease = runtimeOverride ?: downloadedRuntime.get().asFile
val nodeLibrary = nodeRelease.resolve("bin/arm64-v8a/libnode.so")
val nodeHeader = nodeRelease.resolve("include/node/node.h")

val downloadNodeRuntime = tasks.register("downloadNodeRuntime") {
    inputs.property("url", nodeArchiveUrl)
    inputs.property("sha256", nodeArchiveSha256)
    outputs.file(nodeArchive)

    doLast {
        val archive = nodeArchive.get().asFile
        val candidate = temporaryDir.resolve(nodeArchiveName)
        val connection = URI.create(nodeArchiveUrl).toURL().openConnection().apply {
            connectTimeout = 30_000
            readTimeout = 60_000
        }
        val digest = MessageDigest.getInstance("SHA-256")
        connection.getInputStream().use { input ->
            candidate.outputStream().use { output ->
                DigestInputStream(input, digest).copyTo(output)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        check(actual == nodeArchiveSha256) { "SHA-256 mismatch for $nodeArchiveName: $actual" }
        archive.parentFile.mkdirs()
        Files.move(candidate.toPath(), archive.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}

val prepareNodeRuntime = tasks.register<Sync>("prepareNodeRuntime") {
    dependsOn(downloadNodeRuntime)
    from(nodeArchive.map { zipTree(it.asFile) }) {
        include("bin/arm64-v8a/libnode.so", "include/node/**")
    }
    into(downloadedRuntime)
}

val stagedNode = layout.buildDirectory.dir("stagedEntrance")
val generatedAssets = layout.buildDirectory.dir("generated/entranceAssets")
val stageEntrance = tasks.register<Exec>("stageEntrance") {
    workingDir(rootProject.projectDir)
    commandLine(
        "node", "scripts/stage-entrance.js", entranceRepo.get(),
        stagedNode.get().asFile.absolutePath, projectDir.resolve("src/main/web").absolutePath
    )
    inputs.dir(rootProject.layout.projectDirectory.dir("mobile-node"))
    inputs.dir(rootProject.layout.projectDirectory.dir("scripts"))
    inputs.dir("src/main/web")
    inputs.property("entranceRepo", entranceRepo)
    outputs.dir(stagedNode)
}

val packageEntrance = tasks.register<Zip>("packageEntrance") {
    dependsOn(stageEntrance)
    from(stagedNode)
    destinationDirectory.set(generatedAssets)
    archiveFileName.set("node.zip")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

android {
    namespace = "dev.entrance.android"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }
    buildToolsVersion = "37.0.0"
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "dev.entrance.android"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"

        ndk {
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake {
                arguments += "-DNODE_RUNTIME_DIR=${nodeRelease.absolutePath}"
                arguments += "-DANDROID_STL=c++_shared"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

androidComponents {
    onVariants { variant ->
        // Zip declares the archive as its output, so wire the task as well as its directory.
        variant.lifecycleTasks.registerPreBuild(packageEntrance)
        variant.sources.assets?.addGeneratedSourceDirectory(packageEntrance) { it.destinationDirectory }
    }
}

val verifyNodeRuntime = tasks.register("verifyNodeRuntime") {
    if (runtimeOverride == null) dependsOn(prepareNodeRuntime)

    doLast {
        check(nodeLibrary.isFile && nodeHeader.isFile) {
            "The Node.js Mobile Android SDK at $nodeRelease must contain " +
                "include/node/node.h and bin/arm64-v8a/libnode.so."
        }
    }
}

tasks.configureEach {
    if (name.startsWith("configureCMake")) dependsOn(verifyNodeRuntime)
}
