package app.lyrify.books

import okio.Path

/** Where the device tests' books are (app/src/androidTest/assets/books, made by tools/make_book_fixtures.py), on this machine. */
internal expect fun bookFixtures(): Path
