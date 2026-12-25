package app.lyrify.ui

import app.lyrify.books.BookStore
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.IosPlaylists
import app.lyrify.library.PlaylistStore
import app.lyrify.library.Song
import app.lyrify.player.IosPlayerGraph
import app.lyrify.player.PlayerExtras
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.player.queueNames
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.book_source
import app.lyrify.sharedui.camp_queue
import app.lyrify.sharedui.huddle_from
import app.lyrify.sharedui.lib_favourites
import app.lyrify.sharedui.lib_most_played
import app.lyrify.sharedui.lib_not_played
import app.lyrify.sharedui.lib_recently_added
import app.lyrify.sharedui.lib_recently_played
import app.lyrify.sharedui.lib_songs
import app.lyrify.sharedui.lib_source_album
import app.lyrify.sharedui.lib_source_artist
import app.lyrify.sharedui.lib_source_folder
import app.lyrify.sharedui.lib_source_genre
import app.lyrify.sharedui.lib_source_picked
import app.lyrify.sharedui.lib_source_playlist
import app.lyrify.sharedui.lib_source_search
import app.lyrify.sharedui.library_tab_songs
import app.lyrify.sharedui.open_queue
import app.lyrify.sharedui.queue_name_made
import app.lyrify.sinceBootNanos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString

/**
 * The iPhone's player for the screens ([OwnPlayerPort]): over the process's own player, so nothing connects or lets go. No
 * files other apps opened till I5. Main thread only.
 */
internal class IosPlayerPort(
    private val player: IosPlayerGraph,
    library: StateFlow<LibraryState>,
    scope: CoroutineScope,
    books: BookStore,
    private val words: Deferred<QueueWords> = scope.async { queueWords() },
) : OwnPlayerPort(
    player.core, library, scope, books,
    camp = { app.lyrify.huddle.CampView() },
    liveCamp = player.liveCamp,
    opened = kotlinx.coroutines.flow.flowOf(emptyMap()),
    names = { book -> book.listed.associate { it.id to "no name" } },
    ticks = { sinceBootNanos() / 1_000_000 },
    suggests = false,
) {
    init {
        scope.launch { player.transport.collect { transport.value = it } }
        scope.launch { words.await().let { read -> player.names = read::names } }
    }

    override fun attach() = Unit

    override fun detach() = Unit

    override fun play() = player.setPlayWhenReady(true)

    override fun pause() = player.setPlayWhenReady(false)

    override fun next() = player.next()

    override fun previous() = player.previous()

    override fun seekTo(positionMs: Long) = player.seekTo(positionMs)

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun sourceName(source: QueueSource, songs: Int): String = words.getCompleted().source(source, songs)

    override val wordsRead: Job get() = words

    override suspend fun copyOf(path: String, library: Library): Song? = null

    override fun extras(): PlayerExtras = player.extras

    override fun playlists(): PlaylistStore = IosPlaylists.store()
}

/** The queues of [book] by name once the words are read; by their sources' names when they could not be, as a queue without a name is in no list. */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun Deferred<QueueWords>.names(book: QueueBook): Map<String, String> {
    join()
    return if (isCancelled) queueNames(book.queues) { it.source.name } else getCompleted().names(book)
}

/**
 * The words of [queueLabels] outside a composition, read ahead: a name is asked for at once on the main thread, where
 * runBlocking on getString can wait for ever on a read of the same string the main thread began itself. One form for
 * every count but 1, as English has.
 */
internal class QueueWords(private val sources: Map<SourceKind, String>, private val song: String, private val songs: String, private val made: String) {
    /** As [sourceLabel]. */
    fun source(source: QueueSource, songs: Int): String {
        val named = if (source.kind == SourceKind.PICKED) (if (songs == 1) song else this.songs).replace("%1${'$'}s", plainNumber(songs.toLong())) else source.name
        return sources.getValue(source.kind).replace("%1${'$'}s", named)
    }

    /** As [queueLabels]. */
    fun names(book: QueueBook): Map<String, String> =
        queueNames(book.queues) { made.replace("%2${'$'}s", clockTime(it.startedAt)).replace("%1${'$'}s", source(it.source, it.items.size)) }
}

internal suspend fun queueWords(): QueueWords = QueueWords(
    sources = SourceKind.entries.associateWith { kind ->
        when (kind) {
            SourceKind.ALBUM -> getString(Res.string.lib_source_album)
            SourceKind.ARTIST -> getString(Res.string.lib_source_artist)
            SourceKind.FOLDER -> getString(Res.string.lib_source_folder)
            SourceKind.GENRE -> getString(Res.string.lib_source_genre)
            SourceKind.PLAYLIST -> getString(Res.string.lib_source_playlist)
            SourceKind.SEARCH -> getString(Res.string.lib_source_search)
            SourceKind.PICKED -> getString(Res.string.lib_source_picked)
            SourceKind.HUDDLE -> getString(Res.string.huddle_from)
            SourceKind.CAMP -> getString(Res.string.camp_queue)
            SourceKind.FAVOURITES -> getString(Res.string.lib_favourites)
            SourceKind.MOST_PLAYED -> getString(Res.string.lib_most_played)
            SourceKind.RECENTLY_PLAYED -> getString(Res.string.lib_recently_played)
            SourceKind.RECENTLY_ADDED -> getString(Res.string.lib_recently_added)
            SourceKind.NOT_PLAYED -> getString(Res.string.lib_not_played)
            SourceKind.OPENED -> getString(Res.string.open_queue)
            SourceKind.SONGS -> getString(Res.string.library_tab_songs)
            SourceKind.BOOK -> getString(Res.string.book_source)
            SourceKind.SUGGESTIONS -> "%1${'$'}s"
        }
    },
    song = getPluralString(Res.plurals.lib_songs, 1),
    songs = getPluralString(Res.plurals.lib_songs, 2),
    made = getString(Res.string.queue_name_made),
)
