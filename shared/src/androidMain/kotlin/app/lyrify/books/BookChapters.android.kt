package app.lyrify.books

import app.lyrify.tags.channel
import okio.use
import java.io.File
import java.io.IOException

/** [quickTimeChapters] of [file], opened as it is named, as EmbeddedLyrics.android.kt opens a song. Blocking. */
@Throws(IOException::class)
fun quickTimeChapters(file: File): List<Chapter> = channel(file).use { quickTimeChapters(it) }
