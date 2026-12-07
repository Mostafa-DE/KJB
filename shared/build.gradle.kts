import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// What KJB on Android and on iPhone share (lyrify-bench handoff/ios/design.md 3): logic, models and interfaces in
// commonMain, in the packages they had in :app, so a move is a path change. No Compose here, so moves never pull Compose
// Multiplatform into the Android build; and no JDK or Android imports in commonMain (SharedSourceRulesTest).
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    android {
        namespace = "app.lyrify.shared"
        compileSdk = 37
        minSdk = 30

        // JVM tests on the laptop (src/androidHostTest), as :app's unit tests.
        withHostTest {}

        // :app's target: :app inlines from here.
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
    // Phones, and the simulator for CI's tests only.
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.serialization.json)
        }
        getByName("androidHostTest").dependencies {
            implementation(libs.junit)
        }
    }
}

// As :app: test classes spread over a quarter of the cores.
tasks.withType<Test>().configureEach {
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 4).coerceAtLeast(1)
    // SharedSourceRulesTest reads commonMain's sources: a change there runs the tests again instead of reusing a result.
    inputs.dir("src/commonMain").withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("commonSources")
}
