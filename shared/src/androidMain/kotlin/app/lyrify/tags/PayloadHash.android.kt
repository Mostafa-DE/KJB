package app.lyrify.tags

import okio.Path.Companion.toOkioPath
import java.nio.file.Path

// The java.nio forms :app's callers and tests use (A6b).

fun PayloadHash.of(path: Path, strict: Boolean = false, active: () -> Unit = {}): Payload? = of(path.toOkioPath(), strict, active)

fun PayloadHash.slice(path: Path, bytes: Long): PayloadSlice? = slice(path.toOkioPath(), bytes)

fun PayloadHash.fileSha256(path: Path): String = fileSha256(path.toOkioPath())

fun PayloadHash.fileHash(path: Path): Pair<Long, String> = fileHash(path.toOkioPath())
