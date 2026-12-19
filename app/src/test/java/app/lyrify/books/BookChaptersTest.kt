package app.lyrify.books

import androidx.media3.common.C
import androidx.media3.common.Label
import androidx.media3.common.Metadata
import androidx.media3.extractor.metadata.id3.ChapterFrame
import androidx.media3.extractor.metadata.id3.ChapterTocFrame
import androidx.media3.extractor.metadata.id3.Id3Frame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import app.lyrify.library.Library
import app.lyrify.library.song
import app.lyrify.player.FakeExtrasPort
import app.lyrify.settings.Settings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import app.lyrify.player.SleepTimer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.media3.extractor.metadata.Chapter as Media3Chapter

/** KJB's own chapter code: the Ogg comments parser, the mapping of Media3's entries, and the kept chapters. Made-up names only. */
@OptIn(ExperimentalCoroutinesApi::class)
class BookChaptersTest {
    // Ogg Vorbis and Opus comments

    @Test
    fun `Ogg chapters number from 000 or 001, each ending where the next starts`() {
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
    fun `an Ogg chapter without a name has none, a bad time leaves only that chapter out`() {
        val comments = listOf(
            "CHAPTER01" to "0:00:00.000",
            "CHAPTER02" to "later", "CHAPTER02NAME" to "Lost",
            "chapter03" to "1:02:03.5", "CHAPTER03NAME" to "  ",
            "CHAPTERX" to "00:00:09.000",
        )
        assertEquals(listOf(Chapter(0, 3_723_500, null), Chapter(3_723_500, 4_000_000, null)), oggChapters(comments, 4_000_000))
        assertEquals(emptyList<Chapter>(), oggChapters(listOf("TITLE" to "Quiet Orchard"), 1_000))
    }

    @Test
    fun `Ogg chapters are all read, and the book keeps the cap`() {
        val many = (1..BookState.MAX_CHAPTERS + 20).flatMap { n -> listOf("CHAPTER%04d".format(n) to "00:00:%02d.000".format(n % 60)) }
        val read = oggChapters(many, 60_000)
        assertEquals(BookState.MAX_CHAPTERS + 20, read.size)
        assertEquals(BookState.MAX_CHAPTERS, BookState().withChapters(single, "1:1", read, library).entryOf(single, library)!!.chapters!!.size)
    }

    @Test
    fun `chapter times read hours, minutes, seconds and a fraction`() {
        assertEquals(4_000L, chapterTime("00:00:04.000"))
        assertEquals(3_723_500L, chapterTime("1:02:03.5"))
        assertEquals(36_000_000L + 59_999L, chapterTime("10:00:59.999"))
        assertEquals(1_000L, chapterTime("00:00:01"))
        assertNull(chapterTime("00:61:00.000"))
        assertNull(chapterTime("4"))
        assertNull(chapterTime("-1:00:00.000"))
    }

    // Media3's entries

    private fun frame(id: String, start: Int, end: Int, title: String?): ChapterFrame =
        ChapterFrame(id, start, end, C.INDEX_UNSET.toLong(), C.INDEX_UNSET.toLong(), title?.let { arrayOf<Id3Frame>(TextInformationFrame("TIT2", null, listOf(it))) } ?: emptyArray())

    @Test
    fun `MP4 chapters map as they are, an unknown end taken from the next start or the length`() {
        val entries = listOf<Metadata.Entry>(
            Media3Chapter.Builder().setStartTimeMs(0).setEndTimeMs(C.TIME_UNSET).setTitle(Label(null, "Chapter One")).build(),
            Media3Chapter.Builder().setStartTimeMs(4_000).setEndTimeMs(C.TIME_UNSET).setTitle(Label(null, "Chapter Two")).build(),
            Media3Chapter.Builder().setStartTimeMs(8_000).setEndTimeMs(C.TIME_UNSET).build(),
        )
        assertEquals(listOf(Chapter(0, 4_000, "Chapter One"), Chapter(4_000, 8_000, "Chapter Two"), Chapter(8_000, 12_000, null)), chaptersOf(entries, 12_000))
    }

    @Test
    fun `ID3 chapters come in time order, titled by their TIT2`() {
        val entries = listOf<Metadata.Entry>(
            frame("ch2", 8_000, 12_000, "Chapter Three"),
            frame("ch0", 0, 4_000, "Chapter One"),
            frame("ch1", 4_000, 8_000, null),
            ChapterTocFrame("toc", true, true, arrayOf("ch0", "ch1", "ch2"), emptyArray()),
            TextInformationFrame("TIT2", null, listOf("Lantern Keeper")),
        )
        assertEquals(listOf(Chapter(0, 4_000, "Chapter One"), Chapter(4_000, 8_000, null), Chapter(8_000, 12_000, "Chapter Three")), chaptersOf(entries, 12_000))
        // Without a CTOC: by start.
        assertEquals(listOf(0L, 4_000L, 8_000L), chaptersOf(entries.take(3), 12_000).map { it.startMs })
    }

    @Test
    fun `chapters come in time order inside the file, whatever order or times the table has`() {
        // A root CTOC that lists the chapters out of time order.
        val toc = listOf<Metadata.Entry>(
            frame("ch2", 8_000, 12_000, "Chapter Three"),
            frame("ch0", 0, 4_000, "Chapter One"),
            frame("ch1", 4_000, 8_000, "Chapter Two"),
            ChapterTocFrame("toc", true, true, arrayOf("ch2", "ch0", "ch1"), emptyArray()),
        )
        assertEquals(listOf(0L, 4_000L, 8_000L), chaptersOf(toc, 12_000).map { it.startMs })
        // MP4 chapters out of order, one past the end of the file, and an end past it (and past the next start).
        val mp4 = listOf<Metadata.Entry>(
            Media3Chapter.Builder().setStartTimeMs(8_000).setEndTimeMs(C.TIME_UNSET).build(),
            Media3Chapter.Builder().setStartTimeMs(0).setEndTimeMs(C.TIME_UNSET).build(),
            Media3Chapter.Builder().setStartTimeMs(20_000).setEndTimeMs(C.TIME_UNSET).build(),
            Media3Chapter.Builder().setStartTimeMs(4_000).setEndTimeMs(99_000).build(),
        )
        val read = chaptersOf(mp4, 12_000)
        assertEquals(listOf(Chapter(0, 4_000, null), Chapter(4_000, 8_000, null), Chapter(8_000, 12_000, null)), read)
        assertEquals(1, chapterAt(read, 5_000))
        // A length MediaStore does not know (0) keeps every chapter, in time order.
        assertEquals(listOf(0L, 4_000L, 8_000L, 20_000L), chaptersOf(mp4, 0).map { it.startMs })
    }

    @Test
    fun `Ogg chapters past the end of the file are left out`() {
        val comments = listOf("CHAPTER001" to "00:00:00.000", "CHAPTER002" to "00:00:04.000", "CHAPTER003" to "00:00:20.000")
        assertEquals(listOf(Chapter(0, 4_000, null), Chapter(4_000, 12_000, null)), oggChapters(comments, 12_000))
    }

    @Test
    fun `chapters kept for a book are in time order`() {
        val state = BookState().withChapters(single, "1:1", listOf(Chapter(8_000, 12_000, "Three"), Chapter(0, 4_000, "One"), Chapter(4_000, 8_000, "Two")), library)
        assertEquals(listOf("One", "Two", "Three"), bookChapters(single, state, library).map { it.title })
    }

    @Test
    fun `hidden chapters are left out, and without Chapter entries the Ogg comments are read`() {
        val hidden = Media3Chapter.Builder().setStartTimeMs(1_000).setEndTimeMs(2_000).setHidden(true).build()
        assertEquals(emptyList<Chapter>(), chaptersOf(listOf(hidden), 5_000))
        val ogg = listOf<Metadata.Entry>(VorbisComment("CHAPTER001", "00:00:00.000"), VorbisComment("CHAPTER001NAME", "Chapter One"), VorbisComment("TITLE", "Lantern Keeper"))
        assertEquals(listOf(Chapter(0, 5_000, "Chapter One")), chaptersOf(ogg, 5_000))
        assertEquals(emptyList<Chapter>(), chaptersOf(listOf(VorbisComment("TITLE", "Quiet Orchard")), 5_000))
    }

    // Kept chapters

    private val single = booksOf(listOf(song("Audiobooks/Lantern Keeper.m4b", durationMs = 12_000, addedAt = 1_000)), BookMarks()).single()
    private val library = Library.of(single.parts, Settings())

    @Test
    fun `a single file's chapters are its kept ones, a folder book's its parts`() {
        val state = BookState().withChapters(single, chaptersStamp(single.parts.single()), listOf(Chapter(0, 12_000, "Chapter One")), library)
        assertEquals(listOf(Chapter(0, 12_000, "Chapter One")), bookChapters(single, state, library))
        assertEquals(emptyList<Chapter>(), bookChapters(single, BookState(), library))
        val folder = booksOf(listOf("1", "2").map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", durationMs = 4_000) }, BookMarks()).single()
        assertEquals(partChapters(folder), bookChapters(folder, state, Library.of(folder.parts, Settings())))
    }

    @Test
    fun `chapters are read once per file as it is, again when it changes, never for a folder book`() = runTest {
        val reads = mutableListOf<String>()
        val reader = ChapterReader { path, durationMs -> reads += path; ReadChapters(listOf(Chapter(0, durationMs, "Chapter One"))) }
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()
            override suspend fun save(state: BookState): Boolean = true
        }, scope)
        val chapters = BookChapters(store, reader, scope)
        chapters.ensure(single, library)
        chapters.ensure(single, library)
        runCurrent()
        chapters.ensure(single, library)
        runCurrent()
        assertEquals(listOf(single.id), reads)
        assertEquals(listOf(Chapter(0, 12_000, "Chapter One")), bookChapters(single, store.state.value, library))

        val changed = booksOf(listOf(song("Audiobooks/Lantern Keeper.m4b", durationMs = 12_000, addedAt = 2_000)), BookMarks()).single()
        chapters.ensure(changed, Library.of(changed.parts, Settings()))
        runCurrent()
        assertEquals(2, reads.size)
        val folder = booksOf(listOf("1", "2").map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book") }, BookMarks()).single()
        chapters.ensure(folder, Library.of(folder.parts, Settings()))
        runCurrent()
        assertEquals(2, reads.size)
    }

    @Test
    fun `a file that cannot be read keeps nothing, and is read again the next time`() = runTest {
        var reads = 0
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()
            override suspend fun save(state: BookState): Boolean = true
        }, scope)
        val chapters = BookChapters(store, { _, _ -> reads++; null }, scope)
        chapters.ensure(single, library)
        runCurrent()
        chapters.ensure(single, library)
        runCurrent()
        assertEquals(2, reads)
        assertTrue(bookChapters(single, store.state.value, library).isEmpty())
        assertNull(store.state.value.entryOf(single, library)?.chaptersStamp)
    }

    // Code council r1 (G-B1): one file left of a folder book reads its own chapters, carrying the gone files' paths.
    @Test
    fun `the one file left of a folder book keeps its chapters and the count left out through the player's next save`() = runTest {
        val three = listOf("1", "2", "3").map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", durationMs = 600_000) }
        val full = Library.of(three, Settings())
        val lone = Library.of(three.take(1), Settings())
        val book = lone.books.single()
        assertEquals(BookKind.SINGLE to full.books.single().id, book.kind to book.id)
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState().withPlace(full.books.single(), BookPlace(0, 60_000), 10, full, PlaceWrite.HEARD)
            override suspend fun save(state: BookState): Boolean = true
        }, scope)
        val read = listOf(Chapter(0, 300_000, "One"), Chapter(300_000, 600_000, "Two"))
        BookChapters(store, { _, _ -> ReadChapters(read, leftOut = 7) }, scope).ensure(book, lone)
        runCurrent()
        val port = FakeExtrasPort().apply { positionMs = 120_000 }
        val driver = BookDriver(port, { PlayingBook(book, 0) }, { lone }, store, {}) { 20 }
        driver.playingChanged(true)
        driver.playingChanged(false)
        runCurrent()
        val saved = BooksJson.decode(BooksJson.encode(store.state.value))!!.books.getValue(book.id)
        assertEquals(Triple(read, chaptersStamp(book.parts.single()), 7), Triple(saved.chapters, saved.chaptersStamp, saved.chaptersLeftOut))
        assertEquals(read, bookChapters(book, store.state.value, lone))
    }

    // Books audit, red until fixed

    // Books audit B12: a chapter whose stated end runs past the next start ends there, so End of chapter stops there.
    @Test
    fun `a chapter end past the next chapter's start ends at that start, and End of chapter stops there`() {
        val entries = listOf<Metadata.Entry>(
            Media3Chapter.Builder().setStartTimeMs(0).setEndTimeMs(C.TIME_UNSET).build(),
            Media3Chapter.Builder().setStartTimeMs(4_000).setEndTimeMs(99_000).build(),
            Media3Chapter.Builder().setStartTimeMs(8_000).setEndTimeMs(C.TIME_UNSET).build(),
        )
        val read = chaptersOf(entries, 12_000)
        assertEquals(8_000L, read[1].endMs)
        assertEquals(8_000L, sleepToChapterEnd(read, 5_000)?.endMs)
        // Chapters kept in books.json before this rule stop at the next start too.
        val kept = listOf(Chapter(0, 4_000, null), Chapter(4_000, 99_000, null), Chapter(8_000, 12_000, null))
        assertEquals(SleepTimer.ByChapter(8_000, listOf(4_000L, 8_000L, 12_000L)), sleepToChapterEnd(kept, 5_000))
    }

    // Books audit U11: chapters past the cap are counted where the book keeps them, for the chapter sheet's last row.
    @Test
    fun `chapters past the cap are counted where the book keeps them`() = runTest {
        val many = (1..BookState.MAX_CHAPTERS + 20).flatMap { n -> listOf("CHAPTER%04d".format(n) to "%02d:%02d:00.000".format(n / 60, n % 60)) }
        val kept = BookState().withChapters(single, "1:1", oggChapters(many, 0), library).entryOf(single, library)!!
        assertEquals(BookState.MAX_CHAPTERS, kept.chapters!!.size)
        assertEquals(20, kept.chaptersLeftOut)
        val marks = List(BookState.MAX_CHAPTERS + 5) { Media3Chapter.Builder().setStartTimeMs(it * 1_000L).setEndTimeMs(C.TIME_UNSET).build() }
        assertEquals(BookState.MAX_CHAPTERS + 5, chaptersOf(marks, 0).size)
        // A reader that stops at the cap says how many more the file holds.
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()
            override suspend fun save(state: BookState): Boolean = true
        }, scope)
        BookChapters(store, { _, durationMs -> ReadChapters(listOf(Chapter(0, durationMs, "Chapter One")), leftOut = 7) }, scope).ensure(single, library)
        runCurrent()
        assertEquals(7, store.state.value.entryOf(single, library)?.chaptersLeftOut)
    }

    // Books audit U7: the player says a book has no chapters when they could not be read, or a long file has none.
    @Test
    fun `a long file read without chapters, or a file that could not be read, says it has none`() {
        val long = booksOf(listOf(song("Audiobooks/Long Night.m4b", durationMs = 2 * 3_600_000L, addedAt = 1_000)), BookMarks()).single()
        val stamp = chaptersStamp(long.parts.single())
        assertFalse(noChapters(long, BookState(), Library.of(long.parts, Settings()), emptySet()))
        assertTrue(noChapters(long, BookState().withChapters(long, stamp, emptyList(), Library.of(long.parts, Settings())), Library.of(long.parts, Settings()), emptySet()))
        assertFalse(noChapters(long, BookState().withChapters(long, stamp, listOf(Chapter(0, 1_000, "One")), Library.of(long.parts, Settings())), Library.of(long.parts, Settings()), emptySet()))
        // A short file without marks is no surprise.
        assertFalse(noChapters(single, BookState().withChapters(single, chaptersStamp(single.parts.single()), emptyList(), library), library, emptySet()))
        assertTrue(noChapters(single, BookState(), library, setOf(single.id)))
        val folder = booksOf(listOf("1", "2").map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book") }, BookMarks()).single()
        assertFalse(noChapters(folder, BookState(), Library.of(folder.parts, Settings()), setOf(folder.id)))
    }

    // Books audit U7: a file that could not be read is failed until a read works.
    @Test
    fun `a file that cannot be read is failed until it reads`() = runTest {
        var result: ReadChapters? = null
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = BookState()
            override suspend fun save(state: BookState): Boolean = true
        }, scope)
        val chapters = BookChapters(store, { _, _ -> result }, scope)
        chapters.ensure(single, library)
        runCurrent()
        assertEquals(setOf(single.id), chapters.failed.value)
        result = ReadChapters(emptyList())
        chapters.ensure(single, library)
        runCurrent()
        assertEquals(emptySet<String>(), chapters.failed.value)
    }

    // Books audit round 2: chapters an older reader kept (v4.6.0's stamp) are read once again, and stay when that read fails.
    @Test
    fun `chapters an older reader kept are read once again, and kept when that read fails`() = runTest {
        val file = single.parts.single()
        val old = BookState().withChapters(single, "${file.sizeBytes}:${file.modifiedAt ?: 0}", listOf(Chapter(0, 4_000, "SeÙ‹or")), library)
        var result: ReadChapters? = null
        var reads = 0
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = old
            override suspend fun save(state: BookState): Boolean = true
        }, scope)
        val chapters = BookChapters(store, { _, _ -> reads++; result }, scope)
        chapters.ensure(single, library)
        runCurrent()
        assertEquals(old.entryOf(single, library)?.chapters, store.state.value.entryOf(single, library)?.chapters)
        result = ReadChapters(listOf(Chapter(0, 4_000, "Señor")))
        chapters.ensure(single, library)
        runCurrent()
        chapters.ensure(single, library)
        runCurrent()
        assertEquals(listOf(Chapter(0, 4_000, "Señor")), store.state.value.entryOf(single, library)?.chapters)
        assertEquals(2, reads)
    }

    // Books audit round 2: a count past any real book is no count.
    @Test
    fun `chapters not shown are counted only up to a plausible number`() {
        val stamp = chaptersStamp(single.parts.single())
        assertEquals(100_000, BookState().withChapters(single, stamp, emptyList(), library, leftOut = 100_000).entryOf(single, library)?.chaptersLeftOut)
        assertEquals(0, BookState().withChapters(single, stamp, emptyList(), library, leftOut = 100_001).entryOf(single, library)?.chaptersLeftOut)
        assertEquals(0, BookState().withChapters(single, stamp, emptyList(), library, leftOut = Int.MAX_VALUE).entryOf(single, library)?.chaptersLeftOut)
    }

    // Books audit round 2: End of chapter looks past kept chapters that share a start, as chaptersOf does.
    @Test
    fun `End of chapter stops at the next later start when kept chapters share one`() {
        val kept = listOf(Chapter(0, 12_000, "One"), Chapter(0, 12_000, "One again"), Chapter(4_000, 12_000, "Two"))
        assertEquals(SleepTimer.ByChapter(4_000, listOf(4_000L, 4_000L, 12_000L)), sleepToChapterEnd(kept, 1_000))
    }
}
