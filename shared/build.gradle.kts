// What KJB on Android and on iPhone share (lyrify-bench handoff/ios/design.md 3): logic, models and interfaces in
// commonMain, in the packages they had in :app, so a move is a path change. No Compose here, and no JDK or Android imports
// in commonMain (SharedSourceRulesTest). AGP 9 lets no module apply both KMP and com.android.application, hence the
// Android-KMP library plugin.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.kotlin.serialization)
    // Android lint: the Android-KMP library plugin makes its lint tasks only beside this one (AGP 9.4.1 KmpTaskManager).
    id("com.android.lint")
}

kotlin {
    android {
        namespace = "app.lyrify.shared"
        compileSdk = 37
        minSdk = 30

        // JVM tests on the build machine (src/androidHostTest), as :app's unit tests.
        withHostTest {}
    }
    // Phones, and the simulator for CI's tests only.
    iosArm64()
    iosSimulatorArm64()

    // From the first expect class (SecureRandom): quiets the Beta warning (KT-61573).
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    sourceSets {
        commonMain.dependencies {
            // Settings' public API shows its DayOfWeek and YearMonth to :app, the JSON readers their JsonObject, Camp its
            // StateFlow and PayloadHash its okio.Path: api.
            api(libs.kotlinx.datetime)
            api(libs.kotlinx.serialization.json)
            api(libs.kotlinx.coroutines.core)
            implementation(libs.atomicfu)
            api(libs.okio)
        }
        iosMain.dependencies {
            implementation(libs.cryptography.core)
            implementation(libs.cryptography.provider.optimal)
            implementation(libs.cryptography.random)
        }
        getByName("androidHostTest").dependencies {
            implementation(libs.junit)
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

// As :app: test classes spread over a quarter of the cores, and what they read as files declared.
@Suppress("UNCHECKED_CAST")
val testReads = (rootProject.extra["testReads"] as Map<String, Map<String, FileCollection>>)[path].orEmpty()
tasks.withType<Test>().configureEach {
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 4).coerceAtLeast(1)
    testReads.forEach { (read, files) -> inputs.files(files).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("reads.$read") }
    // TimelineCheckTest's size comes from these (TIMELINE_DEPTH=10 TIMELINE_TRACES=1000000 is its full run, set by hand or
    // by a gate that runs it through Gradle): a result is reused only for the same size.
    inputs.property("timelineDepth", providers.environmentVariable("TIMELINE_DEPTH").orElse(""))
    inputs.property("timelineTraces", providers.environmentVariable("TIMELINE_TRACES").orElse(""))
}
