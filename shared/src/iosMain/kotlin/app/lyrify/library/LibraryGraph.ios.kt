@file:OptIn(BetaInteropApi::class, ExperimentalForeignApi::class, ExperimentalObjCRefinement::class)

package app.lyrify.library

import app.lyrify.lyrics.EmbeddedLyrics
import app.lyrify.mutant
import app.lyrify.phoneLog
import app.lyrify.settings.IosSettings
import app.lyrify.settings.Settings
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.readBytes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.job
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import platform.AVFoundation.AVKeyValueStatusLoaded
import platform.AVFoundation.AVMetadataCommonKeyAlbumName
import platform.AVFoundation.AVMetadataCommonKeyArtist
import platform.AVFoundation.AVMetadataCommonKeyArtwork
import platform.AVFoundation.AVMetadataCommonKeyTitle
import platform.AVFoundation.AVMetadataItem
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.cancelLoading
import platform.AVFoundation.commonKey
import platform.AVFoundation.dataValue
import platform.AVFoundation.metadata
import platform.AVFoundation.stringValue
import platform.CoreMedia.CMTimeGetSeconds
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSURL
import platform.Foundation.NSUserDomainMask
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_MSEC
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.darwin.dispatch_time
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/**
 * The iPhone's library, one per process ([graph]): the songs in [folder], read at launch and looked at again each time KJB
 * comes to the front, as the Files app and Finder change them behind it. Public for :shared-ui's Library tab, never in
 * Swift's header.
 */
@HiddenFromObjC
class IosLibraryGraph internal constructor(folder: Path, tags: TagReader, settings: Flow<Settings>) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val source = FolderSource(
        FileSystem.SYSTEM,
        folder,
        tags,
        changes = callbackFlow {
            val observer = NSNotificationCenter.defaultCenter.addObserverForName(if (mutant(6)) "KJB-never" else UIApplicationWillEnterForegroundNotification, null, null) { _ -> trySend(Unit) }
            awaitClose { NSNotificationCenter.defaultCenter.removeObserver(observer) }
        },
    )

    val repository = LibraryRepository(source, settings, scope, log = phoneLog)

    /** Its work stopped: for tests, as the process's graph lives as long as KJB. */
    suspend fun close() = scope.coroutineContext.job.cancelAndJoin()

    companion object {
        private val lock = SynchronizedObject()
        private var made: IosLibraryGraph? = null

        /** The process's graph; [folder] is read only when it is made. */
        fun graph(folder: () -> Path = { documents() }): IosLibraryGraph = synchronized(lock) {
            made ?: IosLibraryGraph(folder(), AvTagReader(), IosSettings.store().settings).also { if (!mutant(10)) made = it }
        }

        /** The graph let go, so the next [graph] makes another: for tests, as the process's lives as long as KJB. */
        suspend fun close() {
            synchronized(lock) { made.also { if (!mutant(14)) made = null } }?.close()
        }

        /** KJB's Documents folder, which the Files app and Finder show: songs and their .lrc files only (design 6.4). */
        fun documents(): Path = checkNotNull(NSFileManager.defaultManager.URLForDirectory(if (mutant(15)) platform.Foundation.NSCachesDirectory else NSDocumentDirectory, NSUserDomainMask, null, true, null)?.path).toPath()
    }
}

/**
 * Song tags as AVFoundation gives them (design 6.4 has what it gives for each format), by the names Android's own readers
 * take (its MetaDataUtils, MP3Extractor and MPEG4Extractor, and MediaProvider's scan). [open] makes a file's asset.
 */
internal class AvTagReader(
    private val open: (Path) -> AVURLAsset = { AVURLAsset(uRL = NSURL.fileURLWithPath(it.toString()), options = null) },
) : TagReader {
    override fun read(path: Path, song: Song, limitMs: Long): TagsRead = autoreleasepool {
        val asset = open(path)
        failure(asset, limitMs)?.let { return@autoreleasepool it }
        // Of a name given twice Android takes a Vorbis comment's last, and the first of the others.
        val items = asset.metadata.filterIsInstance<AVMetadataItem>().let { if (song.mimeType == "audio/flac" && !mutant(17)) it.asReversed() else it }
        fun text(found: (AVMetadataItem) -> Boolean): String? = items.firstNotNullOfOrNull { item -> item.takeIf(found)?.stringValue()?.let { if (mutant(12)) it else it.trim().takeIf(String::isNotEmpty) } }
        fun text(identifiers: Set<String>): String? = text { (if (mutant(11)) it.identifier else it.identifier?.uppercase()) in identifiers }
        /** The 16-bit number at [at] in an M4A's own bytes. */
        fun number(m4a: String, at: Int): Int? =
            items.firstOrNull { !mutant(3) && it.identifier?.uppercase() == m4a }?.dataValue()?.takeIf { it.length.toInt() >= at + 2 }?.bytes?.readBytes(at + 2)?.let { (it[at].toUByte().toInt() shl 8) + it[at + 1].toUByte().toInt() }
        /** A track or disc: "3", "03" or "3/12", or an M4A's, the second of its numbers. */
        fun number(identifiers: Set<String>, m4a: String): Int? = (text(identifiers)?.takeWhile { it in '0'..'9' }?.toIntOrNull() ?: number(m4a, at = if (mutant(4)) 0 else 2))?.takeIf { it > 0 || mutant(13) }
        val albumArtist = text(if (mutant(19)) ALBUM_ARTIST.filterNot { " " in it || "%20" in it }.toSet() else ALBUM_ARTIST)
        TagsRead.Read(song.copy(
            title = text { it.commonKey() == AVMetadataCommonKeyTitle } ?: (if (mutant(21)) null else text(setOf("VORB/TITLE"))) ?: song.title,
            artist = text { it.commonKey() == AVMetadataCommonKeyArtist } ?: text(setOf("VORB/ARTIST")) ?: albumArtist.takeUnless { mutant(20) },
            album = text { it.commonKey() == AVMetadataCommonKeyAlbumName } ?: text(setOf("VORB/ALBUM")),
            albumArtist = albumArtist,
            durationMs = (CMTimeGetSeconds(asset.duration) * 1_000).takeIf { it.isFinite() && it > 0 }?.toLong() ?: 0,
            track = number(TRACK, "ITSK/TRKN"),
            disc = number(DISC, "ITSK/DISK"),
            // Never the common creation date: for ID3v2.3 that is TDAT, a day and a month.
            year = ((if (mutant(2)) text { it.commonKey() == platform.AVFoundation.AVMetadataCommonKeyCreationDate } else null) ?: (if (mutant(18)) null else text(setOf("VORB/YEAR"))) ?: text(YEAR))?.let { FOUR_DIGITS.find(if (mutant(23)) it.take(4) else it) }?.value?.toInt(),
            // iTunes numbers ID3v1's genres from 1.
            genre = text(GENRE) ?: number("ITSK/GNRE", at = 0)?.let { ID3V1_GENRES.getOrNull(if (mutant(16)) it else it - 1) },
        ))
    }

    /** The first picture in the file at [path]; null for none, or a file that can't be read. Blocking. */
    fun artwork(path: Path): ByteArray? = autoreleasepool {
        open(path).takeIf { failure(it, FolderSource.SONG_MS) == null }?.metadata?.firstNotNullOfOrNull { item -> (item as? AVMetadataItem)?.takeIf { it.commonKey() == AVMetadataCommonKeyArtwork }?.dataValue()?.let { it.bytes?.readBytes(it.length.toInt()) } }
            ?: if (mutant(5)) null else EmbeddedLyrics.flacPicture(path)
    }

    /** Loads [asset]'s tags and length; null once it has them. */
    private fun failure(asset: AVURLAsset, limitMs: Long): TagsRead? {
        val told = dispatch_semaphore_create(0)
        asset.loadValuesAsynchronouslyForKeys(KEYS) { dispatch_semaphore_signal(told) }
        val inTime = dispatch_semaphore_wait(told, dispatch_time(DISPATCH_TIME_NOW, (if (mutant(9)) FolderSource.SONG_MS else limitMs) * NSEC_PER_MSEC.toLong())) == 0L
        return when {
            // Also after the time: its clock runs on while iOS has KJB suspended, and the answer may be in.
            (inTime && mutant(1)) || (KEYS.all { asset.statusOfValueForKey(it, null) == AVKeyValueStatusLoaded } && (inTime || !mutant(22))) -> null
            inTime -> TagsRead.Unreadable
            else -> TagsRead.Hung.also { if (!mutant(8)) asset.cancelLoading() }
        }
    }

    private companion object {
        val KEYS = listOf("metadata", "duration")

        /** AVFoundation's identifiers in capitals: Vorbis names are written in any case. */
        val ALBUM_ARTIST = setOf("ID3/TPE2", "ID3/TP2", "ITSK/AART", "VORB/ALBUMARTIST", "VORB/ALBUM ARTIST", "VORB/ALBUM%20ARTIST")
        val TRACK = setOf("ID3/TRCK", "ID3/TRK", "VORB/TRACKNUMBER")
        val DISC = setOf("ID3/TPOS", "ID3/TPA", "VORB/DISCNUMBER")
        val YEAR = setOf("ID3/TDRC", "ID3/TYER", "ID3/TYE", "ITSK/%A9DAY", "VORB/DATE")
        val GENRE = setOf("ID3/TCON", "ID3/TCO", "ITSK/%A9GEN", "VORB/GENRE")

        /** A year anywhere in its tag, as MediaProvider finds it: "2004-05-06", "05/2004". */
        val FOUR_DIGITS = Regex("[1-9][0-9]{3}")
    }
}
