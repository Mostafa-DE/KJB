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
            // The iPhone's plays.db and huddle.json (DriverSql, OkioHuddleFiles): Android's own stores never use them.
            implementation(libs.androidx.sqlite)
            implementation(libs.androidx.datastore.core.okio)
        }
        iosMain.dependencies {
            implementation(libs.androidx.sqlite.bundled)
            implementation(libs.cryptography.core)
            implementation(libs.cryptography.provider.optimal)
            implementation(libs.cryptography.random)
            // HttpPort and SocketPort on the iPhone (KtorHttp, KtorSockets); the WebSockets plugin is in the client's core.
            implementation(libs.ktor.client.darwin)
            // The iPhone app's placeholder screen until :shared-ui (design.md, rows I1 and U1).
            implementation(libs.jetbrains.compose.foundation)
            implementation(libs.jetbrains.compose.ui)
        }
        // The moved tests (design row A10): kotlin.test's annotations and asserts, and CampTest's runTest, on every target.
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }
        // The stand-in huddle-server the iPhone ports' contract tests talk to, in the test process.
        iosTest.dependencies {
            implementation(libs.ktor.server.cio)
            implementation(libs.ktor.server.websockets)
        }
        getByName("androidHostTest").dependencies {
            implementation(libs.junit)
            // The bundled SQLite the iPhone runs, built for the laptop: DriverSql's tests run here too.
            implementation(libs.androidx.sqlite.bundled.jvm)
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
    // NameOrderTest's orders are en_US's; a build machine in another language would reorder them.
    systemProperty("user.language", "en")
    systemProperty("user.country", "US")
    // SharedSourceRulesTest reads commonMain's and iosMain's sources: a change there runs the tests again instead of reusing a result.
    inputs.dir("src/commonMain").withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("commonSources")
    inputs.dir("src/iosMain").withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("iosSources")
    // WorkflowRulesTest reads the repo's workflows, and a Codemagic fallback's file if one is ever added.
    inputs.files(fileTree("../.github/workflows"), "../codemagic.yaml").withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("workflows")
    // LyricsIndexStatementsTest reads the app's lyrics index statements.
    inputs.file("../app/src/main/java/app/lyrify/library/search/LyricsIndex.kt").withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("lyricsIndex")
}

// What the first iOS runs print about Apple's providers (HuddleCryptoIosTest, HuddleCryptoTest) reaches CI's log only so.
tasks.withType<AbstractTestTask>().matching { it.name == "iosSimulatorArm64Test" }.configureEach {
    testLogging.showStandardStreams = true
}
