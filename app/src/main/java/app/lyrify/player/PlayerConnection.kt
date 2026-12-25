package app.lyrify.player

import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import android.text.format.DateFormat
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.lyrify.LOG_TAG
import app.lyrify.R
import app.lyrify.books.BookStore
import app.lyrify.huddle.HuddleGraph
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.PlaylistStore
import app.lyrify.library.Song
import app.lyrify.ui.OwnPlayerPort
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import java.util.Date
import java.util.concurrent.ExecutionException

/**
 * [queue]'s name as the app shows it, the same in every list: the user's name, else its source and the time it started
 * ("Album · Harbour Glass · 21:30", "Songs · 21:30"), numbered when another of [book]'s queues reads the same ([queueNames]).
 */
fun queueLabel(context: Context, book: QueueBook, queue: Queue): String = queueLabels(context, book)[queue.id] ?: madeName(context, queue)

/** Every queue's name in [book], by id ([queueLabel]). */
fun queueLabels(context: Context, book: QueueBook): Map<String, String> = queueNames(book.queues) { madeName(context, it) }

/** An unnamed queue's name: its source and the time it started, in the phone's 12 or 24 hour clock. */
private fun madeName(context: Context, queue: Queue): String =
    context.getString(R.string.queue_name_made, sourceLabel(context, queue.source, queue.items.size), DateFormat.getTimeFormat(context).format(Date(queue.startedAt)))

/** A source as the app names it; a picked queue by its size ("Picked · 3 songs"), a friend's card by its sender ("From Wren"). */
fun sourceLabel(context: Context, source: QueueSource, songs: Int): String {
    val kind = when (source.kind) {
        SourceKind.SONGS -> return context.getString(R.string.queue_source_songs)
        SourceKind.FAVOURITES -> return context.getString(R.string.queue_source_favourites)
        SourceKind.MOST_PLAYED -> return context.getString(R.string.queue_source_most_played)
        SourceKind.RECENTLY_PLAYED -> return context.getString(R.string.queue_source_recently_played)
        SourceKind.RECENTLY_ADDED -> return context.getString(R.string.queue_source_recently_added)
        SourceKind.NOT_PLAYED -> return context.getString(R.string.queue_source_not_played)
        SourceKind.OPENED -> return context.getString(R.string.open_queue)
        SourceKind.SUGGESTIONS -> return source.name
        SourceKind.PICKED -> return context.getString(R.string.queue_source_picked, context.resources.getQuantityString(R.plurals.queue_songs, songs, songs))
        SourceKind.HUDDLE -> return context.getString(R.string.huddle_from, source.name)
        SourceKind.CAMP -> return context.getString(R.string.camp_queue, source.name)
        SourceKind.ALBUM -> R.string.queue_source_album
        SourceKind.ARTIST -> R.string.queue_source_artist
        SourceKind.FOLDER -> R.string.queue_source_folder
        SourceKind.GENRE -> R.string.queue_source_genre
        SourceKind.PLAYLIST -> R.string.queue_source_playlist
        SourceKind.SEARCH -> R.string.queue_source_search
        SourceKind.BOOK -> R.string.queue_source_book
    }
    return context.getString(R.string.queue_source_named, context.getString(kind), source.name)
}

/**
 * The screens' side of KJB's player, one per process ([PlayerGraph.connection]): [ui] for the player, the Now bar and
 * the queue pages; transport through a MediaController to [PlaybackService] (which starts the service, and keeps it in
 * the foreground while it plays); queue changes as [OwnPlayerPort] makes them. Connected while a screen is
 * shown ([attach], [detach]), or on demand for a command. Main thread only.
 */
@OptIn(UnstableApi::class)
class PlayerConnection(
    private val context: Context,
    core: PlayerCore,
    repository: LibraryRepository,
    scope: CoroutineScope,
    bookStore: BookStore,
) : OwnPlayerPort(
    core, repository.state, scope, bookStore,
    camp = { HuddleGraph.camp(context).view.value },
    liveCamp = CampPart.liveCamp,
    opened = combine(OpenedFiles.songs, HuddleGraph.files(context).arriving, Map<String, Song>::plus),
    names = { queueLabels(context, it) },
    ticks = SystemClock::elapsedRealtime,
    suggests = true,
) {
    private var controller: MediaController? = null
    private var connecting: ListenableFuture<MediaController>? = null
    private val waiting = mutableListOf<(MediaController) -> Unit>()
    private var users = 0

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = read(player)
    }

    /** The first screen connects the controller, so the service runs. */
    override fun attach() {
        users++
        connect()
    }

    /** The last screen lets the controller go; playback goes on in the service. */
    override fun detach() {
        users = (users - 1).coerceAtLeast(0)
        if (users == 0 && waiting.isEmpty()) release()
    }

    override fun play() = send { it.play() }

    override fun pause() = send { it.pause() }

    override fun next() = send { it.seekToNext() }

    override fun previous() = send { it.seekToPrevious() }

    override fun seekTo(positionMs: Long) = send { it.seekTo(positionMs.coerceAtLeast(0)) }

    override fun sourceName(source: QueueSource, songs: Int): String = sourceLabel(context, source, songs)

    override suspend fun copyOf(path: String, library: Library): Song? = OpenedFiles.libraryCopyOf(context, path, library.all)

    override fun extras(): PlayerExtras = PlayerGraph.extras(context)

    override fun playlists(): PlaylistStore = LibraryGraph.playlists(context)

    // The controller

    /** [action] on the controller, now or once it is connected. */
    private fun send(action: (MediaController) -> Unit) {
        controller?.let { return action(it) }
        waiting += action
        connect()
    }

    private fun connect() {
        if (controller != null || connecting != null) return
        val future = MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        connecting = future
        future.addListener({
            connecting = null
            val connected = try {
                future.get()
            } catch (e: ExecutionException) {
                Log.w(LOG_TAG, "player: no connection to the service (${e.cause?.javaClass?.simpleName})")
                waiting.clear()
                return@addListener
            }
            controller = connected
            connected.addListener(listener)
            read(connected)
            val actions = waiting.toList()
            waiting.clear()
            actions.forEach { it(connected) }
            if (users == 0) release()
        }, ContextCompat.getMainExecutor(context))
    }

    private fun release() {
        controller?.let {
            it.removeListener(listener)
            it.release()
        }
        controller = null
        transport.value = Transport()
    }

    private fun read(player: Player) {
        transport.value = Transport(
            connected = true,
            playing = player.isPlaying,
            uid = player.currentMediaItem?.mediaId?.toLongOrNull(),
            positionMs = player.currentPosition,
            at = SystemClock.elapsedRealtime(),
            speed = player.playbackParameters.speed,
            durationMs = player.duration,
        )
    }
}
