// CI only (android-test.yml warm-up): downloads the jars of the configurations named in -PciResolve, so a 429 or reset on
// a task-time classpath hits the retried warm-up and not the build. External modules only: project outputs are not built.
allprojects {
    tasks.register("ciResolve") {
        // Each project resolves its own names (Gradle 9 forbids resolving another project's); the root fails on unknown projects.
        val owner = { name: String -> name.substringBeforeLast(':').ifEmpty { ":" } }
        val views = providers.gradleProperty("ciResolve").orElse("").get().split(' ').filter { it.isNotBlank() }
            .filter { (rootProject.findProject(owner(it)) ?: rootProject) == project }
            .associateWith { name ->
                configurations.takeIf { owner(name) == project.path }?.findByName(name.substringAfterLast(':'))
                    ?.takeIf { it.isCanBeResolved }?.incoming?.artifactView {
                        componentFilter { it is org.gradle.api.artifacts.component.ModuleComponentIdentifier }
                    }?.files
            }
        doLast {
            val bad = views.filterValues { it == null }.keys
            if (bad.isNotEmpty()) throw GradleException("ciResolve: missing or not resolvable: ${bad.joinToString(" ")}")
            views.forEach { (name, files) -> println("ciResolve: $name, ${files!!.files.size} files") }
        }
    }
}
