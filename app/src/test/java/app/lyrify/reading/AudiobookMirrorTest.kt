package app.lyrify.reading

import androidx.test.core.app.ApplicationProvider
import app.lyrify.SecureRandom
import app.lyrify.books.BookEntry
import app.lyrify.books.BookPlace
import app.lyrify.books.BookState
import app.lyrify.books.PlaceWrite
import app.lyrify.books.folderBookId
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.SongRef
import app.lyrify.library.VOLUME
import app.lyrify.library.song
import app.lyrify.player.SongState
import app.lyrify.player.followLibrary
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import app.lyrify.stats.LoggedPlay
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneOffset

/** S1's mirror of `books.json`, `song-state.json` and the book log onto the shelf (reader-design-r12a.md 3.1, 9.2, 13.5). Wren's 3-part folder book. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AudiobookMirrorTest {
    private var now = T0
    private val clock = ShelfClock(PHONE, T0, { now })
    private val parts = (1..3).map { song("Audiobooks/Salt Lattice/0$it.mp3", album = "Salt Lattice", durationMs = 600_000, track = it) }
    private val paths = parts.map { it.path }
    private val library = Library.of(parts, Settings())
    private val book = library.books.single()
    private val keys = paths.withIndex().associate { (i, path) -> path to "audio:${i + 1}" }

    @Test
    fun `a bookmark kept on its gone file by a library read stays, one Wren removed while the file is here leaves`() {
        val (one, first) = SongState().withBookmark(SongRef(paths[0]), 60_000, "the storm")!!
        val (marked, second) = one.withBookmark(SongRef(paths[1]), 90_000, "")!!
        val made = mirror(Shelf(), songs = marked)!!.read.shelf
        val notes = made.annotationsOf(made.records.keys)
        assertEquals(listOf("the storm" to 60_000L, "" to 90_000L), notes.sortedBy { spot(it).second }.map { it.note to spot(it).second })
        assertEquals(listOf("audio:1", "audio:2"), notes.map { spot(it).first }.sorted())

        val removed = mirror(made, songs = marked.withoutBookmark(paths[0], first.id))!!.read.shelf
        assertEquals(listOf("audio:2"), removed.annotationsOf(removed.records.keys).map { spot(it).first })

        // TEST CHANGED: lead ruling J40/MK6, book bookmarks are never deleted: a library read keeps part 2's on its gone file.
        val gone = Library.of(parts - parts[1], Settings())
        val refreshed = marked.withoutBookmark(paths[0], first.id).followLibrary(LibraryState.Ready(gone))
        assertEquals(listOf(second.id), refreshed.bookmarksOf(paths[1]).map { it.id })
        val kept = mirror(removed, library = LibraryState.Ready(gone), songs = refreshed, onDisk = paths.toSet() - paths[1])!!.read.shelf
        assertEquals(listOf("audio:2"), kept.annotationsOf(kept.records.keys).map { spot(it).first })
        assertTrue(kept.annotations.values.single { spot(it).first == "audio:2" }.fields.containsKey("bookmarkId"))
        assertEquals(second.id, kept.annotations.values.single { spot(it).first == "audio:2" }.fields.getValue("bookmarkId").jsonPrimitive.long)
    }

    @Test
    fun `Wren's second copy makes a Conflict and her bookmark stays on the record`() {
        val (marked, _) = SongState().withBookmark(SongRef(paths[0]), 60_000, "the storm")!!
        val first = mirror(Shelf(), songs = marked)!!.read
        val id = first.attached.getValue(book.id)
        val copy = (1..3).map { song("Audiobooks/Copies/Salt Lattice/0$it.mp3", album = "Salt Lattice", durationMs = 600_000, track = it) }
        val both = LibraryState.Ready(Library.of(parts + copy, Settings()))
        val twins = keys + copy.withIndex().associate { (i, part) -> part.path to "audio:${i + 1}" }

        val read = mirror(first.shelf, library = both, songs = marked, keys = twins, paths = stored(id), onDisk = (paths + copy.map { it.path }).toSet())!!.read
        assertTrue(read.asks.any { it is Ask.Conflict })
        assertEquals(listOf("the storm"), read.shelf.annotationsOf(listOf(id)).map { it.note })
    }

    @Test
    fun `a retag drops a part's print for one pass and its bookmark stays, then shows with the key back`() {
        val (marked, _) = SongState().withBookmark(SongRef(paths[0]), 60_000, "the storm")!!
        val first = mirror(Shelf(), songs = marked)!!.read
        val id = first.attached.getValue(book.id)

        val retagged = mirror(first.shelf, songs = marked, keys = keys - paths[0], paths = stored(id))!!.read.shelf
        assertEquals(listOf("the storm"), retagged.annotationsOf(listOf(id)).map { it.note })
        now = T0 + 60_000
        val keyed = mirror(retagged, songs = marked, paths = stored(id))!!.read.shelf
        assertEquals(listOf("the storm"), keyed.annotationsOf(listOf(id)).map { it.note })
    }

    @Test
    fun `a bookmark this device marked deleted while song-state still has it comes back`() {
        val (marked, _) = SongState().withBookmark(SongRef(paths[0]), 60_000, "the storm")!!
        val first = mirror(Shelf(), songs = marked)!!.read
        val id = first.attached.getValue(book.id)
        val note = first.shelf.annotations.values.single()
        val wrong = first.shelf.copy(annotations = mapOf(note.id to note.edited("deleted", JsonPrimitive(true), Stamp(T0 + 1, PHONE))))
        assertEquals(emptyList<Annotation>(), wrong.annotationsOf(listOf(id)))

        now = T0 + 60_000
        val back = mirror(wrong, songs = marked, paths = stored(id))!!.read.shelf
        assertEquals(listOf("the storm"), back.annotationsOf(listOf(id)).map { it.note })
        assertTrue(back.annotations.getValue(note.id).stamps.getValue("deleted") > Stamp(T0 + 1, PHONE))
    }

    @Test
    fun `a library that is not Ready changes nothing`() {
        val made = mirror(Shelf())!!.read.shelf
        val placed = BookState().withPlace(book, BookPlace(1, 30_000), T0, library, PlaceWrite.HEARD)
        listOf(LibraryState.Loading, LibraryState.Unreadable).forEach { state ->
            assertNull(mirror(made, library = state, books = placed, onDisk = emptySet()))
        }
    }

    @Test
    fun `an empty Ready library with no part file on disk makes Wren's book not here, a stored path still on disk keeps it here`() {
        val first = mirror(Shelf())!!
        val id = first.read.attached.getValue(book.id)
        assertEquals(setOf(id), first.here)
        assertEquals(listOf(true), first.read.shelf.rowsOf(listOf(id)).map { it.fileHere })

        val empty = LibraryState.Ready(Library.of(emptyList(), Settings()))
        val stored = mapOf((id to "audio:2") to listOf(paths[1]))
        val still = mirror(first.read.shelf, library = empty, paths = stored, onDisk = setOf(paths[1]))!!
        assertEquals(setOf(id), still.here)

        now = T0 + 60_000
        val gone = mirror(first.read.shelf, library = empty, paths = stored, onDisk = emptySet())!!
        assertEquals(emptySet<ShelfId>(), gone.here)
        assertEquals(listOf(false to T0 + 60_000), gone.read.shelf.rowsOf(listOf(id)).map { it.fileHere to it.reportedAt })
        assertEquals(first.read.shelf.records, gone.read.shelf.records)
    }

    @Test
    fun `pre-S1 book-log days become sessions once, through every path the parts had, and later plays each a session`() {
        val day = 24 * 60 * 60 * 1000L
        val moved = "${VOLUME}Old/Salt Lattice/01.mp3"
        val books = BookState(mapOf(book.id to BookEntry(book.id, book.title, parts = listOf(moved) + paths.drop(1))))
        val plays = listOf(
            LoggedPlay(SongRef(moved), T0 - 3 * day, 600_000, counted = true),
            LoggedPlay(SongRef(paths[1]), T0 - 3 * day + 700_000, 300_000, counted = true),
            LoggedPlay(SongRef(paths[2]), T0 - day, 120_000, counted = true),
            LoggedPlay(SongRef(paths[2]), T0 - day + 200_000, 500, counted = false),
            LoggedPlay(SongRef("${VOLUME}Music/Harbour Glass/01.mp3"), T0 - day, 200_000, counted = true),
            LoggedPlay(SongRef(paths[2]), T0 + 1_000, 240_000, counted = true),
        )

        val first = mirror(Shelf(), books = books, plays = plays, since = T0)!!.read.shelf
        val runs = first.sessions.values.sortedBy { it.start }
        // One session a day per part file (S1b r1 P3-1): the old path's and part 2's on the same day.
        assertEquals(listOf(T0 - 3 * day to 600_000L, T0 - 3 * day + 700_000 to 300_000L, T0 - day to 120_000L, T0 + 1_000 to 240_000L), runs.map { it.start to it.activeMs })
        assertEquals(listOf(T0 - 3 * day + 600_000, T0 - 3 * day + 1_000_000, T0 - day + 120_000, T0 + 241_000), runs.map { it.end })
        assertEquals(setOf(PHONE), runs.map { it.device }.toSet())
        assertEquals(1_260_000L, first.readMs(first.records.keys))

        now = T0 + 3_600_000
        assertEquals(first.sessions, mirror(first, books = books, plays = plays, since = T0)!!.read.shelf.sessions)

        val longer = plays.dropLast(1) + LoggedPlay(SongRef(paths[2]), T0 + 1_000, 400_000, counted = true)
        val extended = mirror(first, books = books, plays = longer, since = T0)!!.read.shelf.sessions.values.single { it.start == T0 + 1_000 }
        assertEquals(400_000L to T0 + 401_000, extended.activeMs to extended.end)
        assertEquals(4, mirror(first, books = books, plays = longer, since = T0)!!.read.shelf.sessions.size)
    }

    @Test
    fun `a pre-S1 day is one session whichever record its path's owner is after a merge`() {
        val moved = "${VOLUME}Old/Salt Lattice/01.mp3"
        val plays = listOf(LoggedPlay(SongRef(moved), T0 - 3 * 24 * 3_600_000L, 600_000, counted = true))
        val wrens = ShelfId("0c".repeat(16))
        val auks = ShelfId("0d".repeat(16))

        val first = mirror(Shelf(), plays = plays, paths = mapOf((wrens to "audio:1") to listOf(moved)))!!.read.shelf
        assertEquals(listOf(600_000L), first.sessions.values.map { it.activeMs })
        val after = mirror(first, plays = plays, paths = mapOf((auks to "audio:1") to listOf(moved)))!!.read.shelf
        assertEquals(listOf(600_000L), after.sessions.values.map { it.activeMs })
    }

    @Test
    fun `books_json's place and finished copy onto Wren's record, once each`() {
        val placed = BookState().withPlace(book, BookPlace(1, 30_000), T0, library, PlaceWrite.HEARD)
        val first = mirror(Shelf(), books = placed)!!.read.shelf
        val id = first.records.keys.single()
        assertEquals(Place.Audio("audio:2", 30_000), first.groupPlace(listOf(id))?.place)
        val rows = first.places

        now = T0 + 1_000
        assertEquals(rows, mirror(first, books = placed)!!.read.shelf.places)

        val finished = placed.finished(book, T0 + 5_000, library)
        now = T0 + 5_000
        val done = mirror(first, books = finished)!!.read.shelf
        assertEquals(T0 + 5_000, done.records.getValue(id).finishedAt)
        assertNull(mirror(done, books = finished.withPlace(book, BookPlace(0, 10_000), T0 + 9_000, library, PlaceWrite.HEARD))!!.read.shelf.records.getValue(id).finishedAt)
    }

    @Test
    fun `a finish played after now is copied onto Wren's record at now`() {
        val ahead = BookState().withPlace(book, BookPlace(1, 30_000), T0, library, PlaceWrite.HEARD).finished(book, 4_102_444_800_000L, library)
        now = T0 + 1_000
        assertEquals(T0 + 1_000, mirror(Shelf(), books = ahead)!!.read.shelf.records.values.single().finishedAt)
    }

    @Test
    fun `a disc in Folders to skip played later never holds back the finish copied onto Wren's record`() {
        val discs = (1..2).map { cd -> (1..2).map { song("Audiobooks/Salt Lattice/CD$cd/0$it.mp3", album = "Salt Lattice", durationMs = 600_000, track = it, disc = cd) } }
        val skipping = Library.of(discs.flatten(), Settings(library = LibrarySettings(foldersToSkip = listOf("Audiobooks/Salt Lattice/CD2"))))
        val state = BookState(
            discs.withIndex().associate { (i, files) ->
                folderBookId(files[0].path.substringBeforeLast('/'), "Salt Lattice").let { id -> id to BookEntry(id, "Salt Lattice", parts = files.map { it.path }, lastPlayedAt = T0 + i, finished = i == 0) }
            },
        )
        val cd1 = discs[0].map { it.path }
        val done = mirror(Shelf(), LibraryState.Ready(skipping), state, keys = cd1.withIndex().associate { (i, path) -> path to "audio:${i + 1}" }, onDisk = cd1.toSet())!!.read.shelf
        assertEquals(T0, done.records.values.single().finishedAt)
    }

    @Test
    fun `one pass through the store at 1,000 audiobooks of 20 parts, first and steady, each in under five seconds`() {
        val songs = (1..1000).flatMap { n -> (1..20).map { i -> song("Audiobooks/Book $n/${"%02d".format(i)}.mp3", album = "Book $n", durationMs = 600_000, track = i) } }
        val big = LibraryState.Ready(Library.of(songs, Settings()))
        val keyed = songs.withIndex().associate { (i, part) -> part.path to "audio:$i" }
        val db = ShelfDb(ApplicationProvider.getApplicationContext(), null)
        val store = ShelfStore(db)
        // As ShelfGraph's pass: the mirror inside one store update, then the parts' paths noted.
        val pass = {
            val started = System.nanoTime()
            var read: LibraryRead? = null
            store.update(clock) { shelf -> shelf.mirrored(MirrorInput(big, BookState(), SongState(), keyed, emptyMap(), { true }, emptyMap(), emptyList(), T0, ZoneOffset.UTC), SecureRandom(), clock)!!.read.also { read = it }.shelf }
            store.notePaths(read!!.paths)
            (System.nanoTime() - started) / 1_000_000
        }

        val first = pass()
        now = T0 + 60_000
        val steady = pass()
        println("shelf: one pass at 1,000 audiobooks of 20 parts on the JVM: first $first ms, steady $steady ms")
        assertEquals(1000, store.load()?.records?.size)
        assertTrue("$first ms, $steady ms", first < 5_000 && steady < 5_000)
        db.close()
    }

    private fun mirror(
        shelf: Shelf,
        library: LibraryState = LibraryState.Ready(this.library),
        books: BookState? = BookState(),
        songs: SongState? = SongState(),
        keys: Map<String, String> = this.keys,
        paths: Map<Pair<ShelfId, String>, List<String>> = emptyMap(),
        onDisk: Set<String> = this.paths.toSet(),
        plays: List<LoggedPlay>? = emptyList(),
        since: Long = T0,
    ): Mirrored? = shelf.mirrored(MirrorInput(library, books, songs, keys, paths, onDisk::contains, emptyMap(), plays, since, ZoneOffset.UTC), SecureRandom(), clock)

    /** Each part's last known path as `shelf.db` keeps it for [id] (`parts.paths`), as a pass reads it. */
    private fun stored(id: ShelfId) = keys.entries.associate { (path, key) -> (id to key) to listOf(path) }

    /** A bookmark's part key and ms. */
    private fun spot(note: Annotation): Pair<String, Long> = note.fields.getValue("anchor").jsonObject.getValue("spot").jsonObject.let {
        it.getValue("partKey").jsonPrimitive.content to it.getValue("ms").jsonPrimitive.long
    }

    private companion object {
        const val T0: Long = 1_800_000_000_000L
        val PHONE = ShelfId("a1".repeat(16))
    }
}
