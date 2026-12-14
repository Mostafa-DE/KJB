// TagLib for KJB's tag writer: a vendored copy of Kyant0/taglib (Apache-2.0) over TagLib 2.3.2 (LGPL-2.1), patched as
// README.md says. arm64-v8a only, like the app.
plugins {
    id("com.android.library")
}

android {
    namespace = "com.kyant.taglib"
    compileSdk = 37
    // The installed NDK r27.1. It does not align shared libraries to 16 KB pages by itself, so src/main/cpp/CMakeLists.txt
    // sets max-page-size, and checkReleaseLoadAlignment below fails the release build if that ever stops working.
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

val checkReleaseLoadAlignment = tasks.register<CheckLoadAlignment>("checkReleaseLoadAlignment") {
    // The stripped libraries, as the app packages them.
    libraries.from(tasks.named("stripReleaseDebugSymbols"))
    readelf.set(androidComponents.sdkComponents.ndkDirectory.map { it.file("toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf") })
    report.set(layout.buildDirectory.file("reports/load-alignment-release.txt"))
}

// Every release build checks: this module's own, and the app's (which takes the libraries from copyReleaseJniLibsProjectOnly).
tasks.matching { it.name == "assembleRelease" || it.name == "copyReleaseJniLibsProjectOnly" }.configureEach {
    dependsOn(checkReleaseLoadAlignment)
}
