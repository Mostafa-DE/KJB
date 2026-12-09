import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType

// What KJB on Android and on iPhone share (lyrify-bench handoff/ios/design.md 3): logic, models and interfaces in
// commonMain, in the packages they had in :app, so a move is a path change. No Compose on Android here, and no JDK or
// Android imports in commonMain (SharedSourceRulesTest). AGP 9 lets no module apply both KMP and
// com.android.application, hence the Android-KMP library plugin.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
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
    // Phones, and the simulator for CI's tests only. Each links the static framework the iPhone app embeds through
    // embedAndSignAppleFrameworkForXcode (iosApp/project.yml; the direct integration, design.md F-K14).
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "Shared"
            isStatic = true
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.serialization.json)
        }
        // The iPhone app's placeholder screen until :shared-ui (design.md, rows I1 and U1).
        iosMain.dependencies {
            implementation(libs.jetbrains.compose.foundation)
            implementation(libs.jetbrains.compose.ui)
        }
        getByName("androidHostTest").dependencies {
            implementation(libs.junit)
        }
    }
}

// Compose only for the iPhone's screen: the Android side of :shared stays Compose-free.
composeCompiler {
    targetKotlinPlatforms.set(setOf(KotlinPlatformType.native))
}

// As :app: test classes spread over a quarter of the cores.
tasks.withType<Test>().configureEach {
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 4).coerceAtLeast(1)
    // SharedSourceRulesTest reads commonMain's sources: a change there runs the tests again instead of reusing a result.
    inputs.dir("src/commonMain").withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("commonSources")
    // WorkflowRulesTest reads the repo's workflows, and a Codemagic fallback's file if one is ever added.
    inputs.files(fileTree("../.github/workflows"), "../codemagic.yaml").withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("workflows")
}
