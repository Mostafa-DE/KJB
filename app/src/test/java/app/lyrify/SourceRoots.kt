package app.lyrify

import java.io.File

/**
 * :shared's and :shared-ui's source roots, from :app's folder: every main source set on disk, so a new one is read too
 * (their test sets aren't KJB's code). Every test that walks KJB's sources reads them beside :app's own, so the guards
 * keep seeing code that moved (lyrify-bench handoff/ios/design.md 4, "Tests that read source paths").
 */
internal val SHARED_SOURCE_ROOTS = listOf("../shared/src", "../shared-ui/src").flatMap { src ->
    val roots = File(src).list().orEmpty().filter { it.endsWith("Main") }.sorted().map { "$src/$it/kotlin" }.filter { File(it).isDirectory }
    check(roots.isNotEmpty()) { "run from the app module: no source set in ${File(src).absolutePath}" }
    roots
}

/**
 * The ui package's files, :app's and the shared ones, for the tests that read every screen's source. Two of one name
 * fail here: the tests key them by name, so one would go unread (a copy left in :app beside the moved one).
 */
internal fun uiSources(): List<File> = (listOf("src/main/java") + SHARED_SOURCE_ROOTS)
    .flatMap { File("$it/app/lyrify/ui").listFiles { file -> file.extension == "kt" }.orEmpty().toList() }
    .also { files ->
        val twins = files.groupBy { it.name }.filterValues { it.size > 1 }
        check(twins.keys.all { it == "AppShell.kt" } && twins.values.all { it.size == 2 }) { "ui files of one name: $twins" }
    }
