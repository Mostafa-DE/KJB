import java.util.zip.ZipFile
import org.gradle.api.artifacts.component.ModuleComponentIdentifier

// The screens KJB on Android and on iPhone share (lyrify-bench handoff/ios/u-plan.md): Compose Multiplatform, in the
// packages they had in :app, on top of :shared. The plugins are :shared's, with Compose's two.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.jetbrains.compose)
    alias(libs.plugins.kotlin.serialization)
    // Android lint, as :shared.
    id("com.android.lint")
}

kotlin {
    android {
        namespace = "app.lyrify.sharedui"
        // 37.1, as :app: Compose 1.13.0 asks what uses it to compile against 37.1 or later.
        compileSdk {
            version = release(37) {
                minorApiLevel = 1
            }
        }
        minSdk = 30
        // R.font, and compose resources in the app's assets: without it reading one throws MissingResourceException.
        androidResources.enable = true

        // As :app's unit tests: Robolectric reads the Android resources of the screens it draws.
        withHostTest {
            isIncludeAndroidResources = true
        }
    }
    // Phones, and the simulator for CI's tests only. Each links the static framework the iPhone app embeds through
    // embedAndSignAppleFrameworkForXcode (iosApp/project.yml; the direct integration, design.md F-K14), with :shared's
    // API in its header.
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "Shared"
            isStatic = true
            export(project(":shared"))
        }
    }

    sourceSets {
        androidMain.dependencies {
            implementation(libs.androidx.activity.compose)
            // The Camp's reactions: the app's image loader, and its animated decoder for their WebPs.
            implementation(libs.coil.compose)
            implementation(libs.coil.gif)
        }
        commonMain.dependencies {
            api(project(":shared"))
            implementation(libs.jetbrains.compose.foundation)
            implementation(libs.jetbrains.compose.ui)
            implementation(libs.jetbrains.compose.material3)
            api(libs.jetbrains.compose.components.resources)
            // Also lifecycleScope (HuddleInvite.kt), Lifecycle and repeatOnLifecycle (PlayerControls.kt), from its api edge to lifecycle-runtime.
            implementation(libs.jetbrains.lifecycle.runtime.compose)
        }
        iosMain.dependencies {
            implementation(libs.jetbrains.navigationevent.compose)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }
        iosTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.jetbrains.compose.ui.test)
        }
        getByName("androidHostTest").dependencies {
            implementation(libs.junit)
            implementation(libs.robolectric)
            implementation(project.dependencies.platform(libs.androidx.compose.bom))
            implementation(libs.androidx.compose.ui.test.junit4)
            implementation(libs.androidx.compose.ui.test.manifest)
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

compose.resources {
    packageOfResClass = "app.lyrify.sharedui"
    // The fonts are Android resources, which :app shares in memory between every weight and size; the iPhone bundles the same files.
    // iosFont/font is that folder, iosFont/drawable the icons the shared screens draw, and iosFont/files a link to each of
    // the Camp reactions' art (res/raw and the pig face's PNG).
    customDirectory("iosMain", provider { layout.projectDirectory.dir("src/iosFont") })
}

// :shared's model classes stay stable for the screens here, as for :app's: one file for both (compose-stability.conf).
composeCompiler {
    stabilityConfigurationFiles.add(rootProject.layout.projectDirectory.file("compose-stability.conf"))
}

// What a failed iPhone test prints and says reaches CI's log only so: the streams and the whole failure
// (its message too), as :shared's.
tasks.withType<AbstractTestTask>().matching { it.name == "iosSimulatorArm64Test" }.configureEach {
    testLogging.showStandardStreams = true
    testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
}

// The libraries the iPhone app is linked with, "group:name:version" a line, and the static libraries inside them, a name a
// line, for LicencesTest (:app). The simulator's, which a gate has already: the phone's klibs hold the same, but for the
// name of Skiko's own bridges (read once, Skiko 0.156.1).
tasks.register("iosLibraries") {
    val linked = configurations.named("iosSimulatorArm64CompileKlibraries").map { libraries ->
        libraries.incoming.artifactView { componentFilter { it is ModuleComponentIdentifier } }.artifacts
    }
    val modules = linked.flatMap { it.resolvedArtifacts }.map { found -> found.map { it.id.componentIdentifier.displayName }.distinct().sorted() }
    val klibs = files(linked.map { it.artifactFiles })
    val list = layout.buildDirectory.file("ios-libraries.txt")
    val inside = layout.buildDirectory.file("ios-static-libraries.txt")
    inputs.property("modules", modules)
    inputs.files(klibs).withPathSensitivity(PathSensitivity.NONE).withPropertyName("klibs")
    outputs.files(list, inside)
    doLast {
        list.get().asFile.writeText(modules.get().joinToString("\n"))
        val names = klibs.files.flatMap { klib ->
            ZipFile(klib).use { zip -> zip.entries().asSequence().filter { "/included/" in it.name && !it.isDirectory }.map { it.name.substringAfterLast('/') }.toList() }
        }
        inside.get().asFile.writeText(names.distinct().sorted().joinToString("\n"))
    }
}

// As :app: test classes spread over a quarter of the cores.
tasks.withType<Test>().configureEach {
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 4).coerceAtLeast(1)
    // As :shared: a test outside Robolectric, which brings its own en_US, would take the build machine's language.
    systemProperty("user.language", "en")
    systemProperty("user.country", "US")
    // ChromeTest reads the iPhone's MainViewController.kt and Photos.ios.kt, which no host test compiles: a change to them
    // reruns the tests.
    inputs.files("src/iosMain/kotlin/app/lyrify/ui/MainViewController.kt", "src/iosMain/kotlin/app/lyrify/ui/Photos.ios.kt").withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("iosSources")
}
