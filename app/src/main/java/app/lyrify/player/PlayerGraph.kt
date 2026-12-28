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
    /** Throws when `queues.json` cannot be read (an IOException too): [PlayerCore] then writes nothing over it till it is. */
    override suspend fun load(): Pair<QueueBook, Repeat> = withContext(io) {
        val book = store.data.first()
        val place = places.load()
        withPlace(book, place) to (place?.repeat ?: Repeat.OFF)
    }

    /** A write of the queues failed since the last one that worked: told once, not at each try. */
    private var failing = false

    override suspend fun saveBook(book: QueueBook): Boolean =
        writeWithRetries(onFailure = {
            if (!failing) log("queues not written: ${it.javaClass.simpleName}")
            failing = true
        }) { store.updateData { book } }.also { written ->
            if (written && failing) {
                failing = false
                log("queues written again")
            }
        }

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
            scope.launch { created.followLibrary(LibraryGraph.repository(app).state) { HuddleGraph.files(app).queuedAs(it) } }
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
            scope.launch { created.followLibrary(LibraryGraph.repository(app).state) }
        }
    }.also { extras = it }

    /** Plays songs from any list. */
    fun commands(context: Context): PlaybackCommands = connection(context)

    /** What is not in the file yet is written now ([PlayerCore.flush]): the app going to the background. Nothing before the queues were opened. */
    @Synchronized
    fun flush() {
        core?.flush()
    }
}
