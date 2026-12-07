// The i0 spike (lyrify-bench handoff/ios/design.md 4.1): its own Gradle build, apart from KJB's, so CI builds it with no
// Android SDK and KJB's build never sees it. Run with the repo's wrapper: ./gradlew -p ios-spike <task>.
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "KJBSpike"
include(":spike")
