package app.lyrify.player

import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.settings.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Every queue keeps its place (its song, and the position in it to the millisecond of the test's clock) and its songs
 * while another one plays: left for a song tapped in any list, edited while away, through several switches, with its
 * Shuffle and the app's Repeat, and across closing and reopening KJB. Run through [PlayerCore], the real [QueueBridge]
 * and a made-up player that moves on with the test's clock, wired as PlaybackService wires them. Made-up names only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class QueuePlaceTest {
    private val library: List<Song> = (1..12).map { song("Music/Night Ferry/${it.toString().padStart(2, '0')} Low Water $it.mp3", album = "Night Ferry", track = it, durationMs = 300_000) }
    private val songs = library.map { it.ref }
    private val songsTab = QueueSource(SourceKind.SONGS, "songs", "")
    private val album = QueueSource(SourceKind.ALBUM, "album:night ferry", "Night Ferry")
    private val search = QueueSource(SourceKind.SEARCH, "search:water", "water")
    private val picked = QueueSource(SourceKind.PICKED, "picked:1", "")

    /** `queues.json` and `playback.json` in memory, kept across a restart and read back as [QueueFiles] reads them. */
    internal class Files : QueueStorage {
        var book = QueueBook()
        var place: PlaybackPlace? = null

        override suspend fun load(): Pair<QueueBook, Repeat> = withPlace(book, place) to (place?.repeat ?: Repeat.OFF)

        override suspend fun saveBook(book: QueueBook): Boolean {
            this.book = book
            return true
        }

        override suspend fun savePlace(place: PlaybackPlace) {
            this.place = place
        }
    }

    /**
     * A made-up player: the songs it holds by uid, the current one, and a position that moves on with [clock] while it
     * plays. Like ExoPlayer, it goes on with the next song from its start when its current one is removed; each song it
     * starts is told to the core and its place saved, as PlaybackService's Follower does.
     */
    private class FakePlayer(private val core: PlayerCore, private val clock: () -> Long) : PlayerPort {
        override var loaded: List<Long> = emptyList()
            private set
        override var index: Int = -1
            private set
        val playing = MutableStateFlow(false)
        private var heldMs = 0L
        private var since = 0L

        override val positionMs: Long get() = heldMs + if (playing.value) clock() - since else 0

        /** Where it is, as the service hands it to the core ([PlayerCore.follow]). */
        val at: PlayerAt? get() = loaded.getOrNull(index)?.let { PlayerAt(it, positionMs) }

        override fun load(items: List<Projected>, index: Int, positionMs: Long) {
            val before = loaded.getOrNull(this.index)
            loaded = items.map { it.uid }
            go(index, positionMs, before)
        }

        override fun apply(edit: Edit) {
            val before = loaded.getOrNull(index)
            val list = loaded.toMutableList()
            when (edit) {
                is Edit.Remove -> list.subList(edit.at, edit.at + edit.count).clear()
                is Edit.Insert -> list.addAll(edit.at, edit.items.map { it.uid })
                is Edit.Move -> list.add(edit.to, list.removeAt(edit.from))
                is Edit.Replace -> list[edit.at] = edit.item.uid
                is Edit.Refresh -> Unit
            }
            loaded = list
            if (before != null && before in list) index = list.indexOf(before) else go(index.coerceAtMost(list.lastIndex), 0, before)
        }

        override fun seek(index: Int, positionMs: Long) = go(index, positionMs, loaded.getOrNull(this.index))

        fun play() {
            hold()
            playing.value = true
        }

        fun pause() {
            hold()
            playing.value = false
        }

        private fun hold() {
            heldMs = positionMs
            since = clock()
        }

        private fun go(index: Int, positionMs: Long, before: Long?) {
            this.index = index
            heldMs = positionMs
            since = clock()
            val uid = loaded.getOrNull(index) ?: return
            if (uid != before) {
                core.change { it.at(uid, core.now()) }
                core.savePlace(uid, this.positionMs)
            }
        }
    }

    /**
     * KJB running over [files]: the queues ([core]) and the playback service with its [player], until [close] (the
     * service's last word, then the process ends) or [kill] (the process ends with no last word). The user's actions are
     * the ones the screens send, each followed by the service applying the change.
     */
    private inner class Kjb(private val test: TestScope, files: Files) {
        private val life = CoroutineScope(test.backgroundScope.coroutineContext + Job(test.backgroundScope.coroutineContext[Job]))
        val core = PlayerCore(files, life, wall = { test.currentTime })
        val player = FakePlayer(core, clock = { test.currentTime })
        private val bridge = QueueBridge(player, stop = { player.pause() })

        /** The songs on the phone. */
        val phone = MutableStateFlow(library)
        private val find: (SongRef) -> Song? = { ref -> phone.value.firstOrNull { it.path == ref.path } }

        init {
            core.follow { player.at }
            life.launch {
                core.ready.first { it }
                combine(core.book, phone) { book, _ -> book }.collect { bridge.sync(it, find) }
            }
            life.launch { savePlaces(player.playing) { player.at?.let { core.savePlace(it.uid, it.positionMs) } } }
            test.runCurrent()
        }

        val book: QueueBook get() = core.book.value

        /** The path of the song the player holds now. */
        val song: String? get() = book.current?.items?.firstOrNull { it.uid == player.at?.uid }?.song?.path

        /** A tap on [list]`[at]` in a list from [source] (the Songs tab, an album, Search). */
        fun tap(list: List<SongRef>, at: Int, source: QueueSource) = act { core.switch { it.play(list, at, source, core.now()) } }

        fun resume(id: String) = act { core.switch { it.resume(id, core.now()) } }

        /** A tap on the song at [index] of queue [id]'s page. */
        fun jump(id: String, index: Int) = act { core.switch { it.jump(id, index, core.now()) } }

        /** "New queue" in Add to: a saved queue named [name], waiting. */
        fun newQueue(name: String, list: List<SongRef>): String =
            core.edit { book -> book.newQueue(name, list, picked, core.now())?.let { it.book to it.book.saved.first() } }!!.also { test.runCurrent() }

        /** The phone moved the songs at [paths] to its trash, after its dialog's OK (dupes/SongTrash.kt). */
        fun trash(paths: Set<String>) {
            core.trashed(paths)
            test.runCurrent()
        }

        fun listen(ms: Long) {
            test.advanceTimeBy(ms)
            test.runCurrent()
        }

        fun pause() {
            player.pause()
            test.runCurrent()
        }

        fun close() {
            player.at?.let { core.savePlaceNow(it.uid, it.positionMs) }
            core.follow(null)
            kill()
        }

        fun kill() {
            life.cancel()
            test.runCurrent()
        }

        private fun act(change: () -> Unit) {
            change()
            player.play()
            test.runCurrent()
        }
    }

    /** Queue [id] has the songs [items] (uids and paths, in order), the song [index] current, [positionMs] in. */
    private fun assertPlace(book: QueueBook, id: String, items: List<QueueItem>, index: Int, positionMs: Long) {
        val queue = book.queue(id)!!
        assertEquals(items.map { it.uid to it.song.path }, queue.items.map { it.uid to it.song.path })
        assertEquals(index, queue.index)
        assertEquals(positionMs, queue.positionMs)
    }

    /** The player holds queue [id] at the song with [uid], [positionMs] in, and the book has that queue playing there. */
    private fun assertPlaying(kjb: Kjb, id: String, uid: Long, positionMs: Long) {
        assertEquals(id, kjb.book.currentId)
        assertEquals(projection(kjb.book.current) { ref -> library.firstOrNull { it.path == ref.path } }.map { it.uid }, kjb.player.loaded)
        assertEquals(PlayerAt(uid, positionMs), kjb.player.at)
        assertEquals(uid, kjb.book.current!!.current!!.uid)
        assertTrue(kjb.player.playing.value)
    }

    @Test
    fun `a tap Shuffle or Resume notes the user's move to the song it plays taken once as that song starts`() = runTest {
        val core = PlayerCore(Files(), backgroundScope, wall = { currentTime })
        runCurrent()
        fun playing(): Long = core.book.value.current!!.current!!.uid

        core.switch { it.play(songs, 3, album, currentTime) }
        val tapped = playing()
        assertEquals(Move.PICK, core.takeMove(tapped))
        // Taken once: the same song starting again later (a lap of Repeat one) is no move.
        assertEquals(null, core.takeMove(tapped))

        core.switch(Move.START) { it.shuffle(songs, songsTab, Random(7), currentTime) }
        val first = playing()
        // Another song starting first: the move is let go, never taken for a later start of its song.
        assertEquals(null, core.takeMove(first + 1_000))
        assertEquals(null, core.takeMove(first))

        core.switch(Move.START) { it.resume(it.recent.first(), currentTime) }
        assertEquals(Move.START, core.takeMove(playing()))

        // The last move noted is the one that counts.
        core.moved(41, Move.NEXT)
        core.moved(42, Move.BACK)
        assertEquals(null, core.takeMove(41))
        core.moved(42, Move.BACK)
        assertEquals(Move.BACK, core.takeMove(42))
    }

    @Test
    fun aSongTheUserPicksIsTheChosenOneTillAnotherPlays() = runTest {
        val core = PlayerCore(Files(), backgroundScope, wall = { currentTime })
        runCurrent()
        fun playing(): Long = core.book.value.current!!.current!!.uid
        assertEquals(null, core.chosen)

        core.switch { it.play(songs, 3, album, currentTime) }
        val tapped = playing()
        // At once, before the player has started it; and through its laps with Repeat one.
        assertEquals(tapped, core.chosen)
        repeat(2) { core.takeMove(tapped) }
        assertEquals(tapped, core.chosen)
        // The next song by itself, or by Next.
        core.takeMove(tapped + 1)
        assertEquals(null, core.chosen)
        core.switch { it.play(songs, 3, album, currentTime) }
        core.moved(playing() + 1, Move.NEXT)
        assertEquals(null, core.chosen)
        // Shuffle and Resume choose a list, not a song.
        core.switch(Move.START) { it.shuffle(songs, songsTab, Random(7), currentTime) }
        assertEquals(null, core.chosen)
    }

    @Test
    fun eachLibraryReadGivesMovedSongsTheirNewPathAndTakesSongsGoneOutOfTheSavedQueues() = runTest {
        val core = PlayerCore(Files(), backgroundScope, wall = { currentTime })
        val read = MutableStateFlow<LibraryState>(LibraryState.Loading)
        backgroundScope.launch { core.followLibrary(read) { null } }
        runCurrent()
        val kept = (1L..3L).map { song("Music/Night Ferry/Low Water $it.mp3", id = it) }
        core.edit { book -> book.newQueue("Car", kept.map { it.ref }, picked, currentTime)!!.book to Unit }
        val moved = song("Music/Archive/Low Water 1.mp3", id = 1)
        read.value = LibraryState.Ready(Library.of(listOf(moved, kept[2]), Settings()))
        core.book.first { it.queues.single().items.first().song.path == moved.path }
        assertEquals(listOf(moved.path, kept[2].path), core.book.value.queues.single().items.map { it.song.path })
        // A library that could not be read takes nothing away.
        read.value = LibraryState.Unreadable
        runCurrent()
        // Read again: were the unreadable one taken as empty, no song would be left to move.
        val again = song("Music/Archive/Low Water 3.mp3", id = 3)
        read.value = LibraryState.Ready(Library.of(listOf(moved, again), Settings()))
        core.book.first { book -> book.queues.single().items.let { it.size < 2 || it.last().song.path == again.path } }
        assertEquals(listOf(moved.path, again.path), core.book.value.queues.single().items.map { it.song.path })
    }

    @Test
    fun aFriendsSongIsAskedOfItsCardAndStaysAsItIsInTheQueuePlaying() = runTest {
        val core = PlayerCore(Files(), backgroundScope, wall = { currentTime })
        val read = MutableStateFlow<LibraryState>(LibraryState.Loading)
        val (here, gone, kept) = listOf("here", "gone", "kept").map { SongRef("kjbfile://$it") }
        val saved = song("KJB/Rook - Paper Lantern.mp3", id = 9)
        backgroundScope.launch { core.followLibrary(read) { card -> if (card == kept) SongRef(saved.path) else card.takeIf { it != gone } } }
        runCurrent()
        core.switch { it.play(listOf(kept, gone), 0, picked, currentTime) }
        core.edit { book -> book.newQueue("Car", listOf(here, gone, kept), picked, currentTime)!!.book to Unit }
        read.value = LibraryState.Ready(Library.of(listOf(saved), Settings()))
        val book = core.book.first { book -> book.queues.any { queue -> queue.items.any { it.song.path == saved.path } } }
        assertEquals(listOf(here.path, saved.path), book.queue(book.saved.single())!!.items.map { it.song.path })
        assertEquals(listOf(kept, gone), book.current!!.items.map { it.song })
    }

    @Test
    fun `the move is noted before the queue changes so a player that starts the song at once still finds it`() = runTest {
        val core = PlayerCore(Files(), backgroundScope, wall = { currentTime })
        runCurrent()
        // The service follows the book on the main thread, immediate: the engine can start the new song inside the very
        // change (Crossfade's swap, the player's own listeners), before switch returns.
        val taken = mutableListOf<Move?>()
        backgroundScope.launch(Dispatchers.Unconfined) {
            core.book.drop(1).collect { book -> book.current?.current?.let { taken += core.takeMove(it.uid) } }
        }

        core.switch { it.play(songs, 3, album, currentTime) }
        core.switch(Move.START) { it.shuffle(songs, songsTab, Random(7), currentTime) }

        assertEquals(listOf<Move?>(Move.PICK, Move.START), taken)
    }

    @Test
    fun `a queue started before the queues are read is stored as it lands`() = runTest {
        val files = Files()
        val read = CompletableDeferred<Unit>()
        val slow = object : QueueStorage by files {
            override suspend fun load(): Pair<QueueBook, Repeat> {
                read.await()
                return files.load()
            }
        }
        val core = PlayerCore(slow, backgroundScope, wall = { currentTime })
        core.switch { it.play(songs, 3, album, currentTime) }
        runCurrent()
        assertFalse(core.ready.value)
        assertEquals(QueueBook(), core.book.value)
        read.complete(Unit)
        runCurrent()
        assertEquals(songs[3], core.book.value.current?.current?.song)
        assertEquals(core.book.value, files.book, "not stored")
    }

    @Test
    fun `a saved queue left for a song tapped in any list keeps its song and position to the millisecond and Resume goes on from there`() = runTest {
        val kjb = Kjb(this, Files())
        val trip = kjb.newQueue("Road trip", listOf(songs[1], songs[4], songs[6], songs[9]))
        kjb.resume(trip)
        kjb.jump(trip, 2)
        kjb.listen(83_456)
        val items = kjb.book.queue(trip)!!.items

        for ((at, source) in listOf(7 to songsTab, 3 to album, 0 to search)) {
            kjb.tap(songs, at, source)
            // The tapped song plays straight away, from its start, in a new queue.
            assertNotEquals(trip, kjb.book.currentId)
            assertEquals(songs[at].path, kjb.song)
            assertEquals(0L, kjb.player.positionMs)
            assertTrue(kjb.player.playing.value)
            kjb.listen(20_000)
            assertPlace(kjb.book, trip, items, 2, 83_456)
            assertTrue(trip in kjb.book.saved)
            assertFalse(trip in kjb.book.recent)
        }

        kjb.resume(trip)
        assertPlaying(kjb, trip, items[2].uid, 83_456)
    }

    @Test
    fun `a saved queue that came from the Songs tab is left not jumped inside by a tap in the Songs tab`() = runTest {
        val kjb = Kjb(this, Files())
        kjb.tap(songs, 0, songsTab)
        kjb.listen(5_000)
        val kept = kjb.book.currentId!!
        kjb.tap(songs, 2, album)
        kjb.core.change { it.keep(kept) }
        kjb.resume(kept)
        kjb.listen(40_000)
        val items = kjb.book.queue(kept)!!.items

        kjb.tap(songs, 7, songsTab)
        assertNotEquals(kept, kjb.book.currentId)
        assertEquals(songs[7].path, kjb.song)
        assertPlace(kjb.book, kept, items, 0, 45_000)
        // The header's Play of the Songs tab is a tap on its first song: the saved queue stays where it was too.
        kjb.listen(30_000)
        kjb.resume(kept)
        kjb.listen(1_000)
        kjb.tap(songs, 0, songsTab)
        assertNotEquals(kept, kjb.book.currentId)
        assertPlace(kjb.book, kept, items, 0, 46_000)

        kjb.resume(kept)
        assertPlaying(kjb, kept, items[0].uid, 46_000)
    }

    @Test
    fun `through several switches each saved queue keeps its own place A then a song then B then a song then Resume A`() = runTest {
        val kjb = Kjb(this, Files())
        val a = kjb.newQueue("Road trip", listOf(songs[0], songs[2], songs[4], songs[6]))
        val b = kjb.newQueue("Sunday chores", listOf(songs[1], songs[3], songs[5], songs[7]))
        val aItems = kjb.book.queue(a)!!.items
        val bItems = kjb.book.queue(b)!!.items

        kjb.resume(a)
        kjb.jump(a, 1)
        kjb.listen(30_250)
        kjb.tap(songs, 9, songsTab)
        kjb.listen(15_000)
        kjb.resume(b)
        kjb.listen(12_345)
        kjb.tap(songs.take(6), 5, search)
        kjb.listen(8_000)
        assertPlace(kjb.book, a, aItems, 1, 30_250)
        assertPlace(kjb.book, b, bItems, 0, 12_345)

        kjb.resume(a)
        assertPlaying(kjb, a, aItems[1].uid, 30_250)
        kjb.listen(1_000)
        kjb.resume(b)
        assertPlaying(kjb, b, bItems[0].uid, 12_345)
        kjb.resume(a)
        assertPlaying(kjb, a, aItems[1].uid, 31_250)
    }

    @Test
    fun `closing and reopening KJB keeps the place of the queue playing and of every queue left`() = runTest {
        val files = Files()
        var kjb = Kjb(this, files)
        val trip = kjb.newQueue("Road trip", songs.take(6))
        kjb.resume(trip)
        kjb.jump(trip, 3)
        kjb.listen(61_789)
        val items = kjb.book.queue(trip)!!.items
        kjb.tap(songs, 5, songsTab)
        kjb.listen(12_000)
        kjb.pause()
        kjb.listen(30_000)
        val tapped = kjb.book.currentId!!
        val tappedUid = kjb.player.at!!.uid
        kjb.close()

        kjb = Kjb(this, files)
        assertEquals(tapped, kjb.book.currentId)
        assertEquals(PlayerAt(tappedUid, 12_000), kjb.player.at)
        assertPlace(kjb.book, trip, items, 3, 61_789)
        kjb.resume(trip)
        assertPlaying(kjb, trip, items[3].uid, 61_789)

        // Paused, then the process ends with no last word: the pause wrote the place.
        kjb.listen(4_321)
        kjb.pause()
        kjb.kill()
        kjb = Kjb(this, files)
        assertEquals(trip, kjb.book.currentId)
        assertEquals(PlayerAt(items[3].uid, 66_110), kjb.player.at)
        assertPlace(kjb.book, trip, items, 3, 66_110)
    }

    @Test
    fun `Resume brings back the queue's Shuffle with its order and its place and Repeat as it was`() = runTest {
        val kjb = Kjb(this, Files())
        val trip = kjb.newQueue("Road trip", songs.take(8))
        kjb.resume(trip)
        kjb.core.change { it.toggleShuffle(Random(7)) }
        kjb.core.setRepeat(Repeat.ONE)
        runCurrent()
        kjb.jump(trip, 3)
        kjb.listen(47_500)
        val shuffled = kjb.book.queue(trip)!!
        assertTrue(shuffled.shuffled)

        kjb.tap(songs, 0, songsTab)
        assertFalse(kjb.book.current!!.shuffled)
        kjb.listen(10_000)
        kjb.resume(trip)

        assertTrue(kjb.book.current!!.shuffled)
        assertEquals(shuffled.unshuffled, kjb.book.current!!.unshuffled)
        assertPlaying(kjb, trip, shuffled.items[3].uid, 47_500)
        assertEquals(shuffled.items.map { it.uid }, kjb.player.loaded)
        assertEquals(Repeat.ONE, kjb.core.repeat.value)
    }

    @Test
    fun `edits keep a queue's place while it plays and while another one does and it never holds a song twice`() = runTest {
        val kjb = Kjb(this, Files())
        val trip = kjb.newQueue("Road trip", songs.take(6))
        kjb.resume(trip)
        kjb.jump(trip, 2)
        kjb.listen(20_000)
        val current = kjb.book.current!!.items[2].uid
        // While it plays: a song added at the end, one moved before the song playing; the song plays on.
        kjb.core.edit { book -> book.addTo(trip, listOf(songs[8]))?.let { it.book to it } }
        kjb.core.change { it.move(trip, 5, 0) }
        runCurrent()
        kjb.listen(13_000)
        assertPlaying(kjb, trip, current, 33_000)

        kjb.tap(songs, 9, songsTab)
        val tapped = kjb.book.currentId!!
        val added = kjb.core.edit { book -> book.addTo(trip, listOf(songs[2], songs[10]))?.let { it.book to it } }!!
        assertEquals(1, added.added)
        assertEquals(1, added.already)
        val first = kjb.book.queue(trip)!!.items.first().uid
        kjb.core.edit { book -> book.remove(trip, first)?.let { it.book to it } }
        kjb.core.change { it.move(trip, 0, 3) }
        runCurrent()
        val queue = kjb.book.queue(trip)!!
        assertEquals(queue.items.map { it.song.path }.distinct(), queue.items.map { it.song.path })
        assertTrue(songs[10].path in queue.items.map { it.song.path })
        assertEquals(current, queue.current!!.uid)
        assertEquals(33_000L, queue.positionMs)
        // The queue playing was not touched.
        assertEquals(tapped, kjb.book.currentId)
        assertEquals(songs[9].path, kjb.song)

        kjb.resume(trip)
        assertPlaying(kjb, trip, current, 33_000)
    }

    @Test
    fun `songs gone from the phone while they play leave the player paused at their place last saved once they are back`() = runTest {
        val kjb = Kjb(this, Files())
        // Not read yet: a first read that ends late would take the place the player is at then.
        val read = MutableStateFlow<LibraryState>(LibraryState.Loading)
        backgroundScope.launch { kjb.core.followLibrary(read) { null } }
        kjb.tap(songs, 3, songsTab)
        kjb.listen(12_000)
        val uid = kjb.player.at!!.uid
        kjb.phone.value = emptyList()
        runCurrent()
        assertEquals(emptyList(), kjb.player.loaded)
        read.value = LibraryState.Ready(Library.of(emptyList(), Settings()))
        // The queues' songs are looked up on threads of their own: a wait in real time, with an end.
        withContext(Dispatchers.Default) { withTimeoutOrNull(30_000) { kjb.core.book.first { it.current!!.positionMs == PLACE_EVERY_MS } } }
        assertEquals(PLACE_EVERY_MS, kjb.book.current!!.positionMs, "the queue's place once the library is without its songs")
        kjb.phone.value = library
        runCurrent()
        assertEquals(PlayerAt(uid, PLACE_EVERY_MS), kjb.player.at)
        assertFalse(kjb.player.playing.value)
    }

    @Test
    fun `a song moved to the trash while it plays gives way to the next one and the last one stops the player at the queue's first song`() = runTest {
        val kjb = Kjb(this, Files())
        kjb.tap(songs.take(4), 1, songsTab)
        kjb.listen(30_000)

        kjb.trash(setOf(songs[1].path, songs[2].path))
        // The next song left plays at once, from its start.
        assertEquals(songs[3].path, kjb.song)
        assertEquals(0L, kjb.player.positionMs)
        assertTrue(kjb.player.playing.value)
        assertEquals(listOf(songs[0].path, songs[3].path), kjb.book.current!!.items.map { it.song.path })
        assertEquals(kjb.book.current!!.items.map { it.uid }, kjb.player.loaded)

        kjb.listen(10_000)
        kjb.trash(setOf(songs[3].path))
        // No song after it: the player stops, at the queue's first song.
        assertEquals(songs[0].path, kjb.song)
        assertEquals(0L, kjb.player.positionMs)
        assertFalse(kjb.player.playing.value)
        assertEquals(0, kjb.book.current!!.index)
        assertEquals(listOf(kjb.book.current!!.items.single().uid), kjb.player.loaded)
    }
}
