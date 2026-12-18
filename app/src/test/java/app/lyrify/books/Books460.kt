package app.lyrify.books

import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.VOLUME
import app.lyrify.library.song
import app.lyrify.settings.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * A phone's books as KJB 4.6.0 kept them in `books.json`, before disc folders, numbered m4b parts, a part with no album
 * tag and untagged files side by side grouped as they do now, with one book moved since; and how each reads now. For the
 * books.json and the backup upgrade tests. Made-up names only.
 */
object Books460 {
    private const val T: Long = 1_800_000_000_000L

    val road: List<Song> = (1..2).flatMap { disc -> (1..2).map { song("Audiobooks/Lantern Road/CD$disc/0$it.mp3", album = "Lantern Road", track = it, disc = disc, durationMs = 1_800_000) } }
    val steps: List<Song> = (1..2).map { song("Audiobooks/Harbour Steps/Disc $it/01.mp3", album = "Harbour Steps", track = 1, disc = it, durationMs = 1_800_000) }
    val archive: List<Song> = (1..2).map { song("Audiobooks/The Salt Archive/Part $it.m4b", album = "The Salt Archive", durationMs = 7_200_000) }
    val orchard: Song = song("Audiobooks/Quiet Orchard.mp3", durationMs = 36_000_000)
    val tales: Song = song("Audiobooks/Tin Roof Tales.mp3", durationMs = 30_000_000)
    val night: List<Song> = listOf("Low Tide", "High Water").map { song("Audiobooks/Night Shelf/$it.mp3", durationMs = 20_000_000) }
    val folder: List<Song> = (1..2).map { song("Audiobooks/Folder Book/0$it.mp3", album = "Folder Book", durationMs = 600_000) } +
        song("Audiobooks/Folder Book/03.mp3", durationMs = 600_000)
    val keeper: Song = song("Audiobooks/Lantern Keeper.m4b", title = "Lantern Keeper", artist = "Ada Quill", durationMs = 36_000_000)
    private val talk = song("Music/Talks/Harbour Talk.mp3", durationMs = 2_400_000)
    private val scratch = song("Audiobooks/Scratch/Noise.mp3", durationMs = 60_000)

    /** The phone now: Lantern Keeper moved from Download to Audiobooks since 4.6.0 kept it. */
    val library: List<Song> = road + steps + archive + listOf(orchard, tales) + night + folder + listOf(keeper, talk, scratch)

    /** The phone when 4.6.0 kept its books, as its backup knows the songs. */
    val then: List<Song> = library - keeper + song("Download/Lantern Keeper.m4b", title = "Lantern Keeper", artist = "Ada Quill", durationMs = 36_000_000)

    /** An entry whose file is gone, and one with no parts: no book maps to them. */
    val gone: String = "${VOLUME}Audiobooks/Gone Book.m4b"

    /** As 4.6.0's BooksJson.encode wrote it (books/BookStore.kt at v4.6.0): one entry per book as grouped then. */
    val json: String = """
        {"schemaVersion":1,"books":[
        {"id":"${VOLUME}Audiobooks/Lantern Road/CD1\u0000Lantern Road","title":"Lantern Road","author":"Kit Calloway","parts":["${road[0].path}","${road[1].path}"],"partIndex":0,"positionMs":0,"speed":{"speed":1.25,"keepPitch":true,"semitones":0},"lastPlayedAt":${T + 10},"finished":true},
        {"id":"${VOLUME}Audiobooks/Lantern Road/CD2\u0000Lantern Road","title":"Lantern Road","author":"Kit Calloway","parts":["${road[2].path}","${road[3].path}"],"partIndex":1,"positionMs":420000,"partPath":"${road[3].path}","speed":{"speed":1.5,"keepPitch":true,"semitones":0},"lastPlayedAt":${T + 20},"finished":false},
        {"id":"${VOLUME}Audiobooks/Harbour Steps/Disc 1\u0000Harbour Steps","title":"Harbour Steps","author":"Kit Calloway","parts":["${steps[0].path}"],"partIndex":0,"positionMs":0,"lastPlayedAt":${T + 11},"finished":true},
        {"id":"${VOLUME}Audiobooks/Harbour Steps/Disc 2\u0000Harbour Steps","title":"Harbour Steps","author":"Kit Calloway","parts":["${steps[1].path}"],"partIndex":0,"positionMs":0,"lastPlayedAt":${T + 12},"finished":true},
        {"id":"${archive[0].path}","title":"Part 1","author":"Kit Calloway","parts":["${archive[0].path}"],"partIndex":0,"positionMs":0,"lastPlayedAt":${T + 30},"finished":true},
        {"id":"${archive[1].path}","title":"Part 2","author":"Kit Calloway","parts":["${archive[1].path}"],"partIndex":0,"positionMs":3600000,"partPath":"${archive[1].path}","speed":{"speed":1.75,"keepPitch":true,"semitones":0},"lastPlayedAt":${T + 31},"finished":false},
        {"id":"${VOLUME}Audiobooks\u0000","title":"Audiobooks","author":"Kit Calloway","parts":["${orchard.path}","${tales.path}"],"partIndex":1,"positionMs":900000,"partPath":"${tales.path}","speed":{"speed":1.25,"keepPitch":true,"semitones":0},"lastPlayedAt":${T + 40},"finished":false},
        {"id":"${VOLUME}Audiobooks/Night Shelf\u0000","title":"Night Shelf","author":"Kit Calloway","parts":["${night[0].path}","${night[1].path}"],"partIndex":0,"positionMs":0,"speed":{"speed":2.0,"keepPitch":true,"semitones":0},"lastPlayedAt":${T + 41},"finished":true},
        {"id":"${VOLUME}Audiobooks/Folder Book\u0000Folder Book","title":"Folder Book","author":"Kit Calloway","parts":["${folder[0].path}","${folder[1].path}"],"partIndex":1,"positionMs":30000,"partPath":"${folder[1].path}","speed":{"speed":1.1,"keepPitch":true,"semitones":0},"lastPlayedAt":${T + 50},"finished":false},
        {"id":"${VOLUME}Audiobooks/Folder Book\u0000","title":"03","author":"Kit Calloway","parts":["${folder[2].path}"],"partIndex":0,"positionMs":50000,"partPath":"${folder[2].path}","speed":{"speed":1.3,"keepPitch":true,"semitones":0},"lastPlayedAt":${T + 51},"finished":false},
        {"id":"${VOLUME}Download/Lantern Keeper.m4b","title":"Lantern Keeper","author":"Ada Quill","parts":["${VOLUME}Download/Lantern Keeper.m4b"],"partIndex":0,"positionMs":7800000,"partPath":"${VOLUME}Download/Lantern Keeper.m4b","speed":{"speed":1.5,"keepPitch":true,"semitones":0},"lastPlayedAt":${T + 60},"finished":false},
        {"id":"$gone","title":"Gone Book","parts":["$gone"],"partIndex":0,"positionMs":1000,"partPath":"$gone","lastPlayedAt":${T + 5},"finished":false},
        {"id":"odd","title":"Odd","parts":[],"partIndex":0,"positionMs":0,"finished":false}
        ],"marks":{"songs":["${talk.path}"],"folders":[],"notSongs":[],"notFolders":["Audiobooks/Scratch"]}}
    """.trimIndent()

    /** [read] (4.6.0's books, read or restored) settled in today's library: every place, speed, finished and mark. */
    fun assertKept(read: BookState) {
        val now = Library.of(library, Settings(), read.marks)
        val state = read.settled(now)
        val books = now.books
        fun book(song: Song) = books.single { song in it.parts }

        // Disc folders, merged: the place of the disc played last in the whole book, its speed; one disc not finished.
        val lantern = book(road[0])
        assertEquals(road, lantern.parts)
        assertEquals(BookPlace(3, 420_000), state.placeOf(lantern, now))
        assertEquals(1.5f, state.speedOf(lantern, now).speed)
        assertEquals(false, state.entryOf(lantern, now)?.finished)
        assertEquals(true, state.entryOf(book(steps[0]), now)?.finished)
        // Council r3 (Opus nit 3): finished, at the start of its first part, as any finished book.
        assertEquals(BookPlace(), state.placeOf(book(steps[0]), now))

        // Numbered m4b parts, merged.
        assertEquals(archive, book(archive[0]).parts)
        assertEquals(BookPlace(1, 3_600_000), state.placeOf(book(archive[0]), now))
        assertEquals(1.75f, state.speedOf(book(archive[0]), now).speed)
        assertEquals(false, state.entryOf(book(archive[0]), now)?.finished)

        // The untagged "Audiobooks" book, split: the file it was in keeps the place, the other starts fresh, both at its speed,
        // both played (council r6, J22: a reset keeps lastPlayedAt).
        assertEquals(BookPlace(0, 900_000), state.placeOf(book(tales), now))
        assertTrue(bookStatus(book(tales), state, now) is BookStatus.Listening)
        // TEST CHANGED: S1, E14: the kept file is in the other half and nothing here is left after it, so rule B clause 3, the end of its file, display only.
        assertEquals(BookPlace(0, orchard.durationMs), state.placeOf(book(orchard), now))
        assertTrue(bookStatus(book(orchard), state, now) is BookStatus.Listening)
        assertEquals(listOf(1.25f, 1.25f), listOf(tales, orchard).map { state.speedOf(book(it), now).speed })
        // Untagged files in a book's own folder: one book, as 4.6.0 had it.
        assertEquals(night.reversed(), book(night[0]).parts)
        assertEquals(true, state.entryOf(book(night[0]), now)?.finished)
        assertEquals(2f, state.speedOf(book(night[0]), now).speed)

        // The part with no album tag joins its book, played last: its place and speed.
        assertEquals(folder, book(folder[0]).parts)
        assertEquals(BookPlace(2, 50_000), state.placeOf(book(folder[0]), now))
        assertEquals(1.3f, state.speedOf(book(folder[0]), now).speed)

        // Moved since: found by its title, author and file names.
        assertEquals(BookPlace(0, 7_800_000), state.placeOf(book(keeper), now))
        assertEquals(1.5f, state.speedOf(book(keeper), now).speed)

        // The marks: Mark as book on a song, Not a book on a folder.
        assertTrue(books.any { talk in it.parts })
        assertFalse(books.any { scratch in it.parts })
    }
}
