// Nuqta-Arabic-OCR on llama.cpp b13171 for the reader's Arabic scans (lyrify-bench handoff/readalong/reader-design-s3-final.md
// D): vendored llama.cpp with KJB's JNI, as README.md says. arm64-v8a only, like the app.
plugins {
    id("com.android.library")
}

android {
    namespace = "app.lyrify.llama"
    compileSdk = 37
    // As :taglib: NDK r27.1 does not align shared libraries to 16 KB pages by itself, so src/main/cpp/CMakeLists.txt sets
    // max-page-size, and checkReleaseLoadAlignment below fails the release build if that ever stops working.
    ndkVersion = "27.1.12297006"

    defaultConfig {
        minSdk = 30
        consumerProguardFiles("consumer-rules.pro")
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
}

dependencies {
    testImplementation(libs.junit)
}

/**
 * The host JNI tests (gate h): they load libnuqta.so built for this machine from [nuqtaHost] and read with the Nuqta model
 * files in [nuqtaModels], so they run only when a gate asks for them, never in a plain unit test run.
 */
val nuqtaHost = providers.gradleProperty("nuqtaHost")
// As :addon-shared: what the tests read as files declared, so a C++-only edit reruns NuqtaPromptTest's JNI scan.
@Suppress("UNCHECKED_CAST")
val testReads = (rootProject.extra["testReads"] as Map<String, Map<String, FileCollection>>)[path].orEmpty()
tasks.withType<Test>().configureEach {
    testReads.forEach { (read, files) -> inputs.files(files).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("reads.$read") }
    if (nuqtaHost.isPresent) {
        filter.includeTestsMatching("*.NuqtaCancelTest")
        filter.includeTestsMatching("*.NativeYieldTest")
        systemProperty("java.library.path", nuqtaHost.get())
        listOf("nuqtaModels", "nuqtaPage", "nuqtaHostText", "nuqtaHostTokens").forEach { key ->
            providers.gradleProperty(key).orNull?.let { systemProperty(key, it) }
        }
    } else {
        exclude("**/NuqtaCancelTest*", "**/NativeYieldTest*")
    }
}

val checkReleaseLoadAlignment = tasks.register<CheckLoadAlignment>("checkReleaseLoadAlignment") {
    // The stripped library, as the app packages it.
    libraries.from(tasks.named("stripReleaseDebugSymbols"))
    readelf.set(androidComponents.sdkComponents.ndkDirectory.map { it.file("toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf") })
    report.set(layout.buildDirectory.file("reports/load-alignment-release.txt"))
}

// Every release build checks: this module's own, and the app's (which takes the libraries from copyReleaseJniLibsProjectOnly).
tasks.matching { it.name == "assembleRelease" || it.name == "copyReleaseJniLibsProjectOnly" }.configureEach {
    dependsOn(checkReleaseLoadAlignment)
}
