package app.lyrify.player

import app.lyrify.SHARED_SOURCE_ROOTS
import app.lyrify.backup.ImportPlan
import app.lyrify.backup.PlacedQueue
import app.lyrify.backup.RestorePlan
import app.lyrify.books.BookNow
import app.lyrify.books.BookPlace
import app.lyrify.books.BookStart
import app.lyrify.books.BookState
import app.lyrify.books.asBook
import app.lyrify.books.openedAsBook
import app.lyrify.books.playBook
import app.lyrify.books.resumeAsBook
import app.lyrify.books.toBookmark
import app.lyrify.books.toChapter
import app.lyrify.books.toPlace
import app.lyrify.library.Library
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.settings.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.WildcardType
import java.util.jar.JarFile
import kotlin.coroutines.Continuation
import kotlin.random.Random

/**
 * Writing `queues.json` with a library-sized queue in it (FU1). A change encodes only the song lists it made: a skip or a
 * new place none, a change to one queue that queue's. A change that only moves places (a song starting, a skip) is
 * written at once after a calm, then at most every 10 s, the last one always, and at once when asked (a pause, the app
 * going to the background, the service ending); any other change is written at once. The file reads and writes as KJB
 * 3.0.2's did. Made-up names only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class QueueWritesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @After
    fun stop() = scope.cancel()

    private fun song(n: Int) = SongRef("/storage/emulated/0/Music/Big Shelf/%04d Paper Lantern %d.mp3".format(n, n), n.toLong())

    private val library = (1..LIBRARY).map(::song)
    private val songsTab = QueueSource(SourceKind.SONGS, "songs", "")
    private val picked = QueueSource(SourceKind.PICKED, "picked", "")

    // Encoding

    @Test
    fun `a skip or a new place encodes no song list, and a change to one queue only that queue's`() {
        val encoded = mutableListOf<String>()
        val encoder = QueuesJson.Encoder { encoded += it }
        fun write(book: QueueBook) {
            val text = Buffer().also { encoder.write(book, it) }.readByteArray().decodeToString()
            assertEquals(QueuesJson.encode(book), text)
            assertEquals(book.copy(jumps = 0), QueuesJson.decode(text))
        }

        var book = QueueBook().play(library, 0, songsTab, now = 1).book
        val big = book.currentId!!
        book = book.newQueue("Car", library.take(3), picked, now = 2)!!.book
        val small = book.saved.single()
        book = book.toggleShuffle(Random(3))
        write(book)
        // The first write encodes every list: the big queue's songs and its order before Shuffle, the small one's songs.
        assertEquals(mapOf(big to 2, small to 1), encoded.groupingBy { it }.eachCount())

        encoded.clear()
        book = book.at(book.current!!.items[7].uid, now = 3).place(7, 42_000, at = 4)
        write(book)
        assertEquals(emptyList<String>(), encoded)

        book = book.addTo(small, listOf(song(LIBRARY + 1)))!!.book
        write(book)
        assertEquals(listOf(small), encoded)

        encoded.clear()
        book = book.move(big, 0, 5)
        write(book)
        assertEquals(listOf(big), encoded)

        encoded.clear()
        book = book.delete(small)
        write(book)
        assertEquals(emptyList<String>(), encoded)
    }

    @Test
    fun `a file written before reads back through the store, and is written again byte for byte but the list's length, no longer kept`() = runBlocking {
        val book = QueuesJson.decode(OLD_FILE)!!
        assertEquals("Car \"mix\" é", book.current!!.name)
        assertEquals(listOf(3L, 4L, 5L), book.current!!.unshuffled)
        assertEquals(1 to 30_000L, book.queue("q1")!!.let { it.index to it.positionMs })
        assertEquals(OLD_FILE.replace("\"listSize\":2,", ""), QueuesJson.encode(book))

        val file = File(folder.root, "queues.json").apply { writeText(OLD_FILE) }
        val store = queuesStore(file, folder.root, scope, clock = { 7 }) {}
        assertEquals(book, store.data.first())
        val placed = book.place(1, 5_000, at = 300)
        store.updateData { placed }
        assertEquals(QueuesJson.encode(placed), file.readText())
        assertEquals(placed, QueuesJson.decode(file.readText()))
    }

    // When the book is written

    /**
     * `queues.json` in memory, written as the store writes it (one [QueuesJson.Encoder] for the file): [writes] counts the
     * writes, [encoded] the queues whose lists were encoded. Places are kept too, read back as [QueueFiles] reads them.
     */
    private class Files : QueueStorage {
        var text: String? = null
        var place: PlaybackPlace? = null
        var writes = 0
        val encoded = mutableListOf<String>()
        private val encoder = QueuesJson.Encoder { encoded += it }

        val book: QueueBook get() = text?.let { QueuesJson.decode(it) } ?: QueueBook()

        override suspend fun load(): Pair<QueueBook, Repeat> = withPlace(book, place) to (place?.repeat ?: Repeat.OFF)

        override suspend fun saveBook(book: QueueBook): Boolean {
            writes++
            text = Buffer().also { encoder.write(book, it) }.readByteArray().decodeToString()
            return true
        }

        override suspend fun savePlace(place: PlaybackPlace) {
            this.place = place
        }
    }

    /** A queue of the whole library playing, written; then a long calm. Returns its songs' uids. */
    private fun TestScope.playing(core: PlayerCore): List<Long> {
        runCurrent()
        core.switch { it.play(library, 0, songsTab, currentTime) }
        runCurrent()
        advanceTimeBy(60_000)
        return core.book.value.current!!.items.map { it.uid }
    }

    /** The player went on to song [uid] by itself, as the service tells the core (its place file left out here). */
    private fun TestScope.started(core: PlayerCore, uid: Long) {
        core.change { it.at(uid, currentTime) }
        runCurrent()
    }

    @Test
    fun `skips in a row are written at once, then at most every 10 s, the last one always, and encode no list`() = runTest {
        val files = Files()
        val core = PlayerCore(files, backgroundScope, wall = { currentTime })
        val uids = playing(core)
        assertEquals(1, files.writes)
        files.encoded.clear()

        started(core, uids[1])
        assertEquals(2, files.writes)
        for (uid in uids.subList(2, 6)) {
            advanceTimeBy(500)
            started(core, uid)
        }
        assertEquals(2, files.writes)
        assertEquals(1, files.book.current!!.index)

        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(3, files.writes)
        assertEquals(5, files.book.current!!.index)
        assertEquals(emptyList<String>(), files.encoded)
    }

    @Test
    fun `a change to the queues themselves is written at once, even right after a skip, and encodes that queue's songs only`() = runTest {
        val files = Files()
        val core = PlayerCore(files, backgroundScope, wall = { currentTime })
        runCurrent()
        val kept = core.edit { book -> book.newQueue("Car", library.take(3), picked, currentTime)!!.book.let { it to it.saved.single() } }!!
        val uids = playing(core)
        started(core, uids[1])
        advanceTimeBy(1_000)
        started(core, uids[2])
        val writes = files.writes
        files.encoded.clear()

        core.change { it.addTo(kept, listOf(song(LIBRARY + 1)))!!.book }
        runCurrent()
        assertEquals(writes + 1, files.writes)
        assertEquals(core.book.value.copy(jumps = 0), files.book)
        assertEquals(listOf(kept), files.encoded)
    }

    @Test
    fun `a pause, the app going to the background or the service ending writes what waits at once, and KJB killed then opens there`() = runTest {
        val files = Files()
        val core = PlayerCore(files, backgroundScope, wall = { currentTime })
        val uids = playing(core)
        started(core, uids[1])
        advanceTimeBy(1_000)
        started(core, uids[2])
        assertEquals(1, files.book.current!!.index)

        core.flush()
        runCurrent()
        assertEquals(2, files.book.current!!.index)

        // Killed now: a player built again over the same files opens on that song.
        val again = PlayerCore(files, backgroundScope, wall = { currentTime })
        runCurrent()
        assertEquals(uids[2], again.book.value.current!!.current!!.uid)
    }

    // The copy guard (u3 fix 3, camp-timeline/copy-guard-design.md): while this phone hosts a Camp, its copy of the Camp
    // queue is written by the Camp's follower only (PlayerCore.campWrite).

    @Test
    fun `while this phone hosts a Camp no queue edit but the Camp's follower changes its copy of the Camp queue, and every edit is classified`() = runTest {
        val camp = QueueSource(SourceKind.CAMP, "camp-1", "Wren")
        val core = PlayerCore(Files(), backgroundScope, wall = { currentTime }, copy = { it.from(camp) })
        runCurrent()
        val own = core.edit { book -> book.newQueue("Old songs", library.take(4), songsTab, currentTime)!!.book.let { it to it.saved.single() } }!!
        core.campWrite { it.play(library.subList(10, 12), 0, camp, currentTime) }
        runCurrent()
        // Hosting: the copy plays (the song playing and one next); away: the host's own music plays, the copy waits.
        val hosted = core.book.value
        val copy = hosted.currentId!!
        val (playing, next) = hosted.current!!.items
        core.campWrite { it.resume(own, currentTime) }
        val away = core.book.value
        val songs = library.subList(20, 22)
        val orchard = song("Download/Quiet Orchard.m4b", durationMs = 900_000)
        val shelf = Library.of(listOf(orchard), Settings())
        val book = shelf.bookOf(orchard.path)!!

        fun from(start: QueueBook) = core.campWrite { Switched(start, toRecent = false) }
        // Refused: the book as it was, the next uid too, the door's answer false or null.
        fun refused(answer: Any?) = assertTrue("answered $answer", answer == false || answer == null)
        val refuse: (QueueBook, () -> Any?) -> Unit = { start, call ->
            from(start)
            refused(call())
            assertEquals(start, core.book.value)
        }
        // Allowed: done, the copy's songs as they were.
        val allow: (QueueBook, () -> Any?) -> Unit = { start, call ->
            from(start)
            call()
            assertNotEquals(start, core.book.value)
            assertEquals(start.queue(copy)!!.items, core.book.value.queue(copy)?.items ?: start.queue(copy)!!.items)
        }
        // Nothing to do here: an "Opened file" queue is not playing.
        val stays: (QueueBook, () -> Any?) -> Unit = { start, call ->
            from(start)
            call()
            assertEquals(start, core.book.value)
        }
        // Undo of a Delete, Clear all, Delete selected or Keep selected that took the copy (not playing): all of it comes back.
        val undo: (QueueBook, List<String>) -> Unit = { start, ids ->
            from(start)
            val cleared = core.edit { b -> b.deletedAll(ids)?.let { it.book to it } }!!
            assertEquals(ids.toSet(), cleared.gone.map { it.queue.id }.toSet())
            assertTrue("Undo refused", core.change { it.undeleteAll(cleared) })
            assertEquals(start, core.book.value)
        }
        // Away on its own music with a queue Car kept, and another list playing: the copy and Old songs are in Recent.
        val car = away.newQueue("Car", songs, songsTab, currentTime)!!.book
        val third = car.play(library.subList(30, 32), 0, songsTab, currentTime).book
        val follower: (QueueBook, (QueueBook) -> QueueBook) -> Unit = { start, write ->
            refuse(start) { core.change(write) }
            core.campWrite { Switched(write(it), toRecent = false) }
            assertNotEquals(start, core.book.value)
        }
        val classified = mapOf<String, () -> Unit>(
            "QueueBook.play(List, int, QueueSource, long)" to { allow(hosted) { core.switch { it.play(songs, 0, songsTab, currentTime) } } },
            "QueueBook.playAlong(SongRef, long, QueueSource, long)" to { allow(hosted) { core.switch { it.playAlong(songs[0], 0, QueueSource(SourceKind.HUDDLE, "friend:f-auk", "Auk"), currentTime) } } },
            "QueueBook.shuffle(List, QueueSource, Random, long)" to { allow(hosted) { core.switch { it.shuffle(songs, songsTab, Random(7), currentTime) } } },
            "QueueBook.keepMood(SongRef, QueueSource, long)" to { allow(hosted) { core.switch { it.keepMood(songs[0], songsTab, currentTime) } } },
            "QueueBook.newQueue(String, List, QueueSource, long)" to { allow(hosted) { core.switch { it.newQueue("Car", songs, songsTab, currentTime) } } },
            "BookPlaybackShared.playBook(QueueBook, BookStart, long)" to { allow(hosted) { core.switch { it.playBook(BookStart(book, BookPlace()), currentTime) } } },
            "BookPlaybackShared.toChapter(QueueBook, BookNow, int, Library, long)" to { allow(hosted) { core.switch { it.toChapter(BookNow(book, 0, emptyList(), 0, 0), 0, null, currentTime) } } },
            "BookPlaybackShared.toPlace(QueueBook, BookStart, Library, long)" to { allow(hosted) { core.switch { it.toPlace(BookStart(book, BookPlace()), shelf, currentTime) } } },
            "BookPlaybackShared.asBook(QueueBook, Switched, Library, BookState, long)" to { allow(hosted) { core.switch { it.asBook(it.play(songs, 0, songsTab, currentTime), null, BookState(), currentTime) } } },
            "BookPlaybackShared.openedAsBook(QueueBook, Library, BookState, Function1, long)" to { stays(hosted) { core.switch { it.openedAsBook(shelf, BookState(), { null }, currentTime) } } },
            "BookPlaybackShared.toBookmark(QueueBook, String, long, Library, long)" to { allow(hosted) { core.switch { it.toBookmark(orchard.path, 30_000, shelf, currentTime) } } },
            "QueueBook.jump(String, int, long)" to { refuse(hosted) { core.switch { it.jump(copy, 1, currentTime) } } },
            "QueueBook.playFromStart(String, long)" to { refuse(hosted) { core.switch { it.playFromStart(copy, currentTime) } } },
            "PlaybackExtrasShared.toSpot(QueueBook, SongRef, long, QueueSource, long)" to { refuse(hosted) { core.switch { it.toSpot(next.song, 30_000, picked, currentTime) } } },
            "QueueBook.resume(String, long)" to { refuse(away) { core.switch { it.resume(copy, currentTime) } } },
            "BookPlaybackShared.resumeAsBook(QueueBook, String, Library, BookState, Function1, long)" to { refuse(away) { core.switch { it.resumeAsBook(copy, null, BookState(), { null }, currentTime) } } },
            "QueueBook.playNext(List, QueueSource, long)" to { refuse(hosted) { core.edit { b -> b.playNext(songs, picked, currentTime)?.let { it.book to it } } } },
            "QueueBook.addTo(String, List)" to { refuse(hosted) { core.edit { b -> b.addTo(copy, songs)?.let { it.book to it } } } },
            "QueueBook.addToCurrent(List, QueueSource, long)" to { refuse(hosted) { core.edit { b -> b.addToCurrent(songs, picked, currentTime)?.let { it.book to it } } } },
            "QueueBook.remove(String, long)" to { refuse(hosted) { core.edit { b -> b.remove(copy, next.uid)?.let { it.book to it } } } },
            "QueueBook.move(String, int, int)" to { refuse(hosted) { core.change { it.move(copy, 1, 0) } } },
            "QueueBook.putBack(String, QueueItem, int, List)" to { refuse(hosted) { core.change { it.putBack(copy, QueueItem(999, songs[0]), 1) } } },
            "QueueBook.restore(String, List)" to { refuse(hosted) { core.change { it.restore(copy, listOf(playing)) } } },
            "QueueBook.removeUids(String, Collection)" to { refuse(hosted) { core.change { it.removeUids(copy, listOf(next.uid)) } } },
            "QueueBook.toggleShuffle(Random, String)" to { refuse(hosted) { core.change { it.toggleShuffle(Random(7)) } } },
            "QueueBook.cycleShuffle(Random, String)" to { refuse(hosted) { core.change { it.cycleShuffle(Random(7)) } } },
            "QueueBook.plainShuffle()" to { refuse(hosted.toggleShuffle(Random(7)).cycleShuffle(Random(7))) { core.change { it.plainShuffle() } } },
            "QueueBook.suggest(String, List, Suggested)" to { refuse(hosted) { core.change { it.suggest(copy, listOf(next.uid to songs[0]), Suggested.AUTOPLAY) } } },
            "QueueBook.unsuggest(String, Suggested, boolean)" to { refuse(hosted.suggest(copy, listOf(next.uid to songs[0]), Suggested.AUTOPLAY)) { core.change { it.unsuggest(copy, Suggested.AUTOPLAY) } } },
            "QueueBook.moodOn(String)" to { refuse(hosted) { core.change { it.moodOn() } } },
            "QueueBook.moodOff()" to { refuse(hosted.moodOn()) { core.change { it.moodOff() } } },
            "QueueBook.moodAhead(String, List, int)" to { refuse(hosted) { core.change { it.moodAhead(copy, songs, 1) } } },
            "QueueBook.forget(Set)" to { refuse(hosted) { core.change { it.forget(setOf(next.song.path)) } } },
            "QueueBook.refresh(Function1)" to { refuse(hosted) { core.change { b -> b.refresh { ref -> if (ref == next.song) songs[1] else ref } } } },
            "LyrifyPlayerKt.controllerMove(QueueBook, List, int, int, int)" to { refuse(hosted) { core.change { controllerMove(it, listOf(playing.uid, next.uid), 1, 2, 0) } } },
            "QueueBook.undelete(Deleted)" to {
                from(away)
                val gone = core.edit { b -> b.deleted(copy)?.let { it.book to it } }!!
                assertTrue("Undo refused", core.change { it.undelete(gone) })
                assertEquals(away, core.book.value)
                // Back with the songs it had, not playing; playing it is still the Camp's.
                assertFalse(core.switch { it.resume(copy, currentTime) })
                assertEquals(away, core.book.value)
            },
            "QueueBook.undeleteAll(Cleared)" to {
                undo(third, listOf(copy, own))
                undo(third, third.keepOnly(car.saved.toSet() - own))
            },
            "QueueBook.campNext(String, SongRef, Function1)" to { follower(hosted) { it.campNext(copy, songs[0]) { false }!! } },
            "QueueBook.adopt(QueueSource, long)" to { follower(away) { it.adopt(camp, currentTime)!!.book } },
            // A host's own plays on with the Camp's songs only once the Camp is over.
            "QueueBook.campEnd(List, Set, QueueSource, long)" to { refuse(hosted) { core.edit { b -> b.campEnd(songs, emptySet(), picked, currentTime) to Unit } } },
            "QueueBook.campLeft(List, QueueSource, long, Set)" to { follower(away) { it.campLeft(songs, camp, currentTime) } },
            // Queues read late (PlayerCore.readLater, its one caller) come in beside what this run made. A kept copy of the Camp queue: QueueStoreTest.
            "QueueBook.over(QueueBook, long)" to { allow(hosted) { assertTrue(core.change { it.over(QueueBook().play(songs, 0, songsTab, currentTime).book, currentTime) }) } },
            // The player's place in the copy, as it plays: a song's own end, Next and Previous ([at]), a seek ([place]).
            "QueueBook.at(long, long)" to { allow(hosted) { assertTrue(core.change { it.at(next.uid, currentTime) }) } },
            "QueueBook.place(int, long, Long)" to { allow(hosted) { assertTrue(core.change { it.place(1, 30_000) }) } },
            "QueueStoreShared.withPlace(QueueBook, PlaybackPlace)" to { allow(hosted) { assertTrue(core.change { withPlace(it, PlaybackPlace(copy, next.uid, 30_000, at = currentTime + 1)) }) } },
            // Local list care (host-edit-paths.md C8): a name, a pin, Saved, a delete once it is not playing.
            "QueueBook.rename(String, String)" to { allow(hosted) { core.change { it.rename(copy, "Wren's night") } } },
            "QueueBook.pin(String)" to { allow(away) { core.change { it.pin(copy) } } },
            "QueueBook.unpin(String)" to { allow(away.pin(copy)) { core.change { it.unpin(copy) } } },
            "QueueBook.keep(String)" to { allow(away) { core.change { it.keep(copy) } } },
            "QueueBook.delete(String)" to { allow(away) { core.change { it.delete(copy) } } },
            "QueueBook.deleted(String)" to { allow(away) { core.edit { b -> b.deleted(copy)?.let { it.book to it } } } },
            // A read for the player's screen and its controller, not a write.
            "PlayerConnectionShared.playerUi(QueueBook, Repeat, PlaybackPlace, Transport, Library, long, Map)" to {},
            "QueueBook.deletedAll(Collection)" to { allow(away) { core.edit { b -> b.deletedAll(listOf(copy))?.let { it.book to it } } } },
            // A restore of a backup without this Camp's copy, and an import's queues put in and taken back.
            "RestorePlan.Companion.mergeQueues(QueueBook, QueueBook)" to { allow(hosted) { core.change { RestorePlan.mergeQueues(it, QueueBook().play(songs, 0, songsTab, currentTime).book) } } },
            "ImportPlan.Companion.mergeQueues(QueueBook, List, long)" to { allow(hosted) { core.change { ImportPlan.mergeQueues(it, listOf(PlacedQueue("Car", songs, 0, 0)), currentTime).first } } },
            "ImportPlan.Companion.unqueue(QueueBook, Map)" to { allow(hosted) { core.change { b -> ImportPlan.unqueue(b, mapOf(own to b.queue(own)!!.items.take(1).map { it.uid })) } } },
        )
        // Every function, public or internal, that makes a new book of queues: QueueBook's own, and every one of the app's
        // classes and objects (a file's top level, a companion) that takes a book, suspend ones too, whatever it returns it
        // in (Switched, a Pair), but not a change to make later (a QueueChange goes through the guard) nor a data class's
        // copy. Each is named with its parameter types, so a new overload is a new row. QueueBook and PlayerCore are
        // :shared's, QueueFiles and the rest mostly :app's: both outputs are read.
        val paths = listOf(QueueBook::class.java, QueueFiles::class.java).map { File(it.protectionDomain.codeSource.location.toURI()) }.distinct().flatMap { root ->
            if (root.isDirectory) root.walkTopDown().map { it.relativeTo(root).invariantSeparatorsPath }.toList() else JarFile(root).use { jar -> jar.entries().toList().map { it.name } }
        }
        val classes = paths.filter { it.startsWith("app/lyrify/") && it.endsWith(".class") && !Regex("\\$(\\d|.*lambda)").containsMatchIn(it) }
            .map { Class.forName(it.removeSuffix(".class").replace('/', '.'), false, QueueBook::class.java.classLoader) }
        fun Type.makes(): Boolean = this == QueueBook::class.java || (this as? Class<*>)?.declaredFields?.any { it.type == QueueBook::class.java } == true ||
            (this is ParameterizedType && !Function::class.java.isAssignableFrom(rawType as Class<*>) && actualTypeArguments.any { it.makes() }) || (this is WildcardType && lowerBounds.any { it.makes() })
        val found = classes.flatMap { file ->
            file.declaredMethods.filter { method ->
                !Modifier.isPrivate(method.modifiers) && !method.isSynthetic && !method.name.endsWith("\$default") &&
                    // A data class's own copy only (it has component1); any other copy is classified.
                    !(method.name == "copy" && file.declaredMethods.any { it.name == "component1" }) &&
                    (method.genericReturnType.makes() || method.genericParameterTypes.lastOrNull()?.let { it is ParameterizedType && it.rawType == Continuation::class.java && it.makes() } == true) &&
                    (file == QueueBook::class.java || QueueBook::class.java in method.parameterTypes)
            }.map { method -> "${file.name.substringAfterLast('.').replace('$', '.')}.${method.name.substringBefore('$')}(${method.parameterTypes.joinToString { it.simpleName }})" }
        }.toSet()
        assertEquals("classify each new one in this test (refused, allowed, or the follower's): ${(found - classified.keys).sorted()}; gone: ${(classified.keys - found).sorted()}", found.sorted(), classified.keys.sorted())
        val wrong = classified.mapNotNull { (name, check) -> runCatching(check).exceptionOrNull()?.let { "$name: ${it.message}" } }
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test
    fun `while this phone hosts a Camp a restore or an import that would change its copy of the Camp queue is not stored`() = runTest {
        val camp = QueueSource(SourceKind.CAMP, "camp-1", "Wren")
        val files = Files()
        val core = PlayerCore(files, backgroundScope, wall = { currentTime }, copy = { it.from(camp) })
        runCurrent()
        core.campWrite { it.play(library.take(2), 0, camp, currentTime) }
        runCurrent()
        val hosted = core.book.value
        assertFalse(core.changeNow(tries = 1) { QueueBook().play(library.subList(5, 8), 0, songsTab, currentTime).book })
        assertEquals(hosted, core.book.value)
        // A backup that holds an older copy of this Camp: the restore would add it under a new id, a second copy.
        val backup = QueueBook().play(library.subList(40, 43), 0, camp, currentTime).book.let { it.play(library.subList(5, 8), 0, songsTab, currentTime).book }
        assertFalse("a second copy restored", core.changeNow(tries = 1) { RestorePlan.mergeQueues(it, backup) })
        assertEquals(hosted, core.book.value)
        // A restore of a backup without this Camp's copy, and an import's queues put in and taken back, go in.
        assertTrue(core.changeNow(tries = 1) { RestorePlan.mergeQueues(it, QueueBook().play(library.subList(5, 8), 0, songsTab, currentTime).book) })
        var made = emptyMap<String, List<Long>>()
        assertTrue(core.changeNow(tries = 1) { book -> ImportPlan.mergeQueues(book, listOf(PlacedQueue("Car", library.subList(50, 53), 0, 0)), currentTime).also { made = it.second }.first })
        assertTrue(core.book.value.queues.any { it.name == "Car" })
        assertTrue(core.changeNow(tries = 1) { ImportPlan.unqueue(it, made) })
        assertTrue(core.book.value.queues.none { it.name == "Car" })
        assertEquals(hosted.current, core.book.value.current)
        // Away on its own music: the copy not playing is not made again with other songs.
        core.campWrite { it.play(library.subList(10, 12), 0, songsTab, currentTime) }
        runCurrent()
        val away = core.book.value
        val copy = away.queues.single { it.from(camp) }
        // Its delete, the rest of that change, goes in.
        assertFalse("the copy made again", core.change { it.delete(copy.id).let { b -> b.copy(queues = b.queues + copy.copy(id = "q9", items = library.subList(40, 42).mapIndexed { i, song -> QueueItem(b.nextUid + i, song) }), nextUid = b.nextUid + 2) } })
        assertEquals(away.delete(copy.id).copy(nextUid = away.nextUid + 2), core.book.value)
        // Not hosting: the same restore goes in.
        assertTrue(PlayerCore(files, backgroundScope, wall = { currentTime }).let { other -> runCurrent(); other.changeNow(tries = 1) { QueueBook().play(library.subList(5, 8), 0, songsTab, currentTime).book } })
    }

    @Test
    fun `a write refused while this phone hosts a Camp keeps the player's place for the next one`() = runTest {
        val camp = QueueSource(SourceKind.CAMP, "camp-1", "Wren")
        val core = PlayerCore(Files(), backgroundScope, wall = { currentTime }, copy = { it.from(camp) })
        runCurrent()
        core.campWrite { it.play(library.take(2), 0, camp, currentTime) }
        runCurrent()
        val copy = core.book.value.current!!
        core.savePlace(copy.items[0].uid, 42_000)
        assertFalse(core.switch { it.jump(copy.id, 1, currentTime) })
        assertNull(core.edit { b -> b.addTo(copy.id, library.subList(5, 6))?.let { it.book to it } })
        assertEquals(42_000L, core.place.value?.positionMs)
        // A change refused in part puts in the rest, the place with it.
        assertFalse(core.change { it.move(copy.id, 1, 0) })
        assertEquals(42_000L, core.book.value.current!!.positionMs)
    }

    @Test
    fun `a change that would also make a second copy of the Camp queue applies all but that copy`() = runTest {
        val camp = QueueSource(SourceKind.CAMP, "camp-1", "Wren")
        val core = PlayerCore(Files(), backgroundScope, wall = { currentTime }, copy = { it.from(camp) })
        runCurrent()
        val own = core.edit { book -> book.newQueue("Old songs", library.take(4), songsTab, currentTime)!!.book.let { it to it.saved.single() } }!!
        core.campWrite { it.play(library.subList(10, 12), 0, camp, currentTime) }
        runCurrent()
        val copy = core.book.value.current!!
        assertFalse(core.change { b -> b.rename(own, "Car").let { it.copy(queues = it.queues + copy.copy(id = "q9", items = library.subList(40, 42).mapIndexed { i, song -> QueueItem(it.nextUid + i, song) }), nextUid = it.nextUid + 2) } })
        assertEquals("Car", core.book.value.queue(own)!!.name)
        assertNull(core.book.value.queue("q9"))
        assertEquals(copy, core.book.value.current)
    }

    @Test
    fun `only a Camp's follower writes this phone's copy of its Camp queue past the guard`() {
        // Every source set the app is built from (debug's tools too), not the tests, and :shared's code.
        val src = File("src")
        val writers = (src.walkTopDown().onEnter { it.parentFile != src || it.name !in setOf("test", "androidTest") } +
            SHARED_SOURCE_ROOTS.asSequence().flatMap { File(it).walkTopDown() })
            .filter { it.extension == "kt" && Regex("\\bcampWrite\\b") in it.readText() }.map { it.relativeTo(src).invariantSeparatorsPath }.toSet()
        // Its door, and the follower's hands on each phone: Android's CampHands, the iPhone's SlotFollow and SlotCamp.
        val shared = "../../shared/src/commonMain/kotlin/app/lyrify/player"
        assertEquals(setOf("main/java/app/lyrify/player/CampPart.kt", "$shared/PlayerGraph.kt", "$shared/SlotCamp.kt", "$shared/SlotFollow.kt"), writers)
    }

    private companion object {
        const val LIBRARY: Int = 3_000

        /** `queues.json` as KJB 3.0.2 wrote it: a recent album queue, and a named, shuffled queue playing with a Play next song waiting. */
        const val OLD_FILE: String =
            """{"schemaVersion":1,"current":"q2","recent":["q1"],"saved":[],"nextId":3,"nextUid":6,"queues":[""" +
                """{"id":"q1","source":{"kind":"ALBUM","key":"album:harbour glass","name":"Harbour Glass"},"index":1,"positionMs":30000,"updatedAt":100,"startedAt":90,"listSize":2,""" +
                """"items":[{"uid":1,"path":"/storage/emulated/0/Music/Harbour Glass/01 Tin Kite.mp3","mediaStoreId":11,"sourceIndex":0},""" +
                """{"uid":2,"path":"/storage/emulated/0/Music/Harbour Glass/02 Salt Bell.mp3","sourceIndex":1}]},""" +
                """{"id":"q2","source":{"kind":"PICKED","key":"picked","name":""},"name":"Car \"mix\" é","index":0,"positionMs":0,"updatedAt":200,"startedAt":150,"unshuffled":[3,4,5],""" +
                """"items":[{"uid":4,"path":"/storage/emulated/0/Music/Rips/Paper Lantern.flac","sourceIndex":1},""" +
                """{"uid":3,"path":"/storage/emulated/0/Music/Rips/Low Water.flac","sourceIndex":0},""" +
                """{"uid":5,"path":"/storage/emulated/0/Music/Rips/Night Ferry.flac","playNext":true}]}]}"""
    }
}
