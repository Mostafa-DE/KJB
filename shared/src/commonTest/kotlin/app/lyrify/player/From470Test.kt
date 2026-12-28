package app.lyrify.player

import app.lyrify.books.BookEntry
import app.lyrify.books.BookMarks
import app.lyrify.books.BookPlace
import app.lyrify.books.BookState
import app.lyrify.books.BookStore
import app.lyrify.books.Chapter
import app.lyrify.books.OkioBookFiles
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.syncFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** An iPhone as KJB 4.7.0 left it: its files as text, and the books, queues and places it had. Made-up names only. */
internal object Phone470 {
    // Written on 2026-12-27 by 1955de6ad's own BookStore and PlayerCore over OkioBookFiles and OkioQueueFiles, its clock at the times below.
    private const val BOOKS = """{"schemaVersion":1,"books":[{"id":"kjb-docs:/Audiobooks/Lantern Keeper.m4b","title":"Lantern Keeper","author":"Wren","parts":["kjb-docs:/Audiobooks/Lantern Keeper.m4b"],"partIndex":0,"positionMs":0,"lastPlayedAt":1798000001000,"finished":true,"chapters":[{"startMs":0,"endMs":400000,"title":"The Quay"},{"startMs":400000,"endMs":900000}],"chaptersStamp":"2:4000000:1797000000000"},{"id":"kjb-docs:/Audiobooks/Quiet Orchard.m4b","title":"Quiet Orchard","author":"Wren","parts":["kjb-docs:/Audiobooks/Quiet Orchard.m4b"],"partIndex":0,"positionMs":0,"lastPlayedAt":1798000002000,"finished":false},{"id":"kjb-docs:/Audiobooks/Night Ferry\u0000Night Ferry","title":"Night Ferry","author":"Wren","parts":["kjb-docs:/Audiobooks/Night Ferry/long-48000-0.wav","kjb-docs:/Audiobooks/Night Ferry/long-48000-1.wav","kjb-docs:/Audiobooks/Night Ferry/long-48000-2.wav"],"partIndex":1,"positionMs":4000,"partPath":"kjb-docs:/Audiobooks/Night Ferry/long-48000-1.wav","speed":{"speed":1.5,"keepPitch":true,"semitones":0},"lastPlayedAt":1798000008000,"finished":false}],"marks":{"songs":["kjb-docs:/Stories/Tide Tables.mp3"],"folders":[],"notSongs":[],"notFolders":["Podcasts"]}}"""
    private const val QUEUES = """{"schemaVersion":1,"current":"q2","recent":[],"saved":["q1"],"pinned":["q1"],"nextId":3,"nextUid":7,"queues":[{"id":"q1","source":{"kind":"ALBUM","key":"album:harbour","name":"Harbour Glass"},"name":"Sunday chores","index":1,"positionMs":61000,"updatedAt":1798000005000,"startedAt":1798000003000,"items":[{"uid":1,"path":"kjb-docs:/Music/Harbour Glass/01.flac","sourceIndex":0},{"uid":2,"path":"kjb-docs:/Music/Harbour Glass/02.flac","sourceIndex":1}]},{"id":"q2","source":{"kind":"BOOK","key":"kjb-docs:/Audiobooks/Night Ferry\u0000Night Ferry","name":"Night Ferry"},"index":1,"positionMs":0,"updatedAt":1798000006000,"startedAt":1798000005000,"items":[{"uid":3,"path":"kjb-docs:/Audiobooks/Night Ferry/long-48000-0.wav","sourceIndex":0},{"uid":4,"path":"kjb-docs:/Audiobooks/Night Ferry/long-48000-1.wav","sourceIndex":1},{"uid":5,"path":"kjb-docs:/Audiobooks/Night Ferry/long-48000-2.wav","sourceIndex":2},{"uid":6,"path":"kjb-docs:/Music/long-48000-3.wav"}]}]}"""
    private const val PLAYBACK = """{"queueId":"q2","uid":4,"positionMs":4000,"repeat":"ALL","at":1798000008000}"""

    private fun kept(path: String, title: String, album: String, track: Int? = null, durationMs: Long = 200_000) =
        song(path, title, artist = "Wren", album = album, track = track, durationMs = durationMs, addedAt = 1_797_000_000_000).copy(ref = SongRef("kjb-docs:/$path"))

    /** Night Ferry's three parts, two books of one file, an album's two songs and a song by itself. */
    val songs = List(3) { kept("Audiobooks/Night Ferry/long-48000-$it.wav", "Part ${it + 1}", "Night Ferry", it + 1) } +
        listOf("Lantern Keeper", "Quiet Orchard").map { kept("Audiobooks/$it.m4b", it, it, durationMs = 900_000) } +
        List(2) { kept("Music/Harbour Glass/0${it + 1}.flac", "Harbour $it", "Harbour Glass", it + 1, durationMs = 180_000) } +
        kept("Music/long-48000-3.wav", "Tide Bell", "Tides")

    private fun entry(id: String, title: String, vararg parts: String) = BookEntry(id, title, "Wren", parts.map { "kjb-docs:/Audiobooks/$it" })

    val books = BookState(
        listOf(
            entry("kjb-docs:/Audiobooks/Lantern Keeper.m4b", "Lantern Keeper", "Lantern Keeper.m4b").copy(
                lastPlayedAt = 1_798_000_001_000,
                finished = true,
                chapters = listOf(Chapter(0, 400_000, "The Quay"), Chapter(400_000, 900_000, null)),
                chaptersStamp = "2:4000000:1797000000000",
            ),
            entry("kjb-docs:/Audiobooks/Quiet Orchard.m4b", "Quiet Orchard", "Quiet Orchard.m4b").copy(lastPlayedAt = 1_798_000_002_000),
            entry("kjb-docs:/Audiobooks/Night Ferry\u0000Night Ferry", "Night Ferry", "Night Ferry/long-48000-0.wav", "Night Ferry/long-48000-1.wav", "Night Ferry/long-48000-2.wav").copy(
                place = BookPlace(1, 4_000),
                partPath = "kjb-docs:/Audiobooks/Night Ferry/long-48000-1.wav",
                speed = Speed(1.5f),
                lastPlayedAt = 1_798_000_008_000,
            ),
        ).associateBy { it.id },
        BookMarks(songs = setOf("kjb-docs:/Stories/Tide Tables.mp3"), notFolders = setOf("Podcasts")),
    )

    /** Night Ferry's queue with a song added after it, in its second part, over a kept queue that was left in its second song. */
    val queues = QueueBook(
        queues = listOf(
            Queue(
                "q1",
                QueueSource(SourceKind.ALBUM, "album:harbour", "Harbour Glass"),
                listOf(QueueItem(1, songs[5].ref, sourceIndex = 0), QueueItem(2, songs[6].ref, sourceIndex = 1)),
                index = 1,
                positionMs = 61_000,
                name = "Sunday chores",
                updatedAt = 1_798_000_005_000,
                startedAt = 1_798_000_003_000,
            ),
            Queue(
                "q2",
                QueueSource(SourceKind.BOOK, "kjb-docs:/Audiobooks/Night Ferry\u0000Night Ferry", "Night Ferry"),
                songs.take(3).mapIndexed { at, part -> QueueItem(3L + at, part.ref, sourceIndex = at) } + QueueItem(6, songs[7].ref),
                index = 1,
                positionMs = 4_000,
                updatedAt = 1_798_000_008_000,
                startedAt = 1_798_000_005_000,
            ),
        ),
        currentId = "q2",
        saved = listOf("q1"),
        pinned = listOf("q1"),
        nextId = 3,
        nextUid = 7,
    )
    val repeat = Repeat.ALL

    /** The files put where the iPhone keeps them in [folder]. */
    fun into(folder: Path) {
        FileSystem.SYSTEM.createDirectories(folder / "datastore")
        for ((path, text) in listOf(folder / "datastore" / "books.json" to BOOKS, folder / "queues.json" to QUEUES, folder / "playback.json" to PLAYBACK)) {
            FileSystem.SYSTEM.write(path) { writeUtf8(text) }
        }
    }
}

/** This KJB's stores on [Phone470]'s files; through the iPhone's own graph: PlayerGraphIosTest. */
class From470Test {
    private val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-from-470-${Random.nextLong().toULong()}"
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val log = MutableStateFlow(emptyList<String>())

    @AfterTest
    fun close() {
        scope.cancel()
        FileSystem.SYSTEM.deleteRecursively(folder)
    }

    @Test
    fun `the books and queues and places 4_7_0 left on an iPhone read the same`() = runBlocking {
        Phone470.into(folder)
        val said: (String) -> Unit = { line -> log.update { it + line } }
        val books = BookStore(OkioBookFiles(FileSystem.SYSTEM, folder / "datastore" / "books.json", folder, scope, { 0 }, ::syncFile, said), scope, said)
        val core = PlayerCore(OkioQueueFiles(FileSystem.SYSTEM, folder / "queues.json", folder / "playback.json", folder, scope, Dispatchers.Default, { 0 }, ::syncFile, said), scope, { 0 }, log = said)
        books.ready.first { it }
        core.ready.first { it }
        assertEquals(Phone470.books, books.state.value)
        assertEquals(Phone470.queues, core.book.value)
        assertEquals(Phone470.repeat, core.repeat.value)
        assertEquals(emptyList(), log.value)
    }
}
