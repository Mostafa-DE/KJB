@file:OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)

package app.lyrify.library

import app.lyrify.lyrics.EmbeddedLyrics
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
import platform.Foundation.NSFileType
import platform.Foundation.NSFileTypeDirectory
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

/**
 * The iPhone's library, one per process ([graph]): the songs in [folder], read at launch and looked at again each time KJB
 * comes to the front, as the Files app and Finder change them behind it.
 */
internal class IosLibraryGraph(val folder: Path, tags: TagReader, settings: Flow<Settings>) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val source = FolderSource(
        FileSystem.SYSTEM,
        folder,
        tags,
        changes = callbackFlow {
            val observer = NSNotificationCenter.defaultCenter.addObserverForName(UIApplicationWillEnterForegroundNotification, null, null) { _ -> trySend(Unit) }
            awaitClose { NSNotificationCenter.defaultCenter.removeObserver(observer) }
        },
    )

    val repository = LibraryRepository(
        object : LibrarySource by source {
            override fun stamp(): String? {
                renameBackslashes(folder.toString(), top = true)
                return source.stamp()
            }
        },
        settings,
        scope,
        log = phoneLog,
    )

    /**
     * Gives what Finder put into the folder at [path] with a backslash in its name one both phones can have, as Okio can't
     * name such a file, so the scan would leave it out. A song and its .lrc stay together, and nothing is ever replaced.
     */
    private fun renameBackslashes(path: String, top: Boolean) {
        val manager = NSFileManager.defaultManager
        fun isFolder(at: String): Boolean = manager.attributesOfItemAtPath(at, null)?.get(NSFileType) == NSFileTypeDirectory
        val names = manager.contentsOfDirectoryAtPath(path, null).orEmpty().map { it as String }
            .filterNot { it.startsWith('.') || (top && it.equals(FolderSource.APP_DATA, ignoreCase = true)) }
        val (folders, others) = names.partition { isFolder("$path/$it") }
        folders.forEach { renameBackslashes("$path/$it", top = false) }
        (folders.map { it to "" } + others.map { name -> name.substringBeforeLast('.') to name.removePrefix(name.substringBeforeLast('.')) })
            .filter { (stem, type) -> '\\' in stem && '\\' !in type }
            .groupBy({ it.first }, { it.second })
            .forEach { (stem, types) ->
                val base = FileNames.safe(stem, "Song")
                val name = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base ($it)" }
                    .first { name -> types.none { manager.fileExistsAtPath("$path/$name$it") } }
                // Refuses when something has the name by now; then the next scan tries again.
                types.forEach { manager.moveItemAtPath("$path/$stem$it", "$path/$name$it", null) }
            }
    }

    /** Its work stopped: for tests, as the process's graph lives as long as KJB. */
    suspend fun close() = scope.coroutineContext.job.cancelAndJoin()

    companion object {
        private val lock = SynchronizedObject()
        private var made: IosLibraryGraph? = null

        /** The process's graph over [documents]. */
        fun graph(): IosLibraryGraph = synchronized(lock) {
            made ?: IosLibraryGraph(documents(), AvTagReader(), IosSettings.store().settings).also { made = it }
        }

        /** KJB's Documents folder, which the Files app and Finder show: songs and their .lrc files only (design 6.4). */
        fun documents(): Path = checkNotNull(NSFileManager.defaultManager.URLForDirectory(NSDocumentDirectory, NSUserDomainMask, null, true, null)?.path).toPath()
    }
}

/**
 * Song tags as AVFoundation gives them (design 6.4 has what it gives for each format). [open] makes a file's asset.
 */
internal class AvTagReader(
    private val open: (Path) -> AVURLAsset = { AVURLAsset(uRL = NSURL.fileURLWithPath(it.toString()), options = null) },
) : TagReader {
    override fun read(path: Path, song: Song, limitMs: Long): TagsRead = autoreleasepool {
        val asset = open(path)
        failure(asset, limitMs)?.let { return@autoreleasepool it }
        val items = asset.metadata.filterIsInstance<AVMetadataItem>()
        fun text(found: (AVMetadataItem) -> Boolean): String? = items.firstNotNullOfOrNull { item -> item.takeIf(found)?.stringValue()?.trim()?.takeIf(String::isNotEmpty) }
        fun text(identifiers: Set<String>): String? = text { it.identifier?.uppercase() in identifiers }
        /** A track or disc: "3", "03" or "3/12", or an M4A's own bytes, where the number is the second of its 16-bit ones. */
        fun number(identifiers: Set<String>, m4a: String): Int? =
            (text(identifiers)?.let(::number) ?: items.firstOrNull { it.identifier == m4a }?.dataValue()?.takeIf { it.length >= 4uL }?.bytes?.readBytes(4)?.let { (it[2].toUByte().toInt() shl 8) + it[3].toUByte().toInt() })?.takeIf { it > 0 }
        TagsRead.Read(song.copy(
            title = text { it.commonKey() == AVMetadataCommonKeyTitle } ?: song.title,
            artist = text { it.commonKey() == AVMetadataCommonKeyArtist },
            album = text { it.commonKey() == AVMetadataCommonKeyAlbumName },
            albumArtist = text(ALBUM_ARTIST),
            durationMs = (CMTimeGetSeconds(asset.duration) * 1_000).takeIf { it.isFinite() && it > 0 }?.toLong() ?: 0,
            track = number(TRACK, "itsk/trkn"),
            disc = number(DISC, "itsk/disk"),
            // Never the common creation date: for ID3v2.3 that is TDAT, a day and a month.
            year = text(YEAR)?.take(4)?.let(::number)?.takeIf { it > 0 },
            genre = text(GENRE),
        ))
    }

    /** The first picture in the file at [path]; null for none, or a file that can't be read. Blocking. */
    fun artwork(path: Path): ByteArray? = autoreleasepool {
        open(path).takeIf { failure(it, FolderSource.SONG_MS) == null }?.metadata?.firstNotNullOfOrNull { item -> (item as? AVMetadataItem)?.takeIf { it.commonKey() == AVMetadataCommonKeyArtwork }?.dataValue()?.let { it.bytes?.readBytes(it.length.toInt()) } }
            ?: EmbeddedLyrics.flacPicture(path)
    }

    /** Loads [asset]'s tags and length; null once it has them. */
    private fun failure(asset: AVURLAsset, limitMs: Long): TagsRead? {
        val told = dispatch_semaphore_create(0)
        asset.loadValuesAsynchronouslyForKeys(KEYS) { dispatch_semaphore_signal(told) }
        if (dispatch_semaphore_wait(told, dispatch_time(DISPATCH_TIME_NOW, limitMs * NSEC_PER_MSEC.toLong())) != 0L) {
            asset.cancelLoading()
            return TagsRead.Hung
        }
        return TagsRead.Unreadable.takeUnless { KEYS.all { key -> asset.statusOfValueForKey(key, null) == AVKeyValueStatusLoaded } }
    }

    private fun number(tag: String): Int? = tag.takeWhile { it in '0'..'9' }.toIntOrNull()

    private companion object {
        val KEYS = listOf("metadata", "duration")

        /** AVFoundation's identifiers in capitals: Vorbis names are written in any case. */
        val ALBUM_ARTIST = setOf("ID3/TPE2", "ITSK/AART", "VORB/ALBUMARTIST")
        val TRACK = setOf("ID3/TRCK", "VORB/TRACKNUMBER")
        val DISC = setOf("ID3/TPOS", "VORB/DISCNUMBER")
        val YEAR = setOf("ID3/TDRC", "ID3/TYER", "ITSK/%A9DAY", "VORB/DATE")
        val GENRE = setOf("ID3/TCON", "ITSK/%A9GEN", "VORB/GENRE")
    }
}
