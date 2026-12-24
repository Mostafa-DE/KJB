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
    /** The Books tab's words, and the player's for a book: each keeps its own copy of [CHAPTER_OF]. */
    private val tab by lazy { words(File("src/main/res/values/strings_books.xml").readText() + File("../shared-ui/src/commonMain/composeResources/values/strings_books.xml").readText()) }
    private val player by lazy { words(File("../shared-ui/src/commonMain/composeResources/values/strings_player.xml").readText().substringAfter("<!-- Books:")) }
    private val strings by lazy { tab + player }

    private fun words(xml: String) = Regex("""<string name="([^"]+)">([^<]*)</string>""").findAll(xml).associate { it.groupValues[1] to it.groupValues[2] }

    @Test
    fun `the Books tab shows only while the library holds a book, the other tabs always`() {
        val music = Library.of(listOf(song("Music/Harbour Glass/01 Paper Lantern.mp3")), Settings())
        val withBook = Library.of(listOf(song("Audiobooks/Lantern Keeper.m4b")), Settings())
        assertFalse(libraryTabShows(LibraryTab.BOOKS, music, books = true))
        assertFalse(libraryTabShows(LibraryTab.BOOKS, null, books = true))
        assertTrue(libraryTabShows(LibraryTab.BOOKS, withBook, books = true))
        assertFalse(libraryTabShows(LibraryTab.BOOKS, withBook, books = false))
        LibraryTab.entries.filter { it != LibraryTab.BOOKS }.forEach { assertTrue(libraryTabShows(it, music, books = false)) }
        assertTrue(LibraryTab.BOOKS in shownLibraryTabs(Settings().library, withBook, books = true))
        assertFalse("a phone without books", LibraryTab.BOOKS in shownLibraryTabs(Settings().library, withBook, books = false))
    }

    @Test
    fun `the player's book row shows the chapter icons and music the skip icons, TalkBack hearing chapter words in a book`() {
        assertEquals(app.lyrify.sharedui.R.drawable.ic_chapter_previous to app.lyrify.sharedui.R.drawable.ic_chapter_next, stepIcons(book = true))
        assertEquals(R.drawable.ic_skip_previous_fill to R.drawable.ic_skip_next_fill, stepIcons(book = false))
        // Unit tests run in the module's folder.
        val controls = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/PlayerControls.kt").readText()
        assertTrue(controls.contains("val icons = stepIcons(book != null)"))
        assertTrue(controls.contains("RoundButton(icons.first, stringResource(Res.string.book_previous_chapter)"))
        assertTrue(controls.contains("RoundButton(icons.second, stringResource(Res.string.book_next_chapter)"))
        assertTrue(controls.contains("RoundButton(icons.first, stringResource(Res.string.player_previous)"))
        assertTrue(controls.contains("RoundButton(icons.second, stringResource(Res.string.player_next)"))
        assertEquals("Previous chapter", strings["book_previous_chapter"])
        assertEquals("Next chapter", strings["book_next_chapter"])
    }

    /** Sense audit M-10: a book never played is NotStarted (bookStatus), already at its start. */
    @Test
    fun `a long press on Wren's book offers Start over only once it was played, as Mark finished only before it is finished`() {
        val sheet = File("src/main/java/app/lyrify/ui/BooksScreen.kt").readText().substringAfter("private fun BookActionsSheet(").substringBefore("\n}\n")
        assertTrue(sheet.contains("if (bookStatus(book, state) !is BookStatus.NotStarted) {\n            SheetAction(R.drawable.ic_replay, stringResource(R.string.book_start_over))"))
    }

    @Test
    fun `labels are three words or fewer, the status lines are the spec's, and no text has an em-dash`() {
        val lines = setOf(CHAPTER_OF, "book_left", "book_hours_minutes", "book_minutes", "book_no_lyrics")
        val sentences = setOf("speed_book_sentence", "book_looks_like", "book_cover")
        (tab.entries + player.entries).filter { it.key !in lines + sentences }.forEach { (name, text) -> assertTrue("$name: $text", text.split(' ').size <= 3) }
        assertEquals("Chapter 7 of 22", tab.getValue(CHAPTER_OF).replace("%1\$d", "7").replace("%2\$d", "22"))
        assertEquals("Chapter 7 of 22", player.getValue(CHAPTER_OF).replace("%1\$s", "7").replace("%2\$s", "22"))
        assertEquals("2 h 10 m left", strings.getValue("book_left").replace("%1\$s", strings.getValue("book_hours_minutes").replace("%1\$d", "2").replace("%2\$d", "10")))
        assertEquals("No lyrics for books", strings["book_no_lyrics"])
        // A book's cover never flips: its label offers no lyrics.
        assertFalse(strings.getValue("book_cover").contains("lyrics", ignoreCase = true))
        assertTrue((tab.values + player.values).none { '\u2014' in it })
        assertFalse(File("src/main/java/app/lyrify/ui/BooksScreen.kt").readText().contains('\u2014'))
        File("src/main/java/app/lyrify/books").listFiles().orEmpty().forEach { assertFalse(it.name, it.readText().contains('\u2014')) }
    }

    private companion object {
        const val CHAPTER_OF = "book_chapter_of"
    }
}
