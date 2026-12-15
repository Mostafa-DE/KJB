package app.lyrify.ui

import app.lyrify.R
import app.lyrify.library.Library
import app.lyrify.library.song
import app.lyrify.settings.LibraryTab
import app.lyrify.settings.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The Books tab's place in Library, and its words. Made-up names only. */
class BooksUiTest {
    private val strings: Map<String, String> by lazy {
        val text = File("src/main/res/values/strings_books.xml").readText()
        Regex("""<string name="([^"]+)">([^<]*)</string>""").findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
    }

    @Test
    fun `the Books tab shows only while the library holds a book, the other tabs always`() {
        val music = Library.of(listOf(song("Music/Harbour Glass/01 Paper Lantern.mp3")), Settings())
        val withBook = Library.of(listOf(song("Audiobooks/Lantern Keeper.m4b")), Settings())
        assertFalse(libraryTabShows(LibraryTab.BOOKS, music, null))
        assertFalse(libraryTabShows(LibraryTab.BOOKS, null, null))
        assertTrue(libraryTabShows(LibraryTab.BOOKS, withBook, null))
        LibraryTab.entries.filter { it != LibraryTab.BOOKS }.forEach { assertTrue(libraryTabShows(it, music, null)) }
    }

    @Test
    fun `the player's book row shows the chapter icons and music the skip icons, TalkBack hearing chapter words in a book`() {
        assertEquals(R.drawable.ic_chapter_previous to R.drawable.ic_chapter_next, stepIcons(book = true))
        assertEquals(R.drawable.ic_skip_previous_fill to R.drawable.ic_skip_next_fill, stepIcons(book = false))
        // Unit tests run in the module's folder.
        val controls = File("src/main/java/app/lyrify/ui/PlayerControls.kt").readText()
        assertTrue(controls.contains("val icons = stepIcons(book != null)"))
        assertTrue(controls.contains("RoundButton(icons.first, stringResource(R.string.book_previous_chapter)"))
        assertTrue(controls.contains("RoundButton(icons.second, stringResource(R.string.book_next_chapter)"))
        assertTrue(controls.contains("RoundButton(icons.first, stringResource(R.string.player_previous)"))
        assertTrue(controls.contains("RoundButton(icons.second, stringResource(R.string.player_next)"))
        assertEquals("Previous chapter", strings["book_previous_chapter"])
        assertEquals("Next chapter", strings["book_next_chapter"])
    }

    /** Sense audit M-10: a book never played is NotStarted (bookStatus), already at its start. */
    @Test
    fun `a long press on Wren's book offers Start over only once it was played, as Mark finished only before it is finished`() {
        val sheet = File("src/main/java/app/lyrify/ui/BooksScreen.kt").readText().substringAfter("internal fun BookActionsSheet(").substringBefore("\n}\n")
        assertTrue(sheet.contains("if (bookStatus(book, state, library) !is BookStatus.NotStarted) {\n            SheetAction(R.drawable.ic_replay, stringResource(R.string.book_start_over))"))
    }

    @Test
    fun `Play at an end shown only opens the missing-part notice with Mark finished and Start over, from Continue, a card and the book page`() {
        // Unit tests run in the module's folder.
        val screen = File("src/main/java/app/lyrify/ui/BooksScreen.kt").readText()
        val page = File("src/main/java/app/lyrify/ui/BookPage.kt").readText()
        assertTrue(screen.substringAfter("internal fun play(").substringBefore("\n}\n").contains("val place = state.playPlaceOf(book, library) ?: return false"))
        assertTrue(screen.contains("ContinueCard(going, bookStatus(going, state, library), rowMotion(reduced)) { if (!play(connection, going, state, library, nav)) missing = going }"))
        assertTrue(screen.contains("onClick = { if (!play(connection, book, state, library, nav)) missing = book },"))
        assertTrue(page.contains("onListen = { if (!play(connection, it, state, library, nav)) missing = it },"))
        listOf(screen, page).forEach { assertTrue(it.contains("missing?.let { MissingPartSheet(it, library) { missing = null } }")) }
        val sheet = screen.substringAfter("internal fun MissingPartSheet(").substringBefore("\n}\n")
        assertTrue(sheet.contains("Text(stringResource(R.string.book_part_missing)"))
        assertTrue(sheet.contains("SheetAction(R.drawable.ic_check, stringResource(R.string.book_mark_finished)) {\n            store.change { it.markFinished(book, System.currentTimeMillis(), library) }"))
        assertTrue(sheet.contains("SheetAction(R.drawable.ic_replay, stringResource(R.string.book_start_over)) {\n            store.change { it.startOver(book, System.currentTimeMillis(), library) }"))
        assertEquals("A part of this book is missing", strings["book_part_missing"])
    }

    @Test
    fun `labels are three words or fewer, the status lines are the spec's, and no text has an em-dash`() {
        val lines = setOf(
            "book_chapter_of", "book_left", "book_hours_minutes", "book_minutes", "book_source", "book_no_lyrics",
            "shelf_not_here", "shelf_audiobook", "shelf_listened", "shelf_finished_on", "shelf_part_at",
            "reader_page_of", "reader_no_hits", "reader_page_spoken", "reader_page_in", "shelf_spot_not_found",
            "reader_imperfect", "reader_reading",
        )
        // TEST CHANGED: the missing-part notice is a sentence (X8).
        val sentences = setOf(
            "speed_book_sentence", "book_looks_like", "book_part_missing", "book_cover", "shelf_mixed", "shelf_conflict",
            "reader_not_here", "reader_crashed", "reader_text_failed", "reader_locked", "reader_open_failed", "reader_page_failed", "reader_too_big",
            "reader_models_title", "reader_models_text",
        )
        strings.filterKeys { it !in lines + sentences }.forEach { (name, text) -> assertTrue("$name: $text", text.split(' ').size <= 3) }
        assertEquals("Chapter 7 of 22", strings.getValue("book_chapter_of").replace("%1\$d", "7").replace("%2\$d", "22"))
        assertEquals("2 h 10 m left", strings.getValue("book_left").replace("%1\$s", strings.getValue("book_hours_minutes").replace("%1\$d", "2").replace("%2\$d", "10")))
        assertEquals("No lyrics for books", strings["book_no_lyrics"])
        // A book's cover never flips: its label offers no lyrics.
        assertFalse(strings.getValue("book_cover").contains("lyrics", ignoreCase = true))
        assertTrue(strings.values.none { '\u2014' in it })
        assertFalse(File("src/main/java/app/lyrify/ui/BooksScreen.kt").readText().contains('\u2014'))
        File("src/main/java/app/lyrify/books").listFiles().orEmpty().forEach { assertFalse(it.name, it.readText().contains('\u2014')) }
    }

    // Books audit, red until fixed

    // Books audit U7: where Chapters would be, a book without them says so, TalkBack included.
    @Test
    fun `a book without chapters says so where Chapters would be`() {
        assertEquals("No chapters", strings["book_no_chapters"])
        val controls = File("src/main/java/app/lyrify/ui/PlayerControls.kt").readText().substringAfter("internal fun SecondaryRow(")
        assertTrue(controls.contains("noChapters(book.book, books, it, failed)"))
        assertTrue(controls.contains("RoundButton(R.drawable.ic_format_list_numbered, stringResource(R.string.book_no_chapters)"))
    }

    // Books audit U11: the chapter sheet's last row says how many chapters were left out at the cap.
    @Test
    fun `the chapter sheet says how many chapters are not shown`() {
        assertTrue(File("src/main/res/values/strings_books.xml").readText().contains("<item quantity=\"other\">%1\$d more chapters not shown</item>"))
        val sheet = File("src/main/java/app/lyrify/ui/BooksScreen.kt").readText().substringAfter("internal fun ChapterSheet(")
        assertTrue(sheet.contains("pluralStringResource(R.plurals.book_chapters_left_out, leftOut, leftOut)"))
    }
}
