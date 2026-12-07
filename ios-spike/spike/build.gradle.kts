plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose)
    alias(libs.plugins.cryptography)
}

kotlin {
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        // Static, as the direct integration (embedAndSignAppleFrameworkForXcode) links it into the app (F-K14).
        target.binaries.framework {
            baseName = "Spike"
            isStatic = true
        }
    }
    sourceSets {
        all {
            languageSettings.optIn("kotlinx.cinterop.ExperimentalForeignApi")
            languageSettings.optIn("kotlinx.cinterop.BetaInteropApi")
            languageSettings.optIn("dev.whyoleg.cryptography.DelicateCryptographyApi")
        }
        iosMain.dependencies {
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
            implementation(libs.cryptography.core)
            implementation(libs.cryptography.provider.optimal)
            implementation(libs.sqlite.bundled)
            implementation(libs.ktor.client.darwin)
            implementation(libs.kotlinx.coroutines.core)
        }
        iosTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

cryptography {
    configureSwiftLinkerOpts = true
}

// The simulator tests print what they measured (gapless quiet runs, clock steps, A-1): shown in the CI log.
tasks.withType<AbstractTestTask>().configureEach {
    testLogging {
        showStandardStreams = true
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
