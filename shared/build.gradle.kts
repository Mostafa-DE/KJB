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
    // WorkflowRulesTest reads the repo's workflows, and a Codemagic fallback's file if one is ever added.
    inputs.files(fileTree("../.github/workflows"), "../codemagic.yaml").withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("workflows")
}
