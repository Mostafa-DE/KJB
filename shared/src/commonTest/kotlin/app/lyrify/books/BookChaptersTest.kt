package app.lyrify.books

import app.lyrify.library.song
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** KJB's own chapter code: the Ogg comments parser, a file's marks in order, and the kept chapters. Made-up names only. */
@OptIn(ExperimentalCoroutinesApi::class)
class BookChaptersTest {
    // Ogg Vorbis and Opus comments

    @Test
    fun `Ogg chapters number from 000 or 001 each ending where the next starts`() {
        val three = listOf(
            Chapter(0, 4_000, "Chapter One"),
            Chapter(4_000, 8_000, "Chapter Two"),
            Chapter(8_000, 12_000, "Chapter Three"),
        )
        val ffmpeg = listOf(
            "CHAPTER000" to "00:00:00.000", "CHAPTER000NAME" to "Chapter One",
            "CHAPTER001" to "00:00:04.000", "CHAPTER001NAME" to "Chapter Two",
            "CHAPTER002" to "00:00:08.000", "CHAPTER002NAME" to "Chapter Three",
            "TITLE" to "Lantern Keeper",
        )
        assertEquals(three, oggChapters(ffmpeg, 12_000))
        val vorbis = listOf(
            "CHAPTER003NAME" to "Chapter Three", "CHAPTER001" to "00:00:00.000", "CHAPTER002" to "00:00:04.000",
            "CHAPTER003" to "00:00:08.000", "CHAPTER001NAME" to "Chapter One", "CHAPTER002NAME" to "Chapter Two",
        )
        assertEquals(three, oggChapters(vorbis, 12_000))
    }

    @Test
    fun `an Ogg chapter without a name has none a bad time leaves only that chapter out`() {
        val comments = listOf(
            "CHAPTER01" to "0:00:00.000",
            "CHAPTER02" to "later", "CHAPTER02NAME" to "Lost",
            "chapter03" to "1:02:03.5", "CHAPTER03NAME" to "  ",
            "CHAPTERX" to "00:00:09.000",
        )
        assertEquals(listOf(Chapter(0, 3_723_500, null), Chapter(3_723_500, 4_000_000, null)), oggChapters(comments, 4_000_000))
        assertEquals(emptyList(), oggChapters(listOf("TITLE" to "Quiet Orchard"), 1_000))
    }

    @Test
    fun `Ogg chapters are capped`() {
        val many = (1..BookState.MAX_CHAPTERS + 20).flatMap { n -> listOf("CHAPTER${n.toString().padStart(4, '0')}" to "00:00:${(n % 60).toString().padStart(2, '0')}.000") }
        assertEquals(BookState.MAX_CHAPTERS, oggChapters(many, 60_000).size)
    }

    @Test
    fun `chapter times read hours minutes seconds and a fraction`() {
        assertEquals(4_000L, chapterTime("00:00:04.000"))
        assertEquals(3_723_500L, chapterTime("1:02:03.5"))
        assertEquals(36_000_000L + 59_999L, chapterTime("10:00:59.999"))
        assertEquals(1_000L, chapterTime("00:00:01"))
        assertNull(chapterTime("00:61:00.000"))
        assertNull(chapterTime("4"))
        assertNull(chapterTime("-1:00:00.000"))
    }

    @Test
    fun `a chapter time is read only from digits that make a number and the chapters around it are kept`() {
        assertEquals(3_723_500L, chapterTime("\u0661:\u0660\u0662:\u0660\u0663.\u0665"), "Arabic digits")
        val ogg = listOf(
            "CHAPTER001" to "00:00:00.000", "CHAPTER002" to "00:00:0\uD835\uDFD2.000",
            "CHAPTER003" to "\uD835\uDFCE:00:05.000", "CHAPTER004" to "00:0\uD835\uDFCE:06.000",
            "CHAPTER005" to "00:00:07.\uD835\uDFD3", "CHAPTER006" to "00:00:08.000",
        )
        assertEquals(listOf(Chapter(0, 8_000, null), Chapter(8_000, 12_000, null)), oggChapters(ogg, 12_000))
    }

    // A file's marks

    @Test
    fun `marks come in time order inside the file with an unknown end taken from the next later start or the length`() {
        val marks = listOf(Chapter(8_000, 0, " "), Chapter(-1, 0, " Chapter One "), Chapter(20_000, 0, null), Chapter(4_000, 99_000, null), Chapter(4_000, 4_000, "Chapter Two"), Chapter(8_000, 0, null))
        val read = chaptersInOrder(marks, 12_000)
        assertEquals(listOf(Chapter(0, 4_000, "Chapter One"), Chapter(4_000, 12_000, null), Chapter(4_000, 8_000, "Chapter Two"), Chapter(8_000, 12_000, null)), read)
        assertEquals(2, chapterAt(read, 5_000))
        // A length the library does not know (0) keeps every chapter.
        assertEquals(listOf(0L, 4_000L, 4_000L, 8_000L, 20_000L), chaptersInOrder(marks, 0).map { it.startMs })
        assertEquals(BookState.MAX_CHAPTERS, chaptersInOrder(List(BookState.MAX_CHAPTERS + 20) { Chapter(it.toLong(), 0, null) }, 0).size)
    }

    @Test
    fun `Ogg chapters past the end of the file are left out`() {
        val comments = listOf("CHAPTER001" to "00:00:00.000", "CHAPTER002" to "00:00:04.000", "CHAPTER003" to "00:00:20.000")
        assertEquals(listOf(Chapter(0, 4_000, null), Chapter(4_000, 12_000, null)), oggChapters(comments, 12_000))
    }

    @Test
    fun `chapters kept for a book are in time order`() {
        val state = BookState().withChapters(single, "1:1", listOf(Chapter(8_000, 12_000, "Three"), Chapter(0, 4_000, "One"), Chapter(4_000, 8_000, "Two")))
        assertEquals(listOf("One", "Two", "Three"), bookChapters(single, state).map { it.title })
    }

    // Kept chapters

    private val single = booksOf(listOf(song("Audiobooks/Lantern Keeper.m4b", durationMs = 12_000, addedAt = 1_000)), BookMarks()).single()

    @Test
    fun `a single file's chapters are its kept ones a folder book's its parts`() {
        val state = BookState().withChapters(single, chaptersStamp(single.parts.single()), listOf(Chapter(0, 12_000, "Chapter One")))
        assertEquals(listOf(Chapter(0, 12_000, "Chapter One")), bookChapters(single, state))
        assertEquals(emptyList(), bookChapters(single, BookState()))
        val folder = booksOf(listOf("1", "2").map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", durationMs = 4_000) }, BookMarks()).single()
        assertEquals(partChapters(folder), bookChapters(folder, state))
    }

    @Test
    fun `chapters are read once per file as it is again when it changes never for a folder book`() = runTest {
        val reads = mutableListOf<String>()
        val reader = ChapterReader { path, durationMs -> reads += path; listOf(Chapter(0, durationMs, "Chapter One")) }
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()
            override suspend fun save(state: BookState): Boolean = true
        }, scope)
        val chapters = BookChapters(store, reader, scope)
        chapters.ensure(single)
        chapters.ensure(single)
        runCurrent()
        chapters.ensure(single)
        runCurrent()
        assertEquals(listOf(single.id), reads)
        assertEquals(listOf(Chapter(0, 12_000, "Chapter One")), bookChapters(single, store.state.value))

        val changed = booksOf(listOf(song("Audiobooks/Lantern Keeper.m4b", durationMs = 12_000, addedAt = 2_000)), BookMarks()).single()
        chapters.ensure(changed)
        runCurrent()
        assertEquals(2, reads.size)
        val folder = booksOf(listOf("1", "2").map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book") }, BookMarks()).single()
        chapters.ensure(folder)
        runCurrent()
        assertEquals(2, reads.size)
    }

    @Test
    fun `a file that cannot be read keeps nothing and is read again the next time`() = runTest {
        var reads = 0
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()
            override suspend fun save(state: BookState): Boolean = true
        }, scope)
        val chapters = BookChapters(store, { _, _ -> reads++; null }, scope)
        chapters.ensure(single)
        runCurrent()
        chapters.ensure(single)
        runCurrent()
        assertEquals(2, reads)
        assertTrue(bookChapters(single, store.state.value).isEmpty())
        assertNull(store.state.value.entryOf(single)?.chaptersStamp)
    }
}
