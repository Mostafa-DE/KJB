package app.lyrify.lyrics

import app.lyrify.tags.channel
import java.io.File
import java.io.IOException

// The java.io forms :app's callers use (I4c). Each opens a FileChannel on the File as it is: an okio.Path would read a `\`
// in a file name as a separator (A6b council r1).

fun EmbeddedLyrics.read(file: File): TagLyrics? = read(file.name) { channel(file) }

/** [read], but a file that cannot be read now throws its IOException, told apart from one without lyrics. Blocking. */
@Throws(IOException::class)
fun EmbeddedLyrics.readOrThrow(file: File): TagLyrics? = readOrThrow(file.name) { channel(file) }
