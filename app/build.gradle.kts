plugins {
    id("com.android.application")
}

val entranceRepo = providers.environmentVariable("ENTRANCE_REPO").orElse(
    rootProject.layout.projectDirectory.dir("../Entrance").asFile.absolutePath
)
val minimumAndroidApi = 26
val nodeRuntime = rootProject.layout.buildDirectory.dir("nodeMobile/runtime")
val ndkDirectory = androidComponents.sdkComponents.ndkDirectory
val nodeRevision = providers.exec {
    workingDir(rootProject.projectDir)
    commandLine("git", "submodule", "status", "--", "vendor/nodejs-mobile")
}.standardOutput.asText
val nodeBuildScript = rootProject.layout.projectDirectory.file("scripts/build-node-runtime.sh")
val prepareNodeRuntime = tasks.register<Exec>("prepareNodeRuntime") {
    inputs.file(nodeBuildScript)
    inputs.file(rootProject.layout.projectDirectory.file("scripts/patches/v8-char16-t.patch"))
    inputs.property("nodeRevision", nodeRevision)
    inputs.property("apiLevel", minimumAndroidApi)
    inputs.file(ndkDirectory.map { it.file("source.properties") })
    outputs.dir(nodeRuntime)

    doFirst {
        commandLine(
            "bash", nodeBuildScript.asFile.absolutePath, ndkDirectory.get().asFile.absolutePath,
            nodeRuntime.get().asFile.absolutePath, minimumAndroidApi.toString()
        )
    }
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
    from(rootProject.layout.projectDirectory.file("vendor/nodejs-mobile/LICENSE")) {
        rename { "NODE-LICENSE" }
    }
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
        minSdk = minimumAndroidApi
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"

        ndk {
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake {
                arguments += "-DNODE_RUNTIME_DIR=${nodeRuntime.get().asFile.absolutePath}"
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

tasks.configureEach {
    if (name.startsWith("configureCMake")) dependsOn(prepareNodeRuntime)
}
