package app.lyrify.books

import okio.Path
import okio.Path.Companion.toPath

internal actual fun bookFixtures(): Path = "../app/src/androidTest/assets/books".toPath()
