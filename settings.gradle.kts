pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
        // Google's copy of Maven Central, asked only after a 404: Central answers some CI runners 404 for files it has.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
    }
}

rootProject.name = "Lyrify"
include(":app")
// TagLib for the tag writer (tags/), a vendored native module.
include(":taglib")
// The Baseline Profile's generator and the startup and scroll benchmarks, run on the phone (baselineprofile/).
include(":baselineprofile")
// The AI add-on, its own APK (KJB AI, app.lyrify.ai) that KJB installs and binds (lyrify-bench handoff/ai-addon-design.md),
// and what the two share: the AIDL contract and its wire types, the chip table, the verified downloader, the audio decoder.
include(":ai-shared")
include(":ai-addon")
// What KJB and every add-on share: the trust both ways and the Downloads add-on's contract; and the Downloads add-on, its
// own APK (KJB Downloads, app.lyrify.dl) with yt-dlp (lyrify-bench handoff/downloads-addon-design.md).
include(":addon-shared")
include(":dl-addon")
// What KJB on Android and on iPhone share (lyrify-bench handoff/ios/design.md): logic, models and interfaces in Kotlin
// Multiplatform, in the packages they had in :app; no Compose and no Android or JDK imports in its common code.
include(":shared")
