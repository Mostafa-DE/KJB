// CI only (android-test.yml): repo.maven.apache.org answers some GitHub runners 404 for files it has, and Gradle never
// retries a 404. Google's copy of Maven Central goes after the build's own repositories, so it is asked only after every
// one of them missed. Releases only, and never Google's own groups, which come from google() alone.
fun RepositoryHandler.centralMirror() {
    maven {
        name = "CentralMirror"
        url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenContent {
            releasesOnly()
            excludeGroupByRegex("androidx\\..*")
            excludeGroupByRegex("android\\..*")
            excludeGroupByRegex("com\\.android(\\..*)?")
            excludeGroupByRegex("com\\.google\\.android.*")
            excludeGroupByRegex("com\\.google\\.(firebase|gms|mlkit|ar|testing\\.platform|test\\.platform|prefab)(\\..*)?")
            excludeGroupByRegex("com\\.crashlytics\\..*")
            excludeGroupByRegex("io\\.fabric\\..*")
            excludeGroupByRegex("tools\\.base\\..*")
            excludeGroup("zipflinger")
        }
    }
}

// Also runs for buildSrc. An empty plugin list means Gradle's default, the Plugin Portal, so that goes first; an empty
// dependency list has no default, so it stays empty.
settingsEvaluated {
    pluginManagement.repositories {
        if (isEmpty()) gradlePluginPortal()
        centralMirror()
    }
    dependencyResolutionManagement.repositories { if (isNotEmpty()) centralMirror() }
}
