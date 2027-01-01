plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.android.library)
}

/** Writes the commit for the page "About the app". "-dirty": with changes that are in no commit */
abstract class CommitFile : DefaultTask() {
    @get:Input abstract val commit: Property<String>
    @get:OutputDirectory abstract val folder: DirectoryProperty
    @TaskAction fun write() = folder.file("Commit.kt").get().asFile.writeText("package dev.roundgauge\n\ninternal const val COMMIT = \"${commit.get()}\"\n")
}
val commitFile = tasks.register<CommitFile>("commitFile") {
    commit = providers.exec {
        commandLine("git", "describe", "--always", "--dirty", "--exclude", "*") // without the tags
        isIgnoreExitValue = true // the source without its Git: empty
    }.standardOutput.asText.map { it.trim() }
    folder = layout.buildDirectory.dir("generated/commit")
}

kotlin {
    android {
        namespace = "dev.roundgauge.shared"
        compileSdk { version = release(37) { minorApiLevel = 2 } }
        minSdk = 33
        androidResources { enable = true }
    }
    jvm() // the tests, and the screens as pictures, without a phone
    listOf(iosArm64(), iosSimulatorArm64()).forEach {
        it.binaries.framework {
            baseName = "Shared"
            isStatic = true
        }
    }

    compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }

    sourceSets {
        commonMain { kotlin.srcDir(commitFile) }
        commonMain.dependencies {
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.ui)
            implementation(libs.compose.resources)
            implementation(libs.coroutines.core)
            implementation(libs.serialization.json)
            implementation(libs.ktor.core)
            api(libs.okio)
            implementation(libs.sqlite)
        }
        commonTest.dependencies { implementation(kotlin("test")) }
        androidMain.dependencies {
            implementation(libs.androidx.activity.compose)
            implementation(libs.ktor.okhttp)
            implementation(libs.maplibre)
            implementation(libs.okhttp) // the one of MapLibre: its requests follow the rule of the user too
            implementation(libs.valhalla)
            implementation(libs.valhalla.config)
        }
        iosMain.dependencies { implementation(libs.ktor.darwin) }
        jvmMain.dependencies {
            implementation(compose.desktop.currentOs)
            implementation(libs.coroutines.swing)
            implementation(libs.ktor.okhttp)
        }
        jvmTest.dependencies {
            implementation(libs.compose.ui.test)
            implementation(libs.ktor.mock)
        }
    }
}

// Kotlin that is only for a computer: see Tools.kt
tasks.register<JavaExec>("tool") {
    val tests = kotlin.jvm().compilations["test"]
    classpath(tests.output.allOutputs, tests.runtimeDependencyFiles)
    mainClass = "dev.roundgauge.map.ToolsKt"
    workingDir = rootDir
}

compose.resources { packageOfResClass = "dev.roundgauge.resources" }

tasks.withType<Test> {
    maxParallelForks = 4
    systemProperty("root", rootDir.path)
    systemProperty("java.awt.headless", "true") // the pictures need no display
}
