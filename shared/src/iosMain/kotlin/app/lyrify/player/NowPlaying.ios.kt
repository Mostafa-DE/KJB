@file:OptIn(ExperimentalForeignApi::class)

package app.lyrify.player

import app.lyrify.books.BOOK_SKIP_MS
import app.lyrify.books.inBook
import app.lyrify.library.LibraryState
import app.lyrify.library.SongPicture
import app.lyrify.library.displayTitle
import app.lyrify.library.scaledCover
import app.lyrify.phoneLog
import app.lyrify.settings.Settings
import app.lyrify.sinceBootNanos
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.CoreGraphics.CGImageRelease
import platform.Foundation.NSNumber
import platform.Foundation.NSThread
import platform.MediaPlayer.MPChangePlaybackPositionCommandEvent
import platform.MediaPlayer.MPMediaItemArtwork
import platform.MediaPlayer.MPMediaItemPropertyAlbumTitle
import platform.MediaPlayer.MPMediaItemPropertyArtist
import platform.MediaPlayer.MPMediaItemPropertyArtwork
import platform.MediaPlayer.MPMediaItemPropertyPlaybackDuration
import platform.MediaPlayer.MPMediaItemPropertyTitle
import platform.MediaPlayer.MPNowPlayingInfoCenter
import platform.MediaPlayer.MPNowPlayingInfoPropertyDefaultPlaybackRate
import platform.MediaPlayer.MPNowPlayingInfoPropertyElapsedPlaybackTime
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackRate
import platform.MediaPlayer.MPRemoteCommand
import platform.MediaPlayer.MPRemoteCommandCenter
import platform.MediaPlayer.MPRemoteCommandHandlerStatus
import platform.MediaPlayer.MPRemoteCommandHandlerStatusCommandFailed
import platform.MediaPlayer.MPRemoteCommandHandlerStatusNoActionableNowPlayingItem
import platform.MediaPlayer.MPRemoteCommandHandlerStatusNoSuchContent
import platform.MediaPlayer.MPRemoteCommandHandlerStatusSuccess
import platform.UIKit.UIImage
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.math.abs

/**
 * The song playing on the lock screen, in Control Centre and in a car, and the buttons there and on headphones, which do
 * what KJB's own do. iOS counts the place on by itself, so it is told of changes only. Main thread only; the covers are read and scaled off it.
 */
internal class NowPlaying(
    private val player: IosPlayerGraph,
    private val library: StateFlow<LibraryState>,
    private val settings: StateFlow<Settings>,
    /** A live Camp's speed, null outside one. */
    private val campSpeed: StateFlow<Speed?>,
    /** The picture of the song at a path as it is now, null while its file can't be looked at. */
    private val picture: (String) -> SongPicture?,
    scope: CoroutineScope,
    private val listen: (MPRemoteCommand, (Double?) -> MPRemoteCommandHandlerStatus) -> () -> Unit,
    private val read: (SongPicture) -> CoverFound<ByteArray>? = SongPicture::read,
) {
    private data class Told(val title: String, val artist: String?, val album: String?, val durationMs: Long, val speed: Float, val playing: Boolean, val book: Boolean, val cover: MPMediaItemArtwork?)

    /** The cover of the song at [path], from [picture]. */
    private data class CoverOf(val path: String, val picture: SongPicture)

    private val arriving = player.arriving.stateIn(scope, SharingStarted.Eagerly, emptyMap())

    private var told: Told? = null
    private var toldMs = 0L
    private var toldAt = 0L

    private val wanted = MutableStateFlow<CoverOf?>(null)

    /** The last one read, null for a song with none. */
    private var cover: Pair<CoverOf, MPMediaItemArtwork?>? = null

    /** iOS gave the last Play no sound ([refused]). */
    private var soundRefused = false

    private var targets = listenToAll()

    init {
        write(null)
        listOf(player.transport, library, arriving, settings, campSpeed).forEach { flow -> scope.launch { flow.collect { tell() } } }
        scope.launch {
            // One cover at a time: a song skipped past is waited for, and its cover dropped. Only what iOS still reads of a file
            // that took too long (AvTagReader) may go on beside the next.
            wanted.collectLatest { of ->
                if (of == null || of == cover?.first) return@collectLatest
                // Nothing else asks again while a song only plays on.
                val found = READ_AFTER_MS.firstNotNullOfOrNull { waitMs ->
                    delay(waitMs)
                    withContext(Dispatchers.IO) { read(of.picture)?.let { of to (it as? CoverFound.Own)?.let { own -> lockCover(own.cover) } } }
                }
                if (found != null) {
                    cover = found
                    tell()
                } else {
                    // It can't be read: asked again at the next thing told, unless that is another song by now.
                    wanted.compareAndSet(of, null)
                }
            }
        }
    }

    private fun nowMs(): Long = sinceBootNanos() / 1_000_000

    /** The song the player holds, as KJB's screens show it. */
    private fun shown(): PlayerUi? {
        val transport = player.transport.value
        return playerUi(player.core.book.value, player.core.repeat.value, null, transport, (library.value as? LibraryState.Ready)?.library, nowMs(), arriving.value)?.takeIf { it.item.uid == transport.uid }
    }

    /** iOS told what changed, or all of it [anyway]. */
    private fun tell(anyway: Boolean = false) {
        val ui = shown()
        // The queue is on another song, which the player tells of next.
        if (ui == null && player.transport.value.uid != null) return
        // The song playing keeps its cover when the Camp that brought it takes its file back.
        wanted.value = ui?.item?.song?.path?.let { path -> picture(path)?.let { CoverOf(path, it) } ?: wanted.value?.takeIf { it.path == path } }
        val next = ui?.let {
            Told(
                it.named?.let { song -> displayTitle(song, settings.value.library) } ?: it.item.song.path.substringAfterLast('/'),
                it.named?.artist,
                it.named?.album,
                it.durationMs,
                // A Camp's own is its drift, some hundredths about 1.
                if (campSpeed.value != null) 1f else it.speed,
                it.playing,
                inBook(it.queue),
                cover?.takeIf { (of) -> of == wanted.value }?.second,
            )
        }
        val now = nowMs()
        val positionMs = ui?.positionAt(now) ?: 0
        val counted = toldMs + (told?.takeIf { it.playing }?.let { (now - toldAt) * it.speed } ?: 0f).toLong()
        if (anyway || next != told || abs(positionMs - counted) > OFF_MS) write(next, positionMs)
    }

    private fun write(next: Told?, positionMs: Long = 0) {
        told = next
        toldMs = positionMs
        toldAt = nowMs()
        MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = next?.let {
            listOfNotNull(
                MPMediaItemPropertyTitle to it.title,
                it.artist?.let { artist -> MPMediaItemPropertyArtist to artist },
                it.album?.let { album -> MPMediaItemPropertyAlbumTitle to album },
                if (it.durationMs > 0) MPMediaItemPropertyPlaybackDuration to NSNumber(double = it.durationMs / 1_000.0) else null,
                it.cover?.let { cover -> MPMediaItemPropertyArtwork to cover },
                MPNowPlayingInfoPropertyElapsedPlaybackTime to NSNumber(double = positionMs / 1_000.0),
                MPNowPlayingInfoPropertyDefaultPlaybackRate to NSNumber(double = it.speed.toDouble()),
                // 0 for paused: Apple names no other way to say so on an iPhone.
                MPNowPlayingInfoPropertyPlaybackRate to NSNumber(double = if (it.playing) it.speed.toDouble() else 0.0),
            ).toMap<Any?, Any>()
        }
        MPRemoteCommandCenter.sharedCommandCenter().run {
            listOf(nextTrackCommand, previousTrackCommand, changePlaybackPositionCommand).forEach { it.enabled = next != null }
            listOf(skipForwardCommand, skipBackwardCommand).forEach { it.enabled = next?.book == true }
        }
    }

    /** What each button does, and how to take each back. In a book Next and Previous go 30 s, as on Android (bookPress and bookSeek in :app). */
    private fun listenToAll(): List<() -> Unit> = MPRemoteCommandCenter.sharedCommandCenter().run {
        listOf(skipForwardCommand, skipBackwardCommand).forEach { it.preferredIntervals = listOf(NSNumber(double = BOOK_SKIP_MS / 1_000.0)) }
        listOf(
            listen(playCommand) { play() },
            listen(pauseCommand) { pause() },
            listen(togglePlayPauseCommand) { if (player.transport.value.playing) pause() else play() },
            listen(nextTrackCommand) {
                if (inBook(player.core.book.value.current)) return@listen skip(BOOK_SKIP_MS)
                player.next()
                answer()
            },
            listen(previousTrackCommand) {
                if (inBook(player.core.book.value.current)) return@listen skip(-BOOK_SKIP_MS)
                player.previous()
                answer()
            },
            listen(skipForwardCommand) { skip(BOOK_SKIP_MS) },
            listen(skipBackwardCommand) { skip(-BOOK_SKIP_MS) },
            listen(changePlaybackPositionCommand) { seconds ->
                if (seconds != null) player.seekTo((seconds * 1_000).toLong())
                answer()
            },
        )
    }

    private fun play(): MPRemoteCommandHandlerStatus {
        soundRefused = false
        player.setPlayWhenReady(true, tapped = true)
        return when {
            soundRefused -> MPRemoteCommandHandlerStatusCommandFailed
            // A live Camp waiting at a song's end takes the Play and stays paused till its next song.
            player.engine.run { playWhenReady || campWaits && atItemEnd || loaded.isEmpty() } -> answer()
            // The player stopped again at once: it can read none of its songs.
            else -> MPRemoteCommandHandlerStatusNoSuchContent
        }
    }

    private fun pause(): MPRemoteCommandHandlerStatus {
        player.setPlayWhenReady(false)
        return answer()
    }

    private fun skip(deltaMs: Long): MPRemoteCommandHandlerStatus {
        shown()?.let { player.seekTo(seekTarget(it.positionAt(nowMs()), it.durationMs, deltaMs)) }
        return answer()
    }

    /** Whether there was a song to press a button for; one still being read is waited for. */
    private fun answer(): MPRemoteCommandHandlerStatus =
        if (player.engine.loaded.isEmpty() && player.core.ready.value && library.value !is LibraryState.Loading) MPRemoteCommandHandlerStatusNoActionableNowPlayingItem else MPRemoteCommandHandlerStatusSuccess

    /** iOS gave a Play no sound. */
    fun refused() {
        soundRefused = true
        anew()
    }

    /** Told again with nothing changed: a Play came to nothing, and iOS may show the song playing since the tap. */
    fun anew() = tell(anyway = true)

    /** After a media services reset. Apple doesn't say whether iOS still has the buttons and the song then. */
    fun again() {
        close()
        targets = listenToAll()
        tell()
    }

    fun close() {
        targets.forEach { it() }
        write(null)
    }

    private companion object {
        /** How far iOS's own count of the place may be off before it is told again. */
        const val OFF_MS: Long = 1_000

        /** The waits before each try at a cover that can't be read. */
        val READ_AFTER_MS = listOf(0L, 2_000L, 10_000L)
    }
}

/** [pressed] at each press of [command] on the main thread, with the place in seconds it asks for, if it does, and its answer to iOS; what comes back ends that. */
internal fun listenTo(command: MPRemoteCommand, pressed: (Double?) -> MPRemoteCommandHandlerStatus): () -> Unit {
    val target = command.addTargetWithHandler { event ->
        val seconds = (event as? MPChangePlaybackPositionCommandEvent)?.positionTime
        if (NSThread.isMainThread) return@addTargetWithHandler pressed(seconds)
        // Apple names no thread for it. Not waited for: iOS may hold a lock of its own that the main thread wants.
        phoneLog("a button told off the main thread")
        dispatch_async(dispatch_get_main_queue()) { pressed(seconds) }
        MPRemoteCommandHandlerStatusSuccess
    }
    return { command.removeTarget(target) }
}

/** [bytes], a song's cover, at most [LOCK_COVER_PX] on its longer side; null when it is no picture. */
private fun lockCover(bytes: ByteArray): MPMediaItemArtwork? {
    val scaled = scaledCover(bytes, LOCK_COVER_PX) ?: return null
    val image = UIImage.imageWithCGImage(scaled)
    CGImageRelease(scaled)
    return MPMediaItemArtwork(image.size) { image }
}

private const val LOCK_COVER_PX: Int = 1_024
