@file:OptIn(BetaInteropApi::class, ExperimentalForeignApi::class, ExperimentalObjCRefinement::class)

package app.lyrify.library

import app.lyrify.books.BookMarks
import app.lyrify.books.IosBooks
import app.lyrify.downloads.safeStem
import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.lyrics.EmbeddedLyrics
import app.lyrify.moveWithoutReplacing
import app.lyrify.phoneLog
import app.lyrify.player.CoverFound
import app.lyrify.player.PlayerCore
import app.lyrify.settings.IosSettings
import app.lyrify.settings.Settings
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.readBytes
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import platform.AVFoundation.AVKeyValueStatusLoaded
import platform.AVFoundation.AVMetadataCommonKeyAlbumName
import platform.AVFoundation.AVMetadataCommonKeyArtist
import platform.AVFoundation.AVMetadataCommonKeyArtwork
import platform.AVFoundation.AVMetadataCommonKeyTitle
import platform.AVFoundation.AVMetadataItem
import platform.AVFoundation.AVMetadataKeySpaceID3
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.cancelLoading
import platform.AVFoundation.commonKey
import platform.AVFoundation.dataValue
import platform.AVFoundation.key
import platform.AVFoundation.keySpace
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
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The iPhone's library, one per process ([graph]): the songs in [folder], read at launch and looked at again each time KJB
 * or one of its pages comes to the front, as the Files app and Finder change them behind it, when Library is pulled down,
 * and [NEXT_LOOK] after each change. Public for :shared-ui's Library tab, never in Swift's header.
 */
@HiddenFromObjC
class IosLibraryGraph internal constructor(
    val folder: Path,
    tags: TagReader,
    settings: Flow<Settings>,
    marks: Flow<BookMarks> = flowOf(BookMarks()),
    nextLook: Duration = NEXT_LOOK,
) {
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> phoneLog("library work failed: ${e::class.simpleName}") })

    val source = FolderSource(
        FileSystem.SYSTEM,
        folder,
        tags,
        changes = callbackFlow {
            val observer = NSNotificationCenter.defaultCenter.addObserverForName(UIApplicationWillEnterForegroundNotification, null, null) { _ -> trySend(Unit) }
            awaitClose { NSNotificationCenter.defaultCenter.removeObserver(observer) }
        },
        move = ::moveWithoutReplacing,
        originOf = ::originOf,
        keepOrigin = ::keepOrigin,
        log = phoneLog,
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
        marks = marks,
        log = phoneLog,
    )

    val music = MusicImport(this)

    /**
     * Gives the folders, songs and .lrc files Finder put into the folder at [path] with a backslash in their name one both
     * phones can have, as Okio can't name such a file, so the scan would leave it out. Nothing is ever replaced. The .lrc beside
     * a song goes first, and when it can't be moved the song waits with it for the next scan.
     */
    private fun renameBackslashes(path: String, top: Boolean) {
        val manager = NSFileManager.defaultManager
        fun isFolder(at: String): Boolean = manager.attributesOfItemAtPath(at, null)?.get(NSFileType) == NSFileTypeDirectory
        val names = manager.contentsOfDirectoryAtPath(path, null).orEmpty().map { it as String }
            .filterNot { it.startsWith('.') || (top && it.equals(FolderSource.APP_DATA, ignoreCase = true)) }
        val (folders, others) = names.partition { isFolder("$path/$it") }
        folders.forEach { renameBackslashes("$path/$it", top = false) }
        (folders.map { it to "" } + others.filter { it.substringAfterLast('.', "").lowercase() in FolderSource.READ }.map { name -> name.substringBeforeLast('.') to name.removePrefix(name.substringBeforeLast('.')) })
            .filter { (stem) -> '\\' in stem }
            .groupBy({ it.first }, { it.second })
            .forEach { (stem, types) ->
                val base = safeStem(stem, "Song")
                val name = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base ($it)" }
                    .first { name -> types.none { manager.fileExistsAtPath("$path/$name$it") } }
                // Refuses when something has the name by now.
                types.sortedByDescending { it.equals(".lrc", ignoreCase = true) }.all { manager.moveItemAtPath("$path/$stem$it", "$path/$name$it", null) }
            }
    }

    init {
        scope.launch { repository.keepLooking(nextLook) }
    }

    /**
     * Deletes [songs] for good ([FolderSource.delete]), then as on Android after its trash: they leave [player]'s queues, all
     * at once, and [playlists] with Favourites. The library is read again. It finishes though the page that asked goes.
     */
    suspend fun delete(songs: List<Song>, player: PlayerCore, playlists: PlaylistStore): Deleted? = withContext(NonCancellable) {
        val deleted = withContext(Dispatchers.IO) { source.delete(songs) }
        val gone = deleted?.songs.orEmpty().map { it.path }.toSet()
        if (gone.isNotEmpty()) {
            withContext(Dispatchers.Main) { player.trashed(gone) }
            if (!playlists.forget(gone)) phoneLog("delete: the playlists aren't saved")
        }
        repository.refresh()
        deleted
    }

    /** Its work stopped: for tests, as the process's graph lives as long as KJB. */
    suspend fun close() = scope.coroutineContext.job.cancelAndJoin()

    companion object {
        /** From a change of the library to the graph's own next look. */
        internal val NEXT_LOOK = 3.seconds

        private val lock = SynchronizedObject()

        /** The process's graph once made ([graph]), for a read that must not make one. */
        internal var made: IosLibraryGraph? = null
            private set

        /** The process's graph; [folder] is read only when it is made. */
        fun graph(folder: () -> Path = { documents() }): IosLibraryGraph = synchronized(lock) {
            made ?: IosLibraryGraph(folder(), AvTagReader(), IosSettings.store().settings, IosBooks.store().marks).also {
                made = it
                it.scope.launch(Dispatchers.IO) { putHint(it.folder) }
            }
        }

        /** The graph let go, so the next [graph] makes another: for tests, as the process's lives as long as KJB. */
        suspend fun close() {
            synchronized(lock) { made.also { made = null } }?.close()
        }

        /** Says in [folder] what it's for while nothing else is there: the Files app doesn't show an empty one. */
        internal fun putHint(folder: Path) {
            try {
                if (FileSystem.SYSTEM.list(folder).any { !it.name.startsWith('.') }) return
                FileSystem.SYSTEM.write(folder / "Put your songs here.txt", mustCreate = true) {
                    writeUtf8("KJB plays the songs you put in this folder. Lyrics go next to their song, in a .lrc file with the same name.\n")
                }
            } catch (_: IOException) {
                // safe: the next start tries again, unless a full phone left the file empty: then it stays so, and its name says it all
            }
        }

        /**
         * The songs, their .lrc files and [putHint]'s of the KJB in [home] (design 6.4): the app's Documents folder, which the
         * Files app and Finder show, for the phone's own ([IosHuddleGraph.kjbFolder]); for a test's, one inside it, never the
         * phone's.
         */
        fun documents(home: Path = IosHuddleGraph.launchFolder()): Path = if (home == IosHuddleGraph.kjbFolder()) {
            checkNotNull(NSFileManager.defaultManager.URLForDirectory(NSDocumentDirectory, NSUserDomainMask, null, true, null)?.path).toPath()
        } else {
            (home / "Documents").also { FileSystem.SYSTEM.createDirectories(it) }
        }
    }
}

/**
 * Song tags as AVFoundation gives them (design 6.4 has what it gives for each format), by the names Android's own readers
 * take (its MetaDataUtils, MP3Extractor and MPEG4Extractor, and MediaProvider's scan). On purpose it gives two things more: a year
 * from an ID3v2.4 TDRC or a FLAC's DATE, which Android lists without one, and the name of a genre's number ("(17)", an M4A's
 * gnre), which Android lists as it stands. [open] makes a file's asset and [load] loads it.
 */
internal class AvTagReader(
    /** Starts loading an asset's tags and length, and tells when that has ended. */
    private val load: (AVURLAsset, () -> Unit) -> Unit = { asset, told -> asset.loadValuesAsynchronouslyForKeys(KEYS, told) },
    private val open: (Path) -> AVURLAsset = { AVURLAsset(uRL = NSURL.fileURLWithPath(it.toString()), options = null) },
) : TagReader {
    override fun read(path: Path, song: Song, limitMs: Long): TagsRead = autoreleasepool {
        val asset = open(path)
        failure(asset, limitMs)?.let { return@autoreleasepool it }
        // Of a name given twice Android takes a Vorbis comment's last, and the first of the others.
        val items = asset.metadata.filterIsInstance<AVMetadataItem>().let { if (song.mimeType == "audio/flac") it.asReversed() else it }
        fun text(found: (AVMetadataItem) -> Boolean): String? = items.firstNotNullOfOrNull { item -> item.takeIf(found)?.stringValue()?.trim()?.takeIf(String::isNotEmpty) }
        fun text(identifiers: Set<String>): String? = text { name(it.identifier, it.keySpace(), it.key())?.uppercase() in identifiers }
        /** The 16-bit number at [at] in an M4A's own bytes. */
        fun number(m4a: String, at: Int): Int? =
            items.firstOrNull { it.identifier?.uppercase() == m4a }?.dataValue()?.takeIf { it.length.toInt() >= at + 2 }?.bytes?.readBytes(at + 2)?.let { (it[at].toUByte().toInt() shl 8) + it[at + 1].toUByte().toInt() }
        /** A track or disc: "3", "03" or "3/12", or an M4A's, the second of its numbers. */
        fun number(identifiers: Set<String>, m4a: String): Int? = (text(identifiers)?.takeWhile { it in '0'..'9' }?.toIntOrNull() ?: number(m4a, at = 2))?.takeIf { it > 0 }
        val albumArtist = text(ALBUM_ARTIST)
        TagsRead.Read(song.copy(
            title = text(setOf("VORB/TITLE")) ?: text { it.commonKey() == AVMetadataCommonKeyTitle } ?: song.title,
            artist = text(setOf("VORB/ARTIST")) ?: text { it.commonKey() == AVMetadataCommonKeyArtist } ?: albumArtist,
            album = text(setOf("VORB/ALBUM")) ?: text { it.commonKey() == AVMetadataCommonKeyAlbumName },
            albumArtist = albumArtist,
            durationMs = (CMTimeGetSeconds(asset.duration) * 1_000).takeIf { it.isFinite() && it > 0 }?.toLong() ?: 0,
            track = number(TRACK, "ITSK/TRKN"),
            disc = number(DISC, "ITSK/DISK"),
            // Never the common creation date: for ID3v2.3 that is TDAT, a day and a month.
            year = (text(YEAR) ?: text(DATE))?.let { FOUR_DIGITS.find(it) }?.value?.toInt(),
            // iTunes numbers ID3v1's genres from 1.
            genre = text(GENRE) ?: number("ITSK/GNRE", at = 0)?.let { ID3V1_GENRES.getOrNull(it - 1) },
        ))
    }

    /** The [picture] in the file at [path], of any size; null for none, or a file that can't be read. Blocking. */
    fun artwork(path: Path): ByteArray? = (picture(path, Int.MAX_VALUE) as? CoverFound.Own)?.cover

    /** The first picture of at most [bytesMax] in the file at [path], but of a FLAC's the one [EmbeddedLyrics.flacPicture] takes; [CoverFound.NoArt] when it has none, null when it can't be read. Blocking. */
    fun picture(path: Path, bytesMax: Int = EmbeddedLyrics.MAX_PICTURE_BYTES): CoverFound<ByteArray>? = autoreleasepool {
        val asset = open(path)
        val failure = failure(asset, FolderSource.SONG_MS)
        val bytes = asset.takeIf { failure == null }?.metadata?.firstNotNullOfOrNull { item -> (item as? AVMetadataItem)?.takeIf { it.commonKey() == AVMetadataCommonKeyArtwork }?.dataValue()?.takeIf { it.length in 1uL..bytesMax.toULong() }?.let { it.bytes?.readBytes(it.length.toInt()) } }
            ?: EmbeddedLyrics.flacPicture(path)
        bytes?.let { CoverFound.Own(it) } ?: CoverFound.NoArt.takeIf { failure == null }
    }

    /** Loads [asset]'s tags and length; null once it has them. */
    private fun failure(asset: AVURLAsset, limitMs: Long): TagsRead? {
        val told = dispatch_semaphore_create(0)
        load(asset) { dispatch_semaphore_signal(told) }
        val inTime = dispatch_semaphore_wait(told, dispatch_time(DISPATCH_TIME_NOW, limitMs * NSEC_PER_MSEC.toLong())) == 0L
        return when {
            // Also after the time: its clock runs on while iOS has KJB suspended, and the answer may be in.
            KEYS.all { asset.statusOfValueForKey(it, null) == AVKeyValueStatusLoaded } -> null
            inTime -> TagsRead.Unreadable
            else -> TagsRead.Hung.also { asset.cancelLoading() }
        }
    }

    /** An item's name: its [identifier], or for an ID3v2.2 frame, which has none, its [key], three letters. An item of another [keySpace] without one has no name. */
    internal fun name(identifier: String?, keySpace: String?, key: Any?): String? = identifier ?: if (keySpace == AVMetadataKeySpaceID3) "ID3/$key" else null

    private companion object {
        val KEYS = listOf("metadata", "duration")

        /** AVFoundation's identifiers in capitals: Vorbis names are written in any case. */
        val ALBUM_ARTIST = setOf("ID3/TPE2", "ID3/TP2", "ITSK/AART", "VORB/ALBUMARTIST", "VORB/ALBUM ARTIST", "VORB/ALBUM%20ARTIST")
        val TRACK = setOf("ID3/TRCK", "ID3/TRK", "VORB/TRACKNUMBER")
        val DISC = setOf("ID3/TPOS", "ID3/TPA", "VORB/DISCNUMBER")

        /** Android's names for a year, asked before the dates. */
        val YEAR = setOf("ID3/TYER", "ID3/TYE", "VORB/YEAR")
        val DATE = setOf("ID3/TDRC", "ITSK/%A9DAY", "VORB/DATE")
        val GENRE = setOf("ID3/TCON", "ID3/TCO", "ITSK/%A9GEN", "VORB/GENRE")

        /** A year anywhere in its tag, as MediaProvider finds it: "2004-05-06", "05/2004". */
        val FOUR_DIGITS = Regex("[1-9][0-9]{3}")
    }
}
