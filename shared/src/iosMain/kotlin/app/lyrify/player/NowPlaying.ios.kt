@file:OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)

package app.lyrify.player

import app.lyrify.books.BOOK_SKIP_MS
import app.lyrify.books.inBook
import app.lyrify.library.AvTagReader
import app.lyrify.library.LibraryState
import app.lyrify.library.displayTitle
import app.lyrify.phoneLog
import app.lyrify.settings.Settings
import app.lyrify.sinceBootNanos
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.Path
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSData
import platform.Foundation.NSNumber
import platform.Foundation.NSThread
import platform.Foundation.create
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
 * what KJB's own do. iOS counts the place on by itself, so it is told of changes only. Main thread only.
 */
internal class NowPlaying(
    private val player: IosPlayerGraph,
    private val library: StateFlow<LibraryState>,
    private val settings: StateFlow<Settings>,
    /** A live Camp's speed, null outside one. */
    private val campSpeed: StateFlow<Speed?>,
    private val fileAt: (String) -> Path?,
    scope: CoroutineScope,
    private val listen: (MPRemoteCommand, (Double?) -> MPRemoteCommandHandlerStatus) -> () -> Unit,
) {
    private data class Told(val title: String, val artist: String?, val album: String?, val durationMs: Long, val speed: Float, val playing: Boolean, val book: Boolean, val cover: MPMediaItemArtwork?)

    /** A song's cover, by its file and when that last changed. */
    private data class CoverOf(val path: String, val modifiedAt: Long?)

    private val arriving = player.arriving.stateIn(scope, SharingStarted.Eagerly, emptyMap())

    private var told: Told? = null
    private var toldMs = 0L
    private var toldAt = 0L

    private val wanted = MutableStateFlow<CoverOf?>(null)
    private var cover: Pair<CoverOf, MPMediaItemArtwork>? = null

    /** iOS gave the last Play no sound ([refused]). */
    private var soundRefused = false

    private var targets = listenToAll()

    init {
        write(null)
        listOf(player.transport, library, arriving, settings).forEach { flow -> scope.launch { flow.collect { tell() } } }
        scope.launch {
            // One read at a time: a song skipped past is waited for, and its cover dropped.
            wanted.collectLatest { of ->
                val file = of?.takeIf { it != cover?.first }?.let { fileAt(it.path) } ?: return@collectLatest
                cover = of to (withContext(Dispatchers.IO) { AvTagReader().artwork(file)?.let(::lockCover)?.let { image -> MPMediaItemArtwork(image.size) { image } } } ?: return@collectLatest)
                tell()
            }
        }
    }

    private fun nowMs(): Long = sinceBootNanos() / 1_000_000

    /** The song the player holds, as KJB's screens show it. */
    private fun shown(): PlayerUi? {
        val transport = player.transport.value
        return playerUi(player.core.book.value, player.core.repeat.value, null, transport, (library.value as? LibraryState.Ready)?.library, nowMs(), arriving.value)?.takeIf { it.item.uid == transport.uid }
    }

    private fun tell() {
        val ui = shown()
        // The queue is on another song, which the player tells of next.
        if (ui == null && player.transport.value.uid != null) return
        wanted.value = ui?.let { CoverOf(it.item.song.path, it.named?.modifiedAt) }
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
        if (next != told || abs(positionMs - counted) > OFF_MS) write(next, positionMs)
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
        player.setPlayWhenReady(true)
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
        if (player.engine.loaded.isEmpty() && player.core.ready.value && library.value is LibraryState.Ready) MPRemoteCommandHandlerStatusNoActionableNowPlayingItem else MPRemoteCommandHandlerStatusSuccess

    /** iOS gave a Play no sound. */
    fun refused() {
        soundRefused = true
        anew()
    }

    /** Told again with nothing changed: a Play came to nothing, and iOS may show the song playing since the tap. */
    fun anew() {
        told = null
        tell()
    }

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

/** [own], a song's cover, decoded and at most [LOCK_COVER_PX] on its longer side; null when it is no picture. */
internal fun lockCover(own: ByteArray): UIImage? = autoreleasepool {
    if (own.isEmpty()) return@autoreleasepool null
    val cover = own.usePinned { UIImage.imageWithData(NSData.create(bytes = it.addressOf(0), length = own.size.toULong())) } ?: return@autoreleasepool null
    val (width, height) = cover.size.useContents { width to height }
    val times = minOf(1.0, LOCK_COVER_PX / maxOf(width, height))
    // Never the whole cover decoded: some are of 100 megapixels.
    cover.imageByPreparingThumbnailOfSize(CGSizeMake(width * times, height * times))
}

private const val LOCK_COVER_PX: Double = 1_024.0
