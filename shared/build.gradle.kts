// What KJB on Android and on iPhone share (lyrify-bench handoff/ios/design.md 3): logic, models and interfaces in
// commonMain, in the packages they had in :app, so a move is a path change. No Compose here (:shared-ui has it), and no JDK
// or Android imports in commonMain (SharedSourceRulesTest). AGP 9 lets no module apply both KMP and
// com.android.application, hence the Android-KMP library plugin.
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest
import java.util.concurrent.TimeUnit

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
    // Phones, and the simulator for CI's tests only. The iPhone's framework is :shared-ui's.
    iosArm64()
    iosSimulatorArm64 {
        // One command still runs every test: the task itself Apple's network and player with their real clocks, alone and
        // first (SharedSourceRulesTest keeps the name), then the rest side by side, a failure in one part or not, in
        // processes of their own on the same binary: in one process the long CPU-bound tests were most of 15 minutes.
        val real = "*IosTest.*"
        val timeline = "app.lyrify.huddle.TimelineCheckTest.*"
        val ruleD = "app.lyrify.huddle.CampRuleDTest.*"
        val ruleDCases = "app.lyrify.huddle.CampRuleDTest.T-A11-17 case*"
        val served = "app.lyrify.library.MusicImportIosTest.*"
        val main = tasks.named<KotlinNativeSimulatorTest>("iosSimulatorArm64Test") {
            filter.includeTestsMatching(real)
            filter.excludeTestsMatching(served)
            // Else they run beside :shared-ui's link, which takes minutes of every CPU.
            mustRunAfter(":shared-ui:iosSimulatorArm64Test")
        }
        // Each part: its name, what it runs (null: everything), what it leaves to the others.
        listOf<Triple<String, String?, List<String>>>(
            Triple("ruleDCases", ruleDCases, emptyList()),
            Triple("ruleD", ruleD, listOf(ruleDCases)),
            Triple("timelineCheck", timeline, emptyList()),
            Triple("rest", null, listOf(real, timeline, ruleD)),
            Triple("booted", served, emptyList()),
        ).forEach { (name, include, exclude) ->
            testRuns.create(name)
            val part = tasks.named<KotlinNativeSimulatorTest>("iosSimulatorArm64${name.replaceFirstChar { it.uppercase() }}Test") {
                device.set(main.flatMap { it.device })
                include?.let { filter.includeTestsMatching(it) }
                exclude.forEach { filter.excludeTestsMatching(it) }
            }
            main.configure { finalizedBy(part) }
        }
        // The import's tests, last and in a booted simulator: a standalone test process has none of iOS's servers (file
        // coordination).
        tasks.named<KotlinNativeSimulatorTest>("iosSimulatorArm64BootedTest") {
            mustRunAfter("iosSimulatorArm64RuleDCasesTest", "iosSimulatorArm64RuleDTest", "iosSimulatorArm64TimelineCheckTest", "iosSimulatorArm64RestTest")
            standalone.set(false)
            val simulator = device
            doFirst {
                // Into a file: the daemon's own output never reaches CI's log.
                val said = File.createTempFile("boot", ".txt")
                val boot = ProcessBuilder("/usr/bin/xcrun", "simctl", "bootstatus", simulator.get(), "-b").redirectErrorStream(true).redirectOutput(said).start()
                val ended = boot.waitFor(10, TimeUnit.MINUTES)
                if (!ended) boot.destroyForcibly()
                check(ended && boot.exitValue() == 0) { "the simulator didn't boot: ${said.readText().takeLast(2_000)}" }
            }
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
            // PlatformTest reads Android's SystemClock for sinceBootNanos.
            implementation(libs.robolectric)
        }
    }
}

// As :app: test classes spread over a quarter of the cores.
tasks.withType<Test>().configureEach {
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 4).coerceAtLeast(1)
    // NameOrderTest's orders are en_US's; a build machine in another language would reorder them.
    systemProperty("user.language", "en")
    systemProperty("user.country", "US")
    // SharedSourceRulesTest reads this module's, :shared-ui's and the iPhone app's sources: a change there runs the tests again instead of reusing a result.
    inputs.dir("src").withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("sharedSources")
    inputs.dir("../shared-ui/src").withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("uiSources")
    // And the iPhone app's Swift, privacy manifests, entitlements and purpose strings, with its notification extension's; NotifyGoldenTest reads that one's messages, and Android's words for them.
    inputs.files(fileTree("../iosApp/Sources"), fileTree("../iosApp/Notify"), "../iosApp/NotifyTests/messages.json", fileTree("../iosApp") { include("*.entitlements") }, "../app/src/main/res/values/strings_huddle.xml", "../iosApp/project.yml").withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("iosApp")
    // WorkflowRulesTest reads the repo's workflows, and a Codemagic fallback's file if one is ever added.
    inputs.files(fileTree("../.github/workflows"), "../codemagic.yaml").withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("workflows")
    // LyricsIndexStatementsTest reads the app's lyrics index statements.
    inputs.file("../app/src/main/java/app/lyrify/library/search/LyricsIndex.kt").withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("lyricsIndex")
    // The chapter tests read the device tests' books.
    inputs.dir("../app/src/androidTest/assets/books").withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("bookFixtures")
}

// What the first iOS runs print about Apple's providers (HuddleCryptoIosTest, HuddleCryptoTest) reaches CI's log only so.
// A test process that ended by itself leaves no word in the test's output, only macOS's crash report.
val iosCrashReport by tasks.registering {
    val reports = File(System.getProperty("user.home"), "Library/Logs/DiagnosticReports")
    doLast {
        reports.listFiles { file -> file.name.startsWith("test.kexe") && System.currentTimeMillis() - file.lastModified() < 3_600_000 }
            ?.forEach { println("${it.name}\n${it.readText().take(20_000)}") }
    }
}

tasks.withType<KotlinNativeTest>().configureEach {
    finalizedBy(iosCrashReport)
    testLogging.showStandardStreams = true
    testLogging.exceptionFormat = TestExceptionFormat.FULL
    // The player's audio fixtures (AvNodeGraphIosTest): simctl hands the test process what SIMCTL_CHILD_ names.
    val player = layout.projectDirectory.dir("src/iosTest/resources/player")
    inputs.dir(player).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("playerFixtures")
    environment("SIMCTL_CHILD_KJB_PLAYER_FIXTURES", player.asFile.path)
    // The device tests' books (BookFixtures.ios.kt).
    val books = layout.projectDirectory.dir("../app/src/androidTest/assets/books")
    inputs.dir(books).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("bookFixtures")
    environment("SIMCTL_CHILD_KJB_BOOK_FIXTURES", books.asFile.path)
}
