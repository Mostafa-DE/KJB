// CI only (android-test.yml): repo.maven.apache.org answers some GitHub runners 429 for minutes or 404 for files it has.
// Gradle goes on to the next repository only after a 404, and takes a module's jar from where its POM was found, so
// Google's copy of Maven Central goes first and the build's own repositories answer what it lacks. Releases only, and
// never Google's own groups, which come from google() alone.
fun RepositoryHandler.centralMirror() {
    val mirror = maven {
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
    remove(mirror)
    addFirst(mirror)
}

// Also runs for buildSrc. An empty plugin list means Gradle's default, the Plugin Portal, so that is added; an empty
// dependency list has no default, so it stays empty.
settingsEvaluated {
    pluginManagement.repositories {
        if (isEmpty()) gradlePluginPortal()
        centralMirror()
    }
    dependencyResolutionManagement.repositories { if (isNotEmpty()) centralMirror() }
}
