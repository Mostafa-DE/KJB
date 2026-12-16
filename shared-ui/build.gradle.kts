// The screens KJB on Android and on iPhone share (lyrify-bench handoff/ios/u-plan.md): Compose Multiplatform, in the
// packages they had in :app, on top of :shared. The plugins are :shared's, with Compose's two.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.jetbrains.compose)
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
        commonMain.dependencies {
            api(project(":shared"))
            implementation(libs.jetbrains.compose.foundation)
            implementation(libs.jetbrains.compose.ui)
        }
    }
}
