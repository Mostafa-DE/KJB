package app.lyrify.books

import app.lyrify.library.song
import app.lyrify.player.SleepTimer
import app.lyrify.player.Speed
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
    fun `Ogg chapters are all read and the book keeps the cap`() {
        val many = (1..BookState.MAX_CHAPTERS + 20).flatMap { n -> listOf("CHAPTER${n.toString().padStart(4, '0')}" to "00:00:${(n % 60).toString().padStart(2, '0')}.000") }
        val read = oggChapters(many, 60_000)
        assertEquals(BookState.MAX_CHAPTERS + 20, read.size)
        assertEquals(BookState.MAX_CHAPTERS, bookChapters(single, BookState().withChapters(single, "1:1", read)).size)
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
        val comments = listOf(
            "CHAPTER001" to "00:00:00.000", "CHAPTER002" to "00:00:0\uD835\uDFD2.000", "CHAPTER003" to "\uD835\uDFCE:00:05.000",
            "CHAPTER004" to "00:0\uD835\uDFCE:06.000", "CHAPTER005" to "00:00:07.\uD835\uDFD3", "CHAPTER006" to "00:00:08.000",
        )
        assertEquals(listOf(Chapter(0, 8_000, null), Chapter(8_000, 12_000, null)), oggChapters(comments, 12_000))
    }

    // A file's marks

    @Test
    fun `marks come in time order inside the file with an unknown end taken from the next later start or the length`() {
        val marks = listOf(Chapter(8_000, 0, " "), Chapter(-1, 0, " Chapter One "), Chapter(20_000, 0, null), Chapter(4_000, 99_000, null), Chapter(4_000, 4_000, "Chapter Two"), Chapter(8_000, 0, null))
        val read = chaptersInOrder(marks, 12_000)
        assertEquals(listOf(Chapter(0, 4_000, "Chapter One"), Chapter(4_000, 8_000, null), Chapter(4_000, 8_000, "Chapter Two"), Chapter(8_000, 12_000, null)), read)
        assertEquals(2, chapterAt(read, 5_000))
        // A length the library does not know (0) keeps every chapter.
        assertEquals(listOf(0L, 4_000L, 4_000L, 8_000L, 20_000L), chaptersInOrder(marks, 0).map { it.startMs })
        assertEquals(BookState.MAX_CHAPTERS + 20, chaptersInOrder(List(BookState.MAX_CHAPTERS + 20) { Chapter(it.toLong(), 0, null) }, 0).size)
    }

    @Test
    fun `a chapter whose end runs past the next start ends there and so does End of chapter`() {
        val read = chaptersInOrder(listOf(Chapter(0, 0, null), Chapter(4_000, 99_000, null), Chapter(8_000, 0, null)), 12_000)
        assertEquals(listOf(4_000L, 8_000L, 12_000L), read.map { it.endMs })
        assertEquals(8_000L, sleepToChapterEnd(read, 5_000)?.endMs)
        // One that ends before the next starts keeps its end.
        assertEquals(listOf(3_000L, 12_000L), chaptersInOrder(listOf(Chapter(0, 3_000, null), Chapter(4_000, 0, null)), 12_000).map { it.endMs })
    }

    @Test
    fun `End of chapter stops at the next later start in chapters kept before their ends did`() {
        val kept = listOf(Chapter(0, 4_000, null), Chapter(4_000, 99_000, null), Chapter(8_000, 12_000, null))
        assertEquals(SleepTimer.ByChapter(8_000, listOf(4_000L, 8_000L, 12_000L)), sleepToChapterEnd(kept, 5_000))
        val together = listOf(Chapter(0, 12_000, "One"), Chapter(0, 12_000, "One again"), Chapter(4_000, 12_000, "Two"))
        assertEquals(SleepTimer.ByChapter(4_000, listOf(4_000L, 4_000L, 12_000L)), sleepToChapterEnd(together, 1_000))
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
        val reader = ChapterReader { path, durationMs -> reads += path; ReadChapters(listOf(Chapter(0, durationMs, "Chapter One"))) }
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

    /** A book's chapters read over what `books.json` [kept], by a reader that gives [read] each time. */
    private fun TestScope.reading(kept: BookState = BookState(), read: suspend () -> ReadChapters?): Pair<BookStore, BookChapters> {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = kept
            override suspend fun save(state: BookState): Boolean = true
        }, scope)
        return store to BookChapters(store, { _, _ -> read() }, scope)
    }

    @Test
    fun `chapters 4_6_0 kept are read once again and the book's place and speed and finish stay as they were`() = runTest {
        val file = single.parts.single()
        val old = BookEntry(
            single.id, "Lantern Keeper", single.author, listOf(file.path), BookPlace(0, 7_000), partPath = file.path, speed = Speed(1.5f), lastPlayedAt = 6,
            chapters = listOf(Chapter(0, 99_000, "Se\uFFFDor"), Chapter(4_000, 12_000, null)), chaptersStamp = "${file.sizeBytes}:${file.modifiedAt ?: 0}",
        )
        var result: ReadChapters? = null
        var reads = 0
        val (store, chapters) = reading(BookState(mapOf(single.id to old))) { reads++; result }
        chapters.ensure(single)
        runCurrent()
        assertEquals(old, store.state.value.entryOf(single), "the file could not be read")
        result = ReadChapters(listOf(Chapter(0, 4_000, "Señor"), Chapter(4_000, 12_000, null)))
        repeat(2) {
            chapters.ensure(single)
            runCurrent()
        }
        assertEquals(2, reads)
        assertEquals(old.copy(chapters = result.chapters, chaptersStamp = chaptersStamp(file)), store.state.value.entryOf(single))
        // Finished, its place is its start.
        val finished = old.copy(place = BookPlace(), partPath = null, finished = true)
        val (again, chaptersAgain) = reading(BookState(mapOf(single.id to finished))) { result }
        chaptersAgain.ensure(single)
        runCurrent()
        assertEquals(finished.copy(chapters = result.chapters, chaptersStamp = chaptersStamp(file)), again.state.value.entryOf(single))
    }

    @Test
    fun `twenty books asked for at once are read four at a time and every one is read`() = runTest {
        var together = 0
        var most = 0
        var reads = 0
        val (store, chapters) = reading {
            most = maxOf(most, ++together)
            delay(1_000)
            together--
            // The first four can't be read, and let the next go all the same.
            if (++reads <= 4) null else ReadChapters(listOf(Chapter(0, 12_000, "Chapter One")))
        }
        val shelf = booksOf(List(20) { song("Audiobooks/Lantern Keeper $it.m4b", title = "Lantern Keeper $it") }, BookMarks())
        shelf.forEach(chapters::ensure)
        advanceUntilIdle()
        assertEquals(listOf(20, 4), listOf(shelf.size, most))
        assertEquals(listOf(16, 4), listOf(shelf.count { bookChapters(it, store.state.value).isNotEmpty() }, chapters.failed.value.size))
    }

    // Chapters past the cap

    @Test
    fun `chapters past the cap are counted where the book keeps them`() = runTest {
        val many = List(BookState.MAX_CHAPTERS + 20) { Chapter(it * 1_000L, it * 1_000L + 1_000, null) }
        val kept = BookState().withChapters(single, "1:1", many).entryOf(single)!!
        assertEquals(BookState.MAX_CHAPTERS, kept.chapters?.size)
        assertEquals(20, kept.chaptersLeftOut)
        // A reader that stops at the cap says how many more the file holds.
        val (store, chapters) = reading { ReadChapters(listOf(Chapter(0, 12_000, "Chapter One")), leftOut = 7) }
        chapters.ensure(single)
        runCurrent()
        assertEquals(7, store.state.value.entryOf(single)?.chaptersLeftOut)
    }

    @Test
    fun `a count of chapters no book has is none`() {
        fun counted(leftOut: Int) = BookState().withChapters(single, "1:1", emptyList(), leftOut).entryOf(single)?.chaptersLeftOut
        assertEquals(listOf(100_000, 0, 0), listOf(100_000, 100_001, Int.MAX_VALUE).map(::counted))
    }

    @Test
    fun `the count goes with the chapters it was counted with when books json is read late and when another file has the book's id`() {
        val counted = BookState().withChapters(single, "kept", listOf(Chapter(0, 12_000, "One")), leftOut = 40)
        val readMeanwhile = BookState().withChapters(single, "now", listOf(Chapter(0, 12_000, "Two")))
        fun left(state: BookState) = state.entryOf(single)?.let { it.chaptersStamp to it.chaptersLeftOut }
        assertEquals("now" to 0, left(readMeanwhile.over(counted, emptySet(), emptySet())))
        assertEquals("kept" to 40, left(counted.over(readMeanwhile, emptySet(), emptySet())))
        assertEquals("kept" to 40, left(BookState().withSpeed(single, Speed(1.5f)).over(counted, emptySet(), emptySet())), "only a speed set meanwhile")

        val other = counted.books.getValue(single.id).copy(parts = listOf("/storage/emulated/0/Audiobooks/Lantern Keeper 2.m4b"))
        assertEquals(null to 0, left(BookState(mapOf(single.id to other))))
    }

    // "No chapters"

    @Test
    fun `a long file read without chapters or a file that could not be read says it has none`() {
        val long = booksOf(listOf(song("Audiobooks/Long Night.m4b", durationMs = 3_600_001, addedAt = 1_000)), BookMarks()).single()
        val stamp = chaptersStamp(long.parts.single())
        assertFalse(noChapters(long, BookState(), emptySet()), "still to be read")
        assertTrue(noChapters(long, BookState().withChapters(long, stamp, emptyList()), emptySet()))
        assertFalse(noChapters(long, BookState().withChapters(long, "of the file before", emptyList()), emptySet()), "the file changed since")
        assertFalse(noChapters(long, BookState().withChapters(long, stamp, listOf(Chapter(0, 1_000, "One"))), setOf(long.id)))
        // A file of an hour without marks is no surprise.
        assertFalse(noChapters(single, BookState().withChapters(single, chaptersStamp(single.parts.single()), emptyList()), emptySet()))
        assertTrue(noChapters(single, BookState(), setOf(single.id)))
        val folder = booksOf(listOf("1", "2").map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book") }, BookMarks()).single()
        assertFalse(noChapters(folder, BookState(), setOf(folder.id)))
    }

    @Test
    fun `a file that cannot be read is failed until it reads`() = runTest {
        var result: ReadChapters? = null
        val (_, chapters) = reading { result }
        chapters.ensure(single)
        runCurrent()
        assertEquals(setOf(single.id), chapters.failed.value)
        result = ReadChapters(emptyList())
        chapters.ensure(single)
        runCurrent()
        assertEquals(emptySet(), chapters.failed.value)
    }
}
