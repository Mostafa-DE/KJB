package app.lyrify.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import app.lyrify.library.SongPicture
import app.lyrify.player.CoverFound
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplicationDidReceiveMemoryWarningNotification
import kotlin.math.max
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi

/** The iPhone's covers: the songs' own files, read as they are shown. */
internal object IosCovers : FileCovers()

/**
 * Songs' covers from their files ([find], [read]), as Android's loader has them from MediaStore: at the smallest of [STEPS]
 * that fills the place, kept in memory up to [bytesMax], the ones shown longest ago let go first, and all of them when iOS
 * warns of low memory. Everything but the reads and the scaling is on the main thread, so nothing here is locked.
 */
internal open class FileCovers(
    private val bytesMax: Int = COVER_BYTES,
    private val find: (String) -> SongPicture? = SongPicture.Companion::of,
    private val read: (SongPicture) -> CoverFound<ByteArray>? = SongPicture::read,
) : CoverPort {
    /** Always empty: a changed file is another [SongPicture], which is seen each time its cover is shown. */
    override val versions: StateFlow<Map<String, Int>> = MutableStateFlow(emptyMap())

    /** What was found for a song at a step: [cover], or null for none; [whole] when the file has no more to give a larger place. */
    private class Kept(val picture: SongPicture, val step: Int, val cover: ImageBitmap?) {
        val whole = cover == null || max(cover.width, cover.height) < step
        val bytes = if (cover == null) NONE_BYTES else cover.width * cover.height * 4
    }

    /** One read of a file, for all the places [waiting] for it. */
    private class Reading(val found: Deferred<CoverFound<ByteArray>?>) {
        var waiting = 0
    }

    /** By the song's path and the step, the one shown longest ago first. */
    private val kept = LinkedHashMap<Pair<String, Int>, Kept>()

    /** What [kept] takes, never over [bytesMax]. */
    internal var bytes = 0
        private set

    /** A place has one from its look at the file till its cover is scaled, so no more whole pictures than these are in memory, but for at most two still being read for places that left. */
    private val turns = Semaphore(READS)

    /** The reads, apart from the places: one begun goes on when its place has left, and the next waits for it. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(READS))
    private val readings = mutableMapOf<SongPicture, Reading>()

    /** One cover is scaled at a time, so at most one large one is in memory, and a step two places wait for is scaled once. Tests hold it. */
    internal val scaling = Mutex()

    init {
        NSNotificationCenter.defaultCenter.addObserverForName(UIApplicationDidReceiveMemoryWarningNotification, null, NSOperationQueue.mainQueue) { _ ->
            kept.clear()
            bytes = 0
            // Their pixels go only once Kotlin's collector has found them.
            @OptIn(NativeRuntimeApi::class)
            GC.schedule()
        }
    }

    @Composable
    override fun Cover(model: Any, at: CoverAt, modifier: Modifier) {
        if (model is ImageBitmap) return Image(model, null, modifier, contentScale = ContentScale.Crop, filterQuality = FilterQuality.Medium)
        val path = (model as? SongArt)?.path ?: return
        // The player's cover grows out of the bar's, so it isn't read at each size it passes. The glow is blurred: the smallest does for it at any size.
        var step by remember(at) { mutableIntStateOf(if (at == CoverAt.PLAYER) STEPS.last() else if (at == CoverAt.BACKDROP) STEPS.first() else 0) }
        Box(modifier.onSizeChanged { size -> if (at != CoverAt.BACKDROP) step = max(step, STEPS.firstOrNull { it >= max(size.width, size.height) } ?: STEPS.last()) }) {
            key(path) {
                var cover by remember { mutableStateOf(inMemory(path, if (step == 0) STEPS.last() else step)?.cover) }
                val atOnce = remember { cover != null }
                val shown = animateFloatAsState(if (cover == null) 0f else 1f, if (atOnce) snap() else motion(tween(Motion.FADE_IN_MS), LocalReducedMotion.current), label = "cover")
                // This frame's step: the effect runs after the layout, which may have raised it, and the next frame would throw away what it began.
                val now = step
                LaunchedEffect(now) { if (now > 0) load(path, now)?.let { cover = it.cover } }
                cover?.let { Image(it, null, Modifier.fillMaxSize().graphicsLayer { alpha = shown.value }, contentScale = ContentScale.Crop, filterQuality = FilterQuality.Medium) }
            }
        }
    }

    @Composable
    override fun backdropReady(art: SongArt): Boolean = inMemory(art.path, STEPS.first())?.takeIf { it.fills(STEPS.first()) }?.cover != null

    /** Nothing is read ahead yet: a skip's cover comes as it is shown. */
    @Composable
    override fun ReadAhead(covers: List<SongArt>, playerPx: Int, barPx: Int) = Unit

    private fun Kept.fills(step: Int): Boolean = whole || this.step >= step

    /** The best of what is in memory for a place of [step]: the smallest that fills it, else the largest. */
    private fun inMemory(path: String, step: Int): Kept? {
        val all = STEPS.mapNotNull { kept[path to it] }
        return (all.firstOrNull { it.fills(step) } ?: all.lastOrNull())?.also {
            kept.remove(path to it.step)
            kept[path to it.step] = it
        }
    }

    /**
     * The cover of the song at [path] for a place of [step], from memory while the file is as it was; null when the file can't be
     * found or read now: the place keeps what it shows, and it is asked again the next time. A place
     * that goes gives its turn back at once while it waits for its turn, its read or the scaling, and once done while its cover
     * is scaled.
     */
    private suspend fun load(path: String, step: Int): Kept? = turns.withPermit {
        val picture = withContext(Dispatchers.IO) { find(path) } ?: return null
        fun ready() = inMemory(path, step)?.takeIf { it.picture == picture && it.fills(step) }
        ready()?.let { return it }
        val reading = readings.getOrPut(picture) { Reading(scope.async { read(picture) }) }
        reading.waiting++
        try {
            val found = reading.found.await() ?: return null
            return scaling.withLock {
                ready() ?: keep(path, Kept(picture, step, (found as? CoverFound.Own)?.let { withContext(Dispatchers.IO) { songCover(it.cover, step) } }))
            }
        } finally {
            if (--reading.waiting == 0) {
                readings.remove(picture)
                reading.found.cancel()
            }
        }
    }

    private fun keep(path: String, new: Kept): Kept {
        fun letGo(key: Pair<String, Int>) = kept.remove(key)?.let { bytes -= it.bytes }
        STEPS.map { path to it }.forEach { if (it.second == new.step || kept[it]?.picture != new.picture) letGo(it) }
        kept[path to new.step] = new
        bytes += new.bytes
        while (bytes > bytesMax) letGo(kept.keys.first())
        return new
    }

    internal companion object {
        /** The longer sides covers are kept at, in px: a row's or the glow's, a sheet's, a card's or a hero's, and the player's. */
        val STEPS = listOf(192, 320, 640, 1080)

        /**
         * 64 MB. What a full screen takes: 16 rows (192 px, 0.15 MB each) 2.4, 10 album cards (640 px, 1.6 each) 16.4, the
         * player's and both its neighbours' (1080 px, 4.7 each) 14.0 and a hero's 1.6, in all 34.4; the rest holds 200 rows more.
         */
        const val COVER_BYTES = 64_000_000

        /** What is counted for a song known to have no cover. */
        private const val NONE_BYTES = 200

        /** Files read at once, and places that have a turn. */
        private const val READS = 3
    }
}
