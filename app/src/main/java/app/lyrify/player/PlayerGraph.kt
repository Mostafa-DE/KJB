package app.lyrify.player

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.dataStoreFile
import app.lyrify.LOG_TAG
import app.lyrify.books.BooksGraph
import app.lyrify.data.writeWithRetries
import app.lyrify.huddle.HuddleGraph
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.logFailures
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** [QueueStorage] on the two files: the queues' DataStore, written on change, and the small place file, written whole. */
class QueueFiles internal constructor(
    private val store: DataStore<QueueBook>,
    private val places: PlaceFile,
    private val io: CoroutineDispatcher,
    private val log: (String) -> Unit,
) : QueueStorage {
    /** Throws when `queues.json` cannot be read (an IOException too): [PlayerCore] then writes nothing over it. */
    override suspend fun load(): Pair<QueueBook, Repeat> = withContext(io) {
        val book = store.data.first()
        val place = places.load()
        withPlace(book, place) to (place?.repeat ?: Repeat.OFF)
    }

    override suspend fun saveBook(book: QueueBook): Boolean =
        writeWithRetries(onFailure = { log("queues not written: ${it.javaClass.simpleName}") }) { store.updateData { book } }

    override suspend fun savePlace(place: PlaybackPlace) {
        withContext(io) { places.save(place) }
    }
}

/** The player's objects, built by hand, one of each per process. */
object PlayerGraph {
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + logFailures)
    private var core: PlayerCore? = null
    private var extras: PlayerExtras? = null

    // Holds the application's context only, as every graph object does.
    @SuppressLint("StaticFieldLeak")
    private var connection: PlayerConnection? = null

    /** The audio session of KJB's player, for the phone's sound effects panel; 0 before the service ran. */
    @Volatile
    var audioSessionId: Int = 0

    /** The queues: app-private `files/datastore/queues.json` and `files/playback.json`, copies of an unreadable file in `files`. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Synchronized
    fun core(context: Context): PlayerCore = core ?: run {
        val app = context.applicationContext
        val log: (String) -> Unit = { Log.w(LOG_TAG, it) }
        val io = Dispatchers.IO.limitedParallelism(1)
        val store = queuesStore(app.dataStoreFile("queues.json"), app.filesDir, CoroutineScope(Dispatchers.IO + SupervisorJob()), System::currentTimeMillis, log)
        PlayerCore(
            QueueFiles(store, PlaceFile(File(app.filesDir, "playback.json"), log), io, log),
            scope,
            System::currentTimeMillis,
            log = log,
            copy = { campCopy(HuddleGraph.camp(app).view.value, it, playing = it.id == core?.book?.value?.currentId) },
            split = { campSplit(HuddleGraph.camp(app).view.value, it, playing = it.id == core?.book?.value?.currentId) { queueLabel(app, core?.book?.value ?: QueueBook(), it) } },
        ).also { created ->
            // Each library read: moved songs take their new path, and songs gone leave the saved queues.
            scope.launch {
                created.ready.first { it }
                LibraryGraph.repository(app).state.collect { state ->
                    val library = (state as? LibraryState.Ready)?.library ?: return@collect
                    // Every queued song (Recent alone keeps up to 20,000) looked up off the main thread; on it only the
                    // answers are taken, and a song queued meanwhile is looked up there.
                    val queued = created.book.value
                    val found = withContext(Dispatchers.Default) { queued.queues.flatMap { it.items }.associate { it.song to library.resolver.find(it.song)?.ref } }
                    created.upkeep { book -> book.refresh { ref -> if (ref in found) found[ref] else library.resolver.find(ref)?.ref } }
                }
            }
        }
    }.also { core = it }

    /** The screens' side of the player: its state, and the commands that go through a MediaController. */
    @Synchronized
    fun connection(context: Context): PlayerConnection = connection ?: run {
        val app = context.applicationContext
        PlayerConnection(app, core(app), LibraryGraph.repository(app), scope, BooksGraph.store(app))
    }.also { connection = it }

    /** The app's extras: app-private `files/datastore/song-state.json`, a copy of an unreadable file in `files`. */
    @Synchronized
    fun extras(context: Context): PlayerExtras = extras ?: run {
        val app = context.applicationContext
        val log: (String) -> Unit = { Log.w(LOG_TAG, it) }
        val store = songStateStore(app.dataStoreFile("song-state.json"), app.filesDir, CoroutineScope(Dispatchers.IO + SupervisorJob()), System::currentTimeMillis, log)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + logFailures)
        PlayerExtras(SongStateFiles(store, Dispatchers.IO, log), scope, log).also { created ->
            // Each library read: a moved song's state follows it, and songs gone leave (never on an empty read).
            scope.launch {
                created.ready.first { it }
                LibraryGraph.repository(app).state.collect { library -> created.change { it.followLibrary(library) } }
            }
        }
    }.also { extras = it }

    /** Plays songs from any list. */
    fun commands(context: Context): PlaybackCommands = connection(context)

    /** A queue change still waiting is written now ([PlayerCore.flush]): the app going to the background. Nothing before the queues were opened. */
    @Synchronized
    fun flush() {
        core?.flush()
    }
}
