package app.lyrify.ui

import app.lyrify.books.BookPlace
import app.lyrify.books.BookState
import app.lyrify.books.BookStorage
import app.lyrify.books.BookStore
import app.lyrify.books.bookSource
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampView
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistStore
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.PlaybackPlace
import app.lyrify.player.PlayerCore
import app.lyrify.player.PlayerExtras
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.QueueStorage
import app.lyrify.player.Repeat
import app.lyrify.player.ShuffleStep
import app.lyrify.player.SongState
import app.lyrify.player.SongStateStorage
import app.lyrify.player.SongsTabSource
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import app.lyrify.player.Transport
import app.lyrify.settings.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the lists, the player and the queue pages ask of KJB's own player, on both phones, over a made-up player. */
@OptIn(ExperimentalCoroutinesApi::class)
class OwnPlayerPortTest {
    private fun song(path: String, minutes: Int = 4) = Song(
        SongRef("/storage/emulated/0/$path"), path.substringAfterLast('/').substringBeforeLast('.'), "Kit Calloway", null, null, minutes * 60_000L, null, null,
        null, null, path.substringBeforeLast('/') + "/", null, null, 4_000_000, "audio/mpeg",
    )

    private val lantern = song("Music/Lantern.mp3")
    private val bell = song("Music/Bell.mp3")
    private val tide = song("Music/Tide.mp3")
    private val ember = song("Music/Ember.mp3")
    private val orchard = song("Audiobooks/Quiet Orchard.m4b", minutes = 300)
    private val music = listOf(lantern, bell, tide)
    private val library = Library.of(music + ember + orchard, Settings())
    private val album = QueueSource(SourceKind.ALBUM, "album:harbour glass", "Harbour Glass")

    internal class Files(private val book: QueueBook) : QueueStorage {
        override suspend fun load(): Pair<QueueBook, Repeat> = book to Repeat.OFF
        override suspend fun saveBook(book: QueueBook): Boolean = true
        override suspend fun savePlace(place: PlaybackPlace) = Unit
    }

    internal open class Port(core: PlayerCore, library: Library, scope: CoroutineScope, books: BookStore, camp: MutableStateFlow<CampView>, liveCamp: MutableStateFlow<String?>, suggests: Boolean) : OwnPlayerPort(
        core, MutableStateFlow(LibraryState.Ready(library)), scope, books,
        camp = { camp.value },
        liveCamp = liveCamp,
        opened = flowOf(emptyMap()),
        names = { book -> book.queues.associate { it.id to (it.name ?: it.source.name) } },
        ticks = { 3_000 },
        suggests = suggests,
    ) {
        val asked = mutableListOf<String>()
        val extras = PlayerExtras(object : SongStateStorage {
            override suspend fun load(): SongState = SongState()
            override suspend fun save(state: SongState): Boolean = true
        }, scope)

        fun says(now: Transport) {
            transport.value = now
        }

        override fun play() {
            asked += "play"
        }

        override fun pause() {
            asked += "pause"
        }

        override fun next() = Unit
        override fun previous() = Unit
        override fun attach() = Unit
        override fun detach() = Unit

        override fun seekTo(positionMs: Long) {
            asked += "seek $positionMs"
        }

        public override var wordsRead: Job? = null
        override fun sourceName(source: QueueSource, songs: Int): String = "Album · ${source.name}"
        override suspend fun copyOf(path: String, library: Library): Song? = null
        override fun extras(): PlayerExtras = extras
        override fun playlists(): PlaylistStore = error("OwnPlayerPortTest saves no playlist")
    }

    private val camp = MutableStateFlow(CampView())
    private val liveCamp = MutableStateFlow<String?>(null)

    private fun TestScope.port(kept: QueueBook = QueueBook(), books: BookState = BookState(), suggests: Boolean = false): Port {
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = books
            override suspend fun save(state: BookState): Boolean = true
        }, scope)
        return Port(PlayerCore(Files(kept), scope, wall = { 1_000 }, random = Random(7)), library, scope, store, camp, liveCamp, suggests)
    }

    private fun Port.songs() = book.value.current!!.items.map { it.song }

    @Test
    fun aListsTapPlaysThatListFromTheSongAndABooksFileItsBookAtItsPlace() = runTest {
        val book = library.bookOf(orchard.path)!!
        val port = port(books = BookState().withPlace(book, BookPlace(0, 420_000), now = 6))
        port.play(music.map { it.ref }, 1, SongsTabSource)
        assertEquals(bell.ref, port.ui.value?.item?.song)
        assertEquals(bell, port.ui.value?.song)
        port.play(listOf(orchard.ref), 0, SongsTabSource)
        assertEquals(bookSource(book), port.book.value.current!!.source)
        assertEquals(420_000L, port.ui.value?.positionMs)
        assertEquals(listOf("play", "play"), port.asked)
    }

    @Test
    fun whileACampPlaysATapWaitsForItsSheetAndPlaysOnlyWhenTheSheetSaysSo() = runTest {
        val port = port()
        port.play(music.map { it.ref }, 0, SongsTabSource)
        camp.value = CampView(CampPhase.LISTENING, "camp-1")
        port.play(listOf(ember.ref), 0, album)
        port.shuffle(listOf(tide.ref), album)
        assertEquals(lantern.ref, port.ui.value?.item?.song)
        assertEquals(listOf(tide.ref), port.campPick.value?.songs)
        assertNotNull(port.picked(play = false))
        assertNull(port.picked(play = true))
        assertEquals(listOf("play"), port.asked)
        port.play(listOf(ember.ref), 0, album)
        port.picked(play = true)
        assertEquals(ember.ref, port.ui.value?.item?.song)
        assertEquals(listOf("play", "play"), port.asked)
    }

    @Test
    fun withoutSuggestionsTheShuffleButtonGoesFromShuffleBackToOffWithTheOrderBefore() = runTest {
        val port = port()
        port.play(music.map { it.ref }, 0, SongsTabSource)
        assertEquals(listOf(ShuffleStep.SHUFFLE, ShuffleStep.OFF, ShuffleStep.SHUFFLE), List(3) { port.cycleShuffle() })
        port.cycleShuffle()
        assertEquals(music.map { it.ref }, port.songs())
    }

    @Test
    fun withSuggestionsTheShuffleButtonGoesThroughSmartShuffle() = runTest {
        val port = port(suggests = true)
        port.play(music.map { it.ref }, 0, SongsTabSource)
        assertEquals(listOf(ShuffleStep.SHUFFLE, ShuffleStep.SMART, ShuffleStep.OFF), List(3) { port.cycleShuffle() })
    }

    /** Shuffled with Smart shuffle on, Ember suggested after the song playing, as another phone's backup brings it. */
    private fun smart(): QueueBook {
        val shuffled = QueueBook().play(music.map { it.ref }, 0, SongsTabSource, now = 1).book.toggleShuffle(Random(7)).cycleShuffle(Random(7))
        val queue = shuffled.current!!
        return shuffled.suggest(queue.id, listOf(queue.current!!.uid to ember.ref), Suggested.SMART_SHUFFLE)
    }

    @Test
    fun withoutSuggestionsAQueueKeptWithSmartShuffleOnIsPlainShuffleItsSuggestionsGone() = runTest {
        val kept = smart()
        assertTrue(ember.ref in kept.current!!.items.map { it.song })
        val port = port(kept)
        assertEquals(ShuffleStep.SHUFFLE, port.book.value.current?.shuffleStep)
        assertEquals(kept.current!!.items.map { it.song } - ember.ref, port.songs())
        // One of the other queues, as it is resumed.
        val other = port(kept.play(listOf(bell.ref), 0, album, now = 2).book)
        other.resume(kept.currentId!!)
        assertEquals(ShuffleStep.SHUFFLE, other.book.value.current?.shuffleStep)
        assertEquals(kept.currentId, other.book.value.currentId)
        assertEquals(kept.current!!.items.map { it.song } - ember.ref, other.songs())
        assertEquals(listOf("play"), other.asked)
        assertEquals(ShuffleStep.SMART, port(kept, suggests = true).book.value.current?.shuffleStep)
    }

    @Test
    fun aWaitingSuggestionAddedToTheQueueMovedOrPutBackIsPlacedByTheUserAndSaidToBeThere() = runTest {
        fun Port.ember() = book.value.current!!.items.single { it.song == ember.ref }
        val kept = smart()
        val added = port(kept, suggests = true)
        assertFalse(added.ember().placed)
        assertNull(added.addToQueue(listOf(ember.ref)))
        assertTrue(added.ember().placed)
        assertEquals(kept.current!!.items.map { it.uid }, added.book.value.current!!.items.map { it.uid })
        val sheet = port(kept, suggests = true)
        val said = sheet.addToQueue(kept.currentId!!, listOf(ember.ref))
        assertEquals(listOf(0, 1, null), listOf(said?.added, said?.already, said?.undo))
        assertTrue(sheet.ember().placed)
        val moved = port(kept, suggests = true)
        moved.move(kept.currentId!!, 1, 2)
        assertTrue(moved.ember().placed)
        val back = port(kept, suggests = true)
        val undo = assertNotNull(back.remove(kept.currentId!!, back.ember().uid))
        undo.undo()
        assertTrue(back.ember().placed)
        assertEquals(kept.current!!.items.map { it.uid }, back.book.value.current!!.items.map { it.uid })
    }

    @Test
    fun repeatGoesRoundAndTheLiveCampsQueueKeepsIt() = runTest {
        val copy = QueueBook().play(music.map { it.ref }, 0, QueueSource(SourceKind.CAMP, "camp-1", "Wren"), now = 1).book
        val port = port(copy)
        assertEquals(Repeat.entries.drop(1) + Repeat.OFF, List(Repeat.entries.size) { port.cycleRepeat() })
        liveCamp.value = "camp-1"
        assertEquals(Repeat.OFF, port.cycleRepeat())
        assertEquals(ShuffleStep.OFF, port.cycleShuffle())
    }

    @Test
    fun playPauseFollowsThePlayerAndASeekStaysInTheSong() = runTest {
        val port = port()
        port.play(music.map { it.ref }, 0, SongsTabSource)
        port.asked.clear()
        port.playPause()
        port.says(Transport(connected = true, playing = true, uid = port.ui.value!!.item.uid, positionMs = 5_000, at = 1_000, durationMs = 240_000))
        port.playPause()
        port.seekBy(-10_000)
        port.seekBy(30_000)
        port.seekBy(900_000)
        assertEquals(listOf("play", "pause", "seek 0", "seek 37000", "seek 240000"), port.asked)
    }

    @Test
    fun aNewQueueNamedAsItsSourceIsKeepsNoNameAndItsUndoTakesItBack() = runTest {
        val port = port()
        port.play(listOf(bell.ref), 0, SongsTabSource)
        port.newQueue(" Album · Harbour Glass ", music.map { it.ref }, album)
        val made = port.book.value.queues.single { it.id in port.book.value.saved }
        assertEquals(null to album.name, made.name to made.source.name)
        val undo = port.newQueue("Wren's night", listOf(tide.ref), album)
        assertTrue(port.queues.value.any { it.name == "Wren's night" })
        undo!!.undo()
        assertFalse(port.queues.value.any { it.name == "Wren's night" })
    }

    @Test
    fun aNewQueueMadeBeforeTheWordsAreReadLosesOnlyItsSourcesOwnNameOnceTheyAre() = runTest {
        val port = port()
        val words = Job()
        port.wordsRead = words
        port.newQueue("Album · Harbour Glass", music.map { it.ref }, album)
        port.newQueue("Harbour Glass", listOf(bell.ref), album)
        port.newQueue("Album · Harbour Glass", listOf(ember.ref), SongsTabSource)
        port.newQueue("Album · Harbour Glass", listOf(tide.ref), album)
        port.rename(port.book.value.saved.first(), "Rook's boat")
        words.complete()
        assertEquals(listOf(null, "Harbour Glass", "Album · Harbour Glass", "Rook's boat"), port.book.value.saved.reversed().map { id -> port.book.value.queue(id)!!.name })
    }

    @Test
    fun aNewQueueKeepsTheNameGivenWhenTheWordsCouldNotBeRead() = runTest {
        val port = port()
        val words = Job()
        port.wordsRead = words
        port.newQueue("Album · Harbour Glass", music.map { it.ref }, album)
        words.completeExceptionally(IllegalStateException("no words"))
        port.newQueue("Album · Harbour Glass", listOf(tide.ref), album)
        assertEquals(List(2) { "Album · Harbour Glass" }, port.book.value.saved.map { id -> port.book.value.queue(id)!!.name })
    }

    @Test
    fun aBookmarksJumpPlaysTheSongAloneFromTheMarkNotFromItsKeptPlace() = runTest {
        val port = port()
        port.jumpTo(tide.ref, 61_000)
        assertEquals(tide.path, port.extras.jumpingTo)
        assertEquals(tide.ref to 61_000L, port.ui.value?.let { it.item.song to it.positionMs })
        assertEquals(listOf("play"), port.asked)
    }
}
