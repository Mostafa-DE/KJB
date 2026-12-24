package app.lyrify.books

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import okio.Path
import okio.Path.Companion.toPath
import platform.posix.getenv
import kotlin.test.assertNotNull

@OptIn(ExperimentalForeignApi::class)
internal actual fun bookFixtures(): Path = assertNotNull(getenv("KJB_BOOK_FIXTURES"), "the build names no fixtures").toKString().toPath()
