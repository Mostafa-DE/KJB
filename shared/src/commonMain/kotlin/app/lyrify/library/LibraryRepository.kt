@file:kotlin.jvm.JvmName("LibraryRepositoryShared")

package app.lyrify.library

import app.lyrify.books.BookMarks
import app.lyrify.settings.Settings
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.IO
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.measureTimedValue

/** What reading the phone's songs gave. */
sealed interface SongsRead {
    data class Songs(val songs: List<Song>) : SongsRead

    /** The source refused or failed; [cause] is for the log (an exception's class name, never a title or path). */
    data class Unavailable(val cause: String) : SongsRead
}

/**
 * Where the library's songs come from: MediaStore on Android (LibraryReader), KJB's folder on the iPhone ([FolderSource]),
 * made up in tests.
 */
interface LibrarySource {
    /** Every song. Blocking. */
    fun read(): SongsRead

    /**
     * A token that changes whenever the songs may have changed: MediaStore's version and generation per volume, or a hash
     * of the folder's files. Null when the source cannot say, so the songs are read again. Blocking.
     */
    fun stamp(): String?

    /** A signal for each change the source reports to its songs; MediaStore's come in bursts while it scans. */
    val changes: Flow<Unit>
}

/** The library as the app has it now. */
sealed interface LibraryState {
    /** Not read yet. */
    data object Loading : LibraryState

    /** MediaStore could not be read, and has not been since the app started (no All files access, say). */
    data object Unreadable : LibraryState

    data class Ready(val library: Library) : LibraryState
}

/**
 * The current [Library] for every screen, the player and the play counter. Songs are read on [io] once, then again
 * only when MediaStore reports a change to them, after [DEBOUNCE_MS] without another (it reports a burst while it scans),
 * or at a [look], and only if its version and generation moved ([LibrarySource.stamp]). The library is regrouped on [compute] when the
 * songs, the user's filters ("Skip short clips", "Folders to skip", "Hidden songs"), "Artists with several names" or
 * their book marks change; other settings change nothing here. A read that fails keeps the library as it was. The log gets counts, times and exception
 * names only.
 */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class LibraryRepository(
    private val source: LibrarySource,
    settings: Flow<Settings>,
    scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val compute: CoroutineDispatcher = Dispatchers.Default,
    /** The user's "Mark as book" and "Not a book" (`books.json`), once read: the library regroups when they change. */
    marks: Flow<BookMarks> = flowOf(BookMarks()),
    private val log: (String) -> Unit = {},
) {
    private val asked = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val force = atomic(false)

    /** Every song MediaStore lists, each time that changes; null while it has never been readable. */
    private val songs: Flow<List<Song>?> = flow {
        var stamp: String? = null
        var read = false
        merge(flowOf(Unit), source.changes.debounce(DEBOUNCE_MS), asked).conflate().collect {
            val now = withContext(io) { source.stamp() }
            if (!force.getAndSet(false) && now != null && now == stamp) return@collect
            val (result, took) = measureTimedValue { withContext(io) { source.read() } }
            when (result) {
                is SongsRead.Songs -> {
                    log("library: ${result.songs.size} songs read in ${took.inWholeMilliseconds} ms")
                    stamp = now
                    read = true
                    emit(result.songs)
                }
                is SongsRead.Unavailable -> {
                    log("library: not read (${result.cause})")
                    if (!read) emit(null)
                }
            }
        }
    }

    val state: StateFlow<LibraryState> = combine(
        songs,
        settings.distinctUntilChanged { a, b ->
            a.playback.skipShortClips == b.playback.skipShortClips && a.library.foldersToSkip == b.library.foldersToSkip &&
                a.library.hiddenSongs == b.library.hiddenSongs && a.library.artistSplit == b.library.artistSplit
        },
        marks.distinctUntilChanged(),
    ) { all, filters, books -> Triple(all, filters, books) }
        .mapLatest { (all, filters, books) -> if (all == null) LibraryState.Unreadable else LibraryState.Ready(withContext(compute) { Library.of(all, filters, books) }) }
        .stateIn(scope, SharingStarted.Eagerly, LibraryState.Loading)

    /** Asks for the songs to be read again if [LibrarySource.stamp] moved: the iPhone isn't told of a song copied in while KJB is in front. */
    fun look() {
        asked.tryEmit(Unit)
    }

    /**
     * Looks again [pause] after each change of the library, until a look changes nothing: a song may still be on its way from a
     * computer. After a halt longer than [pause] the rest is found once the source tells of a change or someone asks for a [look].
     */
    suspend fun keepLooking(pause: Duration): Unit = state.collectLatest {
        delay(pause)
        look()
    }

    /** Reads the songs again even if MediaStore says nothing changed: after All files access is granted, say. */
    fun refresh() {
        force.value = true
        look()
    }

    companion object {
        const val DEBOUNCE_MS: Long = 1_000
    }
}
