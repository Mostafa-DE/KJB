// CI only (android-test.yml warm-up): downloads the jars of the configurations named in -PciResolve, so a 429 or reset on
// a task-time classpath hits the retried warm-up and not the build. External modules only: project outputs are not built.
allprojects {
    tasks.register("ciResolve") {
        val prefix = if (path == ":") ":" else "$path:"
        val views = providers.gradleProperty("ciResolve").orElse("").get().split(' ')
            .filter { it.startsWith(prefix) && ':' !in it.removePrefix(prefix) }
            .associateWith { name ->
                configurations.findByName(name.removePrefix(prefix))?.takeIf { it.isCanBeResolved }?.incoming?.artifactView {
                    componentFilter { it is org.gradle.api.artifacts.component.ModuleComponentIdentifier }
                }?.files
            }
        doLast {
            views.forEach { (name, files) ->
                if (files == null) println("::warning::ciResolve: $name is missing or not resolvable")
                else println("ciResolve: $name, ${files.files.size} files")
            }
        }
    }
}
