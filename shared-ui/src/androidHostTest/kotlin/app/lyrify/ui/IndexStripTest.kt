package app.lyrify.ui

import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.SortSongs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset

/** The index strip of a long list (items 143 and 146): its stops for each sort and script, when it shows, where a touch lands, and its place clear of Back. Made-up names only. */
class IndexStripTest {
    private fun day(year: Int, month: Int, day: Int) = LocalDateTime.of(year, month, day, 12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    private val latin = ('A'..'Z').map { StopMark.Letter(it.toString()) }
    private val scripts = listOf(StripScript.GREEK, StripScript.CYRILLIC, StripScript.ARABIC, StripScript.KOREAN, StripScript.JAPANESE, StripScript.HAN).map { StopMark.Script(it) }

    private fun uiSources(): List<File> {
        val roots = listOf(File("../app/src/main/java/app/lyrify/ui"), File("src/commonMain/kotlin/app/lyrify/ui"))
        val files = roots.filter { it.isDirectory }.flatMap { dir -> dir.listFiles { file -> file.extension == "kt" }?.toList().orEmpty() }
        check(files.distinctBy { it.name }.size == files.size) { "ui files of one name" }
        return files
    }


    /** [names] in list order, a heading before each row whose letter differs from the row before, as the Songs tab heads them. */
    private fun named(names: List<String>, headed: Boolean = true): ListIndex =
        listIndex(names, headed = { at -> headed && (at == 0 || app.lyrify.library.nameLetter(names[at]) != app.lyrify.library.nameLetter(names[at - 1])) }) { IndexKey.Name(it) }

    @Test
    fun `a name list has # and A to Z always, then one stop for each other script it has, each at its first row's heading`() {
        val names = listOf("9 Lanterns", "(Don't Go) Home", "Dusty Bells", "Élan Echoes", "Øland Fields", "Θάλασσα", "Белый снег", "ليل طويل", "밤의 노래", "さくら色", "トンネル", "月光")
        val index = named(names)
        // Items: # heading, row, D heading, 2 rows, E heading, row, O heading, row, then a heading and a row for each script
        // letter (Korean, the two kana and Han each their own heading).
        assertEquals(listOf(StopMark.Letter("#")) + latin + scripts, index.stops.map { it.mark })
        val at = index.stops.associate { it.mark to it.item }
        assertEquals(0, at[StopMark.Letter("#")])
        assertEquals(2, at[StopMark.Letter("D")])
        assertEquals(5, at[StopMark.Letter("E")])
        assertEquals(7, at[StopMark.Letter("O")])
        assertEquals(9, at[StopMark.Script(StripScript.GREEK)])
        assertEquals(11, at[StopMark.Script(StripScript.CYRILLIC)])
        assertEquals(13, at[StopMark.Script(StripScript.ARABIC)])
        assertEquals(15, at[StopMark.Script(StripScript.KOREAN)])
        assertEquals(17, at[StopMark.Script(StripScript.JAPANESE)])
        assertEquals(21, at[StopMark.Script(StripScript.HAN)])
        // A letter with no rows stays on the strip, with nowhere of its own to go.
        assertNull(at[StopMark.Letter("A")])
        assertEquals(names.size, index.rows)
        assertEquals(23, index.size)
    }

    @Test
    fun `a script the strip has no stop for adds none, and its rows keep the stop before them`() {
        val index = named(listOf("Amber Doors", "Zephyr", "שלום"))
        assertEquals(listOf(StopMark.Letter("#")) + latin, index.stops.map { it.mark })
        val z = index.stops.indexOfFirst { it.mark == StopMark.Letter("Z") }
        // Items: A heading, row, Z heading, row, the Hebrew row's heading and row.
        assertEquals(z, index.stop(5))
        assertEquals(2, index.row(5))
        assertEquals(2, index.row(4))
    }

    @Test
    fun `a list sorted Z to A has its strip the other way round`() {
        val index = named(listOf("さくら色", "Zephyr", "Amber Doors", "7 Rooms"))
        assertEquals((listOf(StopMark.Letter("#")) + latin + StopMark.Script(StripScript.JAPANESE)).reversed(), index.stops.map { it.mark })
        assertEquals(0, index.stops.first().item)
        assertEquals(6, index.stops.last().item)
    }

    @Test
    fun `the other scripts' stops come in the list's own order of them, as the phone's collation sorts them, and a list of other scripts only still runs A to Z`() {
        // An Arabic phone's collation puts Arabic before Greek among the scripts after Z.
        assertEquals(listOf(StopMark.Letter("#")) + latin + StopMark.Script(StripScript.ARABIC) + StopMark.Script(StripScript.GREEK), named(listOf("Amber Doors", "ليل طويل", "Θάλασσα")).stops.map { it.mark })
        assertEquals(listOf(StopMark.Letter("#")) + latin + StopMark.Script(StripScript.ARABIC) + StopMark.Script(StripScript.GREEK), named(listOf("ليل طويل", "Θάλασσα")).stops.map { it.mark })
        // Z to A, the scripts first, as the list has them.
        assertEquals(listOf(StopMark.Script(StripScript.GREEK), StopMark.Script(StripScript.ARABIC)) + latin.reversed() + StopMark.Letter("#"), named(listOf("Θάλασσα", "ليل طويل", "Zephyr", "Amber Doors")).stops.map { it.mark })
    }

    @Test
    fun `a list by year or by date added has no stops, so it gets the handle, and keeps each row's year or date for its bubble`() {
        // Its stops were "'90", "New" and "'26" on r3, which the owner could not read (fx4).
        val years = listOf(2024, 2019, null)
        val byYear = listIndex(years, headed = { it == 1 }) { IndexKey.Year(it) }
        assertTrue(byYear.stops.isEmpty())
        assertEquals(listOf(IndexKey.Year(2024), IndexKey.Year(2019), IndexKey.Year(null)), (0 until byYear.rows).map { byYear.key(it) })
        val added = listOf(day(2026, 11, 26), day(2025, 1, 2), null)
        val byDate = listIndex(added) { IndexKey.Added(it) }
        assertTrue(byDate.stops.isEmpty())
        assertEquals(listOf(IndexKey.Added(day(2026, 11, 26)), IndexKey.Added(day(2025, 1, 2)), IndexKey.Added(null)), (0 until byDate.rows).map { byDate.key(it) })
        // A list in its own order has none.
        assertNull(listIndex(listOf("x")) { null }.key(0))
    }

    @Test
    fun `a list in its own order has no stops, and the handle's bubble counts rows, never headings`() {
        val index = listIndex(listOf("x", "y", "z"), headed = { it == 1 }) { null }
        assertTrue(index.stops.isEmpty())
        assertEquals(3, index.rows)
        assertEquals(4, index.size)
        assertEquals(listOf(0, 1, 1, 2), (0 until index.size).map { index.row(it) })
        assertEquals(-1, index.stop(0))
    }

    @Test
    fun `each song sort files a song under its title, file name, artist, album, year or date added, and the plays and lengths under nothing`() {
        val song = Song(
            ref = SongRef("/storage/emulated/0/Music/Night Ferry/04 Low Water.flac"),
            title = "Low Water",
            artist = "Mira Solen",
            album = "Night Ferry",
            albumArtist = null,
            durationMs = 200_000,
            track = null,
            disc = null,
            year = 2019,
            genre = null,
            folder = "Music/Night Ferry/",
            addedAt = 7,
            modifiedAt = 7,
            sizeBytes = 4_000_000,
            mimeType = "audio/mpeg",
        )
        val settings = LibrarySettings()
        assertEquals(IndexKey.Name("Low Water"), songIndexKey(song, SortSongs.TITLE, settings))
        assertEquals(IndexKey.Name("04 Low Water.flac"), songIndexKey(song, SortSongs.TITLE, settings.copy(showFileNames = true)))
        assertEquals(IndexKey.Name("04 Low Water.flac"), songIndexKey(song, SortSongs.FILE_NAME, settings))
        assertEquals(IndexKey.Name("Mira Solen"), songIndexKey(song, SortSongs.ARTIST, settings))
        assertEquals(IndexKey.Name("Night Ferry"), songIndexKey(song, SortSongs.ALBUM, settings))
        assertEquals(IndexKey.Year(2019), songIndexKey(song, SortSongs.YEAR, settings))
        assertEquals(IndexKey.Added(7), songIndexKey(song, SortSongs.RECENTLY_ADDED, settings))
        listOf(SortSongs.PLAY_COUNT, SortSongs.LAST_PLAYED, SortSongs.DURATION, null).forEach { assertNull("$it", songIndexKey(song, it, settings)) }
        // A song without an artist or album files under no stop: it keeps the one before it.
        assertNull(songIndexKey(song.copy(artist = null), SortSongs.ARTIST, settings))
        assertNull(songIndexKey(song.copy(album = null), SortSongs.ALBUM, settings))
    }

    @Test
    fun `the strip shows on a list four screens long or more, judged by the rows laid out, and never before any are`() {
        // 100 items of 64 px, 10 of them laid out over 640 px, in an 1,600 px window: 6,400 px is exactly four screens.
        assertTrue(isLongList(total = 100, shown = 10, spanPx = 640, viewportPx = 1600))
        assertFalse(isLongList(total = 99, shown = 10, spanPx = 640, viewportPx = 1600))
        assertFalse(isLongList(total = 100, shown = 0, spanPx = 0, viewportPx = 1600))
        // A grid of two columns: 20 items laid out over 5 lines of 320 px, 160 items are 40 lines, 12,800 px.
        assertTrue(isLongList(total = 160, shown = 20, spanPx = 1600, viewportPx = 3200))
        assertFalse(isLongList(total = 120, shown = 20, spanPx = 1600, viewportPx = 3200))
    }

    @Test
    fun `a touch on the strip picks the stop under it, ends included, and lands on the next stop with rows, else the last before`() {
        assertEquals(0, stopAt(-5f, 270f, 27))
        assertEquals(0, stopAt(9.9f, 270f, 27))
        assertEquals(1, stopAt(10f, 270f, 27))
        assertEquals(26, stopAt(269f, 270f, 27))
        assertEquals(26, stopAt(400f, 270f, 27))
        val stops = listOf(IndexStop(StopMark.Letter("#"), null), IndexStop(StopMark.Letter("A"), 0), IndexStop(StopMark.Letter("B"), null), IndexStop(StopMark.Letter("C"), 4), IndexStop(StopMark.Letter("D"), null))
        assertEquals(1, landing(stops, 0))
        assertEquals(1, landing(stops, 1))
        assertEquals(3, landing(stops, 2))
        assertEquals(3, landing(stops, 4))
    }

    @Test
    fun `on a window too short for every stop's label, only every second or third is labelled and the rest are dots, so no two labels overlap`() {
        // A stop's label takes 12 dp: 21 dp a stop labels every one, 12 dp still does, and less labels one in two or three.
        assertEquals(1, stopStep(per = 21f, line = 12f))
        assertEquals(1, stopStep(per = 12f, line = 12f))
        assertEquals(2, stopStep(per = 8.6f, line = 12f))
        assertEquals(2, stopStep(per = 6f, line = 12f))
        assertEquals(3, stopStep(per = 5.5f, line = 12f))
        assertEquals(1, stopStep(per = 0f, line = 12f))
    }

    @Test
    fun `every page of songs gives its rows' index, so a long one has the strip or the handle, and the queue's page has the handle`() {
        val pages = uiSources().flatMap { file ->
            file.readLines().filter { "SongListFrame(" in it && "fun SongListFrame(" !in it }.map { file.name to it }
        }
        assertTrue("${pages.size}", pages.size >= 11)
        pages.forEach { (file, line) -> assertTrue("$file: $line", "index = " in line) }
        assertTrue(File("../app/src/main/java/app/lyrify/ui/QueueScreens.kt").readText().contains("IndexedList("))
    }

    @Test
    fun `Favourites' songs and Books have the strip or the handle too, and a folder of subfolders only goes by them`() {
        val collections = File("../app/src/main/java/app/lyrify/ui/CollectionScreens.kt").readText()
        val favourites = collections.substring(collections.indexOf("internal fun FavouritesPage("), collections.indexOf("if (sorting) ListSortSheet(SongList.FAVOURITES"))
        // Both of its lists of songs: the one page, and the Songs tab among the others.
        assertEquals(2, Regex("""IndexedList\(""").findAll(favourites).count())
        assertTrue(File("../app/src/main/java/app/lyrify/ui/BooksScreen.kt").readText().contains("IndexedList(rememberListIndex(books) { null }, grid, padding)"))
        val folder = collections.substring(collections.indexOf("private fun FolderPage("), collections.indexOf("private fun GenrePage("))
        assertTrue(folder.contains("if (folder.songs.isEmpty()) rememberListIndex(folder.rows) { IndexKey.Name(it.names.first()) }"))
    }

    @Test
    fun `TalkBack hears where the handle is, the same words its bubble shows, as it hears the strip's stop`() {
        val strip = File("src/commonMain/kotlin/app/lyrify/ui/IndexStrip.kt").readText()
        val handle = strip.substring(strip.indexOf("private fun ListHandle("), strip.indexOf("private fun StripBubble("))
        // Changed on purpose (council round 2): worked out where each reads them, never as the thumb is drawn.
        assertTrue(handle.contains("stateDescription = where()"))
        assertTrue(handle.contains("val words = where()"))
        assertTrue(handle.contains("StripBubble(words, null"))
    }

    @Test
    fun `the rows are the list's last items but those after them, so a stop's row is found from the end and back`() {
        // 3 items above the rows (cards and the header), 40 items of rows, 1 after (New playlist).
        assertEquals(3, jumpItem(total = 44, after = 1, size = 40, item = 0))
        assertEquals(42, jumpItem(total = 44, after = 1, size = 40, item = 39))
        assertEquals(0, listItem(first = 3, total = 44, after = 1, size = 40))
        assertEquals(-2, listItem(first = 1, total = 44, after = 1, size = 40))
        // The handle: its place along the list, and back.
        assertEquals(0, handleItem(0f, total = 300, shown = 12))
        assertEquals(288, handleItem(1f, total = 300, shown = 12))
        assertEquals(144, handleItem(0.5f, total = 300, shown = 12))
        assertEquals(0.5f, handleFraction(first = 144, total = 300, shown = 12), 0.001f)
        assertEquals(0f, handleFraction(first = 0, total = 10, shown = 12), 0.001f)
    }

    @Test
    fun `the strip sits at the screen's edge, clear only of the bar with three buttons and of a cutout`() {
        // Back's gesture edge is no longer one of them: the strip sits on it and keeps Back off itself (fx2).
        assertEquals(0, stripEnd(bars = 0, cutout = 0))
        assertEquals(126, stripEnd(bars = 126, cutout = 0))
        assertEquals(90, stripEnd(bars = 0, cutout = 90))
    }
}
