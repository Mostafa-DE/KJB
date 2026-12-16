package app.lyrify

import java.io.File

/**
 * :shared's and :shared-ui's source roots, from :app's folder (:shared-ui's once each has a file): every test that walks
 * KJB's sources reads them beside :app's own, so the guards keep seeing code that moved (lyrify-bench
 * handoff/ios/design.md 4, "Tests that read source paths").
 */
internal val SHARED_SOURCE_ROOTS = listOf("../shared/src/commonMain/kotlin", "../shared/src/androidMain/kotlin", "../shared/src/iosMain/kotlin") +
    listOf("../shared-ui/src/commonMain/kotlin", "../shared-ui/src/androidMain/kotlin", "../shared-ui/src/iosMain/kotlin").filter { File(it).isDirectory }
